package com.fleexspace.billing.repo;

import com.fleexspace.billing.domain.PricingPlan;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface PricingPlanRepository extends JpaRepository<PricingPlan, Long> {

    Optional<PricingPlan> findByTenantIdAndId(Long tenantId, Long id);

    boolean existsByTenantIdAndCode(Long tenantId, String code);

    List<PricingPlan> findByTenantId(Long tenantId);
    List<PricingPlan> findByTenantIdAndCustomerIdAndWarehouseIdAndType(Long tenantId, Long customerId, Long warehouseId, PricingPlan.Type type);
    List<PricingPlan> findByTenantIdAndStatus(Long tenantId, PricingPlan.Status status);
}
