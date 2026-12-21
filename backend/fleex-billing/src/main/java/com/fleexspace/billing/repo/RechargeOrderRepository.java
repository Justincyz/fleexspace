package com.fleexspace.billing.repo;

import com.fleexspace.billing.domain.RechargeOrder;
import org.springframework.data.jpa.repository.JpaRepository;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;


import java.util.List;
import java.util.Optional;

public interface RechargeOrderRepository extends JpaRepository<RechargeOrder, Long> {

    Optional<RechargeOrder> findByTenantIdAndId(Long tenantId, Long id);

    /** 资金动作行锁（深挖六轮）：审核/驳回/修正先锁单再查状态，防并发双审核重复入账。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from RechargeOrder o where o.tenantId = :tenantId and o.id = :id")
    Optional<RechargeOrder> findByTenantIdAndIdForUpdate(@Param("tenantId") Long tenantId, @Param("id") Long id);

    List<RechargeOrder> findByTenantIdAndCustomerIdOrderByIdAsc(Long tenantId, Long customerId);

    /** 充值幂等回查（深挖三轮）：同租户同客户同幂等键至多一单（部分唯一索引兜底）。 */
    Optional<RechargeOrder> findByTenantIdAndCustomerIdAndIdempotencyKey(
            Long tenantId, Long customerId, String idempotencyKey);

    List<RechargeOrder> findByTenantIdAndStatusOrderByIdAsc(Long tenantId, RechargeOrder.Status status);
}
