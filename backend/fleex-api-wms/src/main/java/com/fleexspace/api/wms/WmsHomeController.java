package com.fleexspace.api.wms;

import com.fleexspace.api.wms.service.WmsHomeSummaryService;
import com.fleexspace.common.api.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * WMS 首页汇总读面（WP-10 盘点 #2/#3/#5）：当前仓库可用 SKU 数、在库总数与
 * 队列真实数值（待收货/待上架/待出库/截单待处理/换标待处理）一次下发，
 * 队列状态集合后端单点定义（见 {@link WmsHomeSummaryService}）。
 */
@RestController
@RequestMapping("/api/wms/home")
public class WmsHomeController {

    private final WmsHomeSummaryService homeSummaryService;

    public WmsHomeController(WmsHomeSummaryService homeSummaryService) {
        this.homeSummaryService = homeSummaryService;
    }

    @GetMapping("/summary")
    public ApiResponse<WmsHomeSummaryService.HomeSummary> summary(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam Long warehouseId) {
        return ApiResponse.ok(homeSummaryService.summary(tenantId, warehouseId));
    }
}
