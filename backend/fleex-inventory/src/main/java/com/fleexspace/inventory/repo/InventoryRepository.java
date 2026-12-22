package com.fleexspace.inventory.repo;

import com.fleexspace.inventory.domain.Inventory;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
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

    /**
     * 库龄分析（报表 F4 口径补全）取数：在库行（qty_total > 0），客户 / 仓 / 产品为可选维度
     * （null = 不过滤）；库龄按 batch_no（上架日期）逐行计算，质量分行呈现。
     */
    @Query("select i from Inventory i where i.tenantId = :tenantId and i.qtyTotal > 0"
            + " and (:customerId is null or i.customerId = :customerId)"
            + " and (:warehouseId is null or i.warehouseId = :warehouseId)"
            + " and (:productId is null or i.productId = :productId)"
            + " order by i.customerId asc, i.warehouseId asc, i.productId asc, i.quality asc, i.batchNo asc")
    List<Inventory> findForAgeAnalysis(@Param("tenantId") Long tenantId,
                                       @Param("customerId") Long customerId,
                                       @Param("warehouseId") Long warehouseId,
                                       @Param("productId") Long productId);

    /** 产品是否已有库存账本行（产品删除引用判定，TC-WP02-003） */
    boolean existsByTenantIdAndProductId(Long tenantId, Long productId);

    /** 库位是否已有库存账本行（库位删除引用判定，D-102-01 同类排查） */
    boolean existsByTenantIdAndLocationId(Long tenantId, Long locationId);

    /** 客户全部仓库的在库总量（OMS 子账号仓库范围收窄的对照基线，TC-WP01-004） */
    @Query("select coalesce(sum(i.qtyTotal), 0) from Inventory i"
            + " where i.tenantId = :tenantId and i.customerId = :customerId")
    long sumQtyTotalByCustomer(@Param("tenantId") Long tenantId, @Param("customerId") Long customerId);

    /** 客户在指定仓库集合内的在库总量（仓库数据范围收窄后的口径，TC-WP01-004） */
    @Query("select coalesce(sum(i.qtyTotal), 0) from Inventory i"
            + " where i.tenantId = :tenantId and i.customerId = :customerId and i.warehouseId in :warehouseIds")
    long sumQtyTotalByCustomerAndWarehouses(@Param("tenantId") Long tenantId,
                                            @Param("customerId") Long customerId,
                                            @Param("warehouseIds") java.util.Collection<Long> warehouseIds);

    // 在途总量不再经账本 qty_in_transit 聚合（D-53-01：该列无生产写入方，
    // 在途以入库单据为源，见 InTransitQtyPort / InboundQueryService）。

    /** 客户名下全部账本行（WP-04 取消零影响等断言与跨仓汇总用） */
    /**
     * 首页汇总（WP-10 盘点 #2/#3，规格 §6.1/§9.2）：有可用库存的 SKU 数——
     * 按产品汇总可用量 > 0 的产品集合（warehouseId null = 全租户，OMP 口径；
     * 非 null = 当前仓库，WMS 口径）。与 OMS「已审核在册产品数」同名不同义。
     */
    @Query("select i.productId from Inventory i where i.tenantId = :tenantId"
            + " and (:warehouseId is null or i.warehouseId = :warehouseId)"
            + " group by i.productId having sum(i.qtyAvailable) > 0")
    List<Long> productIdsWithAvailableStock(@Param("tenantId") Long tenantId,
                                            @Param("warehouseId") Long warehouseId);

    /** 首页在库总数（WP-10 盘点 #3）：在库总量（可用+锁定，含次品），不含在途。 */
    @Query("select coalesce(sum(i.qtyTotal), 0) from Inventory i where i.tenantId = :tenantId"
            + " and (:warehouseId is null or i.warehouseId = :warehouseId)")
    long sumQtyTotal(@Param("tenantId") Long tenantId, @Param("warehouseId") Long warehouseId);

    List<Inventory> findByTenantIdAndCustomerId(Long tenantId, Long customerId);

    List<Inventory> findByTenantIdAndCustomerIdAndWarehouseIdAndProductIdAndQuality(
            Long tenantId, Long customerId, Long warehouseId, Long productId, Inventory.Quality quality);

    List<Inventory> findByTenantIdAndCustomerIdAndWarehouseIdAndLocationId(
            Long tenantId, Long customerId, Long warehouseId, Long locationId);

    /**
     * 库位库存列表（WMS 库存页库位 tab）：仓库必填维度，customerId / productId / locationId
     * 可选筛选（null = 不过滤）；按库位、产品、批次、质量稳定排序，服务端分页。
     */
    @Query("select i from Inventory i where i.tenantId = :tenantId and i.warehouseId = :warehouseId"
            + " and (:customerId is null or i.customerId = :customerId)"
            + " and (:productId is null or i.productId = :productId)"
            + " and (:locationId is null or i.locationId = :locationId)"
            + " order by i.locationId asc, i.productId asc, i.batchNo asc, i.quality asc")
    Page<Inventory> pageLocationStock(@Param("tenantId") Long tenantId,
                                      @Param("warehouseId") Long warehouseId,
                                      @Param("customerId") Long customerId,
                                      @Param("productId") Long productId,
                                      @Param("locationId") Long locationId,
                                      Pageable pageable);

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
    List<Inventory> findLockCandidatesLocked(@Param("tenantId") Long tenantId,
                                       @Param("customerId") Long customerId,
                                       @Param("warehouseId") Long warehouseId,
                                       @Param("productId") Long productId,
                                       @Param("quality") Inventory.Quality quality);

    /** 深挖十轮：上架/移库完成目标行经行锁取行（find-or-create 临界区由库位行锁另行串行化）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from Inventory i where i.tenantId = :tenantId and i.customerId = :customerId"
            + " and i.warehouseId = :warehouseId and i.productId = :productId"
            + " and i.locationId = :locationId and i.batchNo = :batchNo and i.quality = :quality")
    Optional<Inventory> findByGrainLocked(@Param("tenantId") Long tenantId,
                                          @Param("customerId") Long customerId,
                                          @Param("warehouseId") Long warehouseId,
                                          @Param("productId") Long productId,
                                          @Param("locationId") Long locationId,
                                          @Param("batchNo") LocalDate batchNo,
                                          @Param("quality") Inventory.Quality quality);
}
