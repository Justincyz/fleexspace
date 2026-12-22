package com.fleexspace.integration.repo;

import com.fleexspace.integration.domain.OrderPoolEntry;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface OrderPoolEntryRepository extends JpaRepository<OrderPoolEntry, Long> {
    Optional<OrderPoolEntry> findByTenantIdAndId(Long tenantId, Long id);

    /** 放行/拒绝/取消行锁串行化（池放行事务边界重构，承接 §131 登记）：锁覆盖全程。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from OrderPoolEntry e where e.tenantId = :tenantId and e.id = :id")
    Optional<OrderPoolEntry> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId, @Param("id") Long id);
    Optional<OrderPoolEntry> findByTenantIdAndConnectionIdAndExternalOrderNo(
            Long tenantId, Long connectionId, String externalOrderNo);
    Optional<OrderPoolEntry> findByTenantIdAndCustomerIdAndBusinessIdentityKey(
            Long tenantId, Long customerId, String businessIdentityKey);
    List<OrderPoolEntry> findByTenantIdOrderByIdDesc(Long tenantId);
    List<OrderPoolEntry> findByTenantIdAndStatusOrderByIdDesc(Long tenantId, OrderPoolEntry.Status status);
    List<OrderPoolEntry> findByTenantIdAndStatusIn(Long tenantId, List<OrderPoolEntry.Status> statuses);
    Optional<OrderPoolEntry> findByTenantIdAndOutboundOrderId(Long tenantId, Long outboundOrderId);
    /** 延时规则到期未运行单（TC-WP10-012 到期应用面）。 */
    java.util.List<OrderPoolEntry> findByTenantIdAndStatusAndMatchedRuleIdIsNotNullAndRuleAppliedAtIsNullAndRuleDueAtLessThanEqual(
            Long tenantId, OrderPoolEntry.Status status, java.time.Instant dueBefore);
}
