package com.fleexspace.app.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 定时调度装配（WP-10）：仅开启调度基础设施；具体任务在 ScheduledJobs，
 * 由 fleex.scheduling.enabled 总开关（默认关，部署环境开启）与各任务子开关共同门控。
 */
@Configuration
@EnableScheduling
public class SchedulingConfig {
}
