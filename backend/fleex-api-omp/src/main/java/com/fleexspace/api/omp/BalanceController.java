package com.fleexspace.api.omp;

import com.fleexspace.billing.domain.BalanceFlow;
import com.fleexspace.billing.service.BalanceLedgerService;
import com.fleexspace.common.api.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;

/**
 * OMP：客户余额与流水查询（WP-09 余额账本，WP-10 契约轮次落 REST）。
 * 余额变动唯一入口为 BalanceLedgerService；本控制器只读。舍入口径 D0008：行级 4 位，
 * 流水余额与费用单实扣一致。
 */
@RestController
@RequestMapping("/api/omp/balances")
public class BalanceController {

    private final BalanceLedgerService ledgerService;

    public BalanceController(BalanceLedgerService ledgerService) {
        this.ledgerService = ledgerService;
    }

    @GetMapping
    public ApiResponse<BigDecimal> balanceOf(@RequestHeader("X-Tenant-Id") Long tenantId,
                                             @RequestParam Long customerId,
                                             @RequestParam(defaultValue = "USD") String currency) {
        return ApiResponse.ok(ledgerService.balanceOf(tenantId, customerId, currency));
    }

    public record FlowPageView(List<BalanceFlow> items, long total, int page, int size) {}

    /** 资金流水分页（size 1~200 钳制；OMS/OMP 同源同序 TC-WP09-013）。 */
    @GetMapping("/flows")
    public ApiResponse<FlowPageView> flows(@RequestHeader("X-Tenant-Id") Long tenantId,
                                           @RequestParam Long customerId,
                                           @RequestParam(required = false) String currency,
                                           @RequestParam(defaultValue = "0") int page,
                                           @RequestParam(defaultValue = "50") int size) {
        BalanceLedgerService.FlowPage result = ledgerService.pageFlows(tenantId, customerId, currency, page, size);
        return ApiResponse.ok(new FlowPageView(result.items(), result.total(), result.page(), result.size()));
    }
}
