package com.fleexspace.platform.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.domain.AuditLog;
import com.fleexspace.platform.repo.AnnouncementAttachmentRepository;
import com.fleexspace.platform.repo.AuditLogRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * 附件卷租户容量水位与巡检（D0014 容量口径落地）：租户已用 =
 * 公告附件 READY + QUARANTINED size_bytes 合计（文件体仍在卷上；
 * REMOVED 文件体已删、LEGACY_UNAVAILABLE 无文件体，均不计）
 * + 贡献者 SPI 分项（深挖二十五轮：充值凭证同卷合并计量，billing
 * 实现 {@link AttachmentCapacityContributor}；凭证无 REMOVED 态、
 * 无删除面，该分项只增不减，出清靠扩容调阈值，登记）。阈值默认 2GiB、
 * 告警水位默认 80%，均 env 可调（数值待 Justin 定，机制先行）；
 * 超限阻新上传（存前预检 + 存后按实际字节复检，超限删对象拒收）。
 *
 * <p>告警落点：接口异常队列绑连接（connection_id 非空 + shape 约束，
 * §2.7 不产生无主异常），容量告警无连接可绑、不伪造连接——落审计
 * （ANNOUNCEMENT_ATTACHMENT_CAPACITY_ALERT，24h 内同租户去重）+
 * 容量状态面呈现，巡检手动端点与调度同口径。备份本身归 Infra
 * （附件卷与 DB 协调备份，生产部署就绪清单第 7 项），本服务只做
 * 水位巡检与告警留痕，不冒充备份已执行。
 */
@Service
public class AttachmentCapacityService {

    public enum Level { NORMAL, WARN, EXCEEDED }

    public record CapacityStatus(long tenantId, long usedBytes, long limitBytes,
                                 long warnBytes, double usageRatio, String level,
                                 boolean uploadBlocked,
                                 java.util.Map<String, Long> breakdownBytes) {
    }

    public record PatrolResult(long tenantId, long usedBytes, long limitBytes,
                               double usageRatio, String level, boolean alertRaised) {
    }

    static final String ALERT_ACTION = "ANNOUNCEMENT_ATTACHMENT_CAPACITY_ALERT";
    private static final Duration ALERT_DEDUP_WINDOW = Duration.ofHours(24);

    private final AnnouncementAttachmentRepository attachmentRepository;
    private final AuditLogRepository auditLogRepository;
    private final AuditService auditService;
    private final List<AttachmentCapacityContributor> contributors;
    private final long limitBytes;
    private final double warnRatio;

    public AttachmentCapacityService(AnnouncementAttachmentRepository attachmentRepository,
                                     AuditLogRepository auditLogRepository,
                                     AuditService auditService,
                                     List<AttachmentCapacityContributor> contributors,
                                     @Value("${fleex.announcement.attachment.tenant-capacity-bytes:2147483648}")
                                     long limitBytes,
                                     @Value("${fleex.announcement.attachment.capacity-warn-ratio:0.8}")
                                     double warnRatio) {
        this.attachmentRepository = attachmentRepository;
        this.auditLogRepository = auditLogRepository;
        this.auditService = auditService;
        this.contributors = contributors == null ? List.of() : contributors;
        this.limitBytes = Math.max(1, limitBytes);
        this.warnRatio = warnRatio <= 0 || warnRatio >= 1 ? 0.8 : warnRatio;
    }

    @Transactional(readOnly = true)
    public CapacityStatus status(Long tenantId) {
        // 深挖四十轮：分项下发（announcement + 各贡献者），分项和恒等于
        // usedBytes——运营呈现不再只能解析巡检审计字符串。
        java.util.Map<String, Long> breakdown = new java.util.LinkedHashMap<>();
        Long sum = attachmentRepository.sumStoredBytesByTenantId(tenantId);
        breakdown.put("announcement", sum == null ? 0 : sum);
        for (AttachmentCapacityContributor contributor : contributors) {
            breakdown.put(contributor.name(), contributor.usedBytes(tenantId));
        }
        long used = breakdown.values().stream().mapToLong(Long::longValue).sum();
        return new CapacityStatus(tenantId, used, limitBytes, warnBytes(),
                ratio(used), levelOf(used).name(), used >= limitBytes, breakdown);
    }

    /** 上传预检：已达上限直接拒收，不落对象。 */
    @Transactional(readOnly = true)
    public void assertUploadAllowed(Long tenantId) {
        long used = usedBytes(tenantId);
        if (used >= limitBytes) {
            throw exceeded(used, 0);
        }
    }

    /** 存后复检：按实际字节计，超限由调用方删对象后拒收。 */
    @Transactional(readOnly = true)
    public void assertWithinCapacity(Long tenantId, long incomingBytes) {
        long used = usedBytes(tenantId);
        if (used + incomingBytes > limitBytes) {
            throw exceeded(used, incomingBytes);
        }
    }

    /**
     * 水位巡检：达告警水位（≥80%）落审计告警（24h 去重不刷屏），
     * 返回水位供调度/手动触发面呈现。出清路径：扩容调阈值（env）或
     * 处置存量附件（草稿移除/废弃公告后按保留口径清理，归运营）。
     */
    @Transactional
    public PatrolResult patrol(Long tenantId, String operator) {
        long used = usedBytes(tenantId);
        Level level = levelOf(used);
        boolean raised = false;
        if (level != Level.NORMAL && !alertedRecently(tenantId)) {
            auditService.record(tenantId, "SYSTEM", operator, ALERT_ACTION,
                    "AnnouncementAttachmentCapacity", String.valueOf(tenantId),
                    "usedBytes=" + used + breakdown(tenantId) + ", limitBytes=" + limitBytes
                            + ", usageRatio=" + ratio(used) + ", level=" + level.name()
                            + "；出清：扩容调阈值或处置存量公告附件（凭证无删除面、只增不减）");
            raised = true;
        }
        return new PatrolResult(tenantId, used, limitBytes, ratio(used),
                level.name(), raised);
    }

    private boolean alertedRecently(Long tenantId) {
        List<AuditLog> alerts = auditLogRepository
                .findByTenantIdAndActionOrderByCreatedAtAsc(tenantId, ALERT_ACTION);
        if (alerts.isEmpty()) {
            return false;
        }
        Instant last = alerts.get(alerts.size() - 1).getCreatedAt();
        return last != null && last.isAfter(Instant.now().minus(ALERT_DEDUP_WINDOW));
    }

    private long usedBytes(Long tenantId) {
        Long sum = attachmentRepository.sumStoredBytesByTenantId(tenantId);
        long used = sum == null ? 0 : sum;
        for (AttachmentCapacityContributor contributor : contributors) {
            used += contributor.usedBytes(tenantId);
        }
        return used;
    }

    /** 巡检审计分项：announcementBytes + 各贡献者分项（运营看清哪边占的）。 */
    private String breakdown(Long tenantId) {
        Long sum = attachmentRepository.sumStoredBytesByTenantId(tenantId);
        StringBuilder sb = new StringBuilder(", announcementBytes=")
                .append(sum == null ? 0 : sum);
        for (AttachmentCapacityContributor contributor : contributors) {
            sb.append(", ").append(contributor.name()).append("Bytes=")
                    .append(contributor.usedBytes(tenantId));
        }
        return sb.toString();
    }

    /**
     * 租户容量 advisory 事务锁（深挖二十五轮抽取）：定版短事务内取锁后
     * 复检容量，串行化跨公告/跨凭证并发上传。锁序恒为业务行→advisory，
     * 无反序路径、无环。须在事务内调用（xact 锁随事务释放）。
     */
    public void lockTenantCapacity(jakarta.persistence.EntityManager entityManager,
                                   Long tenantId) {
        entityManager.createNativeQuery("select pg_advisory_xact_lock(:k)")
                .setParameter("k", 0x464C_4500L + tenantId)
                .getSingleResult();
    }

    private long warnBytes() {
        return (long) Math.ceil(limitBytes * warnRatio);
    }

    private Level levelOf(long used) {
        if (used >= limitBytes) {
            return Level.EXCEEDED;
        }
        return used >= warnBytes() ? Level.WARN : Level.NORMAL;
    }

    private double ratio(long used) {
        return Math.round(used * 10000.0 / limitBytes) / 10000.0;
    }

    private BizException exceeded(long used, long incomingBytes) {
        return new BizException(ErrorCode.VALIDATION_FAILED,
                "附件卷租户容量已达上限，拒绝新上传: usedBytes=" + used
                        + ", incomingBytes=" + incomingBytes
                        + ", limitBytes=" + limitBytes);
    }
}
