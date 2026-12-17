package com.fleexspace.api.wms;

import com.fleexspace.api.wms.service.WmsActorResolver;
import com.fleexspace.billing.dashboard.DashboardFieldCatalog.End;
import com.fleexspace.billing.dashboard.DashboardService;
import com.fleexspace.common.api.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/**
 * WMS 看板字段目录/勾选配置/取值（D0017 B5 / P0017 规格 §9.2）：
 * 配置按当前仓库保存；取值当前仓库范围（同 WMS 首页口径），通用费用
 * 无仓库归属不计。三端同源同一目录，见 DashboardService。
 * 取值属首页数据面，权限门同首页（D0019 B16②，WMS-13.1.1）；
 * 字段目录/勾选配置为目录与偏好面，不在本门内。
 */
@RestController
@RequestMapping("/api/wms/dashboard")
public class WmsDashboardController {

    private final DashboardService dashboardService;
    private final WmsActorResolver actorResolver;

    public WmsDashboardController(DashboardService dashboardService,
                                  WmsActorResolver actorResolver) {
        this.dashboardService = dashboardService;
        this.actorResolver = actorResolver;
    }

    @GetMapping("/fields")
    public ApiResponse<DashboardService.FieldCatalogView> fields(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam Long warehouseId) {
        requireWarehouse(warehouseId);
        return ApiResponse.ok(dashboardService.fields(End.WMS));
    }

    @GetMapping("/config")
    public ApiResponse<DashboardService.DashboardConfigView> config(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam Long warehouseId) {
        requireWarehouse(warehouseId);
        return ApiResponse.ok(dashboardService.config(
                tenantId, End.WMS, String.valueOf(warehouseId)));
    }

    public record SaveConfigRequest(List<DashboardService.ConfigItem> items) {
    }

    @PutMapping("/config")
    public ApiResponse<DashboardService.DashboardConfigView> saveConfig(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam Long warehouseId,
            @Valid @RequestBody SaveConfigRequest request) {
        requireWarehouse(warehouseId);
        return ApiResponse.ok(dashboardService.saveConfig(tenantId, End.WMS,
                String.valueOf(warehouseId), request == null ? null : request.items()));
    }

    @GetMapping("/values")
    public ApiResponse<DashboardService.DashboardValues> values(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam Long warehouseId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) List<String> keys,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        WmsActorResolver.Actor actor = actorResolver.resolve(tenantId, authorization);
        actor.require(actor.covers("WMS-13.1.1"), "无首页（数据看板）权限");
        requireWarehouse(warehouseId);
        return ApiResponse.ok(dashboardService.values(tenantId,
                new DashboardService.Scope(End.WMS, "WAREHOUSE", warehouseId, null,
                        Set.of(warehouseId), false, String.valueOf(warehouseId)),
                from, to, keys));
    }

    private void requireWarehouse(Long warehouseId) {
        if (warehouseId == null) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "warehouseId 不能为空");
        }
    }
}
