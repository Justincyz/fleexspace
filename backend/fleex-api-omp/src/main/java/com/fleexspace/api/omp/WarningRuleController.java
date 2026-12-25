package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.OmpActorResolver;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.platform.domain.WarningConditionSpec;
import com.fleexspace.platform.domain.WarningRule;
import com.fleexspace.platform.service.WarningRuleService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

/**
 * OMP：预警设置（预警规则管理，P0009 / 契约 OMP v1.0.16）。
 * 规则 = 条件集 + 阈值 + 提醒方式（系统提示 / 企业微信群机器人 webhook）。
 *
 * <p>密钥口径（D0011）：webhook 地址即凭证——视图只出 remindTargetMasked（固定掩码）+
 * remindTargetLength + 是否已设置，永不回明文。更新入参 remindTarget 未提供（null）=
 * 保留原值、空串 = 清空、非空 = 换新（服务层口径，见 WarningRuleService）。
 * 操作人经 OmpActorResolver 取令牌员工账号落痕（深挖二十五轮，legacy
 * 无令牌回落 omp-admin）。
 */
@RestController
@RequestMapping("/api/omp/warning-rules")
public class WarningRuleController {

    private final WarningRuleService ruleService;
    private final OmpActorResolver actorResolver;

    public WarningRuleController(WarningRuleService ruleService, OmpActorResolver actorResolver) {
        this.ruleService = ruleService;
        this.actorResolver = actorResolver;
    }

    public record WarningRuleView(Long id, String name, String remindType, boolean remindTargetPresent,
                                  String remindTargetMasked, Integer remindTargetLength,
                                  List<WarningConditionSpec> conditions, boolean enabled,
                                  Instant lastPushAt, Instant createdAt, Instant updatedAt) {

        static WarningRuleView of(WarningRule rule, List<WarningConditionSpec> conditions) {
            String target = rule.getRemindTarget();
            boolean present = target != null && !target.isBlank();
            return new WarningRuleView(rule.getId(), rule.getName(), rule.getRemindType().name(),
                    present, present ? "********" : null, present ? target.length() : null,
                    conditions, rule.isEnabled(), rule.getLastPushAt(),
                    rule.getCreatedAt(), rule.getUpdatedAt());
        }
    }

    public record SaveWarningRuleRequest(@NotBlank(message = "规则名称不能为空") String name,
                                         WarningRule.RemindType remindType,
                                         String remindTarget, List<WarningConditionSpec> conditions,
                                         Boolean enabled) {
    }

    public record SetEnabledRequest(boolean enabled) {
    }

    public record TestPushView(String remindType, boolean success, Integer errcode, String message,
                               Long warningMessageId) {
    }

    @GetMapping
    public ApiResponse<List<WarningRuleView>> list(@RequestHeader("X-Tenant-Id") Long tenantId) {
        return ApiResponse.ok(ruleService.list(tenantId).stream()
                .map(r -> WarningRuleView.of(r, ruleService.conditionsOf(r)))
                .toList());
    }

    @GetMapping("/{id}")
    public ApiResponse<WarningRuleView> get(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        WarningRule rule = ruleService.get(tenantId, id);
        return ApiResponse.ok(WarningRuleView.of(rule, ruleService.conditionsOf(rule)));
    }

    @PostMapping
    public ApiResponse<WarningRuleView> create(@RequestHeader("X-Tenant-Id") Long tenantId,
                                               @RequestHeader(value = "Authorization", required = false) String authorization,
                                               @Valid @RequestBody SaveWarningRuleRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        WarningRule rule = ruleService.create(tenantId, toCommand(req), operator);
        return ApiResponse.ok(WarningRuleView.of(rule, ruleService.conditionsOf(rule)));
    }

    @PutMapping("/{id}")
    public ApiResponse<WarningRuleView> update(@RequestHeader("X-Tenant-Id") Long tenantId,
                                               @RequestHeader(value = "Authorization", required = false) String authorization,
                                               @PathVariable Long id,
                                               @Valid @RequestBody SaveWarningRuleRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        WarningRule rule = ruleService.update(tenantId, id, toCommand(req), operator);
        return ApiResponse.ok(WarningRuleView.of(rule, ruleService.conditionsOf(rule)));
    }

    @PostMapping("/{id}/enabled")
    public ApiResponse<WarningRuleView> setEnabled(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                   @RequestHeader(value = "Authorization", required = false) String authorization,
                                                   @PathVariable Long id,
                                                   @Valid @RequestBody SetEnabledRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        WarningRule rule = ruleService.setEnabled(tenantId, id, req.enabled(), operator);
        return ApiResponse.ok(WarningRuleView.of(rule, ruleService.conditionsOf(rule)));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        ruleService.delete(tenantId, id, operator);
        return ApiResponse.ok(null);
    }

    /** 测试推送：WEBHOOK 试发验 errcode、结果原文返回；SYSTEM_NOTICE 生成测试消息入队。 */
    @PostMapping("/{id}/test-push")
    public ApiResponse<TestPushView> testPush(@RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        WarningRuleService.TestPushOutcome outcome = ruleService.testPush(tenantId, id, operator);
        return ApiResponse.ok(new TestPushView(outcome.remindType(), outcome.success(),
                outcome.errcode(), outcome.message(), outcome.warningMessageId()));
    }

    private WarningRuleService.SaveCommand toCommand(SaveWarningRuleRequest req) {
        return new WarningRuleService.SaveCommand(req.name(), req.remindType(), req.remindTarget(),
                req.conditions(), req.enabled());
    }
}
