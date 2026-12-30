package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.InboundOrder;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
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

    /**
     * 深挖五十八轮（§176 登记接续）：PDA 任务队列分页下推——按创建时间升序
     * 限量取最老一批（Pageable size=cap），积压再大也不全量加载。
     */
    List<InboundOrder> findByTenantIdAndWarehouseIdAndStatusInOrderByCreatedAtAscIdAsc(
            Long tenantId, Long warehouseId, Collection<InboundOrder.Status> statuses,
            org.springframework.data.domain.Pageable pageable);

    List<InboundOrder> findByTenantIdAndCustomerIdAndWarehouseIdAndStatusIn(
            Long tenantId, Long customerId, Long warehouseId, Collection<InboundOrder.Status> statuses);

    List<InboundOrder> findByTenantIdAndCustomerIdAndStatusIn(
            Long tenantId, Long customerId, Collection<InboundOrder.Status> statuses);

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

    /**
     * OMS 入库单列表（客户维度，契约 OMS v1.0.14）：customerId 为账号归属定死的范围
     * （非筛选条件，不接受自报扩权）；status / warehouseId 可选（null = 不过滤）；
     * keywordPattern 为服务层组装的大小写不敏感 like 模式（命中 docNo 或 trackingNo，
     * null = 不过滤）；创建时间窗 [createdFrom, createdTo] 双闭、由服务层以哨兵收口。
     * like 须带 escape '\\' 与服务层 escapeLike 配对（D-84-01）。
     * 按 id 降序服务端分页。
     */
    @Query("select o from InboundOrder o where o.tenantId = :tenantId"
            + " and o.customerId = :customerId"
            + " and (:status is null or o.status = :status)"
            + " and (:warehouseId is null or o.warehouseId = :warehouseId)"
            + " and (:keywordPattern is null or lower(o.docNo) like :keywordPattern escape '\\'"
            + " or lower(coalesce(o.trackingNo, '')) like :keywordPattern escape '\\')"
            + " and o.createdAt >= :createdFrom and o.createdAt <= :createdTo"
            + " order by o.id desc")
    Page<InboundOrder> pageForCustomer(@Param("tenantId") Long tenantId,
                                       @Param("customerId") Long customerId,
                                       @Param("status") InboundOrder.Status status,
                                       @Param("warehouseId") Long warehouseId,
                                       @Param("keywordPattern") String keywordPattern,
                                       @Param("createdFrom") java.time.Instant createdFrom,
                                       @Param("createdTo") java.time.Instant createdTo,
                                       Pageable pageable);

    /** 预警超时扫描（P0009）：指定状态集内、最近状态时间（updatedAt）早于 cutoff 的单据。 */
    List<InboundOrder> findByTenantIdAndStatusInAndUpdatedAtBefore(
            Long tenantId, java.util.Collection<InboundOrder.Status> statuses, java.time.Instant cutoff);

    // WMS 首页队列计数（WP-10 盘点 #5）
    long countByTenantIdAndWarehouseIdAndStatusIn(Long tenantId, Long warehouseId,
            java.util.Collection<com.fleexspace.inbound.domain.InboundOrder.Status> statuses);

    /**
     * 首页区间单量（WP-10 盘点 #6）：按创建时间 [from, toExclusive) 逐仓计数并回最新创建时间，
     * 供响应换算仓库当地时间。customerId=null 为全租户；restrictWarehouses=false 不限仓。
     */
    @Query("select o.warehouseId, count(o), max(o.createdAt) from InboundOrder o"
            + " where o.tenantId = :tenantId"
            + " and (:customerId is null or o.customerId = :customerId)"
            + " and (:restrictWarehouses = false or o.warehouseId in :warehouseIds)"
            + " and o.createdAt >= :from and o.createdAt < :toExclusive"
            + " group by o.warehouseId")
    List<Object[]> homeRangeCountsByWarehouse(@Param("tenantId") Long tenantId,
                                              @Param("customerId") Long customerId,
                                              @Param("restrictWarehouses") boolean restrictWarehouses,
                                              @Param("warehouseIds") java.util.Collection<Long> warehouseIds,
                                              @Param("from") java.time.Instant from,
                                              @Param("toExclusive") java.time.Instant toExclusive);

    /** 深挖三十五轮：OMP 全局订单监管分页（租户维度，status/客户/仓库/keyword 可选，id 降序）。 */
    @Query("select o from InboundOrder o where o.tenantId = :tenantId"
            + " and (:status is null or o.status = :status)"
            + " and (:customerId is null or o.customerId = :customerId)"
            + " and (:warehouseId is null or o.warehouseId = :warehouseId)"
            + " and (:keywordPattern is null or lower(o.docNo) like :keywordPattern escape '\\'"
            + " or lower(coalesce(o.trackingNo, '')) like :keywordPattern escape '\\'"
            + ") order by o.id desc")
    Page<InboundOrder> pageForGlobalOrders(@Param("tenantId") Long tenantId,
                                           @Param("status") InboundOrder.Status status,
                                           @Param("customerId") Long customerId,
                                           @Param("warehouseId") Long warehouseId,
                                           @Param("keywordPattern") String keywordPattern,
                                           Pageable pageable);

    /** 深挖十轮：单据状态机变更一律经悲观行锁取单串行化（查状态→改状态→落账同临界区）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from InboundOrder e where e.tenantId = :tenantId and e.id = :id")
    Optional<InboundOrder> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId, @Param("id") Long id);
}
