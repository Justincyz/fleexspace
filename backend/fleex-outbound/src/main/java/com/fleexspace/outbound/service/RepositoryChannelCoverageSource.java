package com.fleexspace.outbound.service;

import com.fleexspace.outbound.repo.ChannelCoverageRepository;
import org.springframework.stereotype.Component;

import java.util.List;

/** 默认覆盖数据源：读 WP-05 的 ChannelCoverage 过渡表（计费模块的并集实现会以 @Primary 覆盖本实现）。 */
@Component
public class RepositoryChannelCoverageSource implements ChannelCoverageSource {

    private final ChannelCoverageRepository coverageRepository;

    public RepositoryChannelCoverageSource(ChannelCoverageRepository coverageRepository) {
        this.coverageRepository = coverageRepository;
    }

    @Override
    public List<Segment> segments(Long tenantId, String channelCode) {
        return coverageRepository.findByTenantIdAndChannelCode(tenantId, channelCode).stream()
                .map(c -> new Segment(c.getZipFrom(), c.getZipTo(),
                        c.getMaxBillingWeightKg(), c.getVolumetricDivisor()))
                .toList();
    }
}
