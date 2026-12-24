package com.fleexspace.inventory.repo;

import com.fleexspace.inventory.domain.TransferOrder;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface TransferOrderRepository extends JpaRepository<TransferOrder, Long> {

    Optional<TransferOrder> findByTenantIdAndId(Long tenantId, Long id);

    /** 深挖十六轮：移库单按仓列表（在途出清找回路径），status 可选，id 降序。 */
    @Query("select t from TransferOrder t where t.tenantId = :tenantId"
            + " and t.warehouseId = :warehouseId and (:status is null or t.status = :status)"
            + " order by t.id desc")
    List<TransferOrder> listByWarehouse(@Param("tenantId") Long tenantId,
            @Param("warehouseId") Long warehouseId,
            @Param("status") TransferOrder.Status status);

    /** 深挖十七轮：在途滞留筛选（createdAt 早于 cutoff），超时出清队列面。 */
    @Query("select t from TransferOrder t where t.tenantId = :tenantId"
            + " and t.warehouseId = :warehouseId and (:status is null or t.status = :status)"
            + " and t.createdAt < :cutoff order by t.id desc")
    List<TransferOrder> listByWarehouseCreatedBefore(@Param("tenantId") Long tenantId,
            @Param("warehouseId") Long warehouseId,
            @Param("status") TransferOrder.Status status,
            @Param("cutoff") Instant cutoff);

    /** 深挖十轮：单据状态机变更一律经悲观行锁取单串行化（查状态→改状态→落账同临界区）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from TransferOrder e where e.tenantId = :tenantId and e.id = :id")
    Optional<TransferOrder> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId, @Param("id") Long id);
}
