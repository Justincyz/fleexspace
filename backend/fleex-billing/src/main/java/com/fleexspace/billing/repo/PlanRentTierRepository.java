package com.fleexspace.billing.repo;

import com.fleexspace.billing.domain.PlanRentTier;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface PlanRentTierRepository extends JpaRepository<PlanRentTier, Long> {

    Optional<PlanRentTier> findByTenantIdAndId(Long tenantId, Long id);

    List<PlanRentTier> findByTenantId(Long tenantId);
    List<PlanRentTier> findByTenantIdAndRentTableId(Long tenantId, Long rentTableId);
}
