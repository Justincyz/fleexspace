package com.fleexspace.masterdata.domain;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fleexspace.common.domain.BaseEntity;
import com.fleexspace.platform.domain.AnnouncementAttachment;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * 工单附件（深挖三十七轮，承接 §156 登记）：工单子资源独立实体，文件体落
 * 公告附件同一存储抽象（本地持久卷首发），本表只存元数据、状态、校验和与
 * 不透明 storage_key（永不回前端）。状态/扫描口径同公告附件与充值凭证
 * （READY 可下载 / QUARANTINED 扫描命中隔离不可下载；扫描结论复用
 * AnnouncementAttachment.ScanStatus，不另造口径）；体积并入租户容量水位
 * （TicketAttachmentCapacityContributor），孤儿对账活引用集含本表键。
 *
 * <p>定界：OMS 本客户工单、OMP 监管面、WMS 本仓工单；他客户/他仓统一 404。
 * 终态（CLOSED/CANCELLED）工单不可再传（举证定版），清单/下载仍可读。
 */
@Entity
@Table(name = "md_work_ticket_attachment",
        uniqueConstraints = @UniqueConstraint(name = "uq_md_work_ticket_attachment_storage_key",
                columnNames = {"storage_key"}))
public class WorkTicketAttachment extends BaseEntity {

    public enum Status { READY, QUARANTINED }

    @Column(name = "ticket_id", nullable = false)
    private Long ticketId;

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

    /** 上传端别 OMS/OMP/WMS + 账号留痕。 */
    @Column(name = "uploaded_by", length = 64)
    private String uploadedBy;

    @Column(name = "uploaded_end", length = 8)
    private String uploadedEnd;

    /** 可下载 = 文件体就绪（READY）；隔离一律不可下载。 */
    public boolean isDownloadable() {
        return status == Status.READY && storageKey != null;
    }

    public Long getTicketId() { return ticketId; }
    public void setTicketId(Long v) { this.ticketId = v; }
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
    public String getUploadedEnd() { return uploadedEnd; }
    public void setUploadedEnd(String v) { this.uploadedEnd = v; }
}
