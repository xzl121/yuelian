package com.hmdp.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 预约返回体。
 *
 * createdAt 是逻辑记录首次创建时间，updatedAt 是最后一次状态变更时间：
 * 取消后再预约复用同一行，两者会不同，前端展示时不要混用。
 */
@Data
public class BookingResponse {

    private Long id;

    private Long sessionId;

    /** CONFIRMED / CANCELLED / CHECKED_IN */
    private String status;

    /** 乐观版本，客户端后续的取消/重约/核销要带上它 */
    private Integer version;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
