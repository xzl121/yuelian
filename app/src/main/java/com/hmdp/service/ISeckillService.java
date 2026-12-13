package com.hmdp.service;

import com.hmdp.dto.SeckillActivityView;
import com.hmdp.dto.SeckillOrderView;
import com.hmdp.dto.SeckillSubmitResponse;

import java.util.Map;

public interface ISeckillService {

    /** 启动时为所有未结束的活动做库存预热（已存在则不覆盖） */
    void preheatAll();

    /** 预热指定活动，返回是否为本次首次预热 */
    boolean preheat(Long activityId);

    /**
     * 抢券入口：限流 → 幂等 → 活动校验 → Lua 原子扣减 → 投递队列。
     * 返回「已受理」，最终结果由 queryOrder 查询。
     */
    SeckillSubmitResponse submit(Long activityId, Long userId, String requestId);

    /** 查询订单最终状态，只允许查自己的订单 */
    SeckillOrderView queryOrder(Long orderId, Long userId);

    /** 活动详情（含数据库账本与 Redis 实时库存） */
    SeckillActivityView activityDetail(Long activityId);

    /** 异步落库，由消费者调用；失败时内部完成补偿 */
    void handleMessage(Map<String, String> message);

    /**
     * 死信回滚：消息重试耗尽、永远不会再成功时，
     * 把预扣的库存副本配额还回去（否则副本会永久少一个名额）。
     */
    void rollbackQuota(Long activityId, Long userId);

    /** 对账：校验数据库账本与 Redis 库存 */
    void reconcileAll();
}
