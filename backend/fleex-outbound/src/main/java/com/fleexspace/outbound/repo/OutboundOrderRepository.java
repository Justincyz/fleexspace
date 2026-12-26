package com.fleexspace.outbound.repo;

import com.fleexspace.outbound.domain.OutboundOrder;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface OutboundOrderRepository extends JpaRepository<OutboundOrder, Long> {

    Optional<OutboundOrder> findByTenantIdAndId(Long tenantId, Long id);

    /** 通用费用记录关联单据存在性校验（D0003）。 */
    Optional<OutboundOrder> findByTenantIdAndDocNo(Long tenantId, String docNo);

    List<OutboundOrder> findByTenantIdAndCustomerId(Long tenantId, Long customerId);

    /** OMS 出库单列表（客户维度 + OMS 状态筛选，联调轮契约缺口补齐）。 */
    List<OutboundOrder> findByTenantIdAndCustomerIdAndOmsStatus(Long tenantId, Long customerId,
                                                                OutboundOrder.OmsStatus omsStatus);

    /** WMS 出库单列表（按仓全量，联调轮契约缺口补齐；状态筛选走下方 WmsStatus 版）。 */
    List<OutboundOrder> findByTenantIdAndWarehouseId(Long tenantId, Long warehouseId);

    /** 规则波次候选：本仓 WMS 待处理订单（截单硬排除在服务层按状态位再筛）。 */
    List<OutboundOrder> findByTenantIdAndWarehouseIdAndWmsStatus(Long tenantId, Long warehouseId,
                                                                 OutboundOrder.WmsStatus wmsStatus);

    List<OutboundOrder> findByTenantIdAndWaveId(Long tenantId, Long waveId);

    /** WMS 波次列表订单数批量回填（契约 WMS v1.0.28）：waveId → 波内订单数，一次查回整页。 */
    @Query("select o.waveId, count(o) from OutboundOrder o where o.tenantId = :tenantId"
            + " and o.waveId in :waveIds group by o.waveId")
    List<Object[]> countByWaveIds(@Param("tenantId") Long tenantId,
                                  @Param("waveIds") Collection<Long> waveIds);

    /** 预警超时扫描（P0009）：某 WMS 状态下、最近状态时间（updatedAt）早于 cutoff 的单据。 */
    List<OutboundOrder> findByTenantIdAndWmsStatusAndUpdatedAtBefore(
            Long tenantId, OutboundOrder.WmsStatus wmsStatus, java.time.Instant cutoff);

    /** 预警超时扫描：多个 WMS 状态（拣货超时含 PICKING + PENDING_REVIEW，总控再裁定 2026-12-09）。 */
    List<OutboundOrder> findByTenantIdAndWmsStatusInAndUpdatedAtBefore(
            Long tenantId, java.util.Collection<OutboundOrder.WmsStatus> wmsStatuses,
            java.time.Instant cutoff);

    /** 预警超时扫描（P0009）：截单处理中、最近状态时间早于 cutoff 的单据。 */
    List<OutboundOrder> findByTenantIdAndInterceptionStatusInAndUpdatedAtBefore(
            Long tenantId, java.util.Collection<OutboundOrder.InterceptionStatus> statuses,
            java.time.Instant cutoff);

    // WMS 首页队列计数（WP-10 盘点 #5）
    long countByTenantIdAndWarehouseIdAndWmsStatusIn(Long tenantId, Long warehouseId,
            java.util.Collection<com.fleexspace.outbound.domain.OutboundOrder.WmsStatus> statuses);

    /**
     * 首页区间单量（WP-10 盘点 #6）：按创建时间 [from, toExclusive) 逐仓计数并回最新创建时间，
     * 供响应换算仓库当地时间。customerId=null 为全租户；restrictWarehouses=false 不限仓。
     */
    @Query("select o.warehouseId, count(o), max(o.createdAt) from OutboundOrder o"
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
    @Query("select o from OutboundOrder o where o.tenantId = :tenantId"
            + " and (:status is null or o.omsStatus = :status)"
            + " and (:customerId is null or o.customerId = :customerId)"
            + " and (:warehouseId is null or o.warehouseId = :warehouseId)"
            + " and (:keywordPattern is null or lower(o.docNo) like :keywordPattern escape '\\'"
            + ") order by o.id desc")
    Page<OutboundOrder> pageForGlobalOrders(@Param("tenantId") Long tenantId,
                                            @Param("status") OutboundOrder.OmsStatus status,
                                            @Param("customerId") Long customerId,
                                            @Param("warehouseId") Long warehouseId,
                                            @Param("keywordPattern") String keywordPattern,
                                            Pageable pageable);

    /** 深挖十轮：单据状态机变更一律经悲观行锁取单串行化（查状态→改状态→落账同临界区）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from OutboundOrder e where e.tenantId = :tenantId and e.id = :id")
    Optional<OutboundOrder> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId, @Param("id") Long id);
}
