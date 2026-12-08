package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.BoxInventory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface BoxInventoryRepository extends JpaRepository<BoxInventory, Long> {

    Optional<BoxInventory> findByTenantIdAndId(Long tenantId, Long id);

    List<BoxInventory> findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(
            Long tenantId, Long customerId, Long warehouseId, Long productId);

    Optional<BoxInventory> findByTenantIdAndCustomerIdAndWarehouseIdAndProductIdAndLocationIdAndBatchNoAndBoxBarcode(
            Long tenantId, Long customerId, Long warehouseId, Long productId, Long locationId,
            LocalDate batchNo, String boxBarcode);

    /** 箱型引用判定（TC-WP02-008）：该客户名下只要有以此箱条码记账的箱库存行即视为被引用（含已耗尽行，历史不抹）。 */
    boolean existsByTenantIdAndCustomerIdAndBoxBarcode(Long tenantId, Long customerId, String boxBarcode);
}
