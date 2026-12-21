package com.fleexspace.billing.service;

import com.fleexspace.billing.domain.RechargeOrder;
import com.fleexspace.billing.domain.RechargeVoucherAttachment;
import com.fleexspace.billing.repo.RechargeOrderRepository;
import com.fleexspace.billing.repo.RechargeVoucherAttachmentRepository;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.domain.AnnouncementAttachment;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.service.AnnouncementService;
import com.fleexspace.platform.service.AuditService;
import com.fleexspace.platform.service.OmsAccountService;
import com.fleexspace.platform.service.attachment.AnnouncementAttachmentStorage;
import com.fleexspace.platform.service.attachment.AttachmentContentValidator;
import com.fleexspace.platform.service.attachment.AttachmentVirusScanner;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;

/**
 * 充值凭证文件体服务（深挖五轮，承接 frontend §93/§95 登记）：同公告附件
 * 口径——流式接收（实际字节 ≤10MB）→ 文件头校验 → ClamAV 扫描
 * （fail-closed：扫描不可用拒收不落行；命中落 QUARANTINED 不可下载；
 * provider=clamav 时 require-scan 强制，READY 须 PASSED 否则拒收）→ 落行。
 * 存储/校验/扫描组件复用公告附件同一套，不另造通道。
 *
 * <p>定界：OMS 上传/清单/下载均账号定归属客户，他客户充值单统一 404
 * 不泄露存在性（§122 口径）；上传仅待审单（审核后凭证定版）；单单最多
 * {@value #MAX_COUNT} 份。OMP 审核面清单/下载（隔离件呈现状态不可下载）。
 * 上传/下载全写审计（不记录存储键与文件内容）。租户容量水位现只计公告
 * 附件（§114），凭证量并入登记待 Infra 口径，不冒充已计。
 */
@Service
public class RechargeVoucherService {

    public static final int MAX_COUNT = 5;

    private final RechargeOrderRepository rechargeRepository;
    private final RechargeVoucherAttachmentRepository voucherRepository;
    private final AnnouncementAttachmentStorage storage;
    private final AttachmentVirusScanner virusScanner;
    private final OmsAccountService omsAccountService;
    private final AuditService auditService;
    private final boolean requireScan;

    public RechargeVoucherService(RechargeOrderRepository rechargeRepository,
                                  RechargeVoucherAttachmentRepository voucherRepository,
                                  AnnouncementAttachmentStorage storage,
                                  AttachmentVirusScanner virusScanner,
                                  OmsAccountService omsAccountService,
                                  AuditService auditService,
                                  @Value("${fleex.announcement.attachment.require-scan:false}")
                                  boolean requireScan,
                                  @Value("${fleex.announcement.attachment.scan.provider:noop}")
                                  String scanProvider) {
        this.rechargeRepository = rechargeRepository;
        this.voucherRepository = voucherRepository;
        this.storage = storage;
        this.virusScanner = virusScanner;
        this.omsAccountService = omsAccountService;
        this.auditService = auditService;
        this.requireScan = requireScan || "clamav".equalsIgnoreCase(scanProvider);
    }

    /** 下载载荷：文件体流 + 呈现元数据（调用方负责关流）。 */
    public record Download(String fileName, String contentType, long sizeBytes, InputStream body) {
    }

    /** OMS 上传：本客户待审充值单，流式 ≤10MB + 文件头校验 + 扫描 fail-closed。 */
    public RechargeVoucherAttachment uploadForOms(Long tenantId, String account, Long rechargeId,
                                                  String rawFileName, InputStream body) {
        RechargeOrder order = ownOrder(tenantId, account, rechargeId);
        if (order.getStatus() != RechargeOrder.Status.PENDING) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "只有待审充值单可上传凭证，当前: " + order.getStatus());
        }
        AttachmentContentValidator.FileNameCheck name =
                AttachmentContentValidator.checkFileName(rawFileName);
        long existing = voucherRepository.countByTenantIdAndRechargeOrderId(tenantId, rechargeId);
        if (existing >= MAX_COUNT) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "凭证附件最多 " + MAX_COUNT + " 个");
        }
        AnnouncementAttachmentStorage.StoredObject stored;
        try {
            stored = storage.store(body, AnnouncementService.ATTACHMENT_MAX_BYTES);
        } catch (AnnouncementAttachmentStorage.AttachmentTooLargeException e) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "凭证附件大小超过上限 10MB: " + name.fileName());
        } catch (IOException e) {
            throw new UncheckedIOException("凭证附件存储失败", e);
        }
        try {
            try (InputStream in = storage.open(stored.storageKey())) {
                AttachmentContentValidator.checkContent(name.extension(), stored.sizeBytes(), in);
            }
            AttachmentVirusScanner.ScanResult scan;
            try (InputStream in = storage.open(stored.storageKey())) {
                scan = virusScanner.scan(name.fileName(), in);
            } catch (IOException e) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "病毒扫描未完成，凭证附件拒收（fail-closed）: " + name.fileName());
            }
            if (requireScan && scan.status() == AnnouncementAttachment.ScanStatus.NOT_SCANNED) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "病毒扫描未完成，凭证附件拒收（fail-closed）: " + name.fileName());
            }
            RechargeVoucherAttachment att = new RechargeVoucherAttachment();
            att.setTenantId(tenantId);
            att.setRechargeOrderId(rechargeId);
            att.setCustomerId(order.getCustomerId());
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
                    ? RechargeVoucherAttachment.Status.QUARANTINED
                    : RechargeVoucherAttachment.Status.READY);
            att.setUploadedBy(account);
            att.setCreatedBy(account);
            RechargeVoucherAttachment saved = voucherRepository.save(att);
            auditService.record(tenantId, "OMS_ACCOUNT", account, "RECHARGE_VOUCHER_UPLOADED",
                    "RechargeVoucherAttachment", String.valueOf(saved.getId()),
                    "rechargeOrderId=" + rechargeId + ", fileName=" + saved.getFileName()
                            + ", sizeBytes=" + saved.getSizeBytes()
                            + ", scanStatus=" + saved.getScanStatus()
                            + ", status=" + saved.getStatus());
            return saved;
        } catch (BizException e) {
            deleteQuietly(stored.storageKey());
            throw e;
        } catch (IOException e) {
            deleteQuietly(stored.storageKey());
            throw new UncheckedIOException("凭证附件校验失败", e);
        }
    }

    /** OMS 清单：本客户充值单凭证（READY + QUARANTINED 状态明示）。 */
    @Transactional(readOnly = true)
    public List<RechargeVoucherAttachment> listForOms(Long tenantId, String account,
                                                      Long rechargeId) {
        ownOrder(tenantId, account, rechargeId);
        return voucherRepository.findByTenantIdAndRechargeOrderIdOrderByIdAsc(tenantId, rechargeId);
    }

    /** OMP 审核面清单：充值单须存在（租户内），隔离件呈现不可下载。 */
    @Transactional(readOnly = true)
    public List<RechargeVoucherAttachment> listForOmp(Long tenantId, Long rechargeId) {
        getOrder(tenantId, rechargeId);
        return voucherRepository.findByTenantIdAndRechargeOrderIdOrderByIdAsc(tenantId, rechargeId);
    }

    /** OMS 下载：本客户 + READY，他客户/隔离统一 404。 */
    public Download downloadForOms(Long tenantId, String account, Long rechargeId,
                                   Long attachmentId) {
        ownOrder(tenantId, account, rechargeId);
        RechargeVoucherAttachment att = downloadable(tenantId, rechargeId, attachmentId);
        Download download = open(att);
        auditService.record(tenantId, "OMS_ACCOUNT", account, "RECHARGE_VOUCHER_DOWNLOADED",
                "RechargeVoucherAttachment", String.valueOf(att.getId()),
                "rechargeOrderId=" + rechargeId + ", fileName=" + att.getFileName() + ", via=OMS");
        return download;
    }

    /** OMP 审核面下载：仅 READY，隔离 404。 */
    public Download downloadForOmp(Long tenantId, Long rechargeId, Long attachmentId,
                                   String operator) {
        getOrder(tenantId, rechargeId);
        RechargeVoucherAttachment att = downloadable(tenantId, rechargeId, attachmentId);
        Download download = open(att);
        auditService.record(tenantId, "EMPLOYEE", operator, "RECHARGE_VOUCHER_DOWNLOADED",
                "RechargeVoucherAttachment", String.valueOf(att.getId()),
                "rechargeOrderId=" + rechargeId + ", fileName=" + att.getFileName() + ", via=OMP");
        return download;
    }

    private RechargeOrder ownOrder(Long tenantId, String account, Long rechargeId) {
        OmsAccount acc = omsAccountService.getAccount(tenantId, account);
        return rechargeRepository.findByTenantIdAndId(tenantId, rechargeId)
                .filter(o -> o.getCustomerId().equals(acc.getCustomerId()))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "充值单不存在: " + rechargeId));
    }

    private RechargeOrder getOrder(Long tenantId, Long rechargeId) {
        return rechargeRepository.findByTenantIdAndId(tenantId, rechargeId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "充值单不存在: " + rechargeId));
    }

    private RechargeVoucherAttachment downloadable(Long tenantId, Long rechargeId,
                                                   Long attachmentId) {
        return voucherRepository.findByTenantIdAndRechargeOrderIdAndId(
                        tenantId, rechargeId, attachmentId)
                .filter(RechargeVoucherAttachment::isDownloadable)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "凭证附件不存在: " + attachmentId));
    }

    private Download open(RechargeVoucherAttachment att) {
        try {
            return new Download(att.getFileName(), att.getContentType(), att.getSizeBytes(),
                    storage.open(att.getStorageKey()));
        } catch (IOException e) {
            throw new BizException(ErrorCode.NOT_FOUND, "凭证附件不存在: " + att.getId());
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
