package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.PutawayOrder;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface PutawayOrderRepository extends JpaRepository<PutawayOrder, Long> {

    Optional<PutawayOrder> findByTenantIdAndId(Long tenantId, Long id);

    List<PutawayOrder> findByTenantIdAndInboundOrderId(Long tenantId, Long inboundOrderId);
}
