package com.hmdp.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hmdp.entity.SeckillOrder;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

@Mapper
public interface SeckillOrderMapper extends BaseMapper<SeckillOrder> {

    @Select("SELECT * FROM tb_seckill_order WHERE request_id = #{requestId}")
    SeckillOrder selectByRequestId(@Param("requestId") String requestId);

    /**
     * 有效订单数（PENDING 也算占用，因为 Redis 已经扣过库存）。
     */
    @Select("SELECT COUNT(*) FROM tb_seckill_order "
            + "WHERE activity_id = #{activityId} AND status IN ('PENDING', 'SUCCESS')")
    int countEffective(@Param("activityId") Long activityId);

    @Update("UPDATE tb_seckill_order SET status = #{status}, fail_reason = #{reason}, "
            + "retry_count = #{retry}, updated_at = #{now} WHERE id = #{id}")
    int updateResult(@Param("id") Long id,
                     @Param("status") String status,
                     @Param("reason") String reason,
                     @Param("retry") int retry,
                     @Param("now") LocalDateTime now);
}
