package com.hmdp.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hmdp.entity.LessonSession;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface LessonSessionMapper extends BaseMapper<LessonSession> {

    /**
     * 场馆下已发布且尚未结束的场次，按开课时间升序。
     * 上限由调用方传入，避免一次拉全表。
     */
    @Select("SELECT * FROM tb_lesson_session "
            + "WHERE venue_id = #{venueId} AND status = 'PUBLISHED' AND end_at > #{now} "
            + "ORDER BY start_at ASC, id ASC LIMIT #{limit}")
    List<LessonSession> selectByVenue(@Param("venueId") Long venueId,
                                      @Param("now") LocalDateTime now,
                                      @Param("limit") int limit);

    /**
     * 锁定场次行。所有写路径统一先锁场次、再访问预约行，避免反向加锁死锁。
     * 必须在事务内调用。
     */
    @Select("SELECT * FROM tb_lesson_session WHERE id = #{id} FOR UPDATE")
    LessonSession selectForUpdate(@Param("id") Long id);

    /**
     * 有条件占用一个名额：occupied < capacity 才增加。
     * 返回受影响行数，0 表示已满，由调用方转成名额冲突。
     */
    @Update("UPDATE tb_lesson_session SET occupied = occupied + 1, updated_at = #{now} "
            + "WHERE id = #{id} AND occupied < capacity")
    int tryOccupy(@Param("id") Long id, @Param("now") LocalDateTime now);

    /**
     * 有条件释放一个名额：occupied > 0 才减少，不会把占用减成负数。
     */
    @Update("UPDATE tb_lesson_session SET occupied = occupied - 1, updated_at = #{now} "
            + "WHERE id = #{id} AND occupied > 0")
    int release(@Param("id") Long id, @Param("now") LocalDateTime now);
}
