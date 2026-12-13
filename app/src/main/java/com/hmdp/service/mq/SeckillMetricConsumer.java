package com.hmdp.service.mq;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * 埋点消费端：统计抢券结果分布。
 *
 * Kafka 的消费位点由 consumer group 管理，重启后会从上次提交的 offset 继续，
 * 这与 Redis List 需要自己维护确认完全不同——这是 Kafka 作为「日志型消息系统」的核心特性。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "seckill.kafka", name = "enabled", havingValue = "true")
public class SeckillMetricConsumer {

    private static final String METRIC_TOTAL_KEY = "yuelian:seckill:metric:total";
    private static final String METRIC_ACCEPTED_KEY = "yuelian:seckill:metric:accepted";

    private final StringRedisTemplate redis;

    public SeckillMetricConsumer(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @KafkaListener(
            topics = "${seckill.kafka.topic:yuelian-seckill-metric}",
            groupId = "${seckill.kafka.consumer-group:yuelian-seckill-metric-consumer}")
    public void onMetric(String body) {
        try {
            JSONObject metric = JSONUtil.parseObj(body);
            redis.opsForValue().increment(METRIC_TOTAL_KEY);
            if ("ACCEPTED".equals(metric.getStr("result"))) {
                redis.opsForValue().increment(METRIC_ACCEPTED_KEY);
            }
            log.debug("埋点已消费 userId={} result={}", metric.getLong("userId"), metric.getStr("result"));
        } catch (Exception e) {
            log.warn("埋点消费失败 body={}", body, e);
        }
    }
}
