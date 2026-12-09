package com.fleexspace.billing.service;

import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.inbound.domain.ExceptionParcel;
import com.fleexspace.inbound.service.ExceptionParcelFeeCalculator;
import com.fleexspace.inbound.service.InboundFeeCalculator;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/**
 * 异常件处置费用的方案驱动实现（异常件处置数据驱动化包，经 FeeDocumentService 的
 * ExceptionParcelFeeCalculator 接缝接入，与 PlanDrivenDisposalFeeCalculator 同形）：
 * 按异常件客户/仓库解析应收方案，事实只含所选处置状态计费标识对应的处置量，
 * 故只有以 DISPOSITION_QTY 为计费变量且 dispositionAction 与状态计费标识相同的
 * 费用项命中；处置类费用项归 RETURN_OPERATION 类目（与 D0010 处置计价同一类目）。
 * 方案未配对应费用项即 0 元空单，不补记。
 */
@Primary
@Component
public class PlanDrivenExceptionParcelFeeCalculator implements ExceptionParcelFeeCalculator {

    private final PricingPlanService planService;
    private final FeeCalculationService calculationService;
    private final BillingFactsFactory factsFactory;

    public PlanDrivenExceptionParcelFeeCalculator(PricingPlanService planService,
                                                  FeeCalculationService calculationService,
                                                  BillingFactsFactory factsFactory) {
        this.planService = planService;
        this.calculationService = calculationService;
        this.factsFactory = factsFactory;
    }

    @Override
    public List<InboundFeeCalculator.FeeLineDraft> calculate(ExceptionParcel parcel, String billingAction) {
        FeeFacts facts = factsFactory.forExceptionParcel(parcel.getTenantId(), parcel, billingAction);
        PricingPlanService.PlanResolution resolution = planService.resolvePlan(parcel.getTenantId(),
                parcel.getCustomerId(), parcel.getWarehouseId(), PricingPlan.Type.RECEIVABLE,
                facts.businessDate());
        if (resolution.kind() != PricingPlanService.ResolutionKind.FOUND) {
            return List.of();
        }
        return calculationService.calculate(parcel.getTenantId(), resolution.plan(), facts,
                        Set.of(FeeItem.Category.RETURN_OPERATION)).stream()
                .map(l -> new InboundFeeCalculator.FeeLineDraft(l.feeItemName(), l.qty(), l.unitPrice(),
                        l.amount(), l.feeItemId(), l.calcTrace()))
                .toList();
    }
}
