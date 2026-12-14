package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.OmpHomeSummaryService;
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

    public OmpHomeController(OmpHomeSummaryService homeSummaryService) {
        this.homeSummaryService = homeSummaryService;
    }

    @GetMapping("/summary")
    public ApiResponse<OmpHomeSummaryService.HomeSummary> summary(
            @RequestHeader("X-Tenant-Id") Long tenantId) {
        return ApiResponse.ok(homeSummaryService.summary(tenantId));
    }
}
