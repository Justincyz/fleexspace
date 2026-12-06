package com.fleexspace.billing.repo;

import com.fleexspace.billing.domain.PlanFeeItem;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface PlanFeeItemRepository extends JpaRepository<PlanFeeItem, Long> {

    Optional<PlanFeeItem> findByTenantIdAndId(Long tenantId, Long id);

    List<PlanFeeItem> findByTenantId(Long tenantId);
    List<PlanFeeItem> findByTenantIdAndPlanId(Long tenantId, Long planId);
    Optional<PlanFeeItem> findByTenantIdAndPlanIdAndFeeItemId(Long tenantId, Long planId, Long feeItemId);
}
