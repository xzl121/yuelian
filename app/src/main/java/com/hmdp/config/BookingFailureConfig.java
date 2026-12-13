package com.hmdp.config;

import com.hmdp.service.BookingFailureInjector;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 默认的空实现：生产环境不做任何事。
 * 测试可用自己的实现覆盖，从而注入写入失败。
 */
@Configuration
public class BookingFailureConfig {

    @Bean
    @ConditionalOnMissingBean(BookingFailureInjector.class)
    public BookingFailureInjector noopBookingFailureInjector() {
        return new BookingFailureInjector() {
            @Override
            public void beforeInsert(Long sessionId, Long userId) {
                // 故意为空
            }
        };
    }
}
