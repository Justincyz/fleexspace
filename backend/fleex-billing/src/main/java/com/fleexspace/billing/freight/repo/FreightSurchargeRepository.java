package com.fleexspace.billing.freight.repo;

import com.fleexspace.billing.freight.domain.FreightSurcharge;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface FreightSurchargeRepository extends JpaRepository<FreightSurcharge, Long> {
    Optional<FreightSurcharge> findByTenantIdAndId(Long tenantId, Long id);
    List<FreightSurcharge> findByTenantIdAndFreightIdOrderBySortOrderAsc(Long tenantId, Long freightId);
}
