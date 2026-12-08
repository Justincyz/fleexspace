package com.fleexspace.billing.service;

import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.inbound.domain.DefectiveDisposal;
import com.fleexspace.inbound.service.DisposalFeeCalculator;
import com.fleexspace.inbound.service.InboundFeeCalculator;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/**
 * 次品弃置费用的方案驱动实现（D0010，经 FeeDocumentService 的 DisposalFeeCalculator 接缝接入，
 * 与 PlanDrivenReturnFeeCalculator 同形）：按弃置单客户/仓库解析应收方案，
 * 事实只含弃置件数（disposedQty），故只有以 DISPOSED_QTY 为计费变量的费用项命中——
 * 弃置路径与入库路径在价格表是两个动作（D0010 决定 4）；方案未配弃置费用项即 0 元空单，不补记。
 */
@Primary
@Component
public class PlanDrivenDisposalFeeCalculator implements DisposalFeeCalculator {

    private final PricingPlanService planService;
    private final FeeCalculationService calculationService;
    private final BillingFactsFactory factsFactory;

    public PlanDrivenDisposalFeeCalculator(PricingPlanService planService,
                                           FeeCalculationService calculationService,
                                           BillingFactsFactory factsFactory) {
        this.planService = planService;
        this.calculationService = calculationService;
        this.factsFactory = factsFactory;
    }

    @Override
    public List<InboundFeeCalculator.FeeLineDraft> calculate(DefectiveDisposal disposal) {
        FeeFacts facts = factsFactory.forDefectiveDisposal(disposal.getTenantId(), disposal);
        PricingPlanService.PlanResolution resolution = planService.resolvePlan(disposal.getTenantId(),
                disposal.getCustomerId(), disposal.getWarehouseId(), PricingPlan.Type.RECEIVABLE,
                facts.businessDate());
        if (resolution.kind() != PricingPlanService.ResolutionKind.FOUND) {
            return List.of();
        }
        return calculationService.calculate(disposal.getTenantId(), resolution.plan(), facts,
                        Set.of(FeeItem.Category.RETURN_OPERATION)).stream()
                .map(l -> new InboundFeeCalculator.FeeLineDraft(l.feeItemName(), l.qty(), l.unitPrice(),
                        l.amount(), l.feeItemId(), l.calcTrace()))
                .toList();
    }
}
