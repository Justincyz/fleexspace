package com.fleexspace.billing.freight.repo;

import com.fleexspace.billing.freight.domain.PlanFreight;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PlanFreightRepository extends JpaRepository<PlanFreight, Long> {
    List<PlanFreight> findByTenantIdAndPlanId(Long tenantId, Long planId);
    List<PlanFreight> findByTenantIdAndFreightId(Long tenantId, Long freightId);
    void deleteByTenantIdAndPlanIdAndFreightId(Long tenantId, Long planId, Long freightId);
}
