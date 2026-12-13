package com.hmdp.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 场次返回体。
 *
 * remaining 与 bookable 都由服务端按数据库实时数据与当前时间计算，
 * 不使用缓存里的静态数字，避免拿展示值做预约判断。
 */
@Data
public class LessonSessionResponse {

    private Long id;

    private Long venueId;

    private String title;

    private Integer capacity;

    private Integer occupied;

    /** 实时剩余名额 = capacity - occupied */
    private Integer remaining;

    private LocalDateTime signupStart;

    private LocalDateTime signupEnd;

    private LocalDateTime startAt;

    private LocalDateTime endAt;

    private String status;

    /** 当前是否可预约：已发布 + 在报名窗口内 + 有剩余名额 */
    private Boolean bookable;
}
