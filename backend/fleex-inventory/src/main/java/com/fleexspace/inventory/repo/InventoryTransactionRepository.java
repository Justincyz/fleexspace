package com.fleexspace.inventory.repo;

import com.fleexspace.inventory.domain.InventoryTransaction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface InventoryTransactionRepository extends JpaRepository<InventoryTransaction, Long> {

    List<InventoryTransaction> findByTenantIdAndInventoryIdOrderByIdAsc(Long tenantId, Long inventoryId);

    List<InventoryTransaction> findByTenantIdAndDocNo(Long tenantId, String docNo);

    boolean existsByTenantIdAndInventoryId(Long tenantId, Long inventoryId);

    /** 流水重演：某库存行自始至今的 delta_total 之和，必须恒等于账本 qty_total（F4 同源校验） */
    @Query("select coalesce(sum(t.deltaTotal), 0) from InventoryTransaction t"
            + " where t.tenantId = :tenantId and t.inventoryId = :inventoryId")
    long sumDeltaTotal(@Param("tenantId") Long tenantId, @Param("inventoryId") Long inventoryId);
}
