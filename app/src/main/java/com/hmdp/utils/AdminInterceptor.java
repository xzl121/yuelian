package com.hmdp.utils;

import com.hmdp.dto.UserDTO;
import org.springframework.web.servlet.HandlerInterceptor;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

/**
 * 管理员接口守卫（仅作用于 /admin/**）。
 *
 * 为什么不能只靠前端隐藏入口：
 *   「按钮不显示」不等于「接口不可调用」。任何拿到 token 的人都能直接 curl。
 *   所以权限必须落在服务端，且要在登录校验之后（order 比 LoginInterceptor 大）。
 *
 * 判定顺序：
 *   1. 未登录 → 401（由 LoginInterceptor 负责，order 更小，先执行）
 *   2. 已登录但 role != ADMIN → 403
 */
public class AdminInterceptor implements HandlerInterceptor {

    public static final String ROLE_ADMIN = "ADMIN";

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response,
                             Object handler) throws Exception {
        UserDTO user = UserHolder.getUser();
        if (user == null) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return false;
        }
        if (!ROLE_ADMIN.equals(user.getRole())) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            return false;
        }
        return true;
    }
}
