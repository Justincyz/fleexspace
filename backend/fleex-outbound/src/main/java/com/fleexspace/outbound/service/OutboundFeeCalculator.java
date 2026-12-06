package com.fleexspace.outbound.service;

import com.fleexspace.outbound.domain.OutboundLine;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.domain.OutboundParcel;

import java.math.BigDecimal;
import java.util.List;

/**
 * 出库费用计算接缝（与 WP-04 InboundFeeCalculator 同构）：WP-05 只负责费用单的
 * 生成时点（出库完成）与单据结构，金额由实现类提供——操作费属 WP-07、物流费属 WP-08。
 * 输入上下文携带计费所需的全部事实：计费重、包裹清单（基础运费按包裹逐个计，规格 §5.2）、
 * 称重实重、渠道与目的地，供 WP-07/WP-08 实现时直接取用，不再回查单据拼凑。
 */
public interface OutboundFeeCalculator {

    record FeeContext(OutboundOrder order, List<OutboundLine> lines, List<OutboundParcel> parcels,
                      BigDecimal billingWeightKg) {
    }

    record FeeLineDraft(String feeItemName, int qty, BigDecimal unitPrice, BigDecimal amount,
                        Long feeItemId, String calcTrace) {

        /** 兼容 WP-05 既有调用点（无留痕草稿）。 */
        public FeeLineDraft(String feeItemName, int qty, BigDecimal unitPrice, BigDecimal amount) {
            this(feeItemName, qty, unitPrice, amount, null, null);
        }
    }

    List<FeeLineDraft> calculate(FeeContext context);
}
