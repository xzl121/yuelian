package com.hmdp.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 秒杀链路的集中配置。
 *
 * 所有 key 前缀、流名、消费者组都外部化：
 * 一是便于在测试库与演示库之间隔离，二是避免把这类「魔法字符串」散落在业务代码里。
 */
@Data
@Component
@ConfigurationProperties(prefix = "seckill")
public class SeckillProperties {

    /** 总开关：关闭后不注册消费者，接口返回 503 */
    private boolean enabled = true;

    /**
     * 秒杀下单的传输实现：
     *   redis    Redis List 可靠队列（默认，无需额外服务）
     *   rabbitmq RabbitMQ（Direct Exchange + TTL 重试队列 + 死信）
     *
     * 两种实现共用同一个 handleMessage，切换不影响业务逻辑。
     */
    private String transport = "redis";

    private String stockKeyPrefix = "yuelian:seckill:stock:";

    private String buyerKeyPrefix = "yuelian:seckill:buyers:";

    private String idempotentKeyPrefix = "yuelian:seckill:idem:";

    private String rateLimitKeyPrefix = "yuelian:seckill:rate:";

    private String activityCacheKeyPrefix = "yuelian:seckill:activity:";

    /**
     * 待处理队列。当前环境的 Redis 为 3.0，不支持 Stream（5.0 才引入），
     * 因此改用 List 可靠队列：LPUSH 投递 + BRPOPLPUSH 原子移入处理中队列 +
     * 处理成功 LREM 确认 + 超时未确认的消息重新入队。
     */
    private String queueKey = "yuelian:queue:seckill";

    /** 处理中队列：消息被取走但尚未确认 */
    private String processingKey = "yuelian:queue:seckill:processing";

    /** 延迟重试队列（ZSET，score = 下次可执行的时间戳毫秒） */
    private String retryKey = "yuelian:queue:seckill:retry";

    /** 死信队列：重试耗尽的消息移到这里，保留现场等待人工处理 */
    private String deadLetterKey = "yuelian:queue:seckill:dlq";

    /** 消息在处理中队列的容忍时长（秒），超过则判定消费者已崩溃并重新入队 */
    private long processingTimeoutSeconds = 60L;

    /** 每次失败重试的固定退避（秒） */
    private long retryDelaySeconds = 5L;

    /**
     * 副本与数据库连续不一致多少次后才允许强制对齐。
     * 只出现一次不一致可能是瞬时状态（消息在途），连续出现才说明有泄漏。
     */
    private int reconcileConfirmTimes = 2;

    /** 保留给 Stream 版实现的配置项，切换实现时可直接启用 */
    private String streamKey = "yuelian:stream:seckill";

    private String consumerGroup = "seckill-group";

    private String consumerName = "seckill-consumer-1";

    /** 幂等结果保留时长（秒） */
    private int idempotentTtlSeconds = 86400;

    /** 活动信息本地缓存时长（秒），避免每个抢券请求都打数据库 */
    private int activityCacheSeconds = 5;

    /** 单用户每秒允许的抢券请求数 */
    private int userQps = 5;

    /** 全局限流：所有用户合计每秒请求数 */
    private int globalQps = 2000;

    /** 单次批量拉取的消息条数 */
    private int consumeBatch = 10;

    /** XREADGROUP 阻塞毫秒数 */
    private int consumeBlockMs = 2000;

    /** 落库失败重试上限，超过后进死信 */
    private int maxRetry = 3;

    public String stockKey(Long activityId) {
        return stockKeyPrefix + activityId;
    }

    public String buyerKey(Long activityId) {
        return buyerKeyPrefix + activityId;
    }

    public String idempotentKey(String requestId) {
        return idempotentKeyPrefix + requestId;
    }

    public String userRateKey(Long userId) {
        return rateLimitKeyPrefix + "user:" + userId;
    }

    public String globalRateKey() {
        return rateLimitKeyPrefix + "global";
    }

    public String activityCacheKey(Long activityId) {
        return activityCacheKeyPrefix + activityId;
    }

    public String queueKey() {
        return queueKey;
    }

    public String processingKey() {
        return processingKey;
    }

    public String retryKey() {
        return retryKey;
    }

    public String deadLetterKey() {
        return deadLetterKey;
    }
}
