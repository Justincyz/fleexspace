package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.AuditLog;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.List;

public interface AuditLogRepository extends JpaRepository<AuditLog, Long>, JpaSpecificationExecutor<AuditLog> {
    List<AuditLog> findByTenantIdAndActionOrderByCreatedAtAsc(Long tenantId, String action);
    List<AuditLog> findByTenantIdOrderByCreatedAtAsc(Long tenantId);
}
