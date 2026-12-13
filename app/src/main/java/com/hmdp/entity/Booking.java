package com.hmdp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 场次预约。同一 (session_id, user_id) 只有一条逻辑记录，
 * 取消后再次预约复用该记录并递增 version，不新增行。
 */
@Data
@TableName("tb_booking")
public class Booking {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long sessionId;

    private Long userId;

    /** CONFIRMED / CANCELLED / CHECKED_IN */
    private String status;

    /** 乐观版本：每次写成功 +1，用于识别重放与过期请求 */
    private Integer version;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
