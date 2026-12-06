package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.ClaimOrder;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ClaimOrderRepository extends JpaRepository<ClaimOrder, Long> {

    Optional<ClaimOrder> findByTenantIdAndId(Long tenantId, Long id);

    List<ClaimOrder> findByTenantIdAndCustomerId(Long tenantId, Long customerId);

    List<ClaimOrder> findByTenantIdAndStatus(Long tenantId, ClaimOrder.Status status);
}
