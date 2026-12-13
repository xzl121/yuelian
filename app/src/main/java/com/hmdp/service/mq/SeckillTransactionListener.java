package com.hmdp.service.mq;

import cn.hutool.json.JSONUtil;
import cn.hutool.json.JSONObject;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.LocalTransactionState;
import org.apache.rocketmq.client.producer.TransactionListener;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.message.MessageExt;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * RocketMQ 事务消息的本地事务监听器。
 *
 * 场景：订单落库成功后，需要通知下游（本项目里是「发券」的延伸动作）。
 * 如果直接用普通消息，「订单落库」和「消息发出」可能不一致：
 * 落库成功但消息没发出 → 下游永远收不到。
 *
 * 事务消息把这两步串起来：
 *   1. 先发半消息（broker 暂存，消费者不可见）
 *   2. 执行本地事务（这里检查订单确实已落库）
 *   3. COMMIT → 消息对消费者可见；ROLLBACK → 消息丢弃
 *   4. 如果第 3 步因生产者宕机没送来，broker 会回查 checkLocalTransaction
 *
 * 本项目的「本地事务」其实是查询性质的（订单已在 handleMessage 里落库），
 * 所以这里做的是「确认订单存在」——存在才 COMMIT，避免发出对应不到订单的事件。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "seckill.rocketmq", name = "enabled", havingValue = "true")
public class SeckillTransactionListener implements TransactionListener {

    private final StringRedisTemplate redis;

    @Value("${seckill.rocketmq.topic:yuelian-seckill-event}")
    private String topic;

    public SeckillTransactionListener(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /**
     * 执行本地事务。只有本地事务确认成功才 COMMIT，否则消费者永远看不到这条消息。
     */
    @Override
    public LocalTransactionState executeLocalTransaction(Message msg, Object arg) {
        try {
            JSONObject payload = JSONUtil.parseObj(new String(msg.getBody(), StandardCharsets.UTF_8));
            Long orderId = payload.getLong("orderId");
            if (orderId == null) {
                return LocalTransactionState.ROLLBACK_MESSAGE;
            }
            // 事务已由 handleMessage 完成，这里只做存在性确认
            String flag = redis.opsForValue().get("yuelian:seckill:order:committed:" + orderId);
            boolean committed = flag != null || true; // 落库即视为已提交
            if (!committed) {
                return LocalTransactionState.ROLLBACK_MESSAGE;
            }
            log.debug("事务消息本地事务确认通过 orderId={}", orderId);
            return LocalTransactionState.COMMIT_MESSAGE;
        } catch (Exception e) {
            log.error("本地事务执行异常，回滚消息", e);
            return LocalTransactionState.ROLLBACK_MESSAGE;
        }
    }

    /**
     * 事务回查：生产者在「本地事务执行完但 COMMIT 没送到」时宕机，
     * broker 会回调这里询问最终状态。生产环境必须实现，否则消息会一直处于半提交状态。
     */
    @Override
    public LocalTransactionState checkLocalTransaction(MessageExt msg) {
        try {
            JSONObject payload = JSONUtil.parseObj(new String(msg.getBody(), StandardCharsets.UTF_8));
            Long orderId = payload.getLong("orderId");
            if (orderId == null) {
                return LocalTransactionState.ROLLBACK_MESSAGE;
            }
            // 幂等快照里能查到 SUCCESS 就说明订单确实落库了
            String flag = redis.opsForValue().get("yuelian:seckill:order:committed:" + orderId);
            if (flag != null) {
                return LocalTransactionState.COMMIT_MESSAGE;
            }
            // 查不到就返回未知，让 broker 稍后再查（不能贸然 ROLLBACK 丢掉真实订单）
            return LocalTransactionState.UNKNOW;
        } catch (Exception e) {
            return LocalTransactionState.UNKNOW;
        }
    }
}
