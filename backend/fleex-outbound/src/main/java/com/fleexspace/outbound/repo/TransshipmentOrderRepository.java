package com.fleexspace.outbound.repo;

import com.fleexspace.outbound.domain.TransshipmentOrder;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface TransshipmentOrderRepository extends JpaRepository<TransshipmentOrder, Long> {

    Optional<TransshipmentOrder> findByTenantIdAndId(Long tenantId, Long id);

    // REST 列表（转运单 REST 端点补齐包）：OMS 客户维度 / WMS 仓库维度，status 可选筛选
    List<TransshipmentOrder> findByTenantIdAndCustomerId(Long tenantId, Long customerId);

    List<TransshipmentOrder> findByTenantIdAndCustomerIdAndStatus(Long tenantId, Long customerId,
                                                                  TransshipmentOrder.Status status);

    List<TransshipmentOrder> findByTenantIdAndWarehouseId(Long tenantId, Long warehouseId);

    List<TransshipmentOrder> findByTenantIdAndWarehouseIdAndStatus(Long tenantId, Long warehouseId,
                                                                   TransshipmentOrder.Status status);

    /** 预警超时扫描（P0009）：指定状态集内、最近状态时间（updatedAt）早于 cutoff 的单据。 */
    List<TransshipmentOrder> findByTenantIdAndStatusInAndUpdatedAtBefore(
            Long tenantId, java.util.Collection<TransshipmentOrder.Status> statuses, java.time.Instant cutoff);
}
