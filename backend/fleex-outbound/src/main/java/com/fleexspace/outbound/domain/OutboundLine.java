package com.fleexspace.outbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * 出库单行：requestedQty 为客户申请量；confirmedQty 为截断确认后实际成单量
 * （未截断时与申请量相等；TC-WP05-001 的截断只改本字段并留提示，绝不静默）。
 * reviewedQty 为复核已扫/已验件数，两条复核路径共写（TC-WP05-006）。
 */
@Entity
@Table(name = "out_outbound_line")
public class OutboundLine extends BaseEntity {

    @Column(nullable = false)
    private Long outboundOrderId;

    @Column(nullable = false)
    private Long productId;

    @Column(nullable = false, length = 64)
    private String sku;

    @Column(nullable = false)
    private int requestedQty;

    /** 成单量：提交锁定与出库扣减的依据；草稿期 = 申请量，截断确认后 = 可用量。 */
    @Column(nullable = false)
    private int confirmedQty;

    @Column(nullable = false)
    private int reviewedQty;

    public Long getOutboundOrderId() { return outboundOrderId; }
    public void setOutboundOrderId(Long v) { this.outboundOrderId = v; }
    public Long getProductId() { return productId; }
    public void setProductId(Long v) { this.productId = v; }
    public String getSku() { return sku; }
    public void setSku(String v) { this.sku = v; }
    public int getRequestedQty() { return requestedQty; }
    public void setRequestedQty(int v) { this.requestedQty = v; }
    public int getConfirmedQty() { return confirmedQty; }
    public void setConfirmedQty(int v) { this.confirmedQty = v; }
    public int getReviewedQty() { return reviewedQty; }
    public void setReviewedQty(int v) { this.reviewedQty = v; }
}
