package com.fleexspace.outbound.repo;

import com.fleexspace.outbound.domain.InterceptionRequest;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface InterceptionRequestRepository extends JpaRepository<InterceptionRequest, Long> {

    Optional<InterceptionRequest> findByTenantIdAndId(Long tenantId, Long id);

    List<InterceptionRequest> findByTenantIdAndOutboundOrderIdOrderByIdAsc(Long tenantId, Long outboundOrderId);

    /** WMS 截单处理队列：本仓待处置截单（先进先出）。 */
    List<InterceptionRequest> findByTenantIdAndWarehouseIdAndStatusOrderByIdAsc(
            Long tenantId, Long warehouseId, InterceptionRequest.Status status);

    /** 订单当前打开的截单单（防重复发起）。 */
    Optional<InterceptionRequest> findByTenantIdAndOutboundOrderIdAndStatus(
            Long tenantId, Long outboundOrderId, InterceptionRequest.Status status);

    // WMS 首页队列计数（WP-10 盘点 #5）
    long countByTenantIdAndWarehouseIdAndStatus(Long tenantId, Long warehouseId,
            com.fleexspace.outbound.domain.InterceptionRequest.Status status);

    /** 深挖十轮：单据状态机变更一律经悲观行锁取单串行化（查状态→改状态→落账同临界区）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from InterceptionRequest e where e.tenantId = :tenantId and e.id = :id")
    Optional<InterceptionRequest> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId, @Param("id") Long id);
}
