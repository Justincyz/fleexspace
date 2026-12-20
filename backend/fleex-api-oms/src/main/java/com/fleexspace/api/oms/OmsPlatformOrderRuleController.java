package com.fleexspace.api.oms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.integration.domain.PlatformOrderRule;
import com.fleexspace.integration.service.OrderPoolService;
import com.fleexspace.integration.service.PlatformOrderRuleService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * OMS：平台订单规则管理（TC-WP10-012 / 规格 §11.1.5，契约 OMS v1.0.34）——
 * 规则属客户级配置（OMP 不代配）。列表序即优先级（拖拽重排），
 * 批量禁用/删除，延时规则到期手动应用面（调度同口径）。
 * 客户范围守卫：规则不属该客户回 404，不泄露存在性。
 */
@RestController
@RequestMapping("/api/oms/platform-order-rules")
public class OmsPlatformOrderRuleController {

    private final PlatformOrderRuleService ruleService;
    private final OrderPoolService poolService;

    public OmsPlatformOrderRuleController(PlatformOrderRuleService ruleService,
                                          OrderPoolService poolService) {
        this.ruleService = ruleService;
        this.poolService = poolService;
    }

    public record RuleView(Long id, Long customerId, String name, boolean enabled,
                           int priority, int delayHours,
                           PlatformOrderRule.ApplyScope applyScope,
                           PlatformOrderRuleService.Conditions conditions,
                           PlatformOrderRule.DeliveryMode deliveryMode, Long warehouseId,
                           String channelCode, PlatformOrderRule.LabelType labelType,
                           boolean autoAudit) {
        static RuleView of(PlatformOrderRule r, PlatformOrderRuleService svc) {
            return new RuleView(r.getId(), r.getCustomerId(), r.getName(), r.isEnabled(),
                    r.getPriority(), r.getDelayHours(), r.getApplyScope(),
                    svc.readConditions(r), r.getDeliveryMode(), r.getWarehouseId(),
                    r.getChannelCode(), r.getLabelType(), r.isAutoAudit());
        }
    }

    public record RuleRequest(@NotNull(message = "客户不能为空") Long customerId,
                              @NotBlank(message = "规则名称必填") String name,
                              Boolean enabled, Integer delayHours,
                              PlatformOrderRule.ApplyScope applyScope,
                              PlatformOrderRuleService.Conditions conditions,
                              PlatformOrderRule.DeliveryMode deliveryMode,
                              @NotNull(message = "发货仓库必填") Long warehouseId,
                              @NotBlank(message = "物流渠道必填") String channelCode,
                              PlatformOrderRule.LabelType labelType, Boolean autoAudit) {
        PlatformOrderRuleService.RuleCommand toCommand() {
            return new PlatformOrderRuleService.RuleCommand(customerId, name, enabled,
                    delayHours, applyScope, conditions, deliveryMode, warehouseId,
                    channelCode, labelType, autoAudit);
        }
    }

    public record BatchRequest(@NotNull(message = "客户不能为空") Long customerId,
                               @NotNull(message = "ruleIds 不能为空") List<Long> ruleIds,
                               Boolean enabled) {
    }

    public record ApplyDueRequest(@NotNull(message = "客户不能为空") Long customerId) {
    }

    public record ApplyDueView(int applied, int autoAuditAttempted, int skipped) {
    }

    @PostMapping
    public ApiResponse<RuleView> create(@RequestHeader("X-Tenant-Id") Long tenantId,
                                        @RequestParam String account,
                                        @Valid @RequestBody RuleRequest req) {
        return ApiResponse.ok(RuleView.of(
                ruleService.create(tenantId, req.toCommand(), account), ruleService));
    }

    @GetMapping
    public ApiResponse<List<RuleView>> list(@RequestHeader("X-Tenant-Id") Long tenantId,
                                            @RequestParam String account,
                                            @RequestParam Long customerId) {
        return ApiResponse.ok(ruleService.list(tenantId, customerId).stream()
                .map(r -> RuleView.of(r, ruleService)).toList());
    }

    @GetMapping("/{id}")
    public ApiResponse<RuleView> get(@RequestHeader("X-Tenant-Id") Long tenantId,
                                     @RequestParam String account,
                                     @RequestParam Long customerId,
                                     @PathVariable Long id) {
        return ApiResponse.ok(RuleView.of(
                ruleService.getOwned(tenantId, customerId, id), ruleService));
    }

    @PutMapping("/{id}")
    public ApiResponse<RuleView> update(@RequestHeader("X-Tenant-Id") Long tenantId,
                                        @RequestParam String account,
                                        @PathVariable Long id,
                                        @Valid @RequestBody RuleRequest req) {
        return ApiResponse.ok(RuleView.of(
                ruleService.update(tenantId, id, req.toCommand(), account), ruleService));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@RequestHeader("X-Tenant-Id") Long tenantId,
                                    @RequestParam String account,
                                    @RequestParam Long customerId,
                                    @PathVariable Long id) {
        ruleService.delete(tenantId, customerId, id, account);
        return ApiResponse.ok(null);
    }

    /** 拖拽重排：给定序为新列表序，未列入者按原序排后。 */
    @PutMapping("/order")
    public ApiResponse<List<RuleView>> reorder(@RequestHeader("X-Tenant-Id") Long tenantId,
                                               @RequestParam String account,
                                               @Valid @RequestBody BatchRequest req) {
        return ApiResponse.ok(ruleService.reorder(tenantId, req.customerId(),
                        req.ruleIds(), account).stream()
                .map(r -> RuleView.of(r, ruleService)).toList());
    }

    @PostMapping("/batch-status")
    public ApiResponse<List<RuleView>> batchStatus(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam String account,
            @Valid @RequestBody BatchRequest req) {
        return ApiResponse.ok(ruleService.batchStatus(tenantId, req.customerId(),
                        req.ruleIds(), req.enabled() != null && req.enabled(), account)
                .stream().map(r -> RuleView.of(r, ruleService)).toList());
    }

    @PostMapping("/batch-delete")
    public ApiResponse<Integer> batchDelete(@RequestHeader("X-Tenant-Id") Long tenantId,
                                            @RequestParam String account,
                                            @Valid @RequestBody BatchRequest req) {
        return ApiResponse.ok(ruleService.batchDelete(tenantId, req.customerId(),
                req.ruleIds(), account));
    }

    /** 延时规则到期手动应用（本客户范围；调度面同口径全租户）。 */
    @PostMapping("/apply-due")
    public ApiResponse<ApplyDueView> applyDue(@RequestHeader("X-Tenant-Id") Long tenantId,
                                              @RequestParam String account,
                                              @Valid @RequestBody ApplyDueRequest req) {
        var result = poolService.applyDueRules(tenantId, req.customerId(), account);
        return ApiResponse.ok(new ApplyDueView(result.applied(),
                result.autoAuditAttempted(), result.skipped()));
    }
}
