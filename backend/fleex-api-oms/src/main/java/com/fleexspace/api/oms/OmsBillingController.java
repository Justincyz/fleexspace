package com.fleexspace.api.oms;

import com.fleexspace.billing.domain.BalanceFlow;
import com.fleexspace.billing.domain.Bill;
import com.fleexspace.billing.domain.GenericFeeRecord;
import com.fleexspace.billing.domain.RechargeOrder;
import com.fleexspace.billing.freight.service.BillingTrialService;
import com.fleexspace.billing.freight.service.FreightFacts;
import com.fleexspace.billing.service.BalanceLedgerService;
import com.fleexspace.billing.service.BalanceWarningService;
import com.fleexspace.billing.service.BillService;
import com.fleexspace.billing.service.FeeFacts;
import com.fleexspace.billing.service.GenericFeeRecordService;
import com.fleexspace.billing.service.RechargeService;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.service.FeeDocumentService;
import com.fleexspace.outbound.service.OmsOutboundAccessGuard;
import com.fleexspace.platform.domain.OmsAccount;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDate;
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
    private final BillingTrialService trialService;
    private final OmsOutboundAccessGuard accessGuard;
    private final BalanceWarningService balanceWarningService;
    private final GenericFeeRecordService genericFeeRecordService;

    public OmsBillingController(FeeDocumentService feeDocumentService, BillService billService,
                                BalanceLedgerService ledgerService, RechargeService rechargeService,
                                BillingTrialService trialService, OmsOutboundAccessGuard accessGuard,
                                BalanceWarningService balanceWarningService,
                                GenericFeeRecordService genericFeeRecordService) {
        this.feeDocumentService = feeDocumentService;
        this.billService = billService;
        this.ledgerService = ledgerService;
        this.rechargeService = rechargeService;
        this.trialService = trialService;
        this.accessGuard = accessGuard;
        this.balanceWarningService = balanceWarningService;
        this.genericFeeRecordService = genericFeeRecordService;
    }

    public record SubmitRechargeRequest(@NotBlank(message = "充值币种必选") String currency, @NotNull(message = "充值金额不能为空") BigDecimal amount, String serialNo,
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

    /**
     * OMS 通用费用明细（盘点 A21，D0003）：账号定归属客户（不接受自报
     * customerId，跨客户隔离同 balance-warning 口径）；回本客户未作废记录
     * （未出账/已出账，已出账带 billId 与账单总额对账），已作废不出客户面。
     * 账号不存在回 404 ACCOUNT_NOT_FOUND。
     */
    @GetMapping("/generic-fee-records")
    public ApiResponse<List<GenericFeeRecord>> genericFeeRecords(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam String account) {
        OmsAccount acc = accessGuard.resolveAccount(tenantId, account);
        return ApiResponse.ok(genericFeeRecordService.listForOms(tenantId, acc.getCustomerId()));
    }

    @PostMapping("/bills/{id}/confirm")
    public ApiResponse<Bill> confirmBill(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
                                         @RequestParam String account) {
        return ApiResponse.ok(billService.confirmBillForCustomer(tenantId, account, id));
    }

    @GetMapping("/balance")
    public ApiResponse<BigDecimal> balance(@RequestHeader("X-Tenant-Id") Long tenantId,
                                           @RequestParam Long customerId,
                                           @RequestParam(defaultValue = "USD") String currency) {
        return ApiResponse.ok(ledgerService.balanceOf(tenantId, customerId, currency));
    }


    /**
     * OMS 余额预警读面（D-50-01 后端腿，TC-WP07-023 OMS 实时比对数据源）：
     * 账号定界——范围由 account 归属客户决定，不接受自报 customerId（跨客户隔离）；
     * 子账号与主账号同客户口径（公告同见先例，不做角色过滤）。逐币种回
     * {currency, balance, creditLimit, orderableAmount, warningBalance}（P0004 授信
     * 按币种；creditLimit 为有效授信、到期按 0；warningBalance 未配置回 null =
     * 不预警）。判定口径与 BalanceWarningService/前端 balanceWarningState 同源：
     * orderableAmount < warningBalance 触发。账号不存在回 404 ACCOUNT_NOT_FOUND。
     */
    @GetMapping("/balance-warning")
    public ApiResponse<List<BalanceWarningService.BalanceWarningView>> balanceWarning(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam String account) {
        OmsAccount acc = accessGuard.resolveAccount(tenantId, account);
        return ApiResponse.ok(balanceWarningService.balanceWarningView(tenantId, acc.getCustomerId()));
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

    @PostMapping("/recharges")
    public ApiResponse<RechargeOrder> submitRecharge(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                     @RequestParam Long customerId, @RequestParam String account,
                                                     @RequestHeader(value = "Idempotency-Key", required = false)
                                                     String idempotencyKey,
                                                     @Valid @RequestBody SubmitRechargeRequest req) {
        return ApiResponse.ok(rechargeService.submit(tenantId, customerId, req.currency(), req.amount(),
                req.serialNo(), req.voucherRef(), account, idempotencyKey));
    }

    @GetMapping("/recharges")
    public ApiResponse<List<RechargeOrder>> recharges(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                      @RequestParam Long customerId) {
        return ApiResponse.ok(rechargeService.listForCustomer(tenantId, customerId));
    }

    /** 试算请求：与 OMP 试算同形态（单包裹口径），与实扣同源（BillingTrialService）。boxWeightsLb 为逐箱重量事实（lb，盘点 A12）：
     * ELIGIBLE_BOX_QTY 按 ≤ boxWeightLimitLb（含等于）数合格箱、BOX_QTY 取箱数；
     * 省略/null = 空箱集（合格箱数 0，与实扣无逐箱事实同口径）。 */
    public record TrialRequest(@NotNull(message = "客户不能为空") Long customerId, @NotNull(message = "仓库不能为空") Long warehouseId, @NotBlank(message = "渠道编码不能为空") String channelCode,
                               @NotNull(message = "业务日期不能为空") LocalDate businessDate, @NotNull(message = "实际重量不能为空") BigDecimal actualWeightKg,
                               BigDecimal lengthCm, BigDecimal widthCm, BigDecimal heightCm,
                               String recipientZip, String recipientCountry, String recipientState,
                               FreightFacts.AddressType addressType, int qty, BigDecimal insuredAmount,
                               List<@NotNull(message = "逐箱重量不能为空") @PositiveOrZero(message = "逐箱重量不能为负") BigDecimal> boxWeightsLb) {
    }

    /**
     * OMS 费用试算（QA B6 缺口③，TC-WP08-027 OMS 腿）：与 OMP 试算/实扣同一计算路径，
     * 结果三方一致。客户范围守卫（与转运/出库同口径）：账号定归属——账号不存在 404
     * ACCOUNT_NOT_FOUND；试算客户与账号归属不一致 403 FORBIDDEN，只能试算本客户。
     */
    @PostMapping("/trial")
    public ApiResponse<BillingTrialService.TrialResult> trial(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                              @RequestParam String account,
                                                              @Valid @RequestBody TrialRequest req) {
        OmsAccount acc = accessGuard.resolveAccount(tenantId, account);
        if (!acc.getCustomerId().equals(req.customerId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "账号与试算客户不一致，不可代他人客户试算");
        }
        BigDecimal volumeCm3 = req.lengthCm() == null || req.widthCm() == null || req.heightCm() == null
                ? BigDecimal.ZERO
                : req.lengthCm().multiply(req.widthCm()).multiply(req.heightCm());
        FeeFacts facts = FeeFacts.builder()
                .customerId(req.customerId())
                .warehouseId(req.warehouseId())
                .channelCode(req.channelCode())
                .businessDate(req.businessDate())
                .qty(req.qty())
                .boxQty(req.boxWeightsLb() == null ? 0 : req.boxWeightsLb().size())
                .boxWeightsLb(req.boxWeightsLb())
                .actualWeightKg(req.actualWeightKg())
                .totalVolumeCm3(volumeCm3)
                .build();
        FreightFacts freightFacts = FreightFacts.builder()
                .customerId(req.customerId())
                .warehouseId(req.warehouseId())
                .channelCode(req.channelCode())
                .businessDate(req.businessDate())
                .destinationZip(req.recipientZip())
                .destinationCountry(req.recipientCountry())
                .destinationState(req.recipientState())
                .addressType(req.addressType())
                .parcels(List.of(new FreightFacts.Parcel(req.actualWeightKg(), volumeCm3)))
                .insuredAmount(req.insuredAmount())
                .pieceQty(req.qty())
                .build();
        return ApiResponse.ok(trialService.trialOutbound(tenantId, facts, freightFacts));
    }
}
