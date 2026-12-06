package com.fleexspace.billing.service;

import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.service.InboundFeeCalculator;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/**
 * 入库费用计算的方案驱动实现（WP-07，替换 PlaceholderInboundFeeCalculator）：
 * 按上架完成日（仓库时区）解析客户在该仓的生效应收方案，命中则按方案费用项实算；
 * 无方案 / 方案已过期 → 空行（费用单照常生成、金额 0——规格 §7.2「未配报价时金额 0」口径不变）。
 * 生成时点与单据结构仍由 WP-04 的 FeeDocumentService 负责，本类只提供金额。
 */
@Primary
@Component
public class PlanDrivenInboundFeeCalculator implements InboundFeeCalculator {

    private final PricingPlanService planService;
    private final FeeCalculationService calculationService;
    private final BillingFactsFactory factsFactory;

    public PlanDrivenInboundFeeCalculator(PricingPlanService planService,
                                          FeeCalculationService calculationService,
                                          BillingFactsFactory factsFactory) {
        this.planService = planService;
        this.calculationService = calculationService;
        this.factsFactory = factsFactory;
    }

    @Override
    public List<FeeLineDraft> calculate(InboundOrder order, List<QtyBasis> basis) {
        FeeFacts facts = factsFactory.forInbound(order.getTenantId(), order, basis);
        PricingPlanService.PlanResolution resolution = planService.resolvePlan(order.getTenantId(),
                order.getCustomerId(), order.getWarehouseId(), PricingPlan.Type.RECEIVABLE, facts.businessDate());
        if (resolution.kind() != PricingPlanService.ResolutionKind.FOUND) {
            return List.of();
        }
        return calculationService.calculate(order.getTenantId(), resolution.plan(), facts,
                        Set.of(FeeItem.Category.INBOUND_OPERATION)).stream()
                .map(l -> new FeeLineDraft(l.feeItemName(), l.qty(), l.unitPrice(), l.amount(),
                        l.feeItemId(), l.calcTrace()))
                .toList();
    }
}
