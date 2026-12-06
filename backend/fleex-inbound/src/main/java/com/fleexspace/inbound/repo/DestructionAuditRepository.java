package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.DestructionAudit;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface DestructionAuditRepository extends JpaRepository<DestructionAudit, Long> {

    Optional<DestructionAudit> findByTenantIdAndId(Long tenantId, Long id);

    List<DestructionAudit> findByTenantIdAndReturnLineIdAndStatus(Long tenantId, Long returnLineId,
                                                                  DestructionAudit.Status status);
}
