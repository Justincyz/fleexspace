package com.fleexspace.outbound.service;

import java.math.BigDecimal;
import java.util.List;

/**
 * 渠道覆盖数据源（WP-08 接缝，替换 WP-05 §9.6 的过渡口径）：
 * 提交校验只经此接口取「渠道 → 邮编段 + 重量上限 + 体积除数」，不再直查过渡表。
 * 默认实现读 ChannelCoverage 过渡表（fleex-outbound 自带）；装配了计费模块时，
 * 由 fleex-billing 的并集实现（@Primary）叠加真实物流费的分区行/段表派生段——
 * 过渡表数据保留兼容（存量种子/测试），真实分区表成为校验的权威来源之一。
 */
public interface ChannelCoverageSource {

    /** 覆盖段视图：邮编闭区间 + 该段计费重上限（kg，null = 不限）+ 体积重除数（kg 口径）。 */
    record Segment(String zipFrom, String zipTo, BigDecimal maxBillingWeightKg, int volumetricDivisor) {

        public boolean contains(String zip) {
            return zip != null && zipFrom != null && zipTo != null
                    && zip.compareTo(zipFrom) >= 0 && zip.compareTo(zipTo) <= 0;
        }
    }

    List<Segment> segments(Long tenantId, String channelCode);
}
