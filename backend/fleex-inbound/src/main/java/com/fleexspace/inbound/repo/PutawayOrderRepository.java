package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.domain.PutawayOrder;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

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

    /**
     * WMS 按仓上架单列表（契约 WMS v1.0.28）：上架单无仓库字段，经入库单
     * 定界当前仓库（与 countPendingByWarehouse 同口径）；status 可选筛选
     * （null = 不过滤），id 降序。
     */
    @Query("select p from PutawayOrder p, InboundOrder o"
            + " where o.id = p.inboundOrderId and p.tenantId = :tenantId"
            + " and o.tenantId = :tenantId and o.warehouseId = :warehouseId"
            + " and (:status is null or p.status = :status)"
            + " order by p.id desc")
    List<PutawayOrder> listByWarehouse(@Param("tenantId") Long tenantId,
                                       @Param("warehouseId") Long warehouseId,
                                       @Param("status") PutawayOrder.Status status);

    /**
     * 深挖五十八轮（§176 登记接续）：PDA 待上架任务分页下推——经入库单定界
     * 本仓（入库单已收货/上架中、上架单未完成，同 nextTasks 原口径），
     * 按上架单创建时间升序限量取最老一批，不再逐入库单 N+1 全量派生。
     */
    @Query("select p from PutawayOrder p, InboundOrder o"
            + " where o.id = p.inboundOrderId and p.tenantId = :tenantId"
            + " and o.tenantId = :tenantId and o.warehouseId = :warehouseId"
            + " and o.status in :inboundStatuses and p.status in :putawayStatuses"
            + " order by p.createdAt asc, p.id asc")
    List<PutawayOrder> findPendingByWarehouseOldestFirst(
            @Param("tenantId") Long tenantId,
            @Param("warehouseId") Long warehouseId,
            @Param("inboundStatuses") java.util.Collection<InboundOrder.Status> inboundStatuses,
            @Param("putawayStatuses") java.util.Collection<PutawayOrder.Status> putawayStatuses,
            org.springframework.data.domain.Pageable pageable);

    /** 深挖十轮：单据状态机变更一律经悲观行锁取单串行化（查状态→改状态→落账同临界区）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from PutawayOrder e where e.tenantId = :tenantId and e.id = :id")
    Optional<PutawayOrder> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId, @Param("id") Long id);
}
