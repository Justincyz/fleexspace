package com.fleexspace.masterdata.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.WorkTicket;
import com.fleexspace.masterdata.domain.WorkTicketAttachment;
import com.fleexspace.masterdata.repo.WorkTicketAttachmentRepository;
import com.fleexspace.masterdata.repo.WorkTicketRepository;
import com.fleexspace.platform.domain.AnnouncementAttachment;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.service.AnnouncementService;
import com.fleexspace.platform.service.AttachmentCapacityService;
import com.fleexspace.platform.service.AuditService;
import com.fleexspace.platform.service.OmsAccountService;
import com.fleexspace.platform.service.attachment.AnnouncementAttachmentStorage;
import com.fleexspace.platform.service.attachment.AttachmentContentValidator;
import com.fleexspace.platform.service.attachment.AttachmentVirusScanner;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;

/**
 * 工单附件文件体服务（深挖三十七轮，承接 §156 登记）：同公告附件/充值凭证
 * 口径——流式接收（实际字节 ≤10MB）→ 文件头校验 → ClamAV 扫描
 * （fail-closed：扫描不可用拒收不落行；命中落 QUARANTINED 不可下载；
 * provider=clamav 时 require-scan 强制）→ 两段式定版（短事务锁工单行复核
 * 定界/非终态/计数 + 容量 advisory 锁复检后落行+审计同事务，异常删文件）。
 * 存储/校验/扫描/容量组件复用公告附件同一套，不另造通道。
 *
 * <p>定界：OMS 本客户工单（账号定归属）、OMP 监管面、WMS 本仓工单；
 * 他客户/他仓统一 404 不泄露存在性。终态工单不可再传（举证定版）；
 * 单单最多 {@value #MAX_COUNT} 份。上传/下载全写审计（不记录存储键）。
 */
@Service
public class WorkTicketAttachmentService {

    public static final int MAX_COUNT = 10;

    public enum Scope { OMS, OMP, WMS }

    private final WorkTicketRepository ticketRepository;
    private final WorkTicketAttachmentRepository attachmentRepository;
    private final AnnouncementAttachmentStorage storage;
    private final AttachmentVirusScanner virusScanner;
    private final OmsAccountService omsAccountService;
    private final AuditService auditService;
    private final AttachmentCapacityService capacityService;

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;
    private final TransactionTemplate tx;
    private final boolean requireScan;

    public WorkTicketAttachmentService(WorkTicketRepository ticketRepository,
                                       WorkTicketAttachmentRepository attachmentRepository,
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
        this.ticketRepository = ticketRepository;
        this.attachmentRepository = attachmentRepository;
        this.storage = storage;
        this.virusScanner = virusScanner;
        this.omsAccountService = omsAccountService;
        this.auditService = auditService;
        this.capacityService = capacityService;
        this.tx = new TransactionTemplate(transactionManager);
        this.requireScan = requireScan || "clamav".equalsIgnoreCase(scanProvider);
    }

    /**
     * 附件容量呈现汇总（深挖三十八轮）：上传进度/容量呈现后端字段——
     * 本单份数/总字节 + 单单上限/单文件上限/剩余份数，前端不臆造上限；
     * 租户共池水位仍走 OMP attachment-capacity 面（D0014 共池口径）。
     */
    public record Summary(long count, long totalSizeBytes, int maxCount,
                          long maxFileSizeBytes, long remainingCount) {
    }

    /** 下载载荷：文件体流 + 呈现元数据（调用方负责关流）。 */
    public record Download(String fileName, String contentType, long sizeBytes, InputStream body) {
    }

    /**
     * 上传：scope 定界（OMS account 定客户 / WMS warehouseId 定本仓 / OMP 不限），
     * 非终态工单，流式 ≤10MB + 文件头校验 + 扫描 fail-closed。
     */
    public WorkTicketAttachment upload(Long tenantId, Scope scope, String account,
                                       Long warehouseId, Long ticketId,
                                       String rawFileName, InputStream body) {
        WorkTicket ticket = scopedTicket(tenantId, scope, account, warehouseId, ticketId);
        requireUploadable(ticket);
        AttachmentContentValidator.FileNameCheck name =
                AttachmentContentValidator.checkFileName(rawFileName);
        if (attachmentRepository.countByTenantIdAndTicketId(tenantId, ticketId) >= MAX_COUNT) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "工单附件最多 " + MAX_COUNT + " 个");
        }
        capacityService.assertUploadAllowed(tenantId);
        AnnouncementAttachmentStorage.StoredObject stored;
        try {
            stored = storage.store(body, AnnouncementService.ATTACHMENT_MAX_BYTES);
        } catch (AnnouncementAttachmentStorage.AttachmentTooLargeException e) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "工单附件大小超过上限 10MB: " + name.fileName());
        } catch (IOException e) {
            throw new UncheckedIOException("工单附件存储失败", e);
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
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "病毒扫描未完成，工单附件拒收（fail-closed）: " + name.fileName());
            }
            if (requireScan && scan.status() == AnnouncementAttachment.ScanStatus.NOT_SCANNED) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "病毒扫描未完成，工单附件拒收（fail-closed）: " + name.fileName());
            }
            WorkTicketAttachment att = new WorkTicketAttachment();
            att.setTenantId(tenantId);
            att.setTicketId(ticketId);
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
                    ? WorkTicketAttachment.Status.QUARANTINED
                    : WorkTicketAttachment.Status.READY);
            att.setUploadedBy(account);
            att.setUploadedEnd(scope.name());
            att.setCreatedBy(account);
            // 第二段定版（同凭证 §146 口径）：短事务锁工单行复核后落行+审计同事务
            return tx.execute(status -> {
                WorkTicket locked = ticketRepository.findByTenantIdAndIdLocked(tenantId, ticketId)
                        .orElseThrow(() -> notFound(ticketId));
                requireScope(locked, scope, tenantId, account, warehouseId, ticketId);
                requireUploadable(locked);
                if (attachmentRepository.countByTenantIdAndTicketId(tenantId, ticketId)
                        >= MAX_COUNT) {
                    throw new BizException(ErrorCode.VALIDATION_FAILED,
                            "工单附件最多 " + MAX_COUNT + " 个");
                }
                capacityService.lockTenantCapacity(entityManager, tenantId);
                capacityService.assertWithinCapacity(tenantId, stored.sizeBytes());
                WorkTicketAttachment saved = attachmentRepository.save(att);
                auditService.record(tenantId, scope.name(), account,
                        "WORK_TICKET_ATTACHMENT_UPLOADED",
                        "WORK_TICKET", String.valueOf(ticketId),
                        "attachmentId=" + saved.getId() + ", fileName=" + saved.getFileName()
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
            throw new UncheckedIOException("工单附件校验失败", e);
        } catch (RuntimeException e) {
            deleteQuietly(stored.storageKey());
            throw e;
        }
    }

    /** 清单：定界内工单附件（READY + QUARANTINED 状态明示，终态仍可读）。 */
    @Transactional(readOnly = true)
    public List<WorkTicketAttachment> list(Long tenantId, Scope scope, String account,
                                           Long warehouseId, Long ticketId) {
        scopedTicket(tenantId, scope, account, warehouseId, ticketId);
        return attachmentRepository.findByTenantIdAndTicketIdOrderByIdAsc(tenantId, ticketId);
    }

    /** 容量汇总（深挖三十八轮）：定界同清单，他客户/他仓 404。 */
    @Transactional(readOnly = true)
    public Summary summary(Long tenantId, Scope scope, String account,
                           Long warehouseId, Long ticketId) {
        scopedTicket(tenantId, scope, account, warehouseId, ticketId);
        var items = attachmentRepository.findByTenantIdAndTicketIdOrderByIdAsc(tenantId, ticketId);
        long total = items.stream().mapToLong(WorkTicketAttachment::getSizeBytes).sum();
        return new Summary(items.size(), total, MAX_COUNT,
                com.fleexspace.platform.service.AnnouncementService.ATTACHMENT_MAX_BYTES,
                Math.max(0, MAX_COUNT - items.size()));
    }

    /** 下载代理：定界内 + READY，他客户/他仓/隔离统一 404。 */
    public Download download(Long tenantId, Scope scope, String account, Long warehouseId,
                             Long ticketId, Long attachmentId) {
        scopedTicket(tenantId, scope, account, warehouseId, ticketId);
        WorkTicketAttachment att = attachmentRepository
                .findByTenantIdAndTicketIdAndId(tenantId, ticketId, attachmentId)
                .filter(WorkTicketAttachment::isDownloadable)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "工单附件不存在: " + attachmentId));
        Download download = open(att);
        auditService.record(tenantId, scope.name(), account,
                "WORK_TICKET_ATTACHMENT_DOWNLOADED",
                "WORK_TICKET", String.valueOf(ticketId),
                "attachmentId=" + att.getId() + ", fileName=" + att.getFileName()
                        + ", via=" + scope.name());
        return download;
    }

    private WorkTicket scopedTicket(Long tenantId, Scope scope, String account,
                                    Long warehouseId, Long ticketId) {
        WorkTicket ticket = ticketRepository.findByTenantIdAndId(tenantId, ticketId)
                .orElseThrow(() -> notFound(ticketId));
        requireScope(ticket, scope, tenantId, account, warehouseId, ticketId);
        return ticket;
    }

    private void requireScope(WorkTicket ticket, Scope scope, Long tenantId, String account,
                              Long warehouseId, Long ticketId) {
        switch (scope) {
            case OMS -> {
                OmsAccount acc = omsAccountService.getAccount(tenantId, account);
                if (!ticket.getCustomerId().equals(acc.getCustomerId())) {
                    throw notFound(ticketId);
                }
            }
            case WMS -> {
                if (warehouseId == null || !warehouseId.equals(ticket.getWarehouseId())) {
                    throw notFound(ticketId);
                }
            }
            case OMP -> {
                // 监管面不限
            }
        }
    }

    private void requireUploadable(WorkTicket ticket) {
        if (ticket.isTerminal()) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "工单已终态（" + ticket.getStatus() + "），附件举证定版不可再传");
        }
    }

    private BizException notFound(Long ticketId) {
        return new BizException(ErrorCode.NOT_FOUND, "工单不存在: " + ticketId);
    }

    private Download open(WorkTicketAttachment att) {
        try {
            return new Download(att.getFileName(), att.getContentType(), att.getSizeBytes(),
                    storage.open(att.getStorageKey()));
        } catch (IOException e) {
            throw new BizException(ErrorCode.NOT_FOUND, "工单附件不存在: " + att.getId());
        }
    }

    private void deleteQuietly(String storageKey) {
        try {
            storage.delete(storageKey);
        } catch (IOException ignored) {
            // 清理失败留孤儿对象，由对账/清理处置，不掩盖主流程结果
        }
    }
}
