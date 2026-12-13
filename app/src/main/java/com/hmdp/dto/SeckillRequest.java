package com.hmdp.dto;

import lombok.Data;

/**
 * 抢券请求体。活动 id 在路径上，体里只带幂等键。
 * requestId 由客户端生成（UUID），同一业务意图重试时必须传同一个值。
 */
@Data
public class SeckillRequest {

    private String requestId;
}
