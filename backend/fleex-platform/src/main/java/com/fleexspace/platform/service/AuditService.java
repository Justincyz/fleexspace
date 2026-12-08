package com.fleexspace.platform.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.domain.AuditLog;
import com.fleexspace.platform.repo.AuditLogRepository;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** 审计留痕（WP-01）：登录、权限变更、关键业务操作统一走此入口，只增不改。 */
@Service
public class AuditService {

    private final AuditLogRepository repository;

    public AuditService(AuditLogRepository repository) {
        this.repository = repository;
    }

    /** 审计日志分页响应（OMP 查询面）：items 为本页日志（id 降序，最新在前），total 为同口径总数。 */
    public record AuditLogPage(List<AuditLog> items, long total, int page, int size) {
    }

    /**
     * 审计日志只读查询（TC-WP01-015 / TC-WP09-008 操作日志腿）：按租户隔离，
     * targetType / targetId / action / actorAccount / 时间窗 [from, to] 均为可选筛选（null 不过滤）；
     * page 0 起、size 1~200，参数非法直接拒绝不静默钳制（与客户分页同口径）。
     */
    @Transactional(readOnly = true)
    public AuditLogPage pageLogs(Long tenantId, String targetType, String targetId, String action,
                                 String actorAccount, Instant from, Instant to, int page, int size) {
        if (page < 0 || size < 1 || size > 200) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "分页参数非法：page 须 ≥ 0、size 须在 1~200 之间（收到 page=" + page + ", size=" + size + "）");
        }
        Specification<AuditLog> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("tenantId"), tenantId));
            if (targetType != null) {
                predicates.add(cb.equal(root.get("targetType"), targetType));
            }
            if (targetId != null) {
                predicates.add(cb.equal(root.get("targetId"), targetId));
            }
            if (action != null) {
                predicates.add(cb.equal(root.get("action"), action));
            }
            if (actorAccount != null) {
                predicates.add(cb.equal(root.get("actorAccount"), actorAccount));
            }
            if (from != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("createdAt"), from));
            }
            if (to != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("createdAt"), to));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        Page<AuditLog> result = repository.findAll(spec,
                PageRequest.of(page, size, Sort.by("id").descending()));
        return new AuditLogPage(result.getContent(), result.getTotalElements(), page, size);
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
