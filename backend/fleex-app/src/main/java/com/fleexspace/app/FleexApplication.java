package com.fleexspace.app;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

/**
 * 飞思博物流管理体系后端入口（模块化单体装配）。
 * 三端 API（OMP/OMS/WMS）同进程不同路径前缀，共享 platform/masterdata 核心模块。
 */
@SpringBootApplication(scanBasePackages = "com.fleexspace")
@EntityScan(basePackages = "com.fleexspace")
@EnableJpaRepositories(basePackages = "com.fleexspace")
public class FleexApplication {

    public static void main(String[] args) {
        SpringApplication.run(FleexApplication.class, args);
    }
}
