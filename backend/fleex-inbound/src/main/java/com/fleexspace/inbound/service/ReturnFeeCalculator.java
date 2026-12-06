package com.fleexspace.inbound.service;

import com.fleexspace.inbound.domain.ReturnOrder;

import java.util.List;

/**
 * 退件费用计算口径（WP-07 引入的接缝，替代 WP-04 的 ReturnFeeItemRegistry 内存注册表路径）：
 * 装配了实现时，退件费用单金额由实现（报价方案驱动）给出；未装配时 FeeDocumentService
 * 回落到注册表口径（无项即 0 元空单，行为不变）。
 * 红线不变：方案里没有的费用项一律不得补记（TC-WP04-018）；条件费用必须有触发凭证才计（TC-WP07-013）。
 */
public interface ReturnFeeCalculator {

    List<InboundFeeCalculator.FeeLineDraft> calculate(ReturnOrder order);
}
