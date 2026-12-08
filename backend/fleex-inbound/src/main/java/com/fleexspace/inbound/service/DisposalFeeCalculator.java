package com.fleexspace.inbound.service;

import com.fleexspace.inbound.domain.DefectiveDisposal;

import java.util.List;

/**
 * 次品弃置费用计算口径（D0010）：与 ReturnFeeCalculator 同形的接缝——装配了实现时，
 * 弃置费用单金额由实现（报价方案驱动，事实含 disposedQty）给出；未装配时
 * FeeDocumentService 生成无行 0 元单（行为与退件未装配回落的「无项即空单」一致）。
 * 红线不变：方案里没有的费用项一律不得补记；弃置费用项以 DISPOSED_QTY 计费变量
 * 与入库路径分开计价（价格表不同动作，D0010 决定 4）。
 */
public interface DisposalFeeCalculator {

    List<InboundFeeCalculator.FeeLineDraft> calculate(DefectiveDisposal disposal);
}
