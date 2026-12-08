package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.InboundDiscrepancy;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface InboundDiscrepancyRepository extends JpaRepository<InboundDiscrepancy, Long> {

    Optional<InboundDiscrepancy> findByTenantIdAndId(Long tenantId, Long id);

    List<InboundDiscrepancy> findByTenantIdAndInboundOrderId(Long tenantId, Long inboundOrderId);

    List<InboundDiscrepancy> findByTenantIdAndCustomerId(Long tenantId, Long customerId);

    List<InboundDiscrepancy> findByTenantIdAndCustomerIdAndTypeAndStatusIn(
            Long tenantId, Long customerId, InboundDiscrepancy.Type type,
            Collection<InboundDiscrepancy.Status> statuses);

    /** 异常件队列汇集用（WMS 异常件处理后端包）：按仓 + 状态集取差异记录。 */
    List<InboundDiscrepancy> findByTenantIdAndWarehouseIdAndStatusIn(
            Long tenantId, Long warehouseId, Collection<InboundDiscrepancy.Status> statuses);
}
