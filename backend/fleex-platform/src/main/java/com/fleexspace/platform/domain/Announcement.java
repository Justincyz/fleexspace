package com.fleexspace.platform.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.HashSet;
import java.util.Set;

/**
 * 公告（P0010 / 规格 §10.4）：运营方（OMP）向客户（OMS）的单向广播。
 * 三态：草稿 / 已发布 / 已废弃（已废弃为终态，不设物理删除——权限树无删除点）。
 * 受众：全部客户 / 指定客户（targetCustomerIds 取自客户主数据）；推送系统固定 oms
 * （由发布面页签决定、不可改）；永久展示者常驻 OMS 首页公告区，非永久者亦在
 * 公告区列表内（展示期限细则为开放项挂账，见 P0010 开放项 2）。
 * 附件为独立子资源实体 AnnouncementAttachment（文件体落存储抽象，
 * Justin 2026-12-13 批准本地持久卷首发）；本实体 attachments JSON 列为
 * 存量元数据只读遗留，迁移回填为 LEGACY_UNAVAILABLE 附件行后不再写入。
 */
@Entity
@Table(name = "platform_announcement")
public class Announcement extends BaseEntity {

    public enum Status { DRAFT, PUBLISHED, DISCARDED }

    public enum Audience { ALL, SPECIFIC }

    /** 推送系统唯一档：OMS 客户端（P0010 实测：页签与表单双证，无 WMS 面）。 */
    public static final String PUSH_SYSTEM_OMS = "OMS";

    @Column(nullable = false, length = 256)
    private String title;

    /** 富文本正文（HTML） */
    @Column(nullable = false, columnDefinition = "text")
    private String contentHtml;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.DRAFT;

    @Column(name = "published_at")
    private Instant publishedAt;

    /** 推送系统：固定 OMS，创建时落值、不可改。 */
    @Column(name = "push_system", nullable = false, length = 16)
    private String pushSystem = PUSH_SYSTEM_OMS;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Audience audience = Audience.ALL;

    /** 指定客户时的目标客户集（客户主数据 id）；audience=ALL 时恒为空集。 */
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "platform_announcement_target",
            joinColumns = @JoinColumn(name = "announcement_id"))
    @Column(name = "customer_id")
    private Set<Long> targetCustomerIds = new HashSet<>();

    /** 是否永久展示（常驻 OMS 首页公告区）。 */
    @Column(nullable = false)
    private boolean permanent = false;

    /** 存量附件元数据 JSON（只读遗留）：[{fileName, extension, sizeBytes}]，新写入走附件子资源。 */
    @Column(name = "attachments", columnDefinition = "text")
    private String attachmentsJson;

    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getContentHtml() { return contentHtml; }
    public void setContentHtml(String contentHtml) { this.contentHtml = contentHtml; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getPublishedAt() { return publishedAt; }
    public void setPublishedAt(Instant publishedAt) { this.publishedAt = publishedAt; }
    public String getPushSystem() { return pushSystem; }
    public void setPushSystem(String pushSystem) { this.pushSystem = pushSystem; }
    public Audience getAudience() { return audience; }
    public void setAudience(Audience audience) { this.audience = audience; }
    public Set<Long> getTargetCustomerIds() { return targetCustomerIds; }
    public void setTargetCustomerIds(Set<Long> targetCustomerIds) { this.targetCustomerIds = targetCustomerIds; }
    public boolean isPermanent() { return permanent; }
    public void setPermanent(boolean permanent) { this.permanent = permanent; }
    public String getAttachmentsJson() { return attachmentsJson; }
    public void setAttachmentsJson(String attachmentsJson) { this.attachmentsJson = attachmentsJson; }
}
