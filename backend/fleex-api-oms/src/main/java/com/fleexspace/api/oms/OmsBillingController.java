package com.fleexspace.api.oms;

import com.fleexspace.billing.domain.BalanceFlow;
import com.fleexspace.billing.domain.Bill;
import com.fleexspace.billing.domain.RechargeOrder;
import com.fleexspace.billing.service.BalanceLedgerService;
import com.fleexspace.billing.service.BillService;
import com.fleexspace.billing.service.RechargeService;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.service.FeeDocumentService;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;

/**
 * OMS：客户费用面（WP-09 服务层，WP-10 契约轮次落 REST）——费用单、账单（审核后可见、
 * 确认不可逆、核销状态同步回 OMS，规格 §5.7 修正口径）、余额流水、充值提交。
 */
@RestController
@RequestMapping("/api/oms/billing")
public class OmsBillingController {

    private final FeeDocumentService feeDocumentService;
    private final BillService billService;
    private final BalanceLedgerService ledgerService;
    private final RechargeService rechargeService;

    public OmsBillingController(FeeDocumentService feeDocumentService, BillService billService,
                                BalanceLedgerService ledgerService, RechargeService rechargeService) {
        this.feeDocumentService = feeDocumentService;
        this.billService = billService;
        this.ledgerService = ledgerService;
        this.rechargeService = rechargeService;
    }

    public record SubmitRechargeRequest(@NotNull String currency, @NotNull BigDecimal amount, String serialNo,
                                        String voucherRef) {
    }

    @GetMapping("/fee-documents")
    public ApiResponse<List<FeeDocument>> feeDocuments(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                       @RequestParam Long customerId) {
        return ApiResponse.ok(feeDocumentService.listForCustomer(tenantId, customerId));
    }

    @GetMapping("/bills")
    public ApiResponse<List<Bill>> bills(@RequestHeader("X-Tenant-Id") Long tenantId,
                                         @RequestParam Long customerId) {
        return ApiResponse.ok(billService.listForOms(tenantId, customerId));
    }

    @PostMapping("/bills/{id}/confirm")
    public ApiResponse<Bill> confirmBill(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
                                         @RequestParam String account) {
        return ApiResponse.ok(billService.confirmBill(tenantId, id, account));
    }

    @GetMapping("/balance")
    public ApiResponse<BigDecimal> balance(@RequestHeader("X-Tenant-Id") Long tenantId,
                                           @RequestParam Long customerId,
                                           @RequestParam(defaultValue = "USD") String currency) {
        return ApiResponse.ok(ledgerService.balanceOf(tenantId, customerId, currency));
    }

    @GetMapping("/flows")
    public ApiResponse<List<BalanceFlow>> flows(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                @RequestParam Long customerId,
                                                @RequestParam(required = false) String currency) {
        return ApiResponse.ok(currency == null ? ledgerService.flowsForCustomer(tenantId, customerId)
                : ledgerService.flowsForCustomer(tenantId, customerId, currency));
    }

    @PostMapping("/recharges")
    public ApiResponse<RechargeOrder> submitRecharge(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                     @RequestParam Long customerId, @RequestParam String account,
                                                     @RequestBody SubmitRechargeRequest req) {
        return ApiResponse.ok(rechargeService.submit(tenantId, customerId, req.currency(), req.amount(),
                req.serialNo(), req.voucherRef(), account));
    }

    @GetMapping("/recharges")
    public ApiResponse<List<RechargeOrder>> recharges(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                      @RequestParam Long customerId) {
        return ApiResponse.ok(rechargeService.listForCustomer(tenantId, customerId));
    }
}
