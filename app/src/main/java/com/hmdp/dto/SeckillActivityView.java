package com.hmdp.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 活动详情。
 *
 * dbStockRemain 是数据库账本，redisStock 是 Redis 预扣后的剩余量。
 * 正常情况下前者 - 后者 = 尚未落库的订单数；两者长期不等说明消费或补偿有问题。
 */
@Data
public class SeckillActivityView {

    private Long id;

    private Long voucherId;

    private String title;

    private Integer stockTotal;

    private Integer dbStockRemain;

    private Long redisStock;

    private Integer perUserLimit;

    private LocalDateTime beginAt;

    private LocalDateTime endAt;

    private String status;

    private Boolean selling;
}
