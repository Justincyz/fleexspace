package com.fleexspace.inbound.service;

import com.fleexspace.inbound.domain.InboundOrder;

import java.math.BigDecimal;
import java.util.List;

/**
 * 入库费用计算口径（策略接口）：WP-04 只负责费用单的生成时点与结构，金额计算由实现类提供；
 * WP-07 计费引擎落地后以真实方案计算实现替换本接口实现，生成时点与单据结构不变。
 */
public interface InboundFeeCalculator {

    /** 计费数量基数（产品 × 件数）：主单按实收件数，补收单按补收件数。 */
    record QtyBasis(Long productId, int qty, boolean supplementary) {
        public QtyBasis(Long productId, int qty) {
            this(productId, qty, false);
        }
    }

    record FeeLineDraft(String feeItemName, int qty, BigDecimal unitPrice, BigDecimal amount,
                        Long feeItemId, String calcTrace) {

        /** 兼容 WP-04/WP-05 既有调用点（无留痕草稿）。 */
        public FeeLineDraft(String feeItemName, int qty, BigDecimal unitPrice, BigDecimal amount) {
            this(feeItemName, qty, unitPrice, amount, null, null);
        }
    }

    List<FeeLineDraft> calculate(InboundOrder order, List<QtyBasis> basis);
}
