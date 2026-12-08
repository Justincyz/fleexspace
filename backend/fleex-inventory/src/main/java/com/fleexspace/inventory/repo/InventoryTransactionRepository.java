package com.fleexspace.inventory.repo;

import com.fleexspace.inventory.domain.InventoryTransaction;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

public interface InventoryTransactionRepository extends JpaRepository<InventoryTransaction, Long> {

    List<InventoryTransaction> findByTenantIdAndInventoryIdOrderByIdAsc(Long tenantId, Long inventoryId);

    List<InventoryTransaction> findByTenantIdAndDocNo(Long tenantId, String docNo);

    boolean existsByTenantIdAndInventoryId(Long tenantId, Long inventoryId);

    /** 流水重演：某库存行自始至今的 delta_total 之和，必须恒等于账本 qty_total（F4 同源校验） */
    @Query("select coalesce(sum(t.deltaTotal), 0) from InventoryTransaction t"
            + " where t.tenantId = :tenantId and t.inventoryId = :inventoryId")
    long sumDeltaTotal(@Param("tenantId") Long tenantId, @Param("inventoryId") Long inventoryId);

    /**
     * 库存流水列表（WMS 库存页流水 tab）：仓库必填维度，productId / docNo / type 为可选筛选
     * （null = 不过滤）；occurredAt 时间窗 [from, to] 由服务层以哨兵值收口（未给 = 纪元/远未来，
     * 不走 null 占位——PG 无法推断 null Instant 参数类型）；按 id 降序（最新在前）分页。
     */
    @Query("select t from InventoryTransaction t where t.tenantId = :tenantId and t.warehouseId = :warehouseId"
            + " and (:productId is null or t.productId = :productId)"
            + " and (:docNo is null or t.docNo = :docNo)"
            + " and (:type is null or t.type = :type)"
            + " and t.occurredAt >= :from and t.occurredAt <= :to"
            + " order by t.id desc")
    Page<InventoryTransaction> pageTransactions(@Param("tenantId") Long tenantId,
                                                @Param("warehouseId") Long warehouseId,
                                                @Param("productId") Long productId,
                                                @Param("docNo") String docNo,
                                                @Param("type") InventoryTransaction.TxType type,
                                                @Param("from") Instant from,
                                                @Param("to") Instant to,
                                                Pageable pageable);
}
