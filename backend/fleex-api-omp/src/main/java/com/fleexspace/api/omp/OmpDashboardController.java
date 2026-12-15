package com.fleexspace.api.omp;

import com.fleexspace.billing.dashboard.DashboardFieldCatalog.End;
import com.fleexspace.billing.dashboard.DashboardService;
import com.fleexspace.common.api.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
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

/**
 * OMP 看板字段目录/勾选配置/取值（D0017 B5 / P0017 规格 §9.2）：
 * 字段目录全量备齐、前端按 key 映射；配置按租户保存；取值全租户范围
 * （同 OMP 首页口径）。三端同源同一目录，见 DashboardService。
 */
@RestController
@RequestMapping("/api/omp/dashboard")
public class OmpDashboardController {

    private final DashboardService dashboardService;

    public OmpDashboardController(DashboardService dashboardService) {
        this.dashboardService = dashboardService;
    }

    @GetMapping("/fields")
    public ApiResponse<DashboardService.FieldCatalogView> fields(
            @RequestHeader("X-Tenant-Id") Long tenantId) {
        return ApiResponse.ok(dashboardService.fields(End.OMP));
    }

    @GetMapping("/config")
    public ApiResponse<DashboardService.DashboardConfigView> config(
            @RequestHeader("X-Tenant-Id") Long tenantId) {
        return ApiResponse.ok(dashboardService.config(tenantId, End.OMP, "TENANT"));
    }

    public record SaveConfigRequest(List<DashboardService.ConfigItem> items) {
    }

    @PutMapping("/config")
    public ApiResponse<DashboardService.DashboardConfigView> saveConfig(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @Valid @RequestBody SaveConfigRequest request) {
        return ApiResponse.ok(dashboardService.saveConfig(
                tenantId, End.OMP, "TENANT", request == null ? null : request.items()));
    }

    @GetMapping("/values")
    public ApiResponse<DashboardService.DashboardValues> values(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) List<String> keys) {
        return ApiResponse.ok(dashboardService.values(tenantId,
                new DashboardService.Scope(End.OMP, "ALL_TENANT", null, null, null, true, "TENANT"),
                from, to, keys));
    }
}
