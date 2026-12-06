package com.fleexspace.outbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * 转运流程留痕（TC-WP05-014：转运全程零费用单，但复刻须至少留痕）：
 * 每次状态迁移与关键动作（收货/出库/拦截）落一行，口径与费用单分离——留痕不是费用记录。
 */
@Entity
@Table(name = "out_transshipment_trace")
public class TransshipmentTrace extends BaseEntity {

    @Column(nullable = false)
    private Long transshipmentOrderId;

    @Column(nullable = false, length = 32)
    private String action;

    @Column(length = 24)
    private String fromStatus;

    @Column(length = 24)
    private String toStatus;

    @Column(length = 512)
    private String remark;

    public Long getTransshipmentOrderId() { return transshipmentOrderId; }
    public void setTransshipmentOrderId(Long v) { this.transshipmentOrderId = v; }
    public String getAction() { return action; }
    public void setAction(String v) { this.action = v; }
    public String getFromStatus() { return fromStatus; }
    public void setFromStatus(String v) { this.fromStatus = v; }
    public String getToStatus() { return toStatus; }
    public void setToStatus(String v) { this.toStatus = v; }
    public String getRemark() { return remark; }
    public void setRemark(String v) { this.remark = v; }
}
