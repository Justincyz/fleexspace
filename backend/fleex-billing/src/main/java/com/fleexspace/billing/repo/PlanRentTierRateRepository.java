package com.fleexspace.billing.repo;

import com.fleexspace.billing.domain.PlanRentTierRate;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface PlanRentTierRateRepository extends JpaRepository<PlanRentTierRate, Long> {

    Optional<PlanRentTierRate> findByTenantIdAndId(Long tenantId, Long id);

    List<PlanRentTierRate> findByTenantId(Long tenantId);
    List<PlanRentTierRate> findByTenantIdAndTierId(Long tenantId, Long tierId);
    Optional<PlanRentTierRate> findByTenantIdAndTierIdAndMonth(Long tenantId, Long tierId, int month);
}
