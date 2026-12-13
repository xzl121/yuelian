package com.hmdp.service;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.hmdp.config.SeckillProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 秒杀订单消费者：可靠队列 + 延迟重试 + 死信。
 *
 * <pre>
 *   待处理 queue        ← LPUSH 投递
 *        │  BRPOPLPUSH（原子移入，进程崩溃不丢消息）
 *        ▼
 *   处理中 processing
 *        ├─ 成功 → LREM 确认
 *        │
 *        ├─ 失败且 retry 未超限
 *        │     → 原子转移（seckill_to_retry.lua）到延迟重试队列 retry（ZSET）
 *        │     → 到期后原子转移回 queue（seckill_promote_retry.lua）
 *        │
 *        ├─ 失败且 retry 超限
 *        │     → 原子转移（seckill_to_dlq.lua）到死信队列 dlq
 *        │     → 同时回滚库存副本配额（消息永远不会成功，不能永久占着名额）
 *        │
 *        └─ 长时间无人认领（消费者崩溃）
 *              → requeueStale 重新投回 queue（至少一次投递）
 * </pre>
 *
 * 队列之间的转移全部用 Lua 原子完成：先 LREM/ZREM 成功才写入目标队列，
 * 否则进程在两步之间崩溃就会丢消息。
 *
 * 为什么不用 Stream：当前 Redis 是 3.0（Stream 需要 5.0+），
 * 直接用会得到 ERR unknown command 'XREADGROUP'。
 */
@Slf4j
@Component
// 只在 transport=redis 时启动：切到 rabbitmq 后由 RabbitMqSeckillConsumer 接管
@ConditionalOnProperty(prefix = "seckill", name = "transport",
        havingValue = "redis", matchIfMissing = true)
public class SeckillOrderConsumer {

    private static final DefaultRedisScript<Long> TO_RETRY_SCRIPT = new DefaultRedisScript<>();
    private static final DefaultRedisScript<Long> TO_DLQ_SCRIPT = new DefaultRedisScript<>();
    private static final DefaultRedisScript<Long> PROMOTE_SCRIPT = new DefaultRedisScript<>();

    static {
        TO_RETRY_SCRIPT.setLocation(new ClassPathResource("lua/seckill_to_retry.lua"));
        TO_RETRY_SCRIPT.setResultType(Long.class);
        TO_DLQ_SCRIPT.setLocation(new ClassPathResource("lua/seckill_to_dlq.lua"));
        TO_DLQ_SCRIPT.setResultType(Long.class);
        PROMOTE_SCRIPT.setLocation(new ClassPathResource("lua/seckill_promote_retry.lua"));
        PROMOTE_SCRIPT.setResultType(Long.class);
    }

    private final StringRedisTemplate redis;
    private final ISeckillService seckillService;
    private final SeckillProperties props;

    private volatile boolean running = true;
    private Thread worker;

    private final AtomicLong consumedCount = new AtomicLong();
    private final AtomicLong retryCount = new AtomicLong();
    private final AtomicLong deadLetterCount = new AtomicLong();
    private final AtomicLong requeueCount = new AtomicLong();

    public SeckillOrderConsumer(StringRedisTemplate redis,
                                ISeckillService seckillService,
                                SeckillProperties props) {
        this.redis = redis;
        this.seckillService = seckillService;
        this.props = props;
    }

    @PostConstruct
    public void start() {
        worker = new Thread(this::loop, "seckill-order-consumer");
        worker.setDaemon(true);
        worker.start();
        log.info("秒杀订单消费者已启动 queue={} processing={} retry={} dlq={}",
                props.queueKey(), props.processingKey(), props.retryKey(), props.deadLetterKey());
    }

    @PreDestroy
    public void stop() {
        running = false;
        if (worker != null) {
            worker.interrupt();
            log.info("秒杀订单消费者已停止：消费={} 重试={} 死信={} 超时重入={}",
                    consumedCount.get(), retryCount.get(), deadLetterCount.get(), requeueCount.get());
        }
    }

    private void loop() {
        long lastSweep = System.currentTimeMillis();
        while (running) {
            try {
                // 1. 先把到期的重试消息放回待处理队列
                promoteDueRetries();

                // 2. 阻塞取新消息，取到即原子移入处理中队列
                String payload = redis.opsForList()
                        .rightPopAndLeftPush(props.queueKey(), props.processingKey(), 2, TimeUnit.SECONDS);

                if (payload != null) {
                    process(payload);
                } else {
                    long now = System.currentTimeMillis();
                    if (now - lastSweep > 30_000L) {
                        requeueStale();
                        lastSweep = now;
                    }
                }
            } catch (Exception e) {
                if (!running) {
                    break;
                }
                log.error("秒杀消费循环异常，1 秒后重试", e);
                sleepQuietly();
            }
        }
    }

    private void process(String payload) {
        try {
            seckillService.handleMessage(toMap(payload));
            // 只有真正处理成功才从处理中队列移除
            redis.opsForList().remove(props.processingKey(), 1, payload);
            consumedCount.incrementAndGet();
        } catch (Exception e) {
            handleFailure(payload, e);
        }
    }

    /**
     * 失败分两类：
     *   可重试（retry <= maxRetry）：技术故障，保留预扣，延迟后重试；
     *   不可重试（retry > maxRetry）：进死信，同时回滚库存副本配额——
     *     消息永远不会成功，不能让它永久占着一个名额。
     */
    private void handleFailure(String payload, Exception e) {
        Map<String, String> message;
        try {
            message = toMap(payload);
        } catch (Exception parseError) {
            // 连消息体都解析不了，无法判断重试次数，直接死信
            log.error("消息体损坏，直接移入死信队列 payload={}", payload, parseError);
            redis.opsForList().remove(props.processingKey(), 1, payload);
            redis.opsForList().leftPush(props.deadLetterKey(), payload);
            deadLetterCount.incrementAndGet();
            return;
        }

        int retry = parseInt(message.get("retry"), 0) + 1;
        String msgId = message.get("msgId");
        message.put("retry", String.valueOf(retry));
        message.put("lastError", truncate(String.valueOf(e), 200));
        String refreshed = JSONUtil.toJsonStr(message);

        if (retry > props.getMaxRetry()) {
            Long moved = redis.execute(TO_DLQ_SCRIPT,
                    Arrays.asList(props.processingKey(), props.deadLetterKey()),
                    payload, refreshed);
            if (moved != null && moved == 1L) {
                deadLetterCount.incrementAndGet();
                seckillService.rollbackQuota(
                        parseLong(message.get("activityId")), parseLong(message.get("userId")));
                log.error("消息重试耗尽（已重试 {} 次），移入死信队列并回滚库存副本 msg={}",
                        retry - 1, msgId, e);
            }
            return;
        }

        long nextAt = System.currentTimeMillis() + props.getRetryDelaySeconds() * 1000L;
        Long moved = redis.execute(TO_RETRY_SCRIPT,
                Arrays.asList(props.processingKey(), props.retryKey()),
                payload, refreshed, String.valueOf(nextAt));
        if (moved != null && moved == 1L) {
            retryCount.incrementAndGet();
            log.warn("消息处理失败，第 {} 次重试将在 {} 秒后 msg={}",
                    retry, props.getRetryDelaySeconds(), msgId);
        }
    }

    /**
     * 把到期的重试消息放回待处理队列。
     * 转移用 Lua 原子完成，避免多消费者取到同一条重试消息。
     */
    private void promoteDueRetries() {
        try {
            Long moved = redis.execute(PROMOTE_SCRIPT,
                    Arrays.asList(props.retryKey(), props.queueKey()),
                    String.valueOf(System.currentTimeMillis()),
                    String.valueOf(props.getConsumeBatch()));
            if (moved != null && moved > 0) {
                log.info("已放回 {} 条到期的重试消息", moved);
            }
        } catch (Exception e) {
            log.warn("放回重试消息失败: {}", e.getMessage());
        }
    }

    /**
     * 扫描处理中队列：超过容忍时长仍未确认的消息，说明消费者中途崩溃，
     * 重新投递回待处理队列（至少一次语义，业务侧靠唯一键与幂等快照去重）。
     */
    private void requeueStale() {
        try {
            List<String> pending = redis.opsForList().range(props.processingKey(), 0, 99);
            if (pending == null || pending.isEmpty()) {
                return;
            }
            long now = System.currentTimeMillis();
            long timeoutMillis = props.getProcessingTimeoutSeconds() * 1000L;

            for (String payload : pending) {
                Long ts = readTimestamp(payload);
                if (ts == null || now - ts <= timeoutMillis) {
                    continue;
                }
                // 先原子移出，确认由本线程负责，避免多条消费者同时重投
                Long removed = redis.opsForList().remove(props.processingKey(), 1, payload);
                if (removed != null && removed > 0) {
                    Map<String, String> refreshed = toMap(payload);
                    refreshed.put("ts", String.valueOf(now));
                    redis.opsForList().leftPush(props.queueKey(), JSONUtil.toJsonStr(refreshed));
                    requeueCount.incrementAndGet();
                    log.warn("消息处理超时，已重新入队 msg={}", refreshed.get("msgId"));
                }
            }
        } catch (Exception e) {
            log.warn("重投超时消息失败: {}", e.getMessage());
        }
    }

    private Map<String, String> toMap(String payload) {
        JSONObject object = JSONUtil.parseObj(payload);
        Map<String, String> map = new HashMap<>();
        for (String key : object.keySet()) {
            map.put(key, object.getStr(key));
        }
        return map;
    }

    private Long readTimestamp(String payload) {
        try {
            return JSONUtil.parseObj(payload).getLong("ts");
        } catch (Exception e) {
            return null;
        }
    }

    private int parseInt(String value, int fallback) {
        try {
            return value == null ? fallback : Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return fallback;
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

    private void sleepQuietly() {
        try {
            Thread.sleep(1000L);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }
}
