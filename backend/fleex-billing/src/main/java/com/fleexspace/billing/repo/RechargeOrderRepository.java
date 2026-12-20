package com.fleexspace.billing.repo;

import com.fleexspace.billing.domain.RechargeOrder;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface RechargeOrderRepository extends JpaRepository<RechargeOrder, Long> {

    Optional<RechargeOrder> findByTenantIdAndId(Long tenantId, Long id);

    List<RechargeOrder> findByTenantIdAndCustomerIdOrderByIdAsc(Long tenantId, Long customerId);

    /** 充值幂等回查（深挖三轮）：同租户同客户同幂等键至多一单（部分唯一索引兜底）。 */
    Optional<RechargeOrder> findByTenantIdAndCustomerIdAndIdempotencyKey(
            Long tenantId, Long customerId, String idempotencyKey);

    List<RechargeOrder> findByTenantIdAndStatusOrderByIdAsc(Long tenantId, RechargeOrder.Status status);
}
