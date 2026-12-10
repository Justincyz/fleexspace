package com.fleexspace.api.omp;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.inventory.service.InventoryReportService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

/**
 * OMP：统计分析报表（库存分析 / 库龄分析，报表 F4 口径补全）。
 *
 * <p>与 OMS 同一报表服务（InventoryReportService），运营侧可跨客户查看：
 * customerId / warehouseId / productId 均为可选筛选（缺省 = 全租户范围）。
 * 口径与 OMS 面完全一致（明细行含质量分行、合计 = 明细逐列之和、负统计值行进
 * anomalies 清单），三端同数据同口径（规格 §12 数据一致性）。
 */
@RestController
@RequestMapping("/api/omp/report")
public class OmpReportController {

    private final InventoryReportService reportService;

    public OmpReportController(InventoryReportService reportService) {
        this.reportService = reportService;
    }

    /** 库存分析（期间统计）：窗口 [from, to]（occurredAt UTC，含两端）必填。 */
    @GetMapping("/inventory-analysis")
    public ApiResponse<InventoryReportService.PeriodAnalysis> inventoryAnalysis(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) Long warehouseId,
            @RequestParam(required = false) Long productId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to) {
        return ApiResponse.ok(reportService.periodAnalysis(tenantId, customerId, warehouseId, productId, from, to));
    }

    /** 库龄分析：asOf 缺省为当日（UTC）。 */
    @GetMapping("/age-analysis")
    public ApiResponse<InventoryReportService.AgeAnalysis> ageAnalysis(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) Long warehouseId,
            @RequestParam(required = false) Long productId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return ApiResponse.ok(reportService.ageAnalysis(tenantId, customerId, warehouseId, productId,
                asOf == null ? LocalDate.now(ZoneOffset.UTC) : asOf));
    }
}
