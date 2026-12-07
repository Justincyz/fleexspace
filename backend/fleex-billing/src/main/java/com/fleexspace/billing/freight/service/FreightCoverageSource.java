package com.fleexspace.billing.freight.service;

import com.fleexspace.billing.freight.domain.Freight;
import com.fleexspace.billing.freight.domain.FreightBand;
import com.fleexspace.billing.freight.repo.FreightBandRepository;
import com.fleexspace.billing.freight.repo.FreightRepository;
import com.fleexspace.billing.freight.repo.FreightZoneRowRepository;
import com.fleexspace.outbound.service.ChannelCoverageSource;
import com.fleexspace.outbound.service.RepositoryChannelCoverageSource;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * 校验覆盖段的并集数据源（WP-08，替换 WP-05 §9.6 过渡数据源）：
 * 段 = ① WP-05 过渡表 ChannelCoverage（存量种子/兼容，委托默认实现）
 *   ∪ ② 真实物流费派生段——按渠道取全部物流费的分区行，每行一段：
 *      重量上限 = 该物流费段表最大结束重量换算 kg（段总价方式；公式/首续重无段上限 → 不限，
 *      超段续重配置时上限 = 续重封顶重量）；体积除数 = 物流费除数的 kg 等效值。
 * 真实分区自此进入提交校验：未配分区/邮编出界 → 提交落「分区称重校验」异常（与计费侧同源）。
 *
 * <p>P0005 三方式派生（校验段是区间模型，只能承接可区间化的行）：区间行照旧；
 * **数字前缀行**按 5 位邮编补 0/9 展开为区间（如前缀 900 → [90000, 90099]）；
 * **清单行**的 5 位数字值逐值成单点段。字母前缀（如英邮编 IV）与非 5 位清单值无法区间化，
 * 不派生段——这类目的地的提交校验暂仍以过渡表为准（计费侧匹配不受影响，见 README §15 未做项）。
 */
@Primary
@Component
public class FreightCoverageSource implements ChannelCoverageSource {

    private final RepositoryChannelCoverageSource legacySource;
    private final FreightRepository freightRepository;
    private final FreightZoneRowRepository zoneRowRepository;
    private final FreightBandRepository bandRepository;

    public FreightCoverageSource(RepositoryChannelCoverageSource legacySource,
                                 FreightRepository freightRepository,
                                 FreightZoneRowRepository zoneRowRepository,
                                 FreightBandRepository bandRepository) {
        this.legacySource = legacySource;
        this.freightRepository = freightRepository;
        this.zoneRowRepository = zoneRowRepository;
        this.bandRepository = bandRepository;
    }

    @Override
    public List<Segment> segments(Long tenantId, String channelCode) {
        List<Segment> segments = new ArrayList<>(legacySource.segments(tenantId, channelCode));
        for (Freight freight : freightRepository.findByTenantIdAndChannelCode(tenantId, channelCode)) {
            BigDecimal maxWeightKg = maxBillingWeightKg(tenantId, freight);
            int divisorKg = BillingWeights.divisorKgEquivalent(freight.getUnitSystem(), freight.getDivisor());
            for (var row : zoneRowRepository.findByTenantIdAndFreightIdOrderBySortOrderAsc(tenantId, freight.getId())) {
                switch (row.getMatchType()) {
                    case RANGE -> {
                        if (row.getZipFrom() != null && row.getZipTo() != null) {
                            segments.add(new Segment(row.getZipFrom(), row.getZipTo(), maxWeightKg, divisorKg));
                        }
                    }
                    case PREFIX -> {
                        String prefix = row.getZipFrom();
                        if (prefix != null && prefix.chars().allMatch(Character::isDigit)
                                && prefix.length() <= 5) {
                            String pad = "0".repeat(5 - prefix.length());
                            String pad9 = "9".repeat(5 - prefix.length());
                            segments.add(new Segment(prefix + pad, prefix + pad9, maxWeightKg, divisorKg));
                        }
                    }
                    case LIST -> row.listValues().stream()
                            .filter(v -> v.length() == 5 && v.chars().allMatch(Character::isDigit))
                            .forEach(v -> segments.add(new Segment(v, v, maxWeightKg, divisorKg)));
                }
            }
        }
        return segments;
    }

    /** 物流费的计费重上限（kg）：段总价取最大段界（有续重封顶取封顶）；其他方式不限。 */
    private BigDecimal maxBillingWeightKg(Long tenantId, Freight freight) {
        if (freight.getMethod() != com.fleexspace.billing.freight.domain.FreightMethod.BAND_TOTAL) {
            return null;
        }
        if (freight.getOverageMaxWeight() != null) {
            return toKg(freight.getOverageMaxWeight(), freight);
        }
        return bandRepository.findByTenantIdAndOwnerTypeAndOwnerId(
                        tenantId, FreightBand.OwnerType.FREIGHT, freight.getId()).stream()
                .map(FreightBand::getEndWeight)
                .max(BigDecimal::compareTo)
                .map(end -> toKg(end, freight))
                .orElse(null);
    }

    private BigDecimal toKg(BigDecimal weightInUnit, Freight freight) {
        return freight.getUnitSystem() == com.fleexspace.billing.freight.domain.WeightUnit.LB
                ? BillingWeights.lbToKg(weightInUnit) : weightInUnit;
    }
}
