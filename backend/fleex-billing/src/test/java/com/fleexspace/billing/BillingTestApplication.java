package com.fleexspace.billing;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

/**
 * fleex-billing 模块测试专用装配（AGENTS.md §5：测试随模块走）。
 * 装配全模块（计费引擎依赖 masterdata/inventory/inbound/outbound/platform 的实体、仓储与服务），不启 Web 层。
 */
@SpringBootApplication(scanBasePackages = "com.fleexspace")
@EntityScan(basePackages = "com.fleexspace")
@EnableJpaRepositories(basePackages = "com.fleexspace")
public class BillingTestApplication {
}
