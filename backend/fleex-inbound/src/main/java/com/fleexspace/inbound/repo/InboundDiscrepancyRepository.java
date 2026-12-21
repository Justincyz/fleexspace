package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.InboundDiscrepancy;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface InboundDiscrepancyRepository extends JpaRepository<InboundDiscrepancy, Long> {

    Optional<InboundDiscrepancy> findByTenantIdAndId(Long tenantId, Long id);

    List<InboundDiscrepancy> findByTenantIdAndInboundOrderId(Long tenantId, Long inboundOrderId);

    List<InboundDiscrepancy> findByTenantIdAndCustomerId(Long tenantId, Long customerId);

    List<InboundDiscrepancy> findByTenantIdAndCustomerIdAndTypeAndStatusIn(
            Long tenantId, Long customerId, InboundDiscrepancy.Type type,
            Collection<InboundDiscrepancy.Status> statuses);

    /** 异常件队列汇集用（WMS 异常件处理后端包）：按仓 + 状态集取差异记录。 */
    List<InboundDiscrepancy> findByTenantIdAndWarehouseIdAndStatusIn(
            Long tenantId, Long warehouseId, Collection<InboundDiscrepancy.Status> statuses);

    /** 深挖十轮：单据状态机变更一律经悲观行锁取单串行化（查状态→改状态→落账同临界区）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from InboundDiscrepancy e where e.tenantId = :tenantId and e.id = :id")
    Optional<InboundDiscrepancy> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId, @Param("id") Long id);
}
