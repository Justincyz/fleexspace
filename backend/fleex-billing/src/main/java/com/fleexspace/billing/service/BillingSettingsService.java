package com.fleexspace.billing.service;

import com.fleexspace.common.jpa.AdvisoryLock;
import org.springframework.beans.factory.annotation.Autowired;

import com.fleexspace.billing.domain.BillingSettings;
import com.fleexspace.billing.repo.BillingSettingsRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Set;

/**
 * 计费全局设置（规格 §7.6）：本包落「入库前置计费开关」的设置模型与按客户启用判定
 * （TC-WP07-025 的设置侧）；预扣/轧差的执行编排在 WP-09（一单到底验收）接入。
 * 「仓租按实际操作批次计」为固定口径（RentService 逐批次计价），非开关项。
 */
@Service
public class BillingSettingsService {

    @Autowired AdvisoryLock advisoryLock;

    private final BillingSettingsRepository settingsRepository;

    public BillingSettingsService(BillingSettingsRepository settingsRepository) {
        this.settingsRepository = settingsRepository;
    }

    @Transactional(readOnly = true)
    public BillingSettings getSettings(Long tenantId) {
        return settingsRepository.findByTenantId(tenantId).stream().findFirst().orElseGet(() -> {
            BillingSettings defaults = new BillingSettings();
            defaults.setTenantId(tenantId);
            return defaults;
        });
    }

    @Transactional
    public BillingSettings updatePreCharge(Long tenantId, boolean enabled, Set<Long> customerIds, String operator) {
        advisoryLock.lock("billing-settings:" + tenantId); // 深挖五十五：首创串行化
        BillingSettings settings = settingsRepository.findByTenantId(tenantId).stream().findFirst()
                .orElseGet(BillingSettings::new);
        settings.setTenantId(tenantId);
        settings.setPreChargeEnabled(enabled);
        settings.setPreChargeCustomerIds(customerIds == null ? new java.util.HashSet<>() : new java.util.HashSet<>(customerIds));
        settings.setCreatedBy(operator);
        settings.setUpdatedBy(operator);
        return settingsRepository.save(settings);
    }

    /** 前置计费是否对该客户生效（全局开 + 客户在启用名单内；名单为空 = 全客户）。 */
    @Transactional(readOnly = true)
    public boolean preChargeAppliesTo(Long tenantId, Long customerId) {
        return getSettings(tenantId).preChargeAppliesTo(customerId);
    }
}
