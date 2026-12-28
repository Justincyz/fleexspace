package com.fleexspace.platform.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.domain.Announcement;
import com.fleexspace.platform.domain.AnnouncementAttachment;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.repo.AnnouncementAttachmentRepository;
import com.fleexspace.platform.repo.AnnouncementRepository;
import com.fleexspace.platform.service.attachment.AnnouncementAttachmentStorage;
import com.fleexspace.platform.service.attachment.AttachmentContentValidator;
import com.fleexspace.platform.service.attachment.AttachmentVirusScanner;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 公告附件文件体服务（评估《公告附件文件体上传通道评估-20261213》推荐形态，
 * Justin 2026-12-13 批准本地持久卷首发 + 存储抽象）。
 *
 * <p>流程（与公告保存解耦、附件先绑定草稿）：保存草稿 → 逐个流式上传
 * （实际字节计数、文件头校验、扫描）→ 草稿期可移除 → 发布时复检（数量/
 * 状态/扫描/对象存在）→ 已发布不可增删（改附件走废弃 + 新建）→ 废弃后
 * OMS 立即失去下载权、附件随记录保留不物理删除。存量元数据回填行
 * （LEGACY_UNAVAILABLE）无文件体、不可下载，不伪造下载入口。
 *
 * <p>下载一律经后端鉴权代理：OMP 按公告权限（控制器层校验节点）可追溯
 * 下载草稿/已发布/已废弃附件；OMS 每次按令牌账号归属客户复检已发布 +
 * 受众可见 + 附件 READY，不可见统一 404 不泄露存在性。storage_key 永不
 * 出服务端。上传/移除/下载全写审计（不记录存储键与文件内容）。
 *
 * <p>病毒扫描：自建 ClamAV 已定案（D0014 §6、D0017 B4）——
 * scan.provider=clamav 装配真实扫描且 require-scan 强制生效；
 * 未配置扫描服务时状态如实落 NOT_SCANNED，
 * {@code require-scan=true} 时 fail-closed（未扫描不可发布）；扫描命中
 * 恒隔离（QUARANTINED，不可发布/下载）。
 *
 * <p>深挖二十三轮两段式定版（§146 登记「公告附件两段式同法」，照凭证
 * §146 版）：此前上传无事务无行锁，计数/草稿校验在落盘+扫描（秒级窗口）
 * 之前——存量 9 件双并发可落 11 件、扫描中途发布后仍可追加未经发布复检
 * 的附件（发布前复检只是发布瞬间快照，拦不住发布后落行）、落行与审计
 * 不同事务、RuntimeException 不清文件留孤儿。现第一段无锁落盘/校验/
 * 扫描，第二段短事务锁公告行（与 publish/discard/update 同锁）复核
 * 草稿/计数/容量后落行+审计同事务；容量复核另取租户 advisory 锁串行化
 * 跨公告并发（锁序公告行→advisory）；定版段任何异常删文件再抛。移除
 * 同取公告行锁（与发布串行化），删文件移到事务提交后（回滚不丢文件体）。
 * 残余：进程落盘后定版前崩溃仍留孤儿文件，由孤儿对账清理（本轮同包）。
 */
@Service
public class AnnouncementAttachmentService {

    private final AnnouncementRepository announcementRepository;
    private final AnnouncementAttachmentRepository attachmentRepository;
    private final AnnouncementAttachmentStorage storage;
    private final AttachmentVirusScanner virusScanner;
    private final OmsAccountService omsAccountService;
    private final AuditService auditService;
    private final AttachmentCapacityService capacityService;
    private final TransactionTemplate tx;
    private final boolean requireScan;

    @PersistenceContext
    private EntityManager entityManager;

    public AnnouncementAttachmentService(AnnouncementRepository announcementRepository,
                                         AnnouncementAttachmentRepository attachmentRepository,
                                         AnnouncementAttachmentStorage storage,
                                         AttachmentVirusScanner virusScanner,
                                         OmsAccountService omsAccountService,
                                         AuditService auditService,
                                         AttachmentCapacityService capacityService,
                                         PlatformTransactionManager transactionManager,
                                         @Value("${fleex.announcement.attachment.require-scan:false}")
                                         boolean requireScan,
                                         @Value("${fleex.announcement.attachment.scan.provider:noop}")
                                         String scanProvider) {
        this.announcementRepository = announcementRepository;
        this.attachmentRepository = attachmentRepository;
        this.storage = storage;
        this.virusScanner = virusScanner;
        this.omsAccountService = omsAccountService;
        this.auditService = auditService;
        this.capacityService = capacityService;
        this.tx = new TransactionTemplate(transactionManager);
        // provider=clamav 时 require-scan 强制生效（D0017 B4）：已装配真实
        // 扫描的环境不允许未扫描附件发布，不依赖运维另记开关
        this.requireScan = requireScan || "clamav".equalsIgnoreCase(scanProvider);
    }

    /** 下载载荷：文件体流 + 呈现元数据（调用方负责关流）。 */
    public record Download(String fileName, String contentType, long sizeBytes, InputStream body) {
    }

    // ---------- 读面 ----------

    /** OMP 附件清单：READY / QUARANTINED / LEGACY_UNAVAILABLE（REMOVED 不呈现）。 */
    @Transactional(readOnly = true)
    public List<AnnouncementAttachment> listForOmp(Long tenantId, Long announcementId) {
        return attachmentRepository
                .findByTenantIdAndAnnouncementIdOrderBySortOrderAscIdAsc(tenantId, announcementId)
                .stream()
                .filter(a -> a.getStatus() != AnnouncementAttachment.Status.REMOVED)
                .toList();
    }

    /** OMS 附件清单：READY + LEGACY_UNAVAILABLE（后者 downloadable=false 明示）。 */
    @Transactional(readOnly = true)
    public List<AnnouncementAttachment> listForOms(Long tenantId, Long announcementId) {
        return attachmentRepository
                .findByTenantIdAndAnnouncementIdOrderBySortOrderAscIdAsc(tenantId, announcementId)
                .stream()
                .filter(a -> a.getStatus() == AnnouncementAttachment.Status.READY
                        || a.getStatus() == AnnouncementAttachment.Status.LEGACY_UNAVAILABLE)
                .toList();
    }

    /** 列表页批量取附件（按公告 id 分组，OMP 口径过滤 REMOVED）。 */
    @Transactional(readOnly = true)
    public Map<Long, List<AnnouncementAttachment>> listForOmpBatch(
            Long tenantId, Collection<Long> announcementIds) {
        if (announcementIds.isEmpty()) {
            return Map.of();
        }
        return attachmentRepository
                .findByTenantIdAndAnnouncementIdInOrderBySortOrderAscIdAsc(tenantId, announcementIds)
                .stream()
                .filter(a -> a.getStatus() != AnnouncementAttachment.Status.REMOVED)
                .collect(Collectors.groupingBy(AnnouncementAttachment::getAnnouncementId));
    }

    /** 列表页批量取附件（按公告 id 分组，OMS 口径）。 */
    @Transactional(readOnly = true)
    public Map<Long, List<AnnouncementAttachment>> listForOmsBatch(
            Long tenantId, Collection<Long> announcementIds) {
        if (announcementIds.isEmpty()) {
            return Map.of();
        }
        return attachmentRepository
                .findByTenantIdAndAnnouncementIdInOrderBySortOrderAscIdAsc(tenantId, announcementIds)
                .stream()
                .filter(a -> a.getStatus() == AnnouncementAttachment.Status.READY
                        || a.getStatus() == AnnouncementAttachment.Status.LEGACY_UNAVAILABLE)
                .collect(Collectors.groupingBy(AnnouncementAttachment::getAnnouncementId));
    }

    /** 附件容量汇总（深挖三十九轮，与工单附件 summary 同形）：前端呈现
     * 上传进度/剩余名额的真实上限来源，不臆造。 */
    public record Summary(long count, long totalSizeBytes, int maxCount,
                          long maxFileSizeBytes, int remainingCount) {
    }

    private Summary summarize(List<AnnouncementAttachment> attachments) {
        long total = attachments.stream().mapToLong(AnnouncementAttachment::getSizeBytes).sum();
        int remaining = Math.max(0, AnnouncementService.ATTACHMENT_MAX_COUNT - attachments.size());
        return new Summary(attachments.size(), total, AnnouncementService.ATTACHMENT_MAX_COUNT,
                AnnouncementService.ATTACHMENT_MAX_BYTES, remaining);
    }

    /** OMP 汇总：公告须属本租户（他租户统一 404），口径同 OMP 清单。 */
    @Transactional(readOnly = true)
    public Summary summaryForOmp(Long tenantId, Long announcementId) {
        getAnnouncement(tenantId, announcementId);
        return summarize(listForOmp(tenantId, announcementId));
    }

    /** OMS 汇总：已发布 + 受众可见才可见，不可见统一 404（同下载定界）。 */
    @Transactional(readOnly = true)
    public Summary summaryForOms(Long tenantId, String account, Long announcementId) {
        OmsAccount acc = omsAccountService.getAccount(tenantId, account);
        announcementRepository.findByTenantIdAndId(tenantId, announcementId)
                .filter(a -> a.getStatus() == Announcement.Status.PUBLISHED
                        && (a.getAudience() == Announcement.Audience.ALL
                        || a.getTargetCustomerIds().contains(acc.getCustomerId())))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "公告不存在: " + announcementId));
        return summarize(listForOms(tenantId, announcementId));
    }

    // ---------- 上传 / 移除（草稿期） ----------

    /**
     * 草稿附件上传：流式接收（实际字节 ≤10MB）→ 内容校验 → 病毒扫描 →
     * 落行。校验失败清理已存对象、不留行；扫描命中落 QUARANTINED 行
     * （文件体保留隔离、不可发布/下载，移除时删除）。
     */
    public AnnouncementAttachment upload(Long tenantId, Long announcementId, String rawFileName,
                                         InputStream body, String operator) {
        Announcement announcement = getAnnouncement(tenantId, announcementId);
        requireDraft(announcement, "上传附件");
        AttachmentContentValidator.FileNameCheck name =
                AttachmentContentValidator.checkFileName(rawFileName);
        long existing = attachmentRepository.countByTenantIdAndAnnouncementIdAndStatusNot(
                tenantId, announcementId, AnnouncementAttachment.Status.REMOVED);
        capacityService.assertUploadAllowed(tenantId);
        if (existing >= AnnouncementService.ATTACHMENT_MAX_COUNT) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "附件最多 " + AnnouncementService.ATTACHMENT_MAX_COUNT + " 个");
        }
        AnnouncementAttachmentStorage.StoredObject stored;
        try {
            stored = storage.store(body, AnnouncementService.ATTACHMENT_MAX_BYTES);
        } catch (AnnouncementAttachmentStorage.AttachmentTooLargeException e) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "附件大小超过上限 10MB: " + name.fileName());
        } catch (IOException e) {
            throw new UncheckedIOException("附件存储失败", e);
        }
        try {
            capacityService.assertWithinCapacity(tenantId, stored.sizeBytes());
            try (InputStream in = storage.open(stored.storageKey())) {
                AttachmentContentValidator.checkContent(name.extension(), stored.sizeBytes(), in);
            }
            AttachmentVirusScanner.ScanResult scan;
            try (InputStream in = storage.open(stored.storageKey())) {
                scan = virusScanner.scan(name.fileName(), in);
            } catch (IOException e) {
                // fail-closed 明示（D0014 §6）：扫描不可用拒收，不落行、
                // 已存对象由外层 catch 清理；不以 500 通用错掩盖原因
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "病毒扫描未完成，附件拒收（fail-closed）: " + name.fileName());
            }
            AnnouncementAttachment att = new AnnouncementAttachment();
            att.setTenantId(tenantId);
            att.setAnnouncementId(announcementId);
            att.setFileName(name.fileName());
            att.setExtension(name.extension());
            att.setContentType(AttachmentContentValidator.contentTypeOf(name.extension()));
            att.setSizeBytes(stored.sizeBytes());
            att.setSha256(stored.sha256());
            att.setStorageProvider(storage.provider());
            att.setStorageKey(stored.storageKey());
            att.setScanStatus(scan.status());
            att.setScanDetail(scan.detail());
            att.setStatus(scan.status() == AnnouncementAttachment.ScanStatus.INFECTED
                    ? AnnouncementAttachment.Status.QUARANTINED
                    : AnnouncementAttachment.Status.READY);
            att.setUploadedBy(operator);
            att.setCreatedBy(operator);
            // 第二段定版（深挖二十三轮）：短事务锁公告行复核后落行+审计同事务
            return tx.execute(status -> {
                Announcement locked = announcementRepository
                        .findByTenantIdAndIdLocked(tenantId, announcementId)
                        .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                                "公告不存在: " + announcementId));
                requireDraft(locked, "上传附件");
                long current = attachmentRepository.countByTenantIdAndAnnouncementIdAndStatusNot(
                        tenantId, announcementId, AnnouncementAttachment.Status.REMOVED);
                if (current >= AnnouncementService.ATTACHMENT_MAX_COUNT) {
                    throw new BizException(ErrorCode.VALIDATION_FAILED,
                            "附件最多 " + AnnouncementService.ATTACHMENT_MAX_COUNT + " 个");
                }
                // 容量串行化：租户 advisory 事务锁（锁序公告行→advisory；
                // 深挖二十五轮抽至容量服务，凭证定版同锁同序）
                capacityService.lockTenantCapacity(entityManager, tenantId);
                capacityService.assertWithinCapacity(tenantId, stored.sizeBytes());
                att.setSortOrder((int) current);
                AnnouncementAttachment saved = attachmentRepository.save(att);
                auditService.record(tenantId, "EMPLOYEE", operator,
                        "ANNOUNCEMENT_ATTACHMENT_UPLOADED",
                        "AnnouncementAttachment", String.valueOf(saved.getId()),
                        "announcementId=" + announcementId + ", fileName=" + saved.getFileName()
                                + ", sizeBytes=" + saved.getSizeBytes()
                                + ", scanStatus=" + saved.getScanStatus()
                                + ", status=" + saved.getStatus());
                return saved;
            });
        } catch (BizException e) {
            deleteQuietly(stored.storageKey());
            throw e;
        } catch (IOException e) {
            deleteQuietly(stored.storageKey());
            throw new UncheckedIOException("附件校验失败", e);
        } catch (RuntimeException e) {
            // 定版段落行/审计等非 Biz 异常同样清文件，不留孤儿文件
            deleteQuietly(stored.storageKey());
            throw e;
        }
    }

    /** 草稿附件移除：标 REMOVED 留痕 + 删除文件体；已发布/已废弃不可移除。 */
    @Transactional
    public AnnouncementAttachment remove(Long tenantId, Long announcementId, Long attachmentId,
                                         String operator) {
        // 深挖二十三轮：取公告行锁与发布串行化（此前无锁，发布后并发移除可
        // 删掉已发布附件文件体）；删文件移到提交后，事务回滚不丢文件体。
        Announcement announcement = announcementRepository
                .findByTenantIdAndIdLocked(tenantId, announcementId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "公告不存在: " + announcementId));
        requireDraft(announcement, "移除附件");
        AnnouncementAttachment att = attachmentRepository
                .findByTenantIdAndAnnouncementIdAndId(tenantId, announcementId, attachmentId)
                .filter(a -> a.getStatus() != AnnouncementAttachment.Status.REMOVED)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "附件不存在: " + attachmentId));
        att.setStatus(AnnouncementAttachment.Status.REMOVED);
        att.setRemovedAt(Instant.now());
        att.setRemovedBy(operator);
        att.setUpdatedBy(operator);
        AnnouncementAttachment saved = attachmentRepository.save(att);
        String storageKey = saved.getStorageKey();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                deleteQuietly(storageKey);
            }
        });
        auditService.record(tenantId, "EMPLOYEE", operator, "ANNOUNCEMENT_ATTACHMENT_REMOVED",
                "AnnouncementAttachment", String.valueOf(saved.getId()),
                "announcementId=" + announcementId + ", fileName=" + saved.getFileName());
        return saved;
    }

    // ---------- 发布复检 ----------

    /**
     * 发布复检（AnnouncementService.publish 调用）：附件数 ≤10、无隔离附件、
     * READY 对象在存储中存在、require-scan 时未扫描拦截。存量不可用行
     * 不阻塞发布（历史元数据，需要时重新上传）。
     */
    @Transactional(readOnly = true)
    public void validatePublishable(Long tenantId, Long announcementId) {
        List<AnnouncementAttachment> attachments = listForOmp(tenantId, announcementId);
        if (attachments.size() > AnnouncementService.ATTACHMENT_MAX_COUNT) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "附件最多 " + AnnouncementService.ATTACHMENT_MAX_COUNT
                            + " 个，当前: " + attachments.size());
        }
        for (AnnouncementAttachment att : attachments) {
            if (att.getStatus() == AnnouncementAttachment.Status.QUARANTINED) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "附件扫描未通过，不可发布: " + att.getFileName());
            }
            if (att.getStatus() == AnnouncementAttachment.Status.READY) {
                if (!storage.exists(att.getStorageKey())) {
                    throw new BizException(ErrorCode.VALIDATION_FAILED,
                            "附件文件体缺失，不可发布: " + att.getFileName());
                }
                if (requireScan
                        && att.getScanStatus() != AnnouncementAttachment.ScanStatus.PASSED) {
                    throw new BizException(ErrorCode.VALIDATION_FAILED,
                            "附件未完成病毒扫描，不可发布: " + att.getFileName());
                }
            }
        }
    }

    // ---------- 下载（后端鉴权代理） ----------

    /** OMP 追溯下载：草稿/已发布/已废弃均可（权限节点由控制器校验）；仅 READY。 */
    public Download downloadForOmp(Long tenantId, Long announcementId, Long attachmentId,
                                   String operator) {
        getAnnouncement(tenantId, announcementId);
        AnnouncementAttachment att = attachmentRepository
                .findByTenantIdAndAnnouncementIdAndId(tenantId, announcementId, attachmentId)
                .filter(AnnouncementAttachment::isDownloadable)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "附件不存在: " + attachmentId));
        Download download = open(att);
        auditService.record(tenantId, "EMPLOYEE", operator, "ANNOUNCEMENT_ATTACHMENT_DOWNLOADED",
                "AnnouncementAttachment", String.valueOf(att.getId()),
                "announcementId=" + announcementId + ", fileName=" + att.getFileName() + ", via=OMP");
        return download;
    }

    /**
     * OMS 下载：账号归属客户复检——公告须已发布且受众可见、附件须 READY
     * 且属于该公告；任一不满足统一 404 不泄露存在性。废弃后立即失权。
     */
    public Download downloadForOms(Long tenantId, String account, Long announcementId,
                                   Long attachmentId) {
        OmsAccount acc = omsAccountService.getAccount(tenantId, account);
        Announcement announcement = announcementRepository.findByTenantIdAndId(tenantId, announcementId)
                .filter(a -> a.getStatus() == Announcement.Status.PUBLISHED
                        && (a.getAudience() == Announcement.Audience.ALL
                        || a.getTargetCustomerIds().contains(acc.getCustomerId())))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "公告不存在: " + announcementId));
        AnnouncementAttachment att = attachmentRepository
                .findByTenantIdAndAnnouncementIdAndId(tenantId, announcement.getId(), attachmentId)
                .filter(AnnouncementAttachment::isDownloadable)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "附件不存在: " + attachmentId));
        Download download = open(att);
        auditService.record(tenantId, "OMS_ACCOUNT", account, "ANNOUNCEMENT_ATTACHMENT_DOWNLOADED",
                "AnnouncementAttachment", String.valueOf(att.getId()),
                "announcementId=" + announcementId + ", fileName=" + att.getFileName() + ", via=OMS");
        return download;
    }

    private Download open(AnnouncementAttachment att) {
        try {
            return new Download(att.getFileName(), att.getContentType(), att.getSizeBytes(),
                    storage.open(att.getStorageKey()));
        } catch (IOException e) {
            // 元数据在、对象缺失（对账缺口）：对客户面统一 404，不泄露存储细节
            throw new BizException(ErrorCode.NOT_FOUND, "附件不存在: " + att.getId());
        }
    }

    private Announcement getAnnouncement(Long tenantId, Long announcementId) {
        return announcementRepository.findByTenantIdAndId(tenantId, announcementId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "公告不存在: " + announcementId));
    }

    private void requireDraft(Announcement announcement, String action) {
        if (announcement.getStatus() != Announcement.Status.DRAFT) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "只有草稿公告可" + action + "，当前: " + announcement.getStatus());
        }
    }

    private void deleteQuietly(String storageKey) {
        try {
            storage.delete(storageKey);
        } catch (IOException ignored) {
            // 清理失败留孤儿对象，由对账/清理任务处置（评估 §3.5），不掩盖主流程结果
        }
    }
}
