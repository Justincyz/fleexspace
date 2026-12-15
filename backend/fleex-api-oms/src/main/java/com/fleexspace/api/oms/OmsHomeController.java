package com.fleexspace.api.oms;

import com.fleexspace.billing.service.HomeRangeSummaryService;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.inventory.service.OmsScopedStockService;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.service.OmsAccountService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * OMS 首页区间汇总（WP-10 盘点 #6/#7）：本客户自定义区间单量双值 +
 * 逐币种费用。客户由账号归属定界（不接受自报 customerId），子账号
 * 按生效仓库范围收窄（与首页库存卡同口径）。
 */
@RestController
@RequestMapping("/api/oms/home")
public class OmsHomeController {

    private final OmsAccountService accountService;
    private final OmsScopedStockService scopedStockService;
    private final HomeRangeSummaryService homeRangeSummaryService;

    public OmsHomeController(OmsAccountService accountService,
                             OmsScopedStockService scopedStockService,
                             HomeRangeSummaryService homeRangeSummaryService) {
        this.accountService = accountService;
        this.scopedStockService = scopedStockService;
        this.homeRangeSummaryService = homeRangeSummaryService;
    }

    @GetMapping("/range")
    public ApiResponse<HomeRangeSummaryService.HomeRangeSummary> range(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam String account,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) HomeRangeSummaryService.FeeCaliber feeCaliber) {
        OmsAccount acc = accountService.getAccount(tenantId, account);
        return ApiResponse.ok(homeRangeSummaryService.forCustomer(
                tenantId, acc.getCustomerId(),
                scopedStockService.effectiveWarehouseIds(tenantId, acc),
                from, to, feeCaliber));
    }
}
