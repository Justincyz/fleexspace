package com.fleexspace.billing.repo;

import com.fleexspace.billing.domain.PricingPlan;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface PricingPlanRepository extends JpaRepository<PricingPlan, Long> {

    Optional<PricingPlan> findByTenantIdAndId(Long tenantId, Long id);

    boolean existsByTenantIdAndCode(Long tenantId, String code);

    List<PricingPlan> findByTenantId(Long tenantId);
    List<PricingPlan> findByTenantIdAndCustomerIdAndWarehouseIdAndType(Long tenantId, Long customerId, Long warehouseId, PricingPlan.Type type);
    List<PricingPlan> findByTenantIdAndStatus(Long tenantId, PricingPlan.Status status);

    /** 深挖十轮：单据状态机变更行锁串行化。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from PricingPlan e where e.tenantId = :tenantId and e.id = :id")
    Optional<PricingPlan> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId, @Param("id") Long id);
}
