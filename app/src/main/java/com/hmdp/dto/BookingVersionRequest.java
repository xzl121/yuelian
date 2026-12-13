package com.hmdp.dto;

import lombok.Data;

/**
 * 取消 / 再次预约 / 核销 的请求体。
 * expectedVersion 必须是客户端最近一次查询到的 version，
 * 用于识别过期请求与重放。
 */
@Data
public class BookingVersionRequest {

    private Integer expectedVersion;
}
