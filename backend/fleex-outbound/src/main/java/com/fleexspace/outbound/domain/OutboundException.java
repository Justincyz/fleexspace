package com.fleexspace.outbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * 出库异常单（规格 §10.1「异常必有落点」）：每种出库异常都落一张本单，
 * 带类型 + 原因 + 可见队列（OMS 异常队列 / WMS 异常处理）+ 出清路径（处置动作）。
 * 无异常单的状态不允许存在——校验失败、波次确认异常都经本表落地，不留孤儿状态。
 */
@Entity
@Table(name = "out_exception")
public class OutboundException extends BaseEntity {

    public enum Type {
        /** 分区/称重校验失败（未分区目的地、计费重超段）：不出仓、不锁库存（§10.1）。 */
        ZONE_WEIGH_VALIDATION,
        /** 波次内确认异常（必填原因，TC-WP05-005）。 */
        ABNORMAL_CONFIRMED,
        /** 实扣后余额为负（D0007 / 规格 §10.2 #5）：货已出仓不可回滚，负余额必须落异常单 + 预警，不得静默穿透（批次 H02 缺陷修正）。 */
        BALANCE_NEGATIVE,
        /** 实扣金额超过客户限制下单金额（TC-WP06-004 扣费环节二次复核）：提交试算已拦截，此为试算≠实扣时的落点。 */
        ORDER_LIMIT_EXCEEDED,
        /** 多仓选仓失败（D0018 / §5.9）：无有货仓或无 zone 数据，不选仓、不锁定，运营补货/维护 zone 后重提。 */
        ROUTING_FAILED
    }

    public enum Status { OPEN, RESOLVED, CANCELLED }

    /** 出清动作（处置入口，TC-WP05-005：确认异常后必须有后续处置入口）。 */
    public enum Disposition { RETURN_TO_PENDING, RELEASE_AND_CANCEL }

    @Column(nullable = false, length = 32)
    private String docNo;

    @Column(nullable = false)
    private Long outboundOrderId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 28)
    private Type type;

    /** 异常原因原文（如「分区称重校验：收件邮编超出物流渠道的分区范围」）。 */
    @Column(nullable = false, length = 512)
    private String reason;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12)
    private Status status = Status.OPEN;

    /** OMS 异常队列可见（客户侧可见性，TC-WP05-005 / §10.1）。 */
    @Column(nullable = false)
    private boolean omsVisible = true;

    @Enumerated(EnumType.STRING)
    @Column(length = 24)
    private Disposition disposition;

    @Column(length = 512)
    private String dispositionNote;

    public String getDocNo() { return docNo; }
    public void setDocNo(String v) { this.docNo = v; }
    public Long getOutboundOrderId() { return outboundOrderId; }
    public void setOutboundOrderId(Long v) { this.outboundOrderId = v; }
    public Type getType() { return type; }
    public void setType(Type v) { this.type = v; }
    public String getReason() { return reason; }
    public void setReason(String v) { this.reason = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
    public boolean isOmsVisible() { return omsVisible; }
    public void setOmsVisible(boolean v) { this.omsVisible = v; }
    public Disposition getDisposition() { return disposition; }
    public void setDisposition(Disposition v) { this.disposition = v; }
    public String getDispositionNote() { return dispositionNote; }
    public void setDispositionNote(String v) { this.dispositionNote = v; }
}
