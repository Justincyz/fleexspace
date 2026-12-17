package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.OmpActorResolver;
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
 * 首页数据面权限门（D0019 B16②）：挂既有首页节点 OMP-15（数据看板查看
 * OMP-15.1.1，祖先勾选覆盖），无节点直链回 403，不新造节点。
 */
@RestController
@RequestMapping("/api/omp/home")
public class OmpHomeController {

    private final OmpHomeSummaryService homeSummaryService;
    private final HomeRangeSummaryService homeRangeSummaryService;
    private final OmpActorResolver actorResolver;

    public OmpHomeController(OmpHomeSummaryService homeSummaryService,
                             HomeRangeSummaryService homeRangeSummaryService,
                             OmpActorResolver actorResolver) {
        this.homeSummaryService = homeSummaryService;
        this.homeRangeSummaryService = homeRangeSummaryService;
        this.actorResolver = actorResolver;
    }

    private void requireHome(Long tenantId, String authorization) {
        OmpActorResolver.Actor actor = actorResolver.resolve(tenantId, authorization);
        actor.require(actor.covers("OMP-15.1.1"), "无首页（数据看板）权限");
    }

    @GetMapping("/summary")
    public ApiResponse<OmpHomeSummaryService.HomeSummary> summary(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        requireHome(tenantId, authorization);
        return ApiResponse.ok(homeSummaryService.summary(tenantId));
    }

    /** 首页区间汇总（WP-10 盘点 #6/#7）：全租户自定义区间单量双值 + 逐币种费用。 */
    @GetMapping("/range")
    public ApiResponse<HomeRangeSummaryService.HomeRangeSummary> range(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) HomeRangeSummaryService.FeeCaliber feeCaliber,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        requireHome(tenantId, authorization);
        return ApiResponse.ok(homeRangeSummaryService.forTenant(tenantId, from, to, feeCaliber));
    }
}
