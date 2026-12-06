package com.fleexspace.billing.freight.service;

import com.fleexspace.billing.freight.domain.FreightBand;
import com.fleexspace.billing.freight.domain.WeightUnit;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Optional;

/**
 * 重量段命中（段总价方式）：段以结束重量为键，命中 = 第一段「结束重量 ≥ 落段重量」。
 *
 * <p>**段界表示敏感性（TC-WP08-015 / 黄金集 BAND-004·005）**：同一 0.454kg（= 1.0009lb）在
 * 整数段表（结束重量 1/2/3…lb）落 1lb 段、在含 oz 段表（1lb 段界 0.994–1）落 1–2lb 段——
 * 落段由段表自身的粒度决定。复刻规则：LB 制下先把计费重按段表粒度定标
 * （段表结束重量全为整数 → 定标到整数位；含小数段 → 定标到 3 位小数，HALF_UP），再命中；
 * KG 制直接命中（kg 为产品原生单位、无换算粒度问题）。
 * 段表任何变更后必须对临界重量回归（本类规则即回归锚点的引擎落点）。
 */
public final class BandMatcher {

    /** 命中结果：命中段 + 落段重量（定标后）+ 段下界（上一段结束重量，首段为 0）。 */
    public record Hit(FreightBand band, BigDecimal matchedWeight, BigDecimal bandStart) {
    }

    private BandMatcher() {
    }

    /** 段表粒度：LB 制且全部结束重量为整数 → 0；LB 制含小数段 → 3；KG 制 → -1（不定标）。 */
    static int tableScale(List<FreightBand> bands, WeightUnit unit) {
        if (unit != WeightUnit.LB) {
            return -1;
        }
        boolean allIntegral = bands.stream()
                .allMatch(b -> b.getEndWeight().stripTrailingZeros().scale() <= 0);
        return allIntegral ? 0 : 3;
    }

    /** 计费重按段表粒度定标（见类注释）。 */
    public static BigDecimal quantize(BigDecimal billingWeight, List<FreightBand> bands, WeightUnit unit) {
        int scale = tableScale(bands, unit);
        return scale < 0 ? billingWeight : billingWeight.setScale(scale, RoundingMode.HALF_UP);
    }

    /**
     * 命中判定：bands 须为同一分区、任意顺序（内部按结束重量升序）。
     * 计费重超过最大段时返回空（由调用方走超段续重或超段落点）。
     */
    public static Optional<Hit> match(List<FreightBand> bands, BigDecimal billingWeight, WeightUnit unit) {
        if (bands.isEmpty()) {
            return Optional.empty();
        }
        List<FreightBand> sorted = bands.stream()
                .sorted((a, b) -> a.getEndWeight().compareTo(b.getEndWeight()))
                .toList();
        BigDecimal w = quantize(billingWeight, sorted, unit);
        BigDecimal prevEnd = BigDecimal.ZERO;
        for (FreightBand band : sorted) {
            if (w.compareTo(band.getEndWeight()) <= 0) {
                return Optional.of(new Hit(band, w, prevEnd));
            }
            prevEnd = band.getEndWeight();
        }
        return Optional.empty();
    }
}
