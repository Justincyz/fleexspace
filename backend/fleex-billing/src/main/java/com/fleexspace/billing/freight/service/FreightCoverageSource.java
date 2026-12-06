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
            zoneRowRepository.findByTenantIdAndFreightIdOrderBySortOrderAsc(tenantId, freight.getId()).stream()
                    .filter(r -> r.getZipFrom() != null && r.getZipTo() != null)
                    .forEach(r -> segments.add(new Segment(r.getZipFrom(), r.getZipTo(), maxWeightKg, divisorKg)));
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
