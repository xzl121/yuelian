package com.hmdp.service.mq;

import cn.hutool.json.JSONUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * 抢券行为埋点（Kafka）。
 *
 * 为什么用 Kafka 而不是 RabbitMQ/RocketMQ：
 * 埋点是**高吞吐、可容忍少量丢失、不需要事务**的数据流，
 * 典型链路是「应用 → Kafka → 数仓 / 实时计算」。
 * 用 Kafka 的分区能力可以保证同一用户的行为落在同一分区（有序）。
 *
 * 分区键用 userId：同一用户的事件保持顺序，便于后续会话分析。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "seckill.kafka", name = "enabled", havingValue = "true")
public class SeckillMetricProducer {

    private final KafkaTemplate<String, String> kafkaTemplate;

    @Value("${seckill.kafka.topic:yuelian-seckill-metric}")
    private String topic;

    public SeckillMetricProducer(KafkaTemplate<String, String> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    /**
     * 发送一条抢券埋点。异步发送，不阻塞抢券主流程。
     *
     * @param userId     用户（作为分区键）
     * @param activityId 活动
     * @param result     结果：ACCEPTED / REJECTED
     * @param reason     拒绝原因（可空）
     */
    public void record(Long userId, Long activityId, String result, String reason) {
        Map<String, Object> metric = new HashMap<>();
        metric.put("userId", userId);
        metric.put("activityId", activityId);
        metric.put("result", result);
        metric.put("reason", reason);
        metric.put("ts", System.currentTimeMillis());

        try {
            // key = userId，保证同一用户的事件进入同一分区（有序）
            kafkaTemplate.send(topic, String.valueOf(userId), JSONUtil.toJsonStr(metric));
        } catch (Exception e) {
            // 埋点是旁路：发不出去不能影响抢券
            log.warn("埋点发送失败 userId={} activity={}", userId, activityId, e);
        }
    }
}
