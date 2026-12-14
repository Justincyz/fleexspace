package com.fleexspace.platform.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;

/**
 * 公告附件（文件体通道，评估《公告附件文件体上传通道评估-20261213》推荐形态，
 * Justin 2026-12-13 批准本地持久卷首发 + 存储抽象）：公告子资源独立实体，
 * 文件体落存储抽象（首发本地文件系统持久卷），本表只存元数据、状态、校验和与
 * 不透明 storage_key（永不回前端、不拼原始文件名）。
 *
 * <p>状态：READY 可下载 / QUARANTINED 扫描命中隔离（不可发布、不可下载）/
 * REMOVED 草稿期移除（文件体删除、行留痕）/ LEGACY_UNAVAILABLE 存量元数据
 * 回填（无文件体、不可下载，不得伪造下载入口）。已发布公告附件不可增删；
 * 公告废弃后附件随记录保留不物理删除，OMS 立即失去下载权（服务层定界）。
 */
@Entity
@Table(name = "platform_announcement_attachment",
        uniqueConstraints = @UniqueConstraint(name = "uq_platform_announcement_attachment_storage_key",
                columnNames = {"storage_key"}))
public class AnnouncementAttachment extends BaseEntity {

    public enum Status { READY, QUARANTINED, REMOVED, LEGACY_UNAVAILABLE }

    /** 病毒扫描结论：NOT_SCANNED = 未配置扫描服务（如实登记，不伪造通过）。 */
    public enum ScanStatus { PASSED, INFECTED, NOT_SCANNED }

    @Column(name = "announcement_id", nullable = false)
    private Long announcementId;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    /** 原始文件名（仅展示，落盘键与展示名分离）。 */
    @Column(name = "file_name", nullable = false, length = 256)
    private String fileName;

    /** 规范化扩展名（小写，白名单见 AnnouncementService.ATTACHMENT_EXTENSIONS）。 */
    @Column(nullable = false, length = 16)
    private String extension;

    /** 服务端按文件头探测的内容类型（不采信客户端声明）；存量回填行为 null。 */
    @Column(name = "content_type", length = 128)
    private String contentType;

    /** 实际字节数（流式接收边收边计数）；存量回填行为客户端声明值。 */
    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    /** 文件体 SHA-256（hex 小写）；存量回填行为 null。 */
    @Column(length = 64)
    private String sha256;

    /** 存储提供方标识（如 LOCAL_FS）；存量回填行为 null。 */
    @Column(name = "storage_provider", length = 32)
    private String storageProvider;

    /** 不透明存储键（随机生成，不含文件名/客户名/公告标题）；存量回填行为 null。 */
    @Column(name = "storage_key", length = 128)
    private String storageKey;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private Status status;

    @Enumerated(EnumType.STRING)
    @Column(name = "scan_status", nullable = false, length = 16)
    private ScanStatus scanStatus = ScanStatus.NOT_SCANNED;

    @Column(name = "scan_detail", length = 256)
    private String scanDetail;

    @Column(name = "uploaded_by", length = 64)
    private String uploadedBy;

    @Column(name = "removed_at")
    private Instant removedAt;

    @Column(name = "removed_by", length = 64)
    private String removedBy;

    /** 可下载 = 文件体就绪（READY）；隔离/移除/存量不可用一律不可下载。 */
    public boolean isDownloadable() {
        return status == Status.READY && storageKey != null;
    }

    public Long getAnnouncementId() { return announcementId; }
    public void setAnnouncementId(Long announcementId) { this.announcementId = announcementId; }
    public int getSortOrder() { return sortOrder; }
    public void setSortOrder(int sortOrder) { this.sortOrder = sortOrder; }
    public String getFileName() { return fileName; }
    public void setFileName(String fileName) { this.fileName = fileName; }
    public String getExtension() { return extension; }
    public void setExtension(String extension) { this.extension = extension; }
    public String getContentType() { return contentType; }
    public void setContentType(String contentType) { this.contentType = contentType; }
    public long getSizeBytes() { return sizeBytes; }
    public void setSizeBytes(long sizeBytes) { this.sizeBytes = sizeBytes; }
    public String getSha256() { return sha256; }
    public void setSha256(String sha256) { this.sha256 = sha256; }
    public String getStorageProvider() { return storageProvider; }
    public void setStorageProvider(String storageProvider) { this.storageProvider = storageProvider; }
    public String getStorageKey() { return storageKey; }
    public void setStorageKey(String storageKey) { this.storageKey = storageKey; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public ScanStatus getScanStatus() { return scanStatus; }
    public void setScanStatus(ScanStatus scanStatus) { this.scanStatus = scanStatus; }
    public String getScanDetail() { return scanDetail; }
    public void setScanDetail(String scanDetail) { this.scanDetail = scanDetail; }
    public String getUploadedBy() { return uploadedBy; }
    public void setUploadedBy(String uploadedBy) { this.uploadedBy = uploadedBy; }
    public Instant getRemovedAt() { return removedAt; }
    public void setRemovedAt(Instant removedAt) { this.removedAt = removedAt; }
    public String getRemovedBy() { return removedBy; }
    public void setRemovedBy(String removedBy) { this.removedBy = removedBy; }
}
