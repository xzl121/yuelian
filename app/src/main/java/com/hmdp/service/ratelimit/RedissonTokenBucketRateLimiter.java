package com.hmdp.service.ratelimit;

import com.hmdp.config.SeckillProperties;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RRateLimiter;
import org.redisson.api.RateIntervalUnit;
import org.redisson.api.RateType;
import org.redisson.api.RedissonClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * 令牌桶限流：Redisson RRateLimiter。
 *
 * 原理：桶里按固定速率生成令牌，请求拿走一个令牌才放行；
 * 桶有容量上限，允许一定程度的突发（这是与滑动窗口最大的行为差异）。
 *
 * 相对手写 Lua 的差别：
 *   - 令牌桶允许突发，滑动窗口严格按窗口内计数
 *   - Redisson 内部用 Lua + ZSET 实现，省掉自己维护脚本
 *   - trySetRate 是「设置」而非「读取」，需要处理已存在的情况
 *
 * 代价：多一个客户端依赖，且限流状态放在 Redisson 的私有结构里，
 * 排查时不能像手写实现那样直接用 redis-cli 读 ZSET 看明细。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "seckill", name = "rate-limiter", havingValue = "redisson")
public class RedissonTokenBucketRateLimiter implements SeckillRateLimiter {

    private final RedissonClient redisson;
    private final SeckillProperties props;

    public RedissonTokenBucketRateLimiter(RedissonClient redisson, SeckillProperties props) {
        this.redisson = redisson;
        this.props = props;
    }

    @Override
    public boolean tryAcquire(String key, int limit, long windowSeconds) {
        // 与 Lua 实现分命名空间：令牌桶用的是 Hash，滑动窗口用的是 ZSET，
        // 共用 key 会在切换实现时互相污染，导致 WRONGTYPE
        String fullKey = props.getRateLimitKeyPrefix() + "rb:" + key;
        try {
            RRateLimiter limiter = redisson.getRateLimiter(fullKey);
            // 首次创建时设置速率；已存在则保持原配置，避免运行中被反复改写
            limiter.trySetRate(RateType.OVERALL, limit, windowSeconds, RateIntervalUnit.SECONDS);
            return limiter.tryAcquire(1);
        } catch (Exception e) {
            log.error("令牌桶限流执行失败 key={}", fullKey, e);
            return false;
        }
    }

    @Override
    public String type() {
        return "redisson-token-bucket";
    }
}
