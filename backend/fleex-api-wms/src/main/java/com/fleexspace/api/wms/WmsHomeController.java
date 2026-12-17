package com.fleexspace.api.wms;

import com.fleexspace.api.wms.service.WmsActorResolver;
import com.fleexspace.api.wms.service.WmsHomeSummaryService;
import com.fleexspace.billing.service.HomeRangeSummaryService;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;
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
 * 首页数据面权限门（D0019 B16②）：挂既有首页节点 WMS-13（数据看板查看
 * WMS-13.1.1，祖先勾选覆盖），无节点直链回 403，不新造节点。
 */
@RestController
@RequestMapping("/api/wms/home")
public class WmsHomeController {

    private final WmsHomeSummaryService homeSummaryService;
    private final HomeRangeSummaryService homeRangeSummaryService;
    private final WmsActorResolver actorResolver;

    public WmsHomeController(WmsHomeSummaryService homeSummaryService,
                             HomeRangeSummaryService homeRangeSummaryService,
                             WmsActorResolver actorResolver) {
        this.homeSummaryService = homeSummaryService;
        this.homeRangeSummaryService = homeRangeSummaryService;
        this.actorResolver = actorResolver;
    }

    private void requireHome(Long tenantId, String authorization) {
        WmsActorResolver.Actor actor = actorResolver.resolve(tenantId, authorization);
        actor.require(actor.covers("WMS-13.1.1"), "无首页（数据看板）权限");
    }

    @GetMapping("/summary")
    public ApiResponse<WmsHomeSummaryService.HomeSummary> summary(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam Long warehouseId,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        requireHome(tenantId, authorization);
        return ApiResponse.ok(homeSummaryService.summary(tenantId, warehouseId));
    }

    /** 首页区间汇总（WP-10 盘点 #6/#7）：当前仓库自定义区间单量双值 + 逐币种费用。 */
    @GetMapping("/range")
    public ApiResponse<HomeRangeSummaryService.HomeRangeSummary> range(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam Long warehouseId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) HomeRangeSummaryService.FeeCaliber feeCaliber,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        requireHome(tenantId, authorization);
        return ApiResponse.ok(homeRangeSummaryService.forWarehouse(
                tenantId, warehouseId, from, to, feeCaliber));
    }
}
