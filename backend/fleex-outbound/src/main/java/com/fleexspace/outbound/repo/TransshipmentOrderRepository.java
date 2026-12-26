package com.fleexspace.outbound.repo;

import com.fleexspace.outbound.domain.TransshipmentOrder;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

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

    /** 深挖三十五轮：OMP 全局订单监管分页（租户维度，status/客户/仓库/keyword 可选，id 降序）。 */
    @Query("select o from TransshipmentOrder o where o.tenantId = :tenantId"
            + " and (:status is null or o.status = :status)"
            + " and (:customerId is null or o.customerId = :customerId)"
            + " and (:warehouseId is null or o.warehouseId = :warehouseId)"
            + " and (:keywordPattern is null or lower(o.docNo) like :keywordPattern escape '\\'"
            + ") order by o.id desc")
    Page<TransshipmentOrder> pageForGlobalOrders(@Param("tenantId") Long tenantId,
                                                 @Param("status") TransshipmentOrder.Status status,
                                                 @Param("customerId") Long customerId,
                                                 @Param("warehouseId") Long warehouseId,
                                                 @Param("keywordPattern") String keywordPattern,
                                                 Pageable pageable);

    /** 深挖十轮：单据状态机变更一律经悲观行锁取单串行化（查状态→改状态→落账同临界区）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from TransshipmentOrder e where e.tenantId = :tenantId and e.id = :id")
    Optional<TransshipmentOrder> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId, @Param("id") Long id);
}
