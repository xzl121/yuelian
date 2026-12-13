package com.hmdp.utils;

import org.springframework.web.servlet.HandlerInterceptor;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

/**
 * 仅负责鉴权，不再自行读 Redis。
 *
 * 身份恢复由 RefreshTokenInterceptor 完成（order 0，对所有路径生效），
 * 它把用户放入 UserHolder，本拦截器只判断 UserHolder 是否为空。
 *
 * ThreadLocal 的清理放在 RefreshTokenInterceptor.afterCompletion：
 * 本拦截器返回 401 时，它自己的 afterCompletion 不会触发，
 * 若清理写在这里，被拒绝的请求会在线程复用时残留上一个用户。
 */
public class LoginInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response,
                             Object handler) throws Exception {
        if (UserHolder.getUser() == null) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return false;
        }
        return true;
    }
}
