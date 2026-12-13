package com.hmdp.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hmdp.entity.SeckillActivity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface SeckillActivityMapper extends BaseMapper<SeckillActivity> {

    /**
     * 数据库侧扣减库存。stock_remain > 0 是最后一道闸门：
     * 即使 Redis 预扣出现偏差，也不会把库存扣成负数。
     */
    @Update("UPDATE tb_seckill_activity SET stock_remain = stock_remain - 1, updated_at = #{now} "
            + "WHERE id = #{id} AND stock_remain > 0")
    int deductStock(@Param("id") Long id, @Param("now") LocalDateTime now);

    /**
     * 补偿：落库失败时把数据库库存加回（对应 Redis 已预扣但订单没落成）。
     */
    @Update("UPDATE tb_seckill_activity SET stock_remain = stock_remain + 1, updated_at = #{now} "
            + "WHERE id = #{id} AND stock_remain < stock_total")
    int restoreStock(@Param("id") Long id, @Param("now") LocalDateTime now);

    /**
     * 启动预热：找出需要预热的活动（未结束且未下架）。
     */
    @Select("SELECT * FROM tb_seckill_activity "
            + "WHERE status IN ('INIT', 'PREHEATED') AND end_at > #{now} ORDER BY id")
    List<SeckillActivity> selectPreheatable(@Param("now") LocalDateTime now);

    @Update("UPDATE tb_seckill_activity SET status = #{status}, preheated_at = #{now}, "
            + "updated_at = #{now} WHERE id = #{id}")
    int markStatus(@Param("id") Long id,
                   @Param("status") String status,
                   @Param("now") LocalDateTime now);
}
