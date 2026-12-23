package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.BoxInventory;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface BoxInventoryRepository extends JpaRepository<BoxInventory, Long> {

    Optional<BoxInventory> findByTenantIdAndId(Long tenantId, Long id);

    List<BoxInventory> findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(
            Long tenantId, Long customerId, Long warehouseId, Long productId);

    /** 深挖十二轮：箱库存仓租日结按客户+仓取在库箱行（规格 §7.3 三类库存分别定价）。 */
    List<BoxInventory> findByTenantIdAndCustomerIdAndWarehouseId(
            Long tenantId, Long customerId, Long warehouseId);

    Optional<BoxInventory> findByTenantIdAndCustomerIdAndWarehouseIdAndProductIdAndLocationIdAndBatchNoAndBoxBarcode(
            Long tenantId, Long customerId, Long warehouseId, Long productId, Long locationId,
            LocalDate batchNo, String boxBarcode);

    /** 箱型引用判定（TC-WP02-008）：该客户名下只要有以此箱条码记账的箱库存行即视为被引用（含已耗尽行，历史不抹）。 */
    boolean existsByTenantIdAndCustomerIdAndBoxBarcode(Long tenantId, Long customerId, String boxBarcode);

    /** 深挖十轮：拆箱转产品行锁串行化（并发双拆不得超拆/双入账）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from BoxInventory b where b.tenantId = :tenantId and b.id = :id")
    Optional<BoxInventory> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId, @Param("id") Long id);

    /** 深挖十轮：箱上架 grain 行锁取行（find-or-create 临界区由库位行锁串行化）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from BoxInventory b where b.tenantId = :tenantId and b.customerId = :customerId"
            + " and b.warehouseId = :warehouseId and b.productId = :productId"
            + " and b.locationId = :locationId and b.batchNo = :batchNo and b.boxBarcode = :boxBarcode")
    Optional<BoxInventory> findByGrainLocked(@Param("tenantId") Long tenantId,
                                             @Param("customerId") Long customerId,
                                             @Param("warehouseId") Long warehouseId,
                                             @Param("productId") Long productId,
                                             @Param("locationId") Long locationId,
                                             @Param("batchNo") LocalDate batchNo,
                                             @Param("boxBarcode") String boxBarcode);
}
