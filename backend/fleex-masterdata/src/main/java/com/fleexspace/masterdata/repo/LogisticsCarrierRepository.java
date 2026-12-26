package com.fleexspace.masterdata.repo;

import com.fleexspace.masterdata.domain.LogisticsCarrier;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface LogisticsCarrierRepository extends JpaRepository<LogisticsCarrier, Long> {
    List<LogisticsCarrier> findByTenantIdOrderByIdAsc(Long tenantId);
    Optional<LogisticsCarrier> findByTenantIdAndId(Long tenantId, Long id);
    Optional<LogisticsCarrier> findByTenantIdAndCode(Long tenantId, String code);
    boolean existsByTenantIdAndCode(Long tenantId, String code);
}
