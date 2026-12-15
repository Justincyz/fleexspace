package com.fleexspace.api.oms;

import com.fleexspace.billing.dashboard.DashboardFieldCatalog.End;
import com.fleexspace.billing.dashboard.DashboardService;
import com.fleexspace.common.api.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import com.fleexspace.inventory.service.OmsScopedStockService;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.service.OmsAccountService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

/**
 * OMS 看板字段目录/勾选配置/取值（D0017 B5 / P0017 规格 §9.2）：
 * 客户在 UI 按需求自定义勾选字段/顺序/显隐/参数，配置按客户账号保存；
 * 取值本客户范围、子账号按生效仓库范围收窄（同 OMS 首页口径），
 * 通用费用无仓库归属、收窄时不计。三端同源同一目录。
 */
@RestController
@RequestMapping("/api/oms/dashboard")
public class OmsDashboardController {

    private final OmsAccountService accountService;
    private final OmsScopedStockService scopedStockService;
    private final DashboardService dashboardService;

    public OmsDashboardController(OmsAccountService accountService,
                                  OmsScopedStockService scopedStockService,
                                  DashboardService dashboardService) {
        this.accountService = accountService;
        this.scopedStockService = scopedStockService;
        this.dashboardService = dashboardService;
    }

    @GetMapping("/fields")
    public ApiResponse<DashboardService.FieldCatalogView> fields(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam String account) {
        accountService.getAccount(tenantId, account);
        return ApiResponse.ok(dashboardService.fields(End.OMS));
    }

    @GetMapping("/config")
    public ApiResponse<DashboardService.DashboardConfigView> config(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam String account) {
        accountService.getAccount(tenantId, account);
        return ApiResponse.ok(dashboardService.config(tenantId, End.OMS, account));
    }

    public record SaveConfigRequest(List<DashboardService.ConfigItem> items) {
    }

    @PutMapping("/config")
    public ApiResponse<DashboardService.DashboardConfigView> saveConfig(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam String account,
            @Valid @RequestBody SaveConfigRequest request) {
        accountService.getAccount(tenantId, account);
        return ApiResponse.ok(dashboardService.saveConfig(
                tenantId, End.OMS, account, request == null ? null : request.items()));
    }

    @GetMapping("/values")
    public ApiResponse<DashboardService.DashboardValues> values(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam String account,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) List<String> keys) {
        OmsAccount acc = accountService.getAccount(tenantId, account);
        Collection<Long> warehouseIds = scopedStockService.effectiveWarehouseIds(tenantId, acc);
        return ApiResponse.ok(dashboardService.values(tenantId,
                new DashboardService.Scope(End.OMS, "CUSTOMER", null, acc.getCustomerId(),
                        warehouseIds, warehouseIds == null, account),
                from, to, keys));
    }
}
