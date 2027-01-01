package com.fleexspace.billing.freight.service;

import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.service.FeeCalculationService;
import com.fleexspace.billing.service.FeeFacts;
import com.fleexspace.billing.service.PricingPlanService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 费用试算（规格 §7.6）：与实扣**同源**——物流费走 FreightCalculationService、操作费走
 * FeeCalculationService，与出库完成实扣完全同一计算路径与口径，试算结果 = OMS 试算 = 实扣
 * （TC-WP08-027 锚点 6.5000 三方一致）。仓租只给预估说明（按当前库龄与方案仓租表粗算口径在 WP-07，
 * 逐日精确预估不在本包范围，试算页明示）。
 * 深挖八十七轮 D-176-02：方案已到期时明示方案编码与到期日、试算 0 元
 * （与实扣同口径），不回 500、不静默当无方案。
 */
@Service
public class BillingTrialService {

    public record TrialLine(String name, String kind, BigDecimal amount, String calcTrace) {
    }

    public record TrialResult(BigDecimal freightTotal, BigDecimal operationFeeTotal, BigDecimal total,
                              List<TrialLine> lines, List<String> warnings, String trace) {
    }

    private final PricingPlanService pricingPlanService;
    private final FreightCalculationService freightCalculationService;
    private final FeeCalculationService feeCalculationService;

    public BillingTrialService(PricingPlanService pricingPlanService,
                               FreightCalculationService freightCalculationService,
                               FeeCalculationService feeCalculationService) {
        this.pricingPlanService = pricingPlanService;
        this.freightCalculationService = freightCalculationService;
        this.feeCalculationService = feeCalculationService;
    }

    /**
     * 出库试算：facts 为操作费事实（FeeFacts，含渠道/件数等），freightFacts 为物流费事实。
     * 两侧用同一方案解析（客户+仓库+业务日）；无方案时按实扣同口径降级（0 元 + warnings 明示）。
     */
    @Transactional(readOnly = true)
    public TrialResult trialOutbound(Long tenantId, FeeFacts facts, FreightFacts freightFacts) {
        List<TrialLine> lines = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        StringBuilder trace = new StringBuilder();
        BigDecimal freightTotal = BigDecimal.ZERO;
        BigDecimal operationTotal = BigDecimal.ZERO;

        PricingPlanService.PlanResolution resolution = pricingPlanService.resolvePlan(tenantId,
                facts.customerId(), facts.warehouseId(), PricingPlan.Type.RECEIVABLE, facts.businessDate());
        if (resolution.kind() != PricingPlanService.ResolutionKind.FOUND) {
            warnings.add(noPlanWarning(resolution));
            return new TrialResult(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, lines, warnings,
                    "无生效方案，试算 0");
        }
        PricingPlan plan = resolution.plan();
        // 操作费（与实扣同一 FeeCalculationService 路径、同一分类口径）
        for (FeeCalculationService.CalculatedLine line : feeCalculationService.calculate(
                tenantId, plan, facts, Set.of(FeeItem.Category.OUTBOUND_OPERATION))) {
            lines.add(new TrialLine(line.feeItemName(), "OPERATION_FEE", line.amount(), line.calcTrace()));
            operationTotal = operationTotal.add(line.amount());
            trace.append(line.calcTrace()).append("；");
        }
        // 物流费（与实扣同一 FreightCalculationService 路径）
        FreightCalculationService.FreightResult freightResult =
                freightCalculationService.calculate(tenantId, plan, freightFacts);
        for (FreightCalculationService.CalcLine line : freightResult.lines()) {
            lines.add(new TrialLine(line.name(), line.kind().name(), line.amount(), line.calcTrace()));
        }
        freightTotal = freightResult.total();
        warnings.addAll(freightResult.warnings());
        trace.append(freightResult.trace());
        BigDecimal total = freightTotal.add(operationTotal).setScale(4, RoundingMode.HALF_UP);
        return new TrialResult(freightTotal, operationTotal, total, lines, warnings, trace.toString());
    }

    /**
     * 入库试算（§88 登记清扫）：只算 INBOUND_OPERATION 操作费（与上架实扣
     * 同一 FeeCalculationService 路径、同一分类口径，含逐箱 ELIGIBLE_BOX_QTY
     * 事实）；入库无尾程物流费，freightTotal 恒 0 明示。无方案同出库降级。
     */
    @Transactional(readOnly = true)
    public TrialResult trialInbound(Long tenantId, FeeFacts facts) {
        List<TrialLine> lines = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        StringBuilder trace = new StringBuilder();
        BigDecimal operationTotal = BigDecimal.ZERO;
        PricingPlanService.PlanResolution resolution = pricingPlanService.resolvePlan(tenantId,
                facts.customerId(), facts.warehouseId(), PricingPlan.Type.RECEIVABLE,
                facts.businessDate());
        if (resolution.kind() != PricingPlanService.ResolutionKind.FOUND) {
            warnings.add(noPlanWarning(resolution));
            return new TrialResult(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, lines,
                    warnings, "无生效方案，试算 0");
        }
        for (FeeCalculationService.CalculatedLine line : feeCalculationService.calculate(
                tenantId, resolution.plan(), facts,
                Set.of(FeeItem.Category.INBOUND_OPERATION))) {
            lines.add(new TrialLine(line.feeItemName(), "OPERATION_FEE", line.amount(),
                    line.calcTrace()));
            operationTotal = operationTotal.add(line.amount());
            trace.append(line.calcTrace()).append("；");
        }
        BigDecimal total = operationTotal.setScale(4, RoundingMode.HALF_UP);
        return new TrialResult(BigDecimal.ZERO, operationTotal, total, lines, warnings,
                trace.toString());
    }

    /** 无生效方案明示（深挖八十七轮 D-176-02）：已到期与从未配方案
     *  分开说清，试算均按实扣同口径降级 0 元，不回 500。 */
    private static String noPlanWarning(
            PricingPlanService.PlanResolution resolution) {
        if (resolution.kind() == PricingPlanService.ResolutionKind.EXPIRED
                && resolution.plan() != null) {
            PricingPlan expired = resolution.plan();
            return "报价方案「" + expired.getName() + "」（" + expired.getCode()
                    + "）已于 " + expired.getValidTo()
                    + " 到期，无生效报价方案，试算金额为 0"
                    + "（与实扣同口径：无生效方案不计费，请及时续签方案）";
        }
        return "未找到对应报价方案，试算金额为 0（与实扣同口径：无方案不计费）";
    }
}
