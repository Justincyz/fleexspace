package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.OmpActorResolver;
import com.fleexspace.billing.domain.BillingSettings;
import com.fleexspace.billing.service.BillingSettingsService;
import com.fleexspace.common.api.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Set;

/**
 * OMP：计费全局设置（规格 §7.6，计费侧端点补齐包，契约 OMP v1.0.10 新增）——
 * BillingSettingsService 此前仅服务层：前置计费开关/名单不可经 REST 维护（TC-WP07-025）。
 * 本控制器只开设置读写面：前置计费开关 + 指定客户名单（空名单 = 开关开启时对全客户生效）；
 * 预扣/轧差的执行编排属 WP-09 费用单生命周期，不在本面。
 */
@RestController
@RequestMapping("/api/omp/billing-settings")
public class BillingSettingsController {

    private final BillingSettingsService settingsService;
    private final OmpActorResolver actorResolver;

    public BillingSettingsController(BillingSettingsService settingsService, OmpActorResolver actorResolver) {
        this.settingsService = settingsService;
        this.actorResolver = actorResolver;
    }

    /** 前置计费设置入参：customerIds 可空/空集 = 全客户（服务层既有口径）。 */
    public record UpdatePreChargeRequest(boolean preChargeEnabled, Set<Long> preChargeCustomerIds) {
    }

    /** 计费全局设置回读（TC-WP07-025）：未保存过时回服务层默认口径（开关关、名单空）。 */
    @GetMapping
    public ApiResponse<BillingSettings> get(@RequestHeader("X-Tenant-Id") Long tenantId) {
        return ApiResponse.ok(settingsService.getSettings(tenantId));
    }

    /** 前置计费开关/名单维护（TC-WP07-025 设值腿）：整项替换开关与名单，返回保存后设置。 */
    @PostMapping("/pre-charge")
    public ApiResponse<BillingSettings> updatePreCharge(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                        @RequestHeader(value = "Authorization", required = false) String authorization,
                                                        @Valid @RequestBody UpdatePreChargeRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(settingsService.updatePreCharge(tenantId, req.preChargeEnabled(),
                req.preChargeCustomerIds(), operator));
    }
}
