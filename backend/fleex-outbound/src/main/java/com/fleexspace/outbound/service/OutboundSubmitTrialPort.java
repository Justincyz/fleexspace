package com.fleexspace.outbound.service;

import com.fleexspace.outbound.domain.OutboundOrder;

import java.math.BigDecimal;
import java.util.List;

/**
 * 出库提交试算接缝（D0007 升级，WP-09）：提交环节须按试算金额校验可下单金额，
 * 试算能力属计费域（fleex-billing 的 BillingTrialService，与实扣同源），
 * 出库域只定义本接缝、经 ObjectProvider 可选装配——未装配计费域时（如出库模块
 * 独立测试上下文）提交回落 WP-05 过渡口径（仅可下单金额 &gt; 0 门槛），
 * 全量装配（fleex-app / 计费集成测试）下本接缝恒有实现，规格口径恒生效。
 */
public interface OutboundSubmitTrialPort {

    /**
     * 本单提交试算（订单币种口径）：parcels 尚未生成时以订单行合成包裹事实试算
     * （与实扣同一计算路径，BillingFactsFactory 口径）；无对应报价方案时
     * total = 0 且 warnings 明示——无方案本身不拦截提交（TC-WP06-005(b) 口径）。
     */
    TrialQuote trial(Long tenantId, OutboundOrder order, List<com.fleexspace.outbound.domain.OutboundLine> lines);

    record TrialQuote(BigDecimal total, List<String> warnings) {
    }
}
