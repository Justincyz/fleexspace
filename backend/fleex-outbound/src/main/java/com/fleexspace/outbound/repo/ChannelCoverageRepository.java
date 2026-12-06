package com.fleexspace.outbound.repo;

import com.fleexspace.outbound.domain.ChannelCoverage;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ChannelCoverageRepository extends JpaRepository<ChannelCoverage, Long> {

    List<ChannelCoverage> findByTenantIdAndChannelCode(Long tenantId, String channelCode);
}
