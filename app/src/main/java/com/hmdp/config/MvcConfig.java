package com.hmdp.config;

import com.hmdp.utils.LoginInterceptor;
import com.hmdp.utils.AdminInterceptor;
import com.hmdp.utils.RefreshTokenInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import javax.annotation.Resource;

@Configuration
public class MvcConfig implements WebMvcConfigurer {

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // 登录拦截器
        registry.addInterceptor(new LoginInterceptor())
                .excludePathPatterns(
                        "/shop/**",
                        // 场次列表是公开只读接口；预约写接口在 /sessions 与 /bookings 下，仍需登录
                        "/venues/**",
                        // 秒杀活动详情公开；抢券 /seckill/{id}/orders 与查订单仍需登录
                        "/seckill/activities/**",
                        // 秒杀管理接口（SeckillAdminController 仅 dev 环境存在），本地预调用
                        "/seckill/admin/**",
                        "/voucher/**",
                        "/shop-type/**",
                        "/upload/**",
                        "/blog/hot",
                        "/user/code",
                        "/user/login",
                        // 演示页与静态资源：页面本身公开，页面内的数据请求仍各自校验登录
                        "/*.html",
                        "/js/**",
                        "/css/**",
                        "/imgs/**",
                        "/favicon.ico"
                ).order(1);
        // token刷新的拦截器
        registry.addInterceptor(new RefreshTokenInterceptor(stringRedisTemplate)).addPathPatterns("/**").order(0);

        // 管理员守卫：order 2 保证在登录校验（order 1）之后执行，
        // 因此这里可以假定「已登录」，只需判角色。
        registry.addInterceptor(new AdminInterceptor())
                .addPathPatterns("/admin/**")
                .order(2);
    }
}
