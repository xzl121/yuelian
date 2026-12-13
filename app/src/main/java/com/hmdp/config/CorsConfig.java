package com.hmdp.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 仅本地开发联调使用。
 *
 * 正式演示走 Nginx 的 /api 同源代理，不需要跨域；
 * 这里放开是为了能直接用浏览器打开 web/ 下的静态页面调试。
 * 因为不携带 Cookie（用裸 token 头），所以不开启 allowCredentials。
 */
@Configuration
@Profile("dev")
public class CorsConfig implements WebMvcConfigurer {

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        // Spring 5.2 没有 allowedOriginPatterns；不使用 Cookie，因此可以放开 *
        registry.addMapping("/**")
                .allowedOrigins("*")
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .maxAge(3600);
    }
}
