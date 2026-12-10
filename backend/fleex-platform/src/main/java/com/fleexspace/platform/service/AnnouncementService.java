package com.fleexspace.platform.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.domain.Announcement;
import com.fleexspace.platform.domain.AnnouncementAck;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.repo.AnnouncementAckRepository;
import com.fleexspace.platform.repo.AnnouncementRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 公告模块（P0010 已批准并入规格 §10.4）：运营方（OMP）向客户（OMS）的单向广播。
 *
 * <p>状态机（三态，流转细则按 P0010 开放项 1 建议口径、Justin 2026-12-10 拍板）：
 * 草稿 --发布--> 已发布 --废弃--> 已废弃；草稿可直接废弃；已发布不可直接编辑
 * （改内容 = 废弃 + 新建，服务端拦截）；已废弃为终态、不恢复；**不设物理删除**
 * （本服务与两端控制器均无删除面）。仅立即发布：发布时间 = 发布动作时刻，不做定时。
 *
 * <p>受众（开放项 4/6 建议口径）：全部客户 / 指定客户（目标集取自客户主数据，
 * 存在性由 OMP 控制器经 CustomerService 校验后传入）；客户内全账号同见、不做
 * 角色过滤——可见性只按账号归属客户判定（OmsAccountService 定界，不接受自报
 * customerId）。
 *
 * <p>OMS 展示（开放项 2 建议口径）：公告区列表 = 该客户可见的已发布公告；
 * 弹窗待确认集 = 可见集 − 本账号已确认集（AnnouncementAck 按账号维度落痕，
 * 确认后不再弹窗；永久展示者常驻公告区、弹窗同样只出现一次）。一期不做已读
 * 回执（开放项 3）：ack 只支撑弹窗去重，OMP 侧不呈现已读数。
 *
 * <p>附件边界：本服务只落附件**元数据**（文件名/扩展名/大小）与规格校验
 * （扩展名白名单、单个 ≤10MB、每条 ≤10 个，批次Y §五实测）；文件本体上传与
 * 存储不在本包范围，前端上传通道与对象存储另行排包。
 *
 * <p>与 SystemSettingService 的分工：其公告方法为 TC-WP01-014 服务层旧口径
 * （仅标题/正文/发布），本服务是 P0010 定案后的完整口径（受众/附件/状态机/
 * OMS 展示），两端 REST 面一律走本服务；旧方法保留兼容既有服务层测试。
 */
@Service
public class AnnouncementService {

    /** 附件规格（批次Y §五实测）：扩展名白名单（小写比对）。 */
    public static final Set<String> ATTACHMENT_EXTENSIONS = Set.of(
            "zip", "rar", "xlsx", "docx", "pdf", "png", "jpeg", "jpg", "mp4");
    /** 单个附件大小上限：10MB。 */
    public static final long ATTACHMENT_MAX_BYTES = 10L * 1024 * 1024;
    /** 每条公告附件个数上限。 */
    public static final int ATTACHMENT_MAX_COUNT = 10;

    /** 附件元数据（文件本体不在本包范围，见类注）。 */
    public record Attachment(String fileName, String extension, long sizeBytes) {
    }

    public record SaveCommand(String title, String contentHtml, Announcement.Audience audience,
                              Set<Long> targetCustomerIds, boolean permanent,
                              List<Attachment> attachments) {
    }

    private final AnnouncementRepository announcementRepository;
    private final AnnouncementAckRepository ackRepository;
    private final OmsAccountService omsAccountService;
    private final AuditService auditService;

    public AnnouncementService(AnnouncementRepository announcementRepository,
                               AnnouncementAckRepository ackRepository,
                               OmsAccountService omsAccountService,
                               AuditService auditService) {
        this.announcementRepository = announcementRepository;
        this.ackRepository = ackRepository;
        this.omsAccountService = omsAccountService;
        this.auditService = auditService;
    }

    // ---------- OMP 发布面 ----------

    @Transactional
    public Announcement create(Long tenantId, SaveCommand cmd, String operator) {
        Validated validated = validate(cmd);
        Announcement a = new Announcement();
        a.setTenantId(tenantId);
        a.setCreatedBy(operator);
        apply(a, cmd, validated);
        a.setStatus(Announcement.Status.DRAFT);
        Announcement saved = announcementRepository.save(a);
        auditService.record(tenantId, "EMPLOYEE", operator, "ANNOUNCEMENT_CREATED",
                "Announcement", String.valueOf(saved.getId()), "title=" + saved.getTitle());
        return saved;
    }

    /** 编辑：仅草稿可改；已发布拦截（改内容走废弃 + 新建）、已废弃终态拦截。 */
    @Transactional
    public Announcement update(Long tenantId, Long announcementId, SaveCommand cmd, String operator) {
        Announcement a = get(tenantId, announcementId);
        if (a.getStatus() == Announcement.Status.PUBLISHED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "已发布公告不可直接编辑，请废弃后新建: " + announcementId);
        }
        if (a.getStatus() == Announcement.Status.DISCARDED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "已废弃公告为终态，不可编辑: " + announcementId);
        }
        apply(a, cmd, validate(cmd));
        a.setUpdatedBy(operator);
        Announcement saved = announcementRepository.save(a);
        auditService.record(tenantId, "EMPLOYEE", operator, "ANNOUNCEMENT_UPDATED",
                "Announcement", String.valueOf(saved.getId()), "title=" + saved.getTitle());
        return saved;
    }

    /** 发布：仅草稿可发布，发布时间 = 发布动作时刻（仅立即发布，不做定时）。 */
    @Transactional
    public Announcement publish(Long tenantId, Long announcementId, String operator) {
        Announcement a = get(tenantId, announcementId);
        if (a.getStatus() != Announcement.Status.DRAFT) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "只有草稿公告可发布，当前: " + a.getStatus());
        }
        a.setStatus(Announcement.Status.PUBLISHED);
        a.setPublishedAt(Instant.now());
        a.setUpdatedBy(operator);
        Announcement saved = announcementRepository.save(a);
        auditService.record(tenantId, "EMPLOYEE", operator, "ANNOUNCEMENT_PUBLISHED",
                "Announcement", String.valueOf(saved.getId()), null);
        return saved;
    }

    /** 废弃：草稿/已发布均可废弃；已废弃为终态（废弃 ≠ 删除，记录留痕可查）。 */
    @Transactional
    public Announcement discard(Long tenantId, Long announcementId, String operator) {
        Announcement a = get(tenantId, announcementId);
        if (a.getStatus() == Announcement.Status.DISCARDED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "已废弃公告为终态，不可重复废弃: " + announcementId);
        }
        a.setStatus(Announcement.Status.DISCARDED);
        a.setUpdatedBy(operator);
        Announcement saved = announcementRepository.save(a);
        auditService.record(tenantId, "EMPLOYEE", operator, "ANNOUNCEMENT_DISCARDED",
                "Announcement", String.valueOf(saved.getId()), null);
        return saved;
    }

    @Transactional(readOnly = true)
    public Announcement get(Long tenantId, Long announcementId) {
        return announcementRepository.findByTenantIdAndId(tenantId, announcementId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "公告不存在: " + announcementId));
    }

    /**
     * OMP 公告设置列表（批次X §二实测筛选）：状态 / 名称（实测筛选项名「模板名称」，
     * 与公告名称同一字段）/ 创建时间窗 [from, to] 双闭；创建时间倒序。
     */
    @Transactional(readOnly = true)
    public List<Announcement> listForOmp(Long tenantId, Announcement.Status status, String keyword,
                                         Instant createdFrom, Instant createdTo) {
        if (createdFrom != null && createdTo != null && createdFrom.isAfter(createdTo)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "创建时间窗非法：from 不得晚于 to");
        }
        String kw = keyword == null || keyword.isBlank() ? null : keyword.trim().toLowerCase(Locale.ROOT);
        return announcementRepository.findByTenantIdOrderByCreatedAtDesc(tenantId).stream()
                .filter(a -> status == null || a.getStatus() == status)
                .filter(a -> kw == null || a.getTitle().toLowerCase(Locale.ROOT).contains(kw))
                .filter(a -> createdFrom == null || !a.getCreatedAt().isBefore(createdFrom))
                .filter(a -> createdTo == null || !a.getCreatedAt().isAfter(createdTo))
                .toList();
    }

    public List<Attachment> attachmentsOf(Announcement announcement) {
        return AnnouncementAttachmentsCodec.decode(announcement.getAttachmentsJson());
    }

    // ---------- OMS 展示面 ----------

    /** 公告区列表：账号归属客户可见的已发布公告（发布时间倒序），草稿/已废弃不可见。 */
    @Transactional(readOnly = true)
    public List<Announcement> listVisibleForOms(Long tenantId, String account) {
        OmsAccount acc = omsAccountService.getAccount(tenantId, account);
        return visibleForCustomer(tenantId, acc.getCustomerId());
    }

    /**
     * 弹窗待确认集：本账号可见且尚未确认的已发布公告（发布时间倒序）。
     * 永久展示者也在本集内——弹窗只出现一次，常驻靠公告区列表（见类注）。
     */
    @Transactional(readOnly = true)
    public List<Announcement> listPopupPending(Long tenantId, String account) {
        OmsAccount acc = omsAccountService.getAccount(tenantId, account);
        Set<Long> ackedIds = new HashSet<>();
        ackRepository.findByTenantIdAndAccount(tenantId, account)
                .forEach(ack -> ackedIds.add(ack.getAnnouncementId()));
        return visibleForCustomer(tenantId, acc.getCustomerId()).stream()
                .filter(a -> !ackedIds.contains(a.getId()))
                .toList();
    }

    /**
     * 弹窗确认回写（账号维度）：公告须对本账号客户可见且已发布，否则 404 不泄露
     * 存在性；重复确认幂等（保留首次确认时刻，不重复落痕）。
     */
    @Transactional
    public AnnouncementAck acknowledge(Long tenantId, String account, Long announcementId) {
        OmsAccount acc = omsAccountService.getAccount(tenantId, account);
        Announcement a = announcementRepository.findByTenantIdAndId(tenantId, announcementId)
                .filter(x -> x.getStatus() == Announcement.Status.PUBLISHED
                        && visibleTo(x, acc.getCustomerId()))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "公告不存在: " + announcementId));
        return ackRepository.findByTenantIdAndAnnouncementIdAndAccount(tenantId, a.getId(), account)
                .orElseGet(() -> {
                    AnnouncementAck ack = new AnnouncementAck();
                    ack.setTenantId(tenantId);
                    ack.setAnnouncementId(a.getId());
                    ack.setAccount(account);
                    ack.setCustomerId(acc.getCustomerId());
                    ack.setConfirmedAt(Instant.now());
                    AnnouncementAck saved = ackRepository.save(ack);
                    auditService.record(tenantId, "OMS_ACCOUNT", account, "ANNOUNCEMENT_ACKED",
                            "Announcement", String.valueOf(a.getId()), null);
                    return saved;
                });
    }

    private List<Announcement> visibleForCustomer(Long tenantId, Long customerId) {
        return announcementRepository
                .findByTenantIdAndStatusOrderByPublishedAtDesc(tenantId, Announcement.Status.PUBLISHED)
                .stream()
                .filter(a -> visibleTo(a, customerId))
                .toList();
    }

    private boolean visibleTo(Announcement a, Long customerId) {
        return a.getAudience() == Announcement.Audience.ALL
                || a.getTargetCustomerIds().contains(customerId);
    }

    // ---------- 校验 ----------

    private record Validated(Announcement.Audience audience, Set<Long> targetCustomerIds,
                             List<Attachment> attachments) {
    }

    private Validated validate(SaveCommand cmd) {
        Announcement.Audience audience = cmd.audience() == null ? Announcement.Audience.ALL : cmd.audience();
        Set<Long> targets = cmd.targetCustomerIds() == null ? Set.of() : new HashSet<>(cmd.targetCustomerIds());
        if (audience == Announcement.Audience.SPECIFIC && targets.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "指定客户时目标客户集不能为空");
        }
        if (audience == Announcement.Audience.ALL) {
            // 全部客户口径下目标集无意义，落库恒为空集（防旧目标集残留串面）
            targets = Set.of();
        }
        List<Attachment> attachments = cmd.attachments() == null ? List.of() : cmd.attachments();
        if (attachments.size() > ATTACHMENT_MAX_COUNT) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "附件最多 " + ATTACHMENT_MAX_COUNT + " 个，当前: " + attachments.size());
        }
        for (Attachment att : attachments) {
            if (att.fileName() == null || att.fileName().isBlank()) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "附件文件名不能为空");
            }
            String ext = att.extension() == null ? "" : att.extension().toLowerCase(Locale.ROOT);
            if (!ATTACHMENT_EXTENSIONS.contains(ext)) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "附件扩展名不支持: " + att.extension());
            }
            if (att.sizeBytes() < 0) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "附件大小非法: " + att.fileName());
            }
            if (att.sizeBytes() > ATTACHMENT_MAX_BYTES) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "附件大小超过上限 10MB: " + att.fileName());
            }
        }
        return new Validated(audience, targets, attachments);
    }

    private void apply(Announcement a, SaveCommand cmd, Validated validated) {
        // title/contentHtml 的必填由控制器 BV 先行校验（公告名称不能为空），此处统一落值
        a.setTitle(cmd.title());
        a.setContentHtml(cmd.contentHtml());
        a.setPermanent(cmd.permanent());
        a.setAudience(validated.audience());
        // 防御性拷贝：不可变集合落实体集合字段会在 merge 时炸（同 OmsAccountService 口径）
        a.setTargetCustomerIds(new HashSet<>(validated.targetCustomerIds()));
        a.setAttachmentsJson(AnnouncementAttachmentsCodec.encode(validated.attachments()));
    }
}
