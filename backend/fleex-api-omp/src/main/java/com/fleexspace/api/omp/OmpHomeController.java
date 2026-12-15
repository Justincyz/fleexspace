package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.OmpHomeSummaryService;
import com.fleexspace.billing.service.HomeRangeSummaryService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.RequestParam;

import java.time.LocalDate;
import com.fleexspace.common.api.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * OMP 首页汇总读面（WP-10 盘点 #2/#3/#4）：四卡真实数 + 可用 SKU 数 +
 * 在库总数一次下发，全租户范围口径单点（见 {@link OmpHomeSummaryService}）。
 */
@RestController
@RequestMapping("/api/omp/home")
public class OmpHomeController {

    private final OmpHomeSummaryService homeSummaryService;
    private final HomeRangeSummaryService homeRangeSummaryService;

    public OmpHomeController(OmpHomeSummaryService homeSummaryService,
                             HomeRangeSummaryService homeRangeSummaryService) {
        this.homeSummaryService = homeSummaryService;
        this.homeRangeSummaryService = homeRangeSummaryService;
    }

    @GetMapping("/summary")
    public ApiResponse<OmpHomeSummaryService.HomeSummary> summary(
            @RequestHeader("X-Tenant-Id") Long tenantId) {
        return ApiResponse.ok(homeSummaryService.summary(tenantId));
    }

    /** 首页区间汇总（WP-10 盘点 #6/#7）：全租户自定义区间单量双值 + 逐币种费用。 */
    @GetMapping("/range")
    public ApiResponse<HomeRangeSummaryService.HomeRangeSummary> range(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) HomeRangeSummaryService.FeeCaliber feeCaliber) {
        return ApiResponse.ok(homeRangeSummaryService.forTenant(tenantId, from, to, feeCaliber));
    }
}
