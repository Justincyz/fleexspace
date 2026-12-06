package com.fleexspace.billing.repo;

import com.fleexspace.billing.domain.PlanRentTable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface PlanRentTableRepository extends JpaRepository<PlanRentTable, Long> {

    Optional<PlanRentTable> findByTenantIdAndId(Long tenantId, Long id);

    List<PlanRentTable> findByTenantId(Long tenantId);
    List<PlanRentTable> findByTenantIdAndPlanId(Long tenantId, Long planId);
    Optional<PlanRentTable> findByTenantIdAndPlanIdAndInventoryType(Long tenantId, Long planId,
                                                                    PlanRentTable.InventoryType inventoryType);
}
