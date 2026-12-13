package com.hmdp.service;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.hmdp.config.SeckillProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 秒杀订单消费者：基于 List 的可靠队列。
 *
 * 为什么不用 Stream：当前环境的 Redis 是 3.0（Stream 需要 5.0+），
 * 直接用会得到 ERR unknown command 'XREADGROUP'。List 方案在语义上等价：
 *
 *   LPUSH  queue           ← 投递
 *   BRPOPLPUSH queue processing   ← 原子取出并移入「处理中」，进程崩溃也不会丢消息
 *   LREM processing 1 msg  ← 确认（仅处理成功后）
 *   超过处理时限未确认      ← 重新 LPUSH 回 queue（至少一次投递）
 *
 * 与旧实现的关键差别：旧版在 stream.orders 写、用 s1 确认，流名不一致导致消息被无限重投。
 * 这里确认与投递必然作用于同一条消息，且失败消息不会被「当成成功」丢弃。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "seckill", name = "enabled", havingValue = "true", matchIfMissing = true)
public class SeckillOrderConsumer {

    private final StringRedisTemplate redis;
    private final ISeckillService seckillService;
    private final SeckillProperties props;

    private volatile boolean running = true;
    private Thread worker;

    private final AtomicLong consumedCount = new AtomicLong();
    private final AtomicLong failedCount = new AtomicLong();
    private final AtomicLong requeuedCount = new AtomicLong();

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
        log.info("秒杀订单消费者已启动 queue={} processing={}",
                props.queueKey(), props.processingKey());
    }

    @PreDestroy
    public void stop() {
        running = false;
        if (worker != null) {
            worker.interrupt();
            log.info("秒杀订单消费者已停止：消费={} 失败={} 重入={}",
                    consumedCount.get(), failedCount.get(), requeuedCount.get());
        }
    }

    private void loop() {
        long lastSweep = System.currentTimeMillis();
        while (running) {
            try {
                // 阻塞 2 秒等新消息，取到即原子移入 processing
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
            // 只有真正处理成功才从 processing 移除
            redis.opsForList().remove(props.processingKey(), 1, payload);
            consumedCount.incrementAndGet();
        } catch (Exception e) {
            // 保留在 processing 中，由 requeueStale 重新投递，绝不静默丢弃
            failedCount.incrementAndGet();
            log.error("订单落库失败，消息保留在处理中队列待重投 msg={}",
                    extractMsgId(payload), e);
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
                    requeuedCount.incrementAndGet();
                    log.warn("消息处理超时，已重新入队 msg={}", extractMsgId(payload));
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

    private String extractMsgId(String payload) {
        try {
            return JSONUtil.parseObj(payload).getStr("msgId");
        } catch (Exception e) {
            return "unknown";
        }
    }

    private void sleepQuietly() {
        try {
            Thread.sleep(1000L);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }
}
