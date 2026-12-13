package com.hmdp.service.mq;

import java.util.Map;

/**
 * 秒杀订单的投递端抽象。
 *
 * 两种实现对应两种消息中间件，配置 seckill.transport 切换：
 *   redis    Redis List（LPUSH + BRPOPLPUSH 可靠队列）
 *   rabbitmq RabbitMQ（Direct Exchange + TTL 重试队列 + 死信）
 *
 * 抽出来的意义：业务侧只关心「把消息投出去」，
 * 换成哪种 MQ 都不需要改抢券主链路。
 */
public interface SeckillOrderPublisher {

    /**
     * 投递一条秒杀订单消息。
     * 失败应由实现抛出异常，调用方据此回滚已预扣的库存副本配额。
     */
    void publish(Map<String, String> message);

    /** 实现标识，用于日志与验证断言 */
    String type();
}
