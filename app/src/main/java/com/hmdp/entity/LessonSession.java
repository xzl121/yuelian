package com.hmdp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 课程场次。occupied 是已占名额，含 CONFIRMED 与 CHECKED_IN，取消后释放。
 */
@Data
@TableName("tb_lesson_session")
public class LessonSession {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long venueId;

    private String title;

    private Integer capacity;

    private Integer occupied;

    private LocalDateTime signupStart;

    private LocalDateTime signupEnd;

    private LocalDateTime startAt;

    private LocalDateTime endAt;

    /** PUBLISHED / SUSPENDED */
    private String status;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
