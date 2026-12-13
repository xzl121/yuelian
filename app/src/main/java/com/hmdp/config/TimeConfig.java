package com.hmdp.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.ZoneId;

/**
 * 统一时区与时钟。
 *
 * 全项目约定 Asia/Shanghai；业务时间判断一律通过注入的 Clock，
 * 测试可替换成固定时钟来验证报名窗口、取消截止、核销窗口等边界，
 * 不依赖线程睡眠等待真实时间。
 */
@Configuration
public class TimeConfig {

    public static final String ZONE = "Asia/Shanghai";

    @Bean
    public Clock clock() {
        return Clock.system(ZoneId.of(ZONE));
    }
}
