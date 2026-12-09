package com.fleexspace.inbound.service;

import com.fleexspace.inbound.domain.ExceptionParcel;

import java.util.List;

/**
 * 异常件处置费用计算口径（异常件处置数据驱动化包）：与 DisposalFeeCalculator 同形的接缝——
 * 装配了实现时，异常件处置费用单金额由实现（报价方案驱动）给出；未装配时
 * FeeDocumentService 生成无行 0 元单。事实按所选处置状态的计费动作标识
 * （DispositionState.billingAction）发出：事实处置量 = {billingAction: 异常件件数}，
 * 费用项以 DISPOSITION_QTY 计费变量按标识取量（D0010 同一机制，自定义状态经此接入计费）。
 * 红线不变：方案里没有的费用项一律不得补记；状态无计费标识时不调用本接缝（不生成费用单）。
 */
public interface ExceptionParcelFeeCalculator {

    List<InboundFeeCalculator.FeeLineDraft> calculate(ExceptionParcel parcel, String billingAction);
}
