package com.hmdp.dto;

import lombok.Data;

import java.time.LocalDateTime;

@Data
public class SeckillOrderView {

    private Long orderId;

    private Long activityId;

    private Long voucherId;

    private String status;

    private String failReason;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
