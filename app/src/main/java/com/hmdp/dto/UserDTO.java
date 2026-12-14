package com.hmdp.dto;

import lombok.Data;

@Data
public class UserDTO {
    private Long id;
    private String nickName;
    private String icon;
    /** 角色：STUDENT / WORKER / ADMIN，前端据此决定是否展示管理入口 */
    private String role;
}
