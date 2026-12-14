package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.PutawayOrder;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface PutawayOrderRepository extends JpaRepository<PutawayOrder, Long> {

    Optional<PutawayOrder> findByTenantIdAndId(Long tenantId, Long id);

    List<PutawayOrder> findByTenantIdAndInboundOrderId(Long tenantId, Long inboundOrderId);

    // WMS 首页队列计数（WP-10 盘点 #5）
    /** 待上架计数：上架单无仓库字段，经入库单定界当前仓库。 */
    @org.springframework.data.jpa.repository.Query("select count(p) from PutawayOrder p, InboundOrder o"
            + " where o.id = p.inboundOrderId and p.tenantId = :tenantId"
            + " and o.warehouseId = :warehouseId and p.status in :statuses")
    long countPendingByWarehouse(@org.springframework.data.repository.query.Param("tenantId") Long tenantId,
            @org.springframework.data.repository.query.Param("warehouseId") Long warehouseId,
            @org.springframework.data.repository.query.Param("statuses")
            java.util.Collection<com.fleexspace.inbound.domain.PutawayOrder.Status> statuses);
}
