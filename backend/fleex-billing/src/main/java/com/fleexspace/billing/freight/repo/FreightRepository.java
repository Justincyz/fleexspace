package com.fleexspace.billing.freight.repo;

import com.fleexspace.billing.freight.domain.Freight;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface FreightRepository extends JpaRepository<Freight, Long> {
    Optional<Freight> findByTenantIdAndId(Long tenantId, Long id);
    List<Freight> findByTenantIdAndChannelCode(Long tenantId, String channelCode);
    List<Freight> findByTenantIdOrderByIdAsc(Long tenantId);
}
