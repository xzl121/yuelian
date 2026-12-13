package com.hmdp.service.mq;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.hmdp.config.RabbitMqSeckillConfig;
import com.hmdp.config.SeckillProperties;
import com.hmdp.service.ISeckillService;
import com.rabbitmq.client.Channel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * RabbitMQ 消费端：手动 ACK + 延迟重试 + 死信。
 *
 * <pre>
 * order.queue ──成功──→ basicAck
 *      │
 *      ├─ 失败且 retry < max
 *      │     → publish 到 retry 队列（带 retry+1 头）+ ACK 原消息
 *      │     → retry 队列无消费者，TTL 到期后经死信自动回到 order.queue（延迟重试）
 *      │
 *      └─ 失败且 retry >= max
 *            → publish 到 dlx/dead + 回滚库存副本配额 + ACK 原消息
 * </pre>
 *
 * 为什么用「ACK 原消息 + 另投一条」而不是 nack/requeue：
 * requeue 是**立即**重投，没有延迟，失败消息会立刻回到队首形成忙等循环，
 * 把消费者 CPU 打满。用 TTL 队列才真正实现了「等一会儿再试」。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "seckill", name = "transport", havingValue = "rabbitmq")
public class RabbitMqSeckillConsumer {

    private final ISeckillService seckillService;
    private final SeckillProperties props;
    private final RabbitTemplate rabbitTemplate;

    private final AtomicLong consumedCount = new AtomicLong();
    private final AtomicLong retryCount = new AtomicLong();
    private final AtomicLong deadLetterCount = new AtomicLong();

    public RabbitMqSeckillConsumer(ISeckillService seckillService,
                                   SeckillProperties props,
                                   RabbitTemplate rabbitTemplate) {
        this.seckillService = seckillService;
        this.props = props;
        this.rabbitTemplate = rabbitTemplate;
    }

    @RabbitListener(queues = RabbitMqSeckillConfig.ORDER_QUEUE)
    public void onOrder(Message message, Channel channel) throws IOException {
        long deliveryTag = message.getMessageProperties().getDeliveryTag();
        String body = new String(message.getBody(), StandardCharsets.UTF_8);

        try {
            Map<String, String> payload = toMap(body);
            seckillService.handleMessage(payload);
            // 只有真正落库成功才确认
            channel.basicAck(deliveryTag, false);
            consumedCount.incrementAndGet();
        } catch (Exception e) {
            handleFailure(message, channel, deliveryTag, body, e);
        }
    }

    private void handleFailure(Message message, Channel channel, long deliveryTag,
                               String body, Exception error) throws IOException {
        int retry = readRetry(message);

        // 连消息体都解析不了：无法重试，直接进死信
        Map<String, String> payload;
        try {
            payload = toMap(body);
        } catch (Exception parseError) {
            log.error("消息体损坏，直接进入死信队列 body={}", body, parseError);
            rabbitTemplate.convertAndSend(RabbitMqSeckillConfig.DLX, RabbitMqSeckillConfig.RK_DEAD, body);
            channel.basicAck(deliveryTag, false);
            deadLetterCount.incrementAndGet();
            return;
        }

        if (retry >= props.getMaxRetry()) {
            // 重试耗尽：进死信 + 回滚副本配额（消息永远不会成功，不能占着名额）
            payload.put("lastError", truncate(String.valueOf(error), 200));
            payload.put("retry", String.valueOf(retry));
            rabbitTemplate.convertAndSend(
                    RabbitMqSeckillConfig.DLX, RabbitMqSeckillConfig.RK_DEAD,
                    JSONUtil.toJsonStr(payload));
            seckillService.rollbackQuota(
                    parseLong(payload.get("activityId")), parseLong(payload.get("userId")));
            channel.basicAck(deliveryTag, false);
            deadLetterCount.incrementAndGet();
            log.error("消息重试耗尽（已重试 {} 次），进入死信并回滚库存副本 msg={}",
                    retry, payload.get("msgId"), error);
            return;
        }

        // 投到 TTL 重试队列，到期后自动回到 order.queue
        int nextRetry = retry + 1;
        rabbitTemplate.convertAndSend(
                RabbitMqSeckillConfig.EXCHANGE, RabbitMqSeckillConfig.RK_RETRY, body,
                m -> {
                    m.getMessageProperties().setHeader("retry", nextRetry);
                    m.getMessageProperties().setHeader("lastError",
                            truncate(String.valueOf(error), 200));
                    m.getMessageProperties().setDeliveryMode(MessageDeliveryMode.PERSISTENT);
                    return m;
                });
        // ACK 原消息：它已经「转生」到重试队列，不能让它留在 order 队列被重复投递
        channel.basicAck(deliveryTag, false);
        retryCount.incrementAndGet();
        log.warn("消息处理失败，第 {} 次重试将在 {} 秒后（TTL 队列） msg={}",
                nextRetry, props.getRetryDelaySeconds(), payload.get("msgId"));
    }

    private Map<String, String> toMap(String body) {
        JSONObject object = JSONUtil.parseObj(body);
        Map<String, String> map = new HashMap<>();
        for (String key : object.keySet()) {
            map.put(key, object.getStr(key));
        }
        return map;
    }

    private int readRetry(Message message) {
        Object header = message.getMessageProperties().getHeaders().get("retry");
        if (header == null) {
            return 0;
        }
        try {
            return Integer.parseInt(String.valueOf(header));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private Long parseLong(String value) {
        try {
            return value == null ? null : Long.parseLong(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
