package com.fleexspace.outbound.service;

import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 出库费用占位实现（WP-05 阶段）：返回空行——费用单照常在出库完成时生成（结构与时点属本包），
 * 总额 0、状态 UNBILLED，与 WP-04 退件「无方案计费项即 0 元空单」的口径一致。
 * 严禁在此硬编码任何金额冒充计费完成：真实金额由 WP-07（操作费）/ WP-08（物流费）
 * 以方案驱动实现替换本类，生成时点与单据结构不变。
 */
@Component
public class PlaceholderOutboundFeeCalculator implements OutboundFeeCalculator {

    @Override
    public List<FeeLineDraft> calculate(FeeContext context) {
        return List.of();
    }
}
