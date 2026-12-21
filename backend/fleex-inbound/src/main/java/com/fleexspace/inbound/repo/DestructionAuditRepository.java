package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.DestructionAudit;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface DestructionAuditRepository extends JpaRepository<DestructionAudit, Long> {

    Optional<DestructionAudit> findByTenantIdAndId(Long tenantId, Long id);

    List<DestructionAudit> findByTenantIdAndReturnLineIdAndStatus(Long tenantId, Long returnLineId,
                                                                  DestructionAudit.Status status);

    /** 深挖十轮：单据状态机变更一律经悲观行锁取单串行化（查状态→改状态→落账同临界区）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from DestructionAudit e where e.tenantId = :tenantId and e.id = :id")
    Optional<DestructionAudit> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId, @Param("id") Long id);
}
