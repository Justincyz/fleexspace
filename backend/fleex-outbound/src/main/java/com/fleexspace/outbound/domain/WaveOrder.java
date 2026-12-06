package com.fleexspace.outbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * 波次（规格 §5.3）：手工勾选或规则自动生成。手动波次 ruleName 为空属正常（TC-WP05-004）。
 * 波次内订单全部移出后波次自动消散（DISSOLVED，TC-WP05-005）。
 */
@Entity
@Table(name = "out_wave_order")
public class WaveOrder extends BaseEntity {

    public enum Type { MANUAL, RULE }

    public enum Status { OPEN, PICKING_DONE, COMPLETED, DISSOLVED }

    @Column(nullable = false, length = 32)
    private String docNo;

    @Column(nullable = false)
    private Long warehouseId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12)
    private Type type;

    /** 规则波次的规则名；手动波次为空（正常形态，非缺失）。 */
    @Column(length = 64)
    private String ruleName;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.OPEN;

    public String getDocNo() { return docNo; }
    public void setDocNo(String v) { this.docNo = v; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
    public Type getType() { return type; }
    public void setType(Type v) { this.type = v; }
    public String getRuleName() { return ruleName; }
    public void setRuleName(String v) { this.ruleName = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
}
