package com.hmdp.config;

import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.redisson.config.SingleServerConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

/**
 * 秒杀子系统使用的 Redisson 客户端。
 *
 * 与 {@link RedissonConfig}（旧秒杀链路专用、默认关闭）分开：
 * 这里提供的客户端服务于新的秒杀子系统，默认开启。
 *
 * Redisson 相对手写 Lua 的价值不在「能不能做」，而在「省掉多少容易写错的东西」：
 *   分布式锁  → 可重入 + 看门狗自动续期 + 看门狗防死锁
 *   延迟队列  → 封装了 ZSET + 客户端轮询 + 原子转移
 *   限流器    → 令牌桶，边界处理比手写滑动窗口更周全
 *
 * 但它不能替代 Lua：库存扣减这类「多步判断必须原子」的场景，
 * Redisson 没有直接对应的高级结构，仍然要写脚本。
 */
@Configuration
@ConditionalOnProperty(prefix = "seckill", name = "enabled", havingValue = "true", matchIfMissing = true)
public class SeckillRedissonConfig {

    @Value("${spring.redis.host}")
    private String host;

    @Value("${spring.redis.port}")
    private int port;

    @Value("${spring.redis.password:}")
    private String password;

    @Value("${spring.redis.database:0}")
    private int database;

    @Bean
    @ConditionalOnMissingBean(RedissonClient.class)
    public RedissonClient seckillRedissonClient() {
        Config config = new Config();
        SingleServerConfig server = config.useSingleServer()
                .setAddress("redis://" + host + ":" + port)
                .setDatabase(database)
                // 连接池与超时给足，避免高并发下拿不到连接
                .setConnectionPoolSize(32)
                .setConnectionMinimumIdleSize(8)
                .setTimeout(3000)
                .setRetryAttempts(3);
        if (StringUtils.hasText(password)) {
            server.setPassword(password);
        }
        return Redisson.create(config);
    }
}
