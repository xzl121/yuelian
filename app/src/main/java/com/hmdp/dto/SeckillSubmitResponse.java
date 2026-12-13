package com.hmdp.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 抢券的即时应答：只代表「已受理」，不代表已落库。
 *
 * 客户端凭 orderId 轮询 /seckill/orders/{orderId} 获取最终状态，
 * 这样高峰期的响应不被数据库事务拖慢。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SeckillSubmitResponse {

    private Long orderId;

    /** PENDING / SUCCESS / FAILED */
    private String status;

    private String message;
}
