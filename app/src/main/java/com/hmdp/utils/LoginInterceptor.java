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
        // 静态资源（演示页与其 js/css/img）不参与鉴权：
        // 页面本身公开，页面里的数据请求仍会各自走到需要登录的接口。
        // 放在这里按扩展名判断，比只靠 excludePathPatterns 更稳（pattern 匹配受匹配策略影响）。
        String uri = request.getRequestURI();
        // /error 放行：否则静态资源 404 会被转成 401，把真实错误掩盖掉
        if (uri != null && uri.startsWith("/error")) {
            return true;
        }
        if (uri != null && (uri.endsWith(".html") || uri.endsWith(".js")
                || uri.endsWith(".css") || uri.endsWith(".ico")
                || uri.endsWith(".png") || uri.endsWith(".jpg")
                || uri.endsWith(".svg") || uri.endsWith(".woff")
                || uri.endsWith(".woff2") || uri.endsWith(".ttf")
                || uri.startsWith("/imgs/"))) {
            return true;
        }

        if (UserHolder.getUser() == null) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return false;
        }
        return true;
    }
}
