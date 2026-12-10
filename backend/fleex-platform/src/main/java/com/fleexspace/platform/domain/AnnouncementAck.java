package com.fleexspace.platform.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;

/**
 * 公告弹窗确认留痕（P0010 开放项 2 建议口径）：新公告在客户账号下次登录时弹窗
 * 一次，账号点「我知道了」即落一条本记录，此后该公告不再进入该账号的弹窗待确认集。
 * 确认维度 = **账号**（客户内全账号同见公告，但每个账号各自确认一次，主/子账号
 * 互不代偿）；本记录不是已读回执（一期不做已读回执，OMP 侧不呈现已读数，
 * P0010 开放项 3），仅支撑 OMS 弹窗去重。
 */
@Entity
@Table(name = "platform_announcement_ack",
        uniqueConstraints = @UniqueConstraint(name = "uq_platform_announcement_ack",
                columnNames = {"tenant_id", "announcement_id", "account"}))
public class AnnouncementAck extends BaseEntity {

    @Column(name = "announcement_id", nullable = false)
    private Long announcementId;

    /** 确认账号（OMS 登录账号，主/子账号各自一条）。 */
    @Column(nullable = false, length = 64)
    private String account;

    /** 账号归属客户（落痕时由账号定界回填，便于按客户查留痕）。 */
    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "confirmed_at", nullable = false)
    private Instant confirmedAt;

    public Long getAnnouncementId() { return announcementId; }
    public void setAnnouncementId(Long announcementId) { this.announcementId = announcementId; }
    public String getAccount() { return account; }
    public void setAccount(String account) { this.account = account; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public Instant getConfirmedAt() { return confirmedAt; }
    public void setConfirmedAt(Instant confirmedAt) { this.confirmedAt = confirmedAt; }
}
