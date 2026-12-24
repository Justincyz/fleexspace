package com.fleexspace.inventory.repo;

import com.fleexspace.inventory.domain.StocktakeOrder;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;

public interface StocktakeOrderRepository extends JpaRepository<StocktakeOrder, Long> {

    Optional<StocktakeOrder> findByTenantIdAndId(Long tenantId, Long id);

    /** 深挖十六轮：盘点范围级冻结存在性——进行中盘点覆盖该产品或该库位。 */
    @Query("select count(o) > 0 from StocktakeOrder o where o.tenantId = :tenantId"
            + " and o.customerId = :customerId and o.warehouseId = :warehouseId"
            + " and o.status = com.fleexspace.inventory.domain.StocktakeOrder.Status.IN_PROGRESS"
            + " and ((o.scopeType = com.fleexspace.inventory.domain.StocktakeOrder.ScopeType.PRODUCT"
            + " and o.productId = :productId)"
            + " or (o.scopeType = com.fleexspace.inventory.domain.StocktakeOrder.ScopeType.LOCATION"
            + " and o.locationId = :locationId))")
    boolean existsInProgressCovering(@Param("tenantId") Long tenantId,
            @Param("customerId") Long customerId, @Param("warehouseId") Long warehouseId,
            @Param("productId") Long productId, @Param("locationId") Long locationId);

    /**
     * 盘点单列表（盘点单列表端点补面包新增）：仓库为必填维度（沿 WMS 仓库隔离口径），
     * status / scopeType / customerId 可选筛选（null = 不过滤），createdAt 时间窗
     * [from, to] 由服务层以哨兵收口后传入（不走 null 占位，同流水分页口径）；
     * 按 id 降序（最新在前）服务端分页。
     */
    @Query("select o from StocktakeOrder o where o.tenantId = :tenantId and o.warehouseId = :warehouseId"
            + " and (:status is null or o.status = :status)"
            + " and (:scopeType is null or o.scopeType = :scopeType)"
            + " and (:customerId is null or o.customerId = :customerId)"
            + " and o.createdAt >= :from and o.createdAt <= :to"
            + " order by o.id desc")
    Page<StocktakeOrder> pageStocktakes(@Param("tenantId") Long tenantId,
                                        @Param("warehouseId") Long warehouseId,
                                        @Param("status") StocktakeOrder.Status status,
                                        @Param("scopeType") StocktakeOrder.ScopeType scopeType,
                                        @Param("customerId") Long customerId,
                                        @Param("from") Instant from,
                                        @Param("to") Instant to,
                                        Pageable pageable);

    /** 深挖十轮：单据状态机变更一律经悲观行锁取单串行化（查状态→改状态→落账同临界区）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from StocktakeOrder e where e.tenantId = :tenantId and e.id = :id")
    Optional<StocktakeOrder> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId, @Param("id") Long id);
}
