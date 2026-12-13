package com.hmdp.service.mq;

import cn.hutool.json.JSONUtil;
import com.hmdp.config.SeckillProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Redis List 投递实现（默认）。
 *
 * 消息以 JSON 字符串放进 yuelian:queue:seckill，
 * 由 {@link com.hmdp.service.SeckillOrderConsumer} 用 BRPOPLPUSH 消费。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "seckill", name = "transport",
        havingValue = "redis", matchIfMissing = true)
public class RedisListPublisher implements SeckillOrderPublisher {

    private final StringRedisTemplate redis;
    private final SeckillProperties props;

    public RedisListPublisher(StringRedisTemplate redis, SeckillProperties props) {
        this.redis = redis;
        this.props = props;
    }

    @Override
    public void publish(Map<String, String> message) {
        redis.opsForList().leftPush(props.queueKey(), JSONUtil.toJsonStr(message));
    }

    @Override
    public String type() {
        return "redis-list";
    }
}
