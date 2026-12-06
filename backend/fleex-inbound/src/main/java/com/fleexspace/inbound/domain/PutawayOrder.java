package com.fleexspace.inbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * 上架单：收货完成时生成（整单一张；分箱收货时每箱一张，TC-WP04-005）。
 * topup=true 表示补收上架单——其完成生成的是补充费用单，不与主单费用单合并（TC-WP04-001）。
 */
@Entity
@Table(name = "in_putaway_order")
public class PutawayOrder extends BaseEntity {

    public enum Status { PENDING, IN_PROGRESS, COMPLETED }

    @Column(nullable = false, length = 32)
    private String docNo;

    @Column(nullable = false)
    private Long inboundOrderId;

    @Column
    private Long inboundBoxId;

    @Column(nullable = false)
    private boolean topup;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.PENDING;

    public String getDocNo() { return docNo; }
    public void setDocNo(String v) { this.docNo = v; }
    public Long getInboundOrderId() { return inboundOrderId; }
    public void setInboundOrderId(Long v) { this.inboundOrderId = v; }
    public Long getInboundBoxId() { return inboundBoxId; }
    public void setInboundBoxId(Long v) { this.inboundBoxId = v; }
    public boolean isTopup() { return topup; }
    public void setTopup(boolean v) { this.topup = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
}
