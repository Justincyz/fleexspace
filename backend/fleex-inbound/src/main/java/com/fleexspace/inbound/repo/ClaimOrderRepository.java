package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.ClaimOrder;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ClaimOrderRepository extends JpaRepository<ClaimOrder, Long> {

    Optional<ClaimOrder> findByTenantIdAndId(Long tenantId, Long id);

    List<ClaimOrder> findByTenantIdAndCustomerId(Long tenantId, Long customerId);

    List<ClaimOrder> findByTenantIdAndStatus(Long tenantId, ClaimOrder.Status status);

    /** 异常件队列汇集用（WMS 异常件处理后端包）：按仓 + 状态集取认领单。 */
    List<ClaimOrder> findByTenantIdAndWarehouseIdAndStatusIn(Long tenantId, Long warehouseId,
                                                             Collection<ClaimOrder.Status> statuses);
}
