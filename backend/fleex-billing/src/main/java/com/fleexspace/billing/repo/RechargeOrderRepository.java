package com.fleexspace.billing.repo;

import com.fleexspace.billing.domain.RechargeOrder;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface RechargeOrderRepository extends JpaRepository<RechargeOrder, Long> {

    Optional<RechargeOrder> findByTenantIdAndId(Long tenantId, Long id);

    List<RechargeOrder> findByTenantIdAndCustomerIdOrderByIdAsc(Long tenantId, Long customerId);

    List<RechargeOrder> findByTenantIdAndStatusOrderByIdAsc(Long tenantId, RechargeOrder.Status status);
}
