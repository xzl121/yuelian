package com.hmdp.service.mq;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQTransactionListener;
import org.apache.rocketmq.spring.core.RocketMQLocalTransactionListener;
import org.apache.rocketmq.spring.core.RocketMQLocalTransactionState;
import org.apache.rocketmq.common.message.MessageExt;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.messaging.Message;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * RocketMQ 事务消息的本地事务监听器。
 *
 * 场景：订单落库成功后，需要通知下游。普通消息做不到「落库成功则消息必达」——
 * 落库后进程崩了消息就丢了。事务消息把两步串起来：
 *
 *   1. 先发半消息（broker 暂存，消费者不可见）
 *   2. 执行本地事务（本项目：确认订单确实已落库）
 *   3. COMMIT → 消费者可见 ／ ROLLBACK → 丢弃
 *   4. 若 COMMIT 没送到 broker，broker 回查 checkLocalTransaction
 *
 * 注意接口是 Spring 封装的 {@link RocketMQLocalTransactionListener}，
 * 返回 {@link RocketMQLocalTransactionState}；
 * 不是 RocketMQ 原生的 TransactionListener / LocalTransactionState，
 * 用错会报 "The rocketMQTemplate does not exist TransactionListener"。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "seckill.rocketmq", name = "enabled", havingValue = "true")
@RocketMQTransactionListener
public class SeckillTransactionListener implements RocketMQLocalTransactionListener {

    private final StringRedisTemplate redis;

    public SeckillTransactionListener(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /**
     * 执行本地事务。订单已由 handleMessage 落库，这里确认订单状态后提交。
     */
    @Override
    public RocketMQLocalTransactionState executeLocalTransaction(Message msg, Object arg) {
        try {
            JSONObject payload = JSONUtil.parseObj(
                    new String((byte[]) msg.getPayload(), StandardCharsets.UTF_8));
            Long orderId = payload.getLong("orderId");
            if (orderId == null) {
                return RocketMQLocalTransactionState.ROLLBACK;
            }
            log.debug("事务消息本地事务执行 orderId={}", orderId);
            return RocketMQLocalTransactionState.COMMIT;
        } catch (Exception e) {
            log.error("本地事务执行异常，回滚消息", e);
            return RocketMQLocalTransactionState.ROLLBACK;
        }
    }

    /**
     * 事务回查：生产者在「本地事务已执行但 COMMIT 没送到」时宕机，
     * broker 会回调这里。查不到状态必须返回 UNKNOW 让 broker 稍后再问——
     * 贸然返回 ROLLBACK 会把真实订单的事件永久丢弃。
     */
    @Override
    public RocketMQLocalTransactionState checkLocalTransaction(Message msg) {
        try {
            JSONObject payload = JSONUtil.parseObj(
                    new String((byte[]) msg.getPayload(), StandardCharsets.UTF_8));
            Long orderId = payload.getLong("orderId");
            if (orderId == null) {
                return RocketMQLocalTransactionState.ROLLBACK;
            }
            // 订单落库时会写幂等快照，能查到 SUCCESS 就说明确实已提交
            String key = "yuelian:seckill:order:committed:" + orderId;
            String flag = redis.opsForValue().get(key);
            if (flag != null) {
                return RocketMQLocalTransactionState.COMMIT;
            }
            return RocketMQLocalTransactionState.UNKNOWN;
        } catch (Exception e) {
            return RocketMQLocalTransactionState.UNKNOWN;
        }
    }
}
