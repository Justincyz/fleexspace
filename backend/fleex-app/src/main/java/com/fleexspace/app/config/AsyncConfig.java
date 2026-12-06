package com.fleexspace.app.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 任务中心异步执行装配（WP-10）：为 AsyncTaskExecutor 提供受管线程池。
 * 池参数可配（fleex.async.*），线程名前缀 fleex-task- 便于日志/测试辨识执行线程。
 */
@Configuration
public class AsyncConfig {

    @Bean(name = "fleexTaskExecutor")
    public TaskExecutor fleexTaskExecutor(
            @Value("${fleex.async.core-pool-size:2}") int corePoolSize,
            @Value("${fleex.async.max-pool-size:4}") int maxPoolSize,
            @Value("${fleex.async.queue-capacity:100}") int queueCapacity) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(corePoolSize);
        executor.setMaxPoolSize(maxPoolSize);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix("fleex-task-");
        executor.initialize();
        return executor;
    }
}
