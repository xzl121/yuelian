package com.hmdp.config;

import com.hmdp.service.ISeckillService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 启动时预热库存。
 *
 * 必须在消费者启动之后执行：先让流与消费组就绪，再开放库存，
 * 否则会出现「库存可抢但没人消费」的空窗。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "seckill", name = "enabled", havingValue = "true", matchIfMissing = true)
public class SeckillPreheatRunner implements ApplicationRunner {

    private final ISeckillService seckillService;

    public SeckillPreheatRunner(ISeckillService seckillService) {
        this.seckillService = seckillService;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            seckillService.preheatAll();
        } catch (Exception e) {
            log.error("启动预热失败，秒杀接口将返回 503 直到预热成功", e);
        }
    }
}
