package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.AuditLog;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AuditLogRepository extends JpaRepository<AuditLog, Long> {
    List<AuditLog> findByTenantIdAndActionOrderByCreatedAtAsc(Long tenantId, String action);
    List<AuditLog> findByTenantIdOrderByCreatedAtAsc(Long tenantId);
}
