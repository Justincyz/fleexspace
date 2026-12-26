package com.fleexspace.masterdata.repo;

import com.fleexspace.masterdata.domain.LogisticsChannel;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface LogisticsChannelRepository extends JpaRepository<LogisticsChannel, Long> {
    List<LogisticsChannel> findByTenantIdOrderByIdAsc(Long tenantId);
    List<LogisticsChannel> findByTenantIdAndEnabledTrueOrderByIdAsc(Long tenantId);
    Optional<LogisticsChannel> findByTenantIdAndId(Long tenantId, Long id);
    boolean existsByTenantIdAndCode(Long tenantId, String code);
}
