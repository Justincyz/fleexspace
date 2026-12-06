package com.fleexspace.outbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * 转运单（规格 §5.5）：建单（可单行多箱）→ 收货 → 拣货 → 出库 → 已转运（关闭）。
 * 全程不生成费用记录、不产生库存（实测口径）；流程留痕走 TransshipmentTrace（TC-WP05-014「至少留痕」）。
 * 复刻修正：未收齐禁止关单，未收箱保留收货入口与待收状态（§10.2 #4）。
 */
@Entity
@Table(name = "out_transshipment_order")
public class TransshipmentOrder extends BaseEntity {

    public enum Status {
        DRAFT,
        /** 待收：尚无任何箱到仓。 */
        PENDING_RECEIPT,
        /** 部分收货：已收部分箱、未收齐（此状态下禁止出库关单，TC-WP05-013）。 */
        PARTIALLY_RECEIVED,
        /** 已收齐：全部箱已收，可按行出库。 */
        RECEIVED,
        /** 部分转运：部分行已出库、剩余行可继续出库（TC-WP05-014）。 */
        PARTIALLY_SHIPPED,
        SHIPPED
    }

    @Column(nullable = false, length = 32)
    private String docNo;

    @Column(nullable = false)
    private Long customerId;

    @Column(nullable = false)
    private Long warehouseId;

    /** 目的地类型（FBA 建单前附件守卫，复用 WP-04 TransshipmentGuardService 口径）。 */
    @Column(nullable = false, length = 16)
    private String destinationType;

    @Column(nullable = false)
    private int attachmentCount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private Status status = Status.DRAFT;

    public String getDocNo() { return docNo; }
    public void setDocNo(String v) { this.docNo = v; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long v) { this.customerId = v; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
    public String getDestinationType() { return destinationType; }
    public void setDestinationType(String v) { this.destinationType = v; }
    public int getAttachmentCount() { return attachmentCount; }
    public void setAttachmentCount(int v) { this.attachmentCount = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
}
