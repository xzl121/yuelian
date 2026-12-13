package com.hmdp.service.mq;

import cn.hutool.json.JSONUtil;
import com.hmdp.config.RabbitMqSeckillConfig;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * RabbitMQ 投递实现。
 *
 * 消息体统一用 JSON 字符串（而不是 Java 序列化的对象）：
 * 一是跨语言友好，二是用 rabbitmqctl / 管理台能直接看懂内容。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "seckill", name = "transport", havingValue = "rabbitmq")
public class RabbitMqPublisher implements SeckillOrderPublisher {

    private final RabbitTemplate rabbitTemplate;

    public RabbitMqPublisher(RabbitTemplate rabbitTemplate) {
        this.rabbitTemplate = rabbitTemplate;
    }

    @Override
    public void publish(Map<String, String> message) {
        rabbitTemplate.convertAndSend(
                RabbitMqSeckillConfig.EXCHANGE,
                RabbitMqSeckillConfig.RK_ORDER,
                JSONUtil.toJsonStr(message),
                m -> {
                    // 持久化：broker 重启后消息不丢（前提是队列本身 durable）
                    m.getMessageProperties().setDeliveryMode(MessageDeliveryMode.PERSISTENT);
                    return m;
                });
    }

    @Override
    public String type() {
        return "rabbitmq";
    }
}
