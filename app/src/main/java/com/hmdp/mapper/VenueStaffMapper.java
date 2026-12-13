package com.hmdp.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hmdp.entity.VenueStaff;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface VenueStaffMapper extends BaseMapper<VenueStaff> {

    /**
     * 是否为指定场馆的工作人员。核销权限按具体场馆判断。
     */
    @Select("SELECT COUNT(*) FROM tb_venue_staff WHERE user_id = #{userId} AND venue_id = #{venueId}")
    int countByUserAndVenue(@Param("userId") Long userId, @Param("venueId") Long venueId);
}
