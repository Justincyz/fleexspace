package com.fleexspace.inventory.repo;

import com.fleexspace.inventory.domain.Inventory;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface InventoryRepository extends JpaRepository<Inventory, Long> {

    Optional<Inventory> findByTenantIdAndId(Long tenantId, Long id);

    /** 悲观写锁取行：一切账本变更（锁定/释放/扣减/调整/移库/盘点提交）都经此入口串行化。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from Inventory i where i.tenantId = :tenantId and i.id = :id")
    Optional<Inventory> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId, @Param("id") Long id);

    /** 账本行唯一定位（客户 × 仓 × 产品 × 库位 × 批次 × 质量） */
    Optional<Inventory> findByTenantIdAndCustomerIdAndWarehouseIdAndProductIdAndLocationIdAndBatchNoAndQuality(
            Long tenantId, Long customerId, Long warehouseId, Long productId, Long locationId,
            LocalDate batchNo, Inventory.Quality quality);

    List<Inventory> findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(
            Long tenantId, Long customerId, Long warehouseId, Long productId);

    List<Inventory> findByTenantIdAndCustomerIdAndWarehouseIdAndProductIdAndQuality(
            Long tenantId, Long customerId, Long warehouseId, Long productId, Inventory.Quality quality);

    List<Inventory> findByTenantIdAndCustomerIdAndWarehouseIdAndLocationId(
            Long tenantId, Long customerId, Long warehouseId, Long locationId);

    /**
     * FIFO 锁定候选（规格 §6.2）：仅正品、可用 > 0、未被盘点冻结的行；
     * 排序 = 失效日期（无失效日期者最后）> 批次号 > 可用数量 > 库位名称。
     * 悲观写锁保证并发下单不超锁；「有可用量的最早批次」由 qty_available > 0 天然保证（TC-WP03-004）。
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from Inventory i, Location l"
            + " where l.id = i.locationId"
            + " and i.tenantId = :tenantId and i.customerId = :customerId"
            + " and i.warehouseId = :warehouseId and i.productId = :productId"
            + " and i.quality = :quality and i.qtyAvailable > 0 and i.stocktakeId is null"
            + " order by i.expiryDate asc nulls last, i.batchNo asc, i.qtyAvailable asc, l.code asc")
    List<Inventory> findLockCandidates(@Param("tenantId") Long tenantId,
                                       @Param("customerId") Long customerId,
                                       @Param("warehouseId") Long warehouseId,
                                       @Param("productId") Long productId,
                                       @Param("quality") Inventory.Quality quality);
}
