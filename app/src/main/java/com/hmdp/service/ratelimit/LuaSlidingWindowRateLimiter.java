package com.hmdp.service.ratelimit;

import com.hmdp.config.SeckillProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.UUID;

/**
 * 滑动窗口限流：手写 Lua + ZSET。
 *
 * 原理：把每个请求的时间戳写进 ZSET，判定前先清掉窗口外的记录，
 * 再看窗口内还剩多少个。窗口是「跟着时间滑动」的，不存在固定窗口的边界翻倍问题。
 *
 * 优点：实现简单、无额外依赖、行为完全可控。
 * 代价：每个请求一次 ZADD + ZREMRANGEBYSCORE + ZCARD，写放大比较明显；
 *       窗口内请求数多时 ZSET 会变长。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "seckill", name = "rate-limiter",
        havingValue = "lua", matchIfMissing = true)
public class LuaSlidingWindowRateLimiter implements SeckillRateLimiter {

    private static final DefaultRedisScript<Long> SCRIPT = new DefaultRedisScript<>();

    static {
        SCRIPT.setLocation(new ClassPathResource("lua/rate_limit.lua"));
        SCRIPT.setResultType(Long.class);
    }

    private final StringRedisTemplate redis;
    private final SeckillProperties props;

    public LuaSlidingWindowRateLimiter(StringRedisTemplate redis, SeckillProperties props) {
        this.redis = redis;
        this.props = props;
    }

    @Override
    public boolean tryAcquire(String key, int limit, long windowSeconds) {
        // 与 Redisson 实现分命名空间：两种实现的数据结构不同（ZSET vs Hash），
        // 共用 key 会在切换实现时互相污染，导致 WRONGTYPE
        String fullKey = props.getRateLimitKeyPrefix() + "lua:" + key;
        try {
            Long allowed = redis.execute(SCRIPT,
                    Collections.singletonList(fullKey),
                    String.valueOf(System.currentTimeMillis()),
                    String.valueOf(windowSeconds * 1000L),
                    String.valueOf(limit),
                    UUID.randomUUID().toString());
            return allowed != null && allowed == 1L;
        } catch (Exception e) {
            // 限流依赖 Redis：不可用时宁可拒绝，也不放洪水进后端
            log.error("滑动窗口限流执行失败 key={}", fullKey, e);
            return false;
        }
    }

    @Override
    public String type() {
        return "lua-sliding-window";
    }
}
