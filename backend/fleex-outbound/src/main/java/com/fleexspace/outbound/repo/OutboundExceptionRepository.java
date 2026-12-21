package com.fleexspace.outbound.repo;

import com.fleexspace.outbound.domain.OutboundException;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface OutboundExceptionRepository extends JpaRepository<OutboundException, Long> {

    Optional<OutboundException> findByTenantIdAndId(Long tenantId, Long id);

    List<OutboundException> findByTenantIdAndOutboundOrderId(Long tenantId, Long outboundOrderId);

    /** OMS 异常队列：客户名下全部可见异常（经出库单归属客户过滤在服务层完成）。 */
    List<OutboundException> findByTenantIdAndOmsVisibleTrue(Long tenantId);

    /** 深挖十轮：单据状态机变更一律经悲观行锁取单串行化（查状态→改状态→落账同临界区）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from OutboundException e where e.tenantId = :tenantId and e.id = :id")
    Optional<OutboundException> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId, @Param("id") Long id);

    /** 深挖十轮：同单同类 OPEN 异常存在性（确认异常去重，异常落点不重复落单）。 */
    boolean existsByTenantIdAndOutboundOrderIdAndTypeAndStatus(
            Long tenantId, Long outboundOrderId, OutboundException.Type type, OutboundException.Status status);

    /** 深挖十轮：同单任一 OPEN 异常存在性（移除异常/回主线前须先经异常单处置出清）。 */
    boolean existsByTenantIdAndOutboundOrderIdAndStatus(
            Long tenantId, Long outboundOrderId, OutboundException.Status status);
}
