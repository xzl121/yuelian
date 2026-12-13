package com.hmdp.service.mq;

import cn.hutool.json.JSONUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.client.producer.TransactionSendResult;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.apache.rocketmq.spring.support.RocketMQHeaders;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * 秒杀订单事件的事务消息生产者。
 *
 * 只在 seckill.rocketmq.enabled=true 时生效，且**不阻塞主流程**：
 * 发送失败只记日志，不影响已经落库的订单（后续由对账/补偿兜底）。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "seckill.rocketmq", name = "enabled", havingValue = "true")
public class SeckillEventProducer {

    private final RocketMQTemplate rocketMQTemplate;

    @Value("${seckill.rocketmq.topic:yuelian-seckill-event}")
    private String topic;

    public SeckillEventProducer(RocketMQTemplate rocketMQTemplate) {
        this.rocketMQTemplate = rocketMQTemplate;
    }

    /**
     * 发送「订单已完成」事务消息。
     *
     * 半消息发出后由 {@link SeckillTransactionListener} 判定 COMMIT / ROLLBACK，
     * 只有 COMMIT 的消息才会被下游消费者看到。
     */
    public void sendOrderCompleted(Long orderId, Long userId, Long activityId, Long voucherId) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("eventType", "ORDER_COMPLETED");
        payload.put("orderId", orderId);
        payload.put("userId", userId);
        payload.put("activityId", activityId);
        payload.put("voucherId", voucherId);
        payload.put("ts", System.currentTimeMillis());

        try {
            TransactionSendResult result = rocketMQTemplate.sendMessageInTransaction(
                    topic,
                    MessageBuilder.withPayload(JSONUtil.toJsonStr(payload))
                            .setHeader(RocketMQHeaders.TRANSACTION_ID, "order-" + orderId)
                            .build(),
                    orderId);
            if (result.getSendStatus() == SendStatus.SEND_OK) {
                log.debug("事务消息已发送 orderId={} state={}", orderId, result.getLocalTransactionState());
            } else {
                log.warn("事务消息发送状态异常 orderId={} status={}", orderId, result.getSendStatus());
            }
        } catch (Exception e) {
            // 旁路能力：消息发不出去不能影响已经落库的订单
            log.error("事务消息发送失败 orderId={}（不影响主流程）", orderId, e);
        }
    }
}
