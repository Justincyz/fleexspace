package com.fleexspace.billing.service;

import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.freight.service.FreightCalculationService;
import com.fleexspace.billing.freight.service.FreightFacts;
import com.fleexspace.outbound.service.OutboundFeeCalculator;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 出库费用方案驱动实现（WP-07 操作费 + WP-08 物流费）：出库完成时按生效应收方案实算——
 * 先操作费（FeeCalculationService），再叠加物流费引擎产出（基础运费/附加费/燃油/税费，
 * feeItemId 为空、名称取物流费/附加费名，与费用单行同构）；
 * 无方案 / 已过期 → 空行 0 元单（时点与结构属 WP-05，不变）。
 * 物流费状态非 OK（未挂载/未分区/超段）时不落物流费行；深挖二十三轮起
 * UNZONED/OVERWEIGHT 由 BillingFeeDocumentEnricher 生成侧门控兜底（费用单
 * 保持未计费 + FREIGHT_UNPRICED 预警），NO_FREIGHT 为正常不计。
 */
@Primary
@Component
public class PlanDrivenOutboundFeeCalculator implements OutboundFeeCalculator {

    private final PricingPlanService planService;
    private final FeeCalculationService calculationService;
    private final BillingFactsFactory factsFactory;
    private final FreightCalculationService freightCalculationService;

    public PlanDrivenOutboundFeeCalculator(PricingPlanService planService,
                                           FeeCalculationService calculationService,
                                           BillingFactsFactory factsFactory,
                                           FreightCalculationService freightCalculationService) {
        this.planService = planService;
        this.calculationService = calculationService;
        this.factsFactory = factsFactory;
        this.freightCalculationService = freightCalculationService;
    }

    @Override
    public List<FeeLineDraft> calculate(FeeContext context) {
        var order = context.order();
        FeeFacts facts = factsFactory.forOutbound(order.getTenantId(), context);
        PricingPlanService.PlanResolution resolution = planService.resolvePlan(order.getTenantId(),
                order.getCustomerId(), order.getWarehouseId(), PricingPlan.Type.RECEIVABLE, facts.businessDate());
        if (resolution.kind() != PricingPlanService.ResolutionKind.FOUND) {
            return List.of();
        }
        List<FeeLineDraft> lines = new ArrayList<>(calculationService.calculate(order.getTenantId(),
                        resolution.plan(), facts, Set.of(FeeItem.Category.OUTBOUND_OPERATION)).stream()
                .map(l -> new FeeLineDraft(l.feeItemName(), l.qty(), l.unitPrice(), l.amount(),
                        l.feeItemId(), l.calcTrace()))
                .toList());
        FreightFacts freightFacts = factsFactory.freightFactsForOutbound(order.getTenantId(), context);
        FreightCalculationService.FreightResult freight = freightCalculationService.calculate(
                order.getTenantId(), resolution.plan(), freightFacts);
        if (freight.status() == FreightCalculationService.Status.OK) {
            freight.lines().forEach(l -> lines.add(new FeeLineDraft(l.name(), l.qty(), l.unitPrice(),
                    l.amount(), null, l.calcTrace())));
        }
        return lines;
    }
}
