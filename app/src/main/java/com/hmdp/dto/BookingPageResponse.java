package com.hmdp.dto;

import lombok.Data;

import java.util.List;

/**
 * 分页返回体，放在 Result.data 内。
 * total 与 items 使用同一个身份与筛选条件，口径必须一致。
 */
@Data
public class BookingPageResponse {

    private Long total;

    private Integer page;

    private Integer size;

    private List<BookingResponse> items;
}
