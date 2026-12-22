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
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 审计留痕（WP-01）：登录、权限变更、关键业务操作统一走此入口，只增不改。
 * 查询面按 BATCH / CONFIGURATION / CONNECTION / OPERATION 分类；detail
 * 写入与回读双重脱敏，密码、令牌、密钥等敏感字段永不落审计原文。
 */
@Service
public class AuditService {

    public static final String CATEGORY_BATCH = "BATCH";
    public static final String CATEGORY_CONFIGURATION = "CONFIGURATION";
    public static final String CATEGORY_CONNECTION = "CONNECTION";
    public static final String CATEGORY_OPERATION = "OPERATION";
    private static final Set<String> CATEGORIES = Set.of(CATEGORY_BATCH,
            CATEGORY_CONFIGURATION, CATEGORY_CONNECTION, CATEGORY_OPERATION);
    private static final String SENSITIVE_KEY =
            "(?:password|passwd|pwd|secret|token|access[_-]?token|refresh[_-]?token|"
                    + "api[_-]?key|app[_-]?secret|webhook[_-]?secret|callback[_-]?secret|"
                    + "client[_-]?secret|private[_-]?key|credential|authorization)";
    private static final Pattern JSON_SENSITIVE = Pattern.compile(
            "(?i)(\"" + SENSITIVE_KEY + "\"\\s*:\\s*\")[^\"]*(\")");
    private static final Pattern KV_SENSITIVE = Pattern.compile(
            "(?i)(\\b" + SENSITIVE_KEY + "\\b\\s*[:=]\\s*)(?:Bearer\\s+|Basic\\s+)?[^\\s,;}&]+");
    private static final Pattern BEARER = Pattern.compile(
            "(?i)\\b(Bearer|Basic)\\s+[^\\s,;}&]+");

    private final AuditLogRepository repository;

    public AuditService(AuditLogRepository repository) {
        this.repository = repository;
    }

    /** 审计日志只读视图：detail 恒脱敏，不直接暴露实体。 */
    public record AuditLogView(Long id, Long tenantId, String actorType, String actorAccount,
                               String category, String action, String targetType, String targetId,
                               String detail, Instant createdAt, Instant updatedAt,
                               String createdBy, String updatedBy) {
        static AuditLogView of(AuditLog log) {
            return new AuditLogView(log.getId(), log.getTenantId(), log.getActorType(),
                    log.getActorAccount(),
                    log.getCategory() == null ? classify(log.getAction(), log.getTargetType())
                            : log.getCategory(),
                    log.getAction(), log.getTargetType(), log.getTargetId(),
                    sanitize(log.getDetail()), log.getCreatedAt(), log.getUpdatedAt(),
                    log.getCreatedBy(), log.getUpdatedBy());
        }
    }

    /** 审计日志分页响应（OMP 查询面）：items 为本页日志（id 降序，最新在前），total 为同口径总数。 */
    public record AuditLogPage(List<AuditLogView> items, long total, int page, int size) {
    }

    @Transactional(readOnly = true)
    public AuditLogPage pageLogs(Long tenantId, String targetType, String targetId, String action,
                                 String actorAccount, Instant from, Instant to, int page, int size) {
        return pageLogs(tenantId, null, null, null, targetType, targetId, action,
                actorAccount, from, to, page, size);
    }

    /**
     * 审计日志只读查询：按租户隔离，category / actorType / keyword 与既有
     * targetType / targetId / action / actorAccount / 时间窗均为可选筛选；
     * keyword 对动作、对象、操作者与脱敏后 detail 做不分大小写包含匹配。
     * page 0 起、size 1~200，参数非法直接拒绝不静默钳制。
     */
    @Transactional(readOnly = true)
    public AuditLogPage pageLogs(Long tenantId, String category, String actorType, String keyword,
                                 String targetType, String targetId, String action,
                                 String actorAccount, Instant from, Instant to, int page, int size) {
        if (page < 0 || size < 1 || size > 200) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "分页参数非法：page 须 ≥ 0、size 须在 1~200 之间（收到 page=" + page + ", size=" + size + "）");
        }
        String normalizedCategory = blankToNull(category);
        if (normalizedCategory != null) {
            normalizedCategory = normalizedCategory.trim().toUpperCase(Locale.ROOT);
            if (!CATEGORIES.contains(normalizedCategory)) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "审计分类非法：须为 BATCH/CONFIGURATION/CONNECTION/OPERATION");
            }
        }
        if (from != null && to != null && from.isAfter(to)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "审计时间窗非法：from 不得晚于 to");
        }
        String categoryFilter = normalizedCategory;
        String actorTypeFilter = blankToNull(actorType);
        String keywordFilter = blankToNull(keyword);
        Specification<AuditLog> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("tenantId"), tenantId));
            if (categoryFilter != null) {
                predicates.add(cb.equal(root.get("category"), categoryFilter));
            }
            if (actorTypeFilter != null) {
                predicates.add(cb.equal(root.get("actorType"), actorTypeFilter));
            }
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
            if (keywordFilter != null) {
                String pattern = "%" + escapeLike(keywordFilter.trim().toLowerCase(Locale.ROOT)) + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("action")), pattern, '\\'),
                        cb.like(cb.lower(cb.coalesce(root.get("targetType"), "")), pattern, '\\'),
                        cb.like(cb.lower(cb.coalesce(root.get("targetId"), "")), pattern, '\\'),
                        cb.like(cb.lower(cb.coalesce(root.get("actorAccount"), "")), pattern, '\\'),
                        cb.like(cb.lower(cb.coalesce(root.get("detail"), "")), pattern, '\\')));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        Page<AuditLog> result = repository.findAll(spec,
                PageRequest.of(page, size, Sort.by("id").descending()));
        return new AuditLogPage(result.getContent().stream().map(AuditLogView::of).toList(),
                result.getTotalElements(), page, size);
    }

    @Transactional
    public AuditLog record(Long tenantId, String actorType, String actorAccount,
                           String action, String targetType, String targetId, String detail) {
        AuditLog log = new AuditLog();
        log.setTenantId(tenantId);
        log.setActorType(actorType);
        log.setActorAccount(actorAccount);
        log.setAction(action);
        log.setCategory(classify(action, targetType));
        log.setTargetType(targetType);
        log.setTargetId(targetId);
        String sanitized = sanitize(detail);
        log.setDetail(sanitized == null || sanitized.length() <= 1024
                ? sanitized : sanitized.substring(0, 1024));
        log.setCreatedBy(actorAccount);
        return repository.save(log);
    }

    /** 动作分类：批量优先，其次连接管理，再次配置变更，其余为一般操作。 */
    public static String classify(String action, String targetType) {
        String a = action == null ? "" : action.toUpperCase(Locale.ROOT);
        String t = targetType == null ? "" : targetType.toUpperCase(Locale.ROOT);
        if (a.startsWith("BATCH_") || a.contains("_BATCH_") || t.contains("BATCH")) {
            return CATEGORY_BATCH;
        }
        if (a.contains("ROLE")) {
            // 角色权限变更属配置变更；须先于 PLATFORM_ 连接判定（PLATFORM_ROLE_* 非平台连接）
            return CATEGORY_CONFIGURATION;
        }
        if (a.contains("CONNECTION") || a.startsWith("PLATFORM_")
                || t.contains("CONNECTION")) {
            return CATEGORY_CONNECTION;
        }
        if (a.contains("CONFIG") || a.contains("SETTING") || a.contains("ROUTING")
                || a.contains("ZONE") || a.contains("EXCHANGE_RATE") || a.contains("BRAND")
                || a.contains("DASHBOARD") || a.contains("WARNING_RULE")
                || a.contains("SYNC_SETTINGS") || t.contains("CONFIG")
                || t.contains("SETTING") || t.contains("ROUTING")) {
            return CATEGORY_CONFIGURATION;
        }
        return CATEGORY_OPERATION;
    }

    /** 敏感字段脱敏：JSON、key=value、key: value、URL 参数与 Bearer/Basic 形态全覆盖。 */
    public static String sanitize(String detail) {
        if (detail == null) {
            return null;
        }
        String out = JSON_SENSITIVE.matcher(detail).replaceAll("$1[REDACTED]$2");
        out = KV_SENSITIVE.matcher(out).replaceAll("$1[REDACTED]");
        return BEARER.matcher(out).replaceAll("$1 [REDACTED]");
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
