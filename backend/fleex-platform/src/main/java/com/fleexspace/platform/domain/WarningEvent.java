package com.fleexspace.platform.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * 预警事件记录（TC-WP01-015）：预警触发必须落记录、可查、可标记处理状态——
 * 复刻修正领星「OMP 预警消息列表不产出」的套餐缺口（规格 §9.2：复刻须双端都产出）。
 * 触发源（余额预警等）在计费包接入，本实体是平台侧的记录底座。
 */
@Entity
@Table(name = "platform_warning_event")
public class WarningEvent extends BaseEntity {

    /** 预警类型：BALANCE（余额预警）等，后续按触发源扩展 */
    @Column(name = "warning_type", nullable = false, length = 32)
    private String warningType;

    @Column(name = "customer_id")
    private Long customerId;

    @Column(nullable = false, length = 512)
    private String message;

    @Column(nullable = false)
    private boolean handled = false;

    public String getWarningType() { return warningType; }
    public void setWarningType(String warningType) { this.warningType = warningType; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }
    public boolean isHandled() { return handled; }
    public void setHandled(boolean handled) { this.handled = handled; }
}
