package com.hmdp.task;

import com.hmdp.service.ISeckillService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 秒杀对账任务。
 *
 * 每分钟校验一次：
 * 1. 数据库账本是否自洽：stock_total - 有效订单数 == stock_remain
 * 2. Redis 预扣库存与数据库是否长期偏离
 *
 * 只告警不改数据：自动「修复」库存会把真实业务问题掩盖成静默错误。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "seckill", name = "enabled", havingValue = "true", matchIfMissing = true)
public class SeckillReconcileTask {

    private final ISeckillService seckillService;

    public SeckillReconcileTask(ISeckillService seckillService) {
        this.seckillService = seckillService;
    }

    @Scheduled(initialDelay = 60_000L, fixedDelay = 60_000L)
    public void reconcile() {
        try {
            seckillService.reconcileAll();
        } catch (Exception e) {
            log.error("秒杀对账任务执行失败", e);
        }
    }
}
