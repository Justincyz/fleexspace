package com.fleexspace.billing.freight.domain;

/**
 * 运费计费方式（物流费级三选一，规格 §7.4，补丁 P0001）：
 * 段总价 / 公式型 / 首续重。纯线性「单价 × 计费重 + 每票固定费」是公式型的特例，不另设方式。
 */
public enum FreightMethod {
    /** 分区 × 重量段 → 每票总价（段表 + 可选超段续重）。 */
    BAND_TOTAL,
    /** 基础运费 = max(基础费 + 计费重单价 × 计费重, 最低收费)。 */
    FORMULA,
    /** 基础运费 = 首重价 + 续重单价 × max(计费重 − 首重重量, 0)。 */
    FIRST_CONTINUED
}
