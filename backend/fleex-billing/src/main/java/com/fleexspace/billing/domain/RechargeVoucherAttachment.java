package com.fleexspace.billing.domain;

import com.fleexspace.common.domain.BaseEntity;
import com.fleexspace.platform.domain.AnnouncementAttachment;
import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * 充值凭证附件（深挖五轮，承接 frontend §93/§95 登记）：充值单子资源独立
 * 实体，文件体落公告附件同一存储抽象（本地持久卷首发），本表只存元数据、
 * 状态、校验和与不透明 storage_key（永不回前端）。状态/扫描口径同公告附件
 * （READY 可下载 / QUARANTINED 扫描命中隔离不可下载；扫描结论复用
 * AnnouncementAttachment.ScanStatus 枚举，不另造口径）。
 *
 * <p>上传仅待审（PENDING）充值单可增（审核后凭证定版不可增删，驳回重提
 * 新单另传）；下载经后端鉴权代理：OMS 本客户、OMP 审核面，他客户统一 404。
 *
 * <p>深挖三十二轮保留期清理（§148 登记）：终态充值单（APPROVED/
 * REJECTED）凭证超保留期由 VoucherRetentionService 标 REMOVED +
 * 删文件体（行留痕 removed_at/removed_by，storage_key 保留举证），
 * 容量水位随之释放；保留期默认 0=关、dry-run 默认开，数值待 Justin 定。
 */
@Entity
@Table(name = "bl_recharge_voucher_attachment",
        uniqueConstraints = @UniqueConstraint(name = "uq_bl_recharge_voucher_storage_key",
                columnNames = {"storage_key"}))
public class RechargeVoucherAttachment extends BaseEntity {

    public enum Status { READY, QUARANTINED, REMOVED }

    @Column(name = "recharge_order_id", nullable = false)
    private Long rechargeOrderId;

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "file_name", nullable = false, length = 256)
    private String fileName;

    @Column(nullable = false, length = 16)
    private String extension;

    @Column(name = "content_type", length = 128)
    private String contentType;

    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    @Column(length = 64)
    private String sha256;

    @Column(name = "storage_provider", length = 32)
    private String storageProvider;

    /** 不透明存储键，永不回前端。 */
    @JsonIgnore
    @Column(name = "storage_key", length = 128)
    private String storageKey;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private Status status;

    @Enumerated(EnumType.STRING)
    @Column(name = "scan_status", nullable = false, length = 16)
    private AnnouncementAttachment.ScanStatus scanStatus =
            AnnouncementAttachment.ScanStatus.NOT_SCANNED;

    @Column(name = "scan_detail", length = 256)
    private String scanDetail;

    @Column(name = "uploaded_by", length = 64)
    private String uploadedBy;

    /** 保留期清理时刻（REMOVED 期有效）。 */
    @Column(name = "removed_at")
    private java.time.Instant removedAt;

    @Column(name = "removed_by", length = 64)
    private String removedBy;

    /** 可下载 = 文件体就绪（READY）；隔离一律不可下载。 */
    public boolean isDownloadable() {
        return status == Status.READY && storageKey != null;
    }

    public Long getRechargeOrderId() { return rechargeOrderId; }
    public void setRechargeOrderId(Long v) { this.rechargeOrderId = v; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long v) { this.customerId = v; }
    public String getFileName() { return fileName; }
    public void setFileName(String v) { this.fileName = v; }
    public String getExtension() { return extension; }
    public void setExtension(String v) { this.extension = v; }
    public String getContentType() { return contentType; }
    public void setContentType(String v) { this.contentType = v; }
    public long getSizeBytes() { return sizeBytes; }
    public void setSizeBytes(long v) { this.sizeBytes = v; }
    public String getSha256() { return sha256; }
    public void setSha256(String v) { this.sha256 = v; }
    public String getStorageProvider() { return storageProvider; }
    public void setStorageProvider(String v) { this.storageProvider = v; }
    public String getStorageKey() { return storageKey; }
    public void setStorageKey(String v) { this.storageKey = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
    public AnnouncementAttachment.ScanStatus getScanStatus() { return scanStatus; }
    public void setScanStatus(AnnouncementAttachment.ScanStatus v) { this.scanStatus = v; }
    public String getScanDetail() { return scanDetail; }
    public void setScanDetail(String v) { this.scanDetail = v; }
    public String getUploadedBy() { return uploadedBy; }
    public void setUploadedBy(String v) { this.uploadedBy = v; }
    public java.time.Instant getRemovedAt() { return removedAt; }
    public void setRemovedAt(java.time.Instant v) { this.removedAt = v; }
    public String getRemovedBy() { return removedBy; }
    public void setRemovedBy(String v) { this.removedBy = v; }
}
