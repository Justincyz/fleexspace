package com.fleexspace.outbound.repo;

import com.fleexspace.outbound.domain.OutboundOrder;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface OutboundOrderRepository extends JpaRepository<OutboundOrder, Long> {

    Optional<OutboundOrder> findByTenantIdAndId(Long tenantId, Long id);

    List<OutboundOrder> findByTenantIdAndCustomerId(Long tenantId, Long customerId);

    /** 规则波次候选：本仓 WMS 待处理订单（截单硬排除在服务层按状态位再筛）。 */
    List<OutboundOrder> findByTenantIdAndWarehouseIdAndWmsStatus(Long tenantId, Long warehouseId,
                                                                 OutboundOrder.WmsStatus wmsStatus);

    List<OutboundOrder> findByTenantIdAndWaveId(Long tenantId, Long waveId);
}
