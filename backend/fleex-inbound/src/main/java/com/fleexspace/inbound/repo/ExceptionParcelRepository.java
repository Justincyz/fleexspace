package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.ExceptionParcel;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface ExceptionParcelRepository extends JpaRepository<ExceptionParcel, Long> {

    Optional<ExceptionParcel> findByTenantIdAndId(Long tenantId, Long id);

    List<ExceptionParcel> findByTenantIdAndWarehouseId(Long tenantId, Long warehouseId);

    List<ExceptionParcel> findByTenantIdAndWarehouseIdAndStatusIn(Long tenantId, Long warehouseId,
                                                                  List<ExceptionParcel.Status> statuses);

    /**
     * OMS 异常件列表（客户维度，契约 OMS v1.0.16）：customerId 为账号归属定死的范围
     * （非筛选条件，不接受自报扩权；无主件 customerId 为空、天然不命中任何客户）；
     * status / type / warehouseId 可选（null = 不过滤）；创建时间窗 [createdFrom, createdTo]
     * 双闭、由服务层以哨兵收口。按 id 降序服务端分页（与 InboundOrderRepository
     * .pageForCustomer 同口径）。
     */
    @Query("select p from ExceptionParcel p where p.tenantId = :tenantId"
            + " and p.customerId = :customerId"
            + " and (:status is null or p.status = :status)"
            + " and (:type is null or p.type = :type)"
            + " and (:warehouseId is null or p.warehouseId = :warehouseId)"
            + " and p.createdAt >= :createdFrom and p.createdAt <= :createdTo"
            + " order by p.id desc")
    Page<ExceptionParcel> pageForCustomer(@Param("tenantId") Long tenantId,
                                          @Param("customerId") Long customerId,
                                          @Param("status") ExceptionParcel.Status status,
                                          @Param("type") ExceptionParcel.Type type,
                                          @Param("warehouseId") Long warehouseId,
                                          @Param("createdFrom") java.time.Instant createdFrom,
                                          @Param("createdTo") java.time.Instant createdTo,
                                          Pageable pageable);

    /** 深挖十轮：单据状态机变更一律经悲观行锁取单串行化（查状态→改状态→落账同临界区）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from ExceptionParcel e where e.tenantId = :tenantId and e.id = :id")
    Optional<ExceptionParcel> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId, @Param("id") Long id);
}
