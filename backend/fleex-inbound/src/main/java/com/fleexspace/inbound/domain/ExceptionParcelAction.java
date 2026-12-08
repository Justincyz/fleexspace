package com.fleexspace.inbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * 异常件处理留痕（规格 §10.1 + §10.2 #10 口径）：异常件的每一次动作（登记/移位/转认领/
 * 确认处置/销毁申请·审批·驳回）都落一行——谁（createdBy）/ 何时（createdAt）/ 动作 /
 * 状态迁移 / 备注 / 细节（如目标库位、生成的认领单号、次品入账库位）。
 * 异常件关闭后动作流水只读，不提供删除入口。
 */
@Entity
@Table(name = "in_exception_parcel_action")
public class ExceptionParcelAction extends BaseEntity {

    public enum Action {
        REGISTER, MOVE_TO_ABNORMAL_ZONE, CONVERT_TO_CLAIM, CONFIRM_DISPOSITION,
        REQUEST_DESTRUCTION, APPROVE_DESTRUCTION, REJECT_DESTRUCTION
    }

    @Column(nullable = false)
    private Long parcelId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private Action action;

    @Column(length = 20)
    private String fromStatus;

    @Column(length = 20)
    private String toStatus;

    /** 动作细节（如 from/to 库位、认领单号、处置去向），供页面留痕展示。 */
    @Column(length = 512)
    private String detail;

    @Column(length = 255)
    private String remark;

    public Long getParcelId() { return parcelId; }
    public void setParcelId(Long v) { this.parcelId = v; }
    public Action getAction() { return action; }
    public void setAction(Action v) { this.action = v; }
    public String getFromStatus() { return fromStatus; }
    public void setFromStatus(String v) { this.fromStatus = v; }
    public String getToStatus() { return toStatus; }
    public void setToStatus(String v) { this.toStatus = v; }
    public String getDetail() { return detail; }
    public void setDetail(String v) { this.detail = v; }
    public String getRemark() { return remark; }
    public void setRemark(String v) { this.remark = v; }
}
