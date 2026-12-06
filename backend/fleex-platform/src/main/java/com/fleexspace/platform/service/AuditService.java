package com.fleexspace.platform.service;

import com.fleexspace.platform.domain.AuditLog;
import com.fleexspace.platform.repo.AuditLogRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 审计留痕（WP-01）：登录、权限变更、关键业务操作统一走此入口，只增不改。 */
@Service
public class AuditService {

    private final AuditLogRepository repository;

    public AuditService(AuditLogRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public AuditLog record(Long tenantId, String actorType, String actorAccount,
                           String action, String targetType, String targetId, String detail) {
        AuditLog log = new AuditLog();
        log.setTenantId(tenantId);
        log.setActorType(actorType);
        log.setActorAccount(actorAccount);
        log.setAction(action);
        log.setTargetType(targetType);
        log.setTargetId(targetId);
        log.setDetail(detail);
        log.setCreatedBy(actorAccount);
        return repository.save(log);
    }
}
