package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.ReturnOrder;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface ReturnOrderRepository extends JpaRepository<ReturnOrder, Long> {

    Optional<ReturnOrder> findByTenantIdAndId(Long tenantId, Long id);

    /** 通用费用记录关联单据存在性校验（D0003）。 */
    Optional<ReturnOrder> findByTenantIdAndDocNo(Long tenantId, String docNo);

    List<ReturnOrder> findByTenantIdAndWarehouseIdAndTrackingNo(Long tenantId, Long warehouseId, String trackingNo);

    /**
     * OMS 退件单列表（客户维度，契约 OMS v1.0.19）：customerId 为账号归属定死的范围
     * （非筛选条件，不接受自报扩权）；status / requested（退货出库申请标记）/
     * warehouseId 可选（null = 不过滤）；keywordPattern 为服务层组装的大小写不敏感
     * like 模式（命中 docNo 或 trackingNo，null = 不过滤，escape '\\' 与
     * 服务层 escapeLike 配对，D-84-01）；创建时间窗
     * [createdFrom, createdTo] 双闭、由服务层以哨兵收口。按 id 降序服务端分页
     * （与 InboundOrderRepository.pageForCustomer 同口径）。
     */
    @Query("select o from ReturnOrder o where o.tenantId = :tenantId"
            + " and o.customerId = :customerId"
            + " and (:status is null or o.status = :status)"
            + " and (:requested is null or o.returnOutboundRequested = :requested)"
            + " and (:warehouseId is null or o.warehouseId = :warehouseId)"
            + " and (:keywordPattern is null or lower(o.docNo) like :keywordPattern escape '\\'"
            + " or lower(coalesce(o.trackingNo, '')) like :keywordPattern escape '\\')"
            + " and o.createdAt >= :createdFrom and o.createdAt <= :createdTo"
            + " order by o.id desc")
    Page<ReturnOrder> pageForCustomer(@Param("tenantId") Long tenantId,
                                      @Param("customerId") Long customerId,
                                      @Param("status") ReturnOrder.Status status,
                                      @Param("requested") Boolean requested,
                                      @Param("warehouseId") Long warehouseId,
                                      @Param("keywordPattern") String keywordPattern,
                                      @Param("createdFrom") java.time.Instant createdFrom,
                                      @Param("createdTo") java.time.Instant createdTo,
                                      Pageable pageable);

    /** 深挖三十四轮：WMS 退件作业台列表（仓库维度，status/keyword 可选，id 降序分页）。 */
    @Query("select o from ReturnOrder o where o.tenantId = :tenantId"
            + " and o.warehouseId = :warehouseId"
            + " and (:status is null or o.status = :status)"
            + " and (:keywordPattern is null or lower(o.docNo) like :keywordPattern escape '\\'"
            + " or lower(coalesce(o.trackingNo, '')) like :keywordPattern escape '\\')"
            + " order by o.id desc")
    Page<ReturnOrder> pageForWarehouse(@Param("tenantId") Long tenantId,
                                       @Param("warehouseId") Long warehouseId,
                                       @Param("status") ReturnOrder.Status status,
                                       @Param("keywordPattern") String keywordPattern,
                                       Pageable pageable);

    /** 深挖三十五轮：OMP 全局订单监管分页（租户维度，status/客户/仓库/keyword 可选，id 降序）。 */
    @Query("select o from ReturnOrder o where o.tenantId = :tenantId"
            + " and (:status is null or o.status = :status)"
            + " and (:customerId is null or o.customerId = :customerId)"
            + " and (:warehouseId is null or o.warehouseId = :warehouseId)"
            + " and (:keywordPattern is null or lower(o.docNo) like :keywordPattern escape '\\'"
            + " or lower(coalesce(o.trackingNo, '')) like :keywordPattern escape '\\'"
            + ") order by o.id desc")
    Page<ReturnOrder> pageForGlobalOrders(@Param("tenantId") Long tenantId,
                                          @Param("status") ReturnOrder.Status status,
                                          @Param("customerId") Long customerId,
                                          @Param("warehouseId") Long warehouseId,
                                          @Param("keywordPattern") String keywordPattern,
                                          Pageable pageable);

    /** 深挖十轮：单据状态机变更一律经悲观行锁取单串行化（查状态→改状态→落账同临界区）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from ReturnOrder e where e.tenantId = :tenantId and e.id = :id")
    Optional<ReturnOrder> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId, @Param("id") Long id);
}
