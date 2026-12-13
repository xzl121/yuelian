package com.hmdp.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 打开定时任务：秒杀对账依赖 @Scheduled。
 * 单独一个配置类，避免把调度开关散在业务代码里。
 */
@Configuration
@EnableScheduling
public class SchedulingConfig {
}
