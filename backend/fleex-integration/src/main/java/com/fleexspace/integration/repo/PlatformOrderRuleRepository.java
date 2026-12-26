package com.fleexspace.integration.repo;

import com.fleexspace.integration.domain.PlatformOrderRule;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface PlatformOrderRuleRepository extends JpaRepository<PlatformOrderRule, Long> {
    List<PlatformOrderRule> findByTenantIdAndCustomerIdOrderByPriorityAscIdAsc(
            Long tenantId, Long customerId);

    Optional<PlatformOrderRule> findByTenantIdAndId(Long tenantId, Long id);

    /** 深挖二十九轮：到期应用事务内锁规则行重读 enabled/发货仓，与停用/删除串行化。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from PlatformOrderRule e where e.tenantId = :tenantId and e.id = :id")
    Optional<PlatformOrderRule> findByTenantIdAndIdLocked(
            @Param("tenantId") Long tenantId, @Param("id") Long id);
}
