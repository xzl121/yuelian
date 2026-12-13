package com.hmdp.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hmdp.entity.Booking;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface BookingMapper extends BaseMapper<Booking> {

    /**
     * 取某用户在某场次的逻辑预约记录（唯一键保证最多一条）。
     */
    @Select("SELECT * FROM tb_booking WHERE session_id = #{sessionId} AND user_id = #{userId}")
    Booking selectBySessionAndUser(@Param("sessionId") Long sessionId,
                                   @Param("userId") Long userId);

    /**
     * 锁定预约行。必须在已锁定场次行之后调用，保持统一加锁顺序。
     */
    @Select("SELECT * FROM tb_booking WHERE id = #{id} FOR UPDATE")
    Booking selectForUpdate(@Param("id") Long id);

    /**
     * 统计某场次当前有效占用数（CONFIRMED + CHECKED_IN），用于对账。
     */
    @Select("SELECT COUNT(*) FROM tb_booking "
            + "WHERE session_id = #{sessionId} AND status IN ('CONFIRMED', 'CHECKED_IN')")
    int countActiveBySession(@Param("sessionId") Long sessionId);

    /**
     * 本人预约总数。与列表使用同一个 user_id 条件，保证总数与列表口径一致。
     */
    @Select("SELECT COUNT(*) FROM tb_booking WHERE user_id = #{userId}")
    long countByUser(@Param("userId") Long userId);

    /**
     * 本人预约分页，按创建时间倒序。
     * offset 用 long，避免大页码时 (page-1)*size 在 int 上溢出。
     */
    @Select("SELECT * FROM tb_booking WHERE user_id = #{userId} "
            + "ORDER BY created_at DESC, id DESC LIMIT #{size} OFFSET #{offset}")
    List<Booking> selectByUser(@Param("userId") Long userId,
                               @Param("offset") long offset,
                               @Param("size") int size);
}
