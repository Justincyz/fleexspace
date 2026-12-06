package com.fleexspace.inbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 入库认领单（无预报包裹到仓，规格 §5.6）：失效日期 = 建单日（仓库时区日历日）+30 天，系统固定、无配置入口
 * （批次 J 定论）。到期行为在领星从未观测到，按复刻要求实现：仅 PENDING_CLAIM 到期——
 * 状态转 EXPIRED、包裹落点转异常区（系统虚拟库位）、客户侧可见提醒；已认领/已转单永不到期。
 * expiryDate 以仓库时区日历日单字段存储，三端读同一字段，结构性消除 ±1 天时区漂移。
 */
@Entity
@Table(name = "in_claim_order")
public class ClaimOrder extends BaseEntity {

    public enum Status { PENDING_CLAIM, CLAIMED, CONVERTED, EXPIRED }

    /** 操作类型：直接建单 / 拆包清点（批次 T 实测两类）。 */
    public enum OperationType { DIRECT_CREATE, UNPACK_COUNT }

    @Column(nullable = false, length = 32)
    private String docNo;

    @Column(nullable = false)
    private Long warehouseId;

    @Column(nullable = false, length = 64)
    private String trackingNo;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private OperationType operationType;

    /** 指定/认领客户；建单时可为空（待认领），认领时写入。 */
    @Column
    private Long customerId;

    /** 暂存库位（包裹物理落点）。 */
    @Column
    private Long stagingLocationId;

    @Column(length = 255)
    private String remark;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "in_claim_order_images", joinColumns = @JoinColumn(name = "claim_order_id"))
    @Column(name = "image_url", length = 255)
    private List<String> imageUrls = new ArrayList<>();

    @Column(nullable = false)
    private LocalDate expiryDate;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.PENDING_CLAIM;

    /** 到期后的异常区落点（系统虚拟库位）。 */
    @Column
    private Long abnormalLocationId;

    @Column
    private Instant expiredAt;

    @Column(length = 32)
    private String convertedDocNo;

    public String getDocNo() { return docNo; }
    public void setDocNo(String v) { this.docNo = v; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
    public String getTrackingNo() { return trackingNo; }
    public void setTrackingNo(String v) { this.trackingNo = v; }
    public OperationType getOperationType() { return operationType; }
    public void setOperationType(OperationType v) { this.operationType = v; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long v) { this.customerId = v; }
    public Long getStagingLocationId() { return stagingLocationId; }
    public void setStagingLocationId(Long v) { this.stagingLocationId = v; }
    public String getRemark() { return remark; }
    public void setRemark(String v) { this.remark = v; }
    public List<String> getImageUrls() { return imageUrls; }
    public void setImageUrls(List<String> v) { this.imageUrls = v; }
    public LocalDate getExpiryDate() { return expiryDate; }
    public void setExpiryDate(LocalDate v) { this.expiryDate = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
    public Long getAbnormalLocationId() { return abnormalLocationId; }
    public void setAbnormalLocationId(Long v) { this.abnormalLocationId = v; }
    public Instant getExpiredAt() { return expiredAt; }
    public void setExpiredAt(Instant v) { this.expiredAt = v; }
    public String getConvertedDocNo() { return convertedDocNo; }
    public void setConvertedDocNo(String v) { this.convertedDocNo = v; }
}
