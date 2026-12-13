package com.hmdp.service.mq;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 秒杀订单事件的消费端。
 *
 * 真实业务里这里会做：发券、加积分、推送通知。
 * 本项目把它简化为「记录事件」——用 Redis 计数器 + 日志，
 * 这样验证时能直接读到消费次数，而不需要额外建表。
 *
 * 关键点：RocketMQ 的消费是**至少一次**语义，同一条消息可能被投递多次，
 * 所以真实业务必须在这里做幂等（用 orderId 作唯一键）。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "seckill.rocketmq", name = "enabled", havingValue = "true")
@RocketMQMessageListener(
        topic = "${seckill.rocketmq.topic:yuelian-seckill-event}",
        consumerGroup = "${seckill.rocketmq.consumer-group:yuelian-seckill-event-consumer}")
public class SeckillEventConsumer implements RocketMQListener<String> {

    private static final String EVENT_COUNT_KEY = "yuelian:seckill:event:count";
    private static final String EVENT_LAST_KEY = "yuelian:seckill:event:last";

    private final StringRedisTemplate redis;

    public SeckillEventConsumer(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public void onMessage(String body) {
        try {
            JSONObject payload = JSONUtil.parseObj(body);
            Long orderId = payload.getLong("orderId");
            log.info("收到订单完成事件 orderId={} userId={} activityId={}",
                    orderId, payload.getLong("userId"), payload.getLong("activityId"));

            // 演示用：记计数 + 最近一条，便于验证脚本直接断言
            redis.opsForValue().increment(EVENT_COUNT_KEY);
            redis.opsForValue().set(EVENT_LAST_KEY, body);
        } catch (Exception e) {
            // 抛异常让 RocketMQ 按消费失败处理（重试），不要静默吞掉
            log.error("处理订单完成事件失败 body={}", body, e);
            throw new IllegalStateException("订单事件处理失败", e);
        }
    }
}
