package com.fleexspace.platform.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * 审计日志（规格 §12 / WP-01 验收：登录与关键操作留痕）。
 * 只增不改：本实体不提供业务更新路径，服务层仅 append。
 */
@Entity
@Table(name = "platform_audit_log")
public class AuditLog extends BaseEntity {

    /** EMPLOYEE（OMP/WMS 员工）/ OMS_ACCOUNT（客户侧账号）/ SYSTEM */
    @Column(name = "actor_type", nullable = false, length = 16)
    private String actorType;

    @Column(name = "actor_account", length = 64)
    private String actorAccount;

    @Column(nullable = false, length = 64)
    private String action;

    /** BATCH / CONFIGURATION / CONNECTION / OPERATION（查询分类，写入时派生）。 */
    @Column(nullable = false, length = 24)
    private String category = "OPERATION";

    @Column(name = "target_type", length = 64)
    private String targetType;

    @Column(name = "target_id", length = 64)
    private String targetId;

    @Column(length = 1024)
    private String detail;

    public String getActorType() { return actorType; }
    public void setActorType(String actorType) { this.actorType = actorType; }
    public String getActorAccount() { return actorAccount; }
    public void setActorAccount(String actorAccount) { this.actorAccount = actorAccount; }
    public String getAction() { return action; }
    public void setAction(String action) { this.action = action; }
    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }
    public String getTargetType() { return targetType; }
    public void setTargetType(String targetType) { this.targetType = targetType; }
    public String getTargetId() { return targetId; }
    public void setTargetId(String targetId) { this.targetId = targetId; }
    public String getDetail() { return detail; }
    public void setDetail(String detail) { this.detail = detail; }
}
