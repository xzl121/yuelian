package com.hmdp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 秒杀活动：库存账本与时间窗口。
 *
 * stock_remain 是数据库侧的真实库存，Redis 只是它的高速预扣副本；
 * 两者的一致性由「异步落库 + 补偿 + 对账」保证。
 */
@Data
@TableName("tb_seckill_activity")
public class SeckillActivity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long voucherId;

    private String title;

    private Integer stockTotal;

    private Integer stockRemain;

    private Integer perUserLimit;

    private LocalDateTime beginAt;

    private LocalDateTime endAt;

    /** INIT / PREHEATED / CLOSED / OFFLINE */
    private String status;

    private LocalDateTime preheatedAt;

    private Integer version;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
