package com.hmdp.service.ratelimit;

/**
 * 限流器抽象。
 *
 * 两种实现对应两种经典算法，配置 seckill.rate-limiter 切换：
 *   lua      滑动窗口（手写 Lua + ZSET）
 *   redisson 令牌桶（Redisson RRateLimiter）
 *
 * 保留两个实现是为了能对比差异，而不是只看到其中一种。
 */
public interface SeckillRateLimiter {

    /**
     * 尝试获取一个许可。
     *
     * @param key    限流维度（如 user:1001 或 global）
     * @param limit  窗口内允许的请求数
     * @param windowSeconds 窗口长度（秒）
     * @return true 放行，false 拒绝
     */
    boolean tryAcquire(String key, int limit, long windowSeconds);

    /** 实现标识，用于日志与验证脚本断言 */
    String type();
}
