package com.hmdp.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 工作人员与场馆的关联。核销权限按具体场馆判断。
 */
@Data
@TableName("tb_venue_staff")
public class VenueStaff {

    private Long userId;

    private Long venueId;
}
