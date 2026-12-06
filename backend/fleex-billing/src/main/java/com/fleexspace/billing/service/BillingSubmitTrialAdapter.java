package com.fleexspace.billing.service;

import com.fleexspace.billing.freight.service.BillingTrialService;
import com.fleexspace.outbound.domain.OutboundLine;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.service.OutboundFeeCalculator;
import com.fleexspace.outbound.service.OutboundSubmitTrialPort;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 出库提交试算接缝实现（D0007 升级，WP-09）：以提交时点的订单/行组装计费事实
 * （包裹未生成——运费事实走 BillingFactsFactory 的行推导合成口径），
 * 交 BillingTrialService 与实扣同源试算。提交校验只取总额与警告，
 * 试算明细口径与 OMS 费用试算页完全一致（同一服务）。
 */
@Component
public class BillingSubmitTrialAdapter implements OutboundSubmitTrialPort {

    private final BillingTrialService trialService;
    private final BillingFactsFactory factsFactory;

    public BillingSubmitTrialAdapter(BillingTrialService trialService, BillingFactsFactory factsFactory) {
        this.trialService = trialService;
        this.factsFactory = factsFactory;
    }

    @Override
    public TrialQuote trial(Long tenantId, OutboundOrder order, List<OutboundLine> lines) {
        var context = new OutboundFeeCalculator.FeeContext(order, lines, List.of(), order.getBillingWeightKg());
        var result = trialService.trialOutbound(tenantId,
                factsFactory.forOutbound(tenantId, context),
                factsFactory.freightFactsForOutbound(tenantId, context));
        return new TrialQuote(result.total(), result.warnings());
    }
}
