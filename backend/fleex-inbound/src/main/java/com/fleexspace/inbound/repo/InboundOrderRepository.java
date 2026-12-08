package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.InboundOrder;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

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

    /**
     * OMP 入库单列表（租户维度监管）：status / customerId / warehouseId 均为可选筛选
     * （null = 不过滤），按 id 降序（最新在前）服务端分页。
     */
    @Query("select o from InboundOrder o where o.tenantId = :tenantId"
            + " and (:status is null or o.status = :status)"
            + " and (:customerId is null or o.customerId = :customerId)"
            + " and (:warehouseId is null or o.warehouseId = :warehouseId)"
            + " order by o.id desc")
    Page<InboundOrder> pageForTenant(@Param("tenantId") Long tenantId,
                                     @Param("status") InboundOrder.Status status,
                                     @Param("customerId") Long customerId,
                                     @Param("warehouseId") Long warehouseId,
                                     Pageable pageable);

    /** 预警超时扫描（P0009）：指定状态集内、最近状态时间（updatedAt）早于 cutoff 的单据。 */
    List<InboundOrder> findByTenantIdAndStatusInAndUpdatedAtBefore(
            Long tenantId, java.util.Collection<InboundOrder.Status> statuses, java.time.Instant cutoff);
}
