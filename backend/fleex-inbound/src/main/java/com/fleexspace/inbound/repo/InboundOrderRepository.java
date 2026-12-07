package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.InboundOrder;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface InboundOrderRepository extends JpaRepository<InboundOrder, Long> {

    Optional<InboundOrder> findByTenantIdAndId(Long tenantId, Long id);

    Optional<InboundOrder> findByTenantIdAndDocNo(Long tenantId, String docNo);

    List<InboundOrder> findByTenantIdAndWarehouseIdAndTrackingNo(Long tenantId, Long warehouseId, String trackingNo);

    List<InboundOrder> findByTenantIdAndWarehouseIdOrderByIdDesc(Long tenantId, Long warehouseId);

    List<InboundOrder> findByTenantIdAndWarehouseIdAndStatusOrderByIdDesc(Long tenantId, Long warehouseId,
                                                                           InboundOrder.Status status);

    List<InboundOrder> findByTenantIdAndWarehouseIdAndStatusIn(Long tenantId, Long warehouseId,
                                                                Collection<InboundOrder.Status> statuses);

    List<InboundOrder> findByTenantIdAndCustomerIdAndWarehouseIdAndStatusIn(
            Long tenantId, Long customerId, Long warehouseId, Collection<InboundOrder.Status> statuses);
}
