package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.ReturnOrder;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ReturnOrderRepository extends JpaRepository<ReturnOrder, Long> {

    Optional<ReturnOrder> findByTenantIdAndId(Long tenantId, Long id);

    List<ReturnOrder> findByTenantIdAndWarehouseIdAndTrackingNo(Long tenantId, Long warehouseId, String trackingNo);
}
