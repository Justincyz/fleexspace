package com.fleexspace.billing.service;

import com.fleexspace.inbound.service.InboundPreChargePolicy;
import org.springframework.stereotype.Component;

/**
 * 入库前置计费接缝实现（TC-WP07-025 执行侧，WP-09）：判定直通计费全局设置
 * （BillingSettingsService：全局开关 + 客户名单，名单为空 = 全客户）。
 */
@Component
public class BillingPreChargePolicy implements InboundPreChargePolicy {

    private final BillingSettingsService settingsService;

    public BillingPreChargePolicy(BillingSettingsService settingsService) {
        this.settingsService = settingsService;
    }

    @Override
    public boolean preChargeApplies(Long tenantId, Long customerId) {
        return settingsService.preChargeAppliesTo(tenantId, customerId);
    }
}
