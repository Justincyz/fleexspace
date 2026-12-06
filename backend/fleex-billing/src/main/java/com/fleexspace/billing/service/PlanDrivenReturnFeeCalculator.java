package com.fleexspace.billing.service;

import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.repo.ReturnLineRepository;
import com.fleexspace.inbound.service.InboundFeeCalculator;
import com.fleexspace.inbound.service.ReturnFeeCalculator;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/**
 * 退件费用的方案驱动实现（WP-07，经 WP-07 在 FeeDocumentService 引入的 ReturnFeeCalculator 接缝接入，
 * 替代 WP-04 的 ReturnFeeItemRegistry 内存注册表路径）：
 * 严格按方案计费项计费，方案没有的费用项一律不补记（TC-WP04-018）；
 * 条件费用（如二次换标费）必须有触发凭证（换标作业记录）才计——无凭证时事实层给 0/false，引擎自然不计（TC-WP07-013）。
 */
@Primary
@Component
public class PlanDrivenReturnFeeCalculator implements ReturnFeeCalculator {

    private final PricingPlanService planService;
    private final FeeCalculationService calculationService;
    private final BillingFactsFactory factsFactory;
    private final ReturnLineRepository returnLineRepository;

    public PlanDrivenReturnFeeCalculator(PricingPlanService planService,
                                         FeeCalculationService calculationService,
                                         BillingFactsFactory factsFactory,
                                         ReturnLineRepository returnLineRepository) {
        this.planService = planService;
        this.calculationService = calculationService;
        this.factsFactory = factsFactory;
        this.returnLineRepository = returnLineRepository;
    }

    @Override
    public List<InboundFeeCalculator.FeeLineDraft> calculate(ReturnOrder order) {
        var lines = returnLineRepository.findByTenantIdAndReturnOrderId(order.getTenantId(), order.getId());
        FeeFacts facts = factsFactory.forReturn(order.getTenantId(), order, lines);
        PricingPlanService.PlanResolution resolution = planService.resolvePlan(order.getTenantId(),
                order.getCustomerId(), order.getWarehouseId(), PricingPlan.Type.RECEIVABLE, facts.businessDate());
        if (resolution.kind() != PricingPlanService.ResolutionKind.FOUND) {
            return List.of();
        }
        return calculationService.calculate(order.getTenantId(), resolution.plan(), facts,
                        Set.of(FeeItem.Category.RETURN_OPERATION)).stream()
                .map(l -> new InboundFeeCalculator.FeeLineDraft(l.feeItemName(), l.qty(), l.unitPrice(),
                        l.amount(), l.feeItemId(), l.calcTrace()))
                .toList();
    }
}
