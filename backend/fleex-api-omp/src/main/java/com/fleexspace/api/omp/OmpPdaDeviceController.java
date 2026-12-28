package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.OmpActorResolver;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.masterdata.service.PdaDeviceService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * OMP PDA 设备管理面（契约 OMP v1.0.52 新增 4 操作，backend/README §128，
 * 承接 §124 登记）：绑定令牌签发（明文仅回一次供生成二维码、24h 一次性）、
 * 设备列表（仓库/启停筛选、分页、不回凭证哈希）、停用/启用（停用即全扫码
 * 端点 403）。操作者经 OmpActorResolver 解析落审计。深挖三十八轮补
 * 绑定令牌列表/撤销面 + PDA 权限节点入树（OMP-7.12 PDA设备管理，
 * backend/README §158）。
 */
@RestController
@RequestMapping("/api/omp/pda")
@Validated
public class OmpPdaDeviceController {

    private final PdaDeviceService deviceService;
    private final OmpActorResolver actorResolver;

    public OmpPdaDeviceController(PdaDeviceService deviceService, OmpActorResolver actorResolver) {
        this.deviceService = deviceService;
        this.actorResolver = actorResolver;
    }

    public record IssueBindTokenRequest(@NotNull(message = "仓库不能为空") Long warehouseId) {
    }

    @PostMapping("/bind-tokens")
    public ApiResponse<PdaDeviceService.BindTokenResult> issueBindToken(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody IssueBindTokenRequest req) {
        var actor = actorResolver.resolve(tenantId, authorization);
        return ApiResponse.ok(deviceService.issueBindTokenDetail(tenantId, req.warehouseId(), actor.account()));
    }

    /** 绑定令牌列表（深挖三十八轮）：默认 ACTIVE，元数据不回显明文/哈希。 */
    @GetMapping("/bind-tokens")
    public ApiResponse<PdaDeviceService.BindTokenPage> listBindTokens(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam(required = false) Long warehouseId,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return ApiResponse.ok(deviceService.listBindTokens(tenantId, warehouseId, status, page, size));
    }

    /** 撤销绑定令牌（深挖三十八轮）：撤销即失效，已撤销幂等，他租户 404。 */
    public record CleanupBindTokensRequest(Boolean dryRun, Integer retentionDays) {
    }

    /** 深挖四十一轮：过期件清理（dryRun 默认开，只删终态过期件）。 */
    @PostMapping("/bind-tokens/cleanup")
    public ApiResponse<PdaDeviceService.BindTokenCleanupResult> cleanupBindTokens(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody(required = false) CleanupBindTokensRequest req) {
        var actor = actorResolver.resolve(tenantId, authorization);
        return ApiResponse.ok(deviceService.cleanupBindTokens(tenantId,
                req == null ? null : req.dryRun(),
                req == null ? null : req.retentionDays(), actor.account()));
    }

    @PostMapping("/bind-tokens/{id}/revoke")
    public ApiResponse<PdaDeviceService.BindTokenView> revokeBindToken(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id) {
        var actor = actorResolver.resolve(tenantId, authorization);
        return ApiResponse.ok(deviceService.revokeBindToken(tenantId, id, actor.account()));
    }

    @GetMapping("/devices")
    public ApiResponse<PdaDeviceService.DevicePage> listDevices(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam(required = false) Long warehouseId,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return ApiResponse.ok(deviceService.listDevices(tenantId, warehouseId, enabled, page, size));
    }

    @PostMapping("/devices/{id}/disable")
    public ApiResponse<PdaDeviceService.DeviceView> disable(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id) {
        var actor = actorResolver.resolve(tenantId, authorization);
        return ApiResponse.ok(deviceService.setEnabled(tenantId, id, false, actor.account()));
    }

    @PostMapping("/devices/{id}/enable")
    public ApiResponse<PdaDeviceService.DeviceView> enable(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id) {
        var actor = actorResolver.resolve(tenantId, authorization);
        return ApiResponse.ok(deviceService.setEnabled(tenantId, id, true, actor.account()));
    }
}
