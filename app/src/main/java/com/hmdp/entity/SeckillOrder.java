package com.hmdp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 秒杀订单。
 *
 * id 不用自增：由 RedisIdWorker 生成时间有序的全局 id，
 * 便于分库分表与按时间检索，也避免暴露连续序号。
 */
@Data
@TableName("tb_seckill_order")
public class SeckillOrder {

    @TableId(type = IdType.INPUT)
    private Long id;

    private Long activityId;

    private Long voucherId;

    private Long userId;

    /** 客户端幂等键：同一 requestId 只会落一单 */
    private String requestId;

    /** PENDING / SUCCESS / FAILED / CANCELLED */
    private String status;

    private String failReason;

    private Integer retryCount;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
