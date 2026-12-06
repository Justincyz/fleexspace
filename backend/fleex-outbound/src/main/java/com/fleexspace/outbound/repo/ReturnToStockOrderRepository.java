package com.fleexspace.outbound.repo;

import com.fleexspace.outbound.domain.ReturnToStockOrder;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ReturnToStockOrderRepository extends JpaRepository<ReturnToStockOrder, Long> {

    Optional<ReturnToStockOrder> findByTenantIdAndId(Long tenantId, Long id);

    Optional<ReturnToStockOrder> findByTenantIdAndInterceptionRequestId(Long tenantId, Long interceptionRequestId);

    List<ReturnToStockOrder> findByTenantIdAndOutboundOrderId(Long tenantId, Long outboundOrderId);
}
