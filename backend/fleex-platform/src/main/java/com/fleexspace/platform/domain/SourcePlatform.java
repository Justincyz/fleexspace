package com.fleexspace.platform.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * 订单来源 / 授权平台统一维度（规格 §4.5，裁决 4 / TC-WP01-016）：
 * 授权页平台与订单规则来源代码同属一张表，差异只在 source_type 与是否可授权；
 * 新增来源只加行、不改表。
 */
@Entity
@Table(name = "platform_source_platform",
        uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "code"}))
public class SourcePlatform extends BaseEntity {

    public enum SourceType { PLATFORM, ERP }

    /** 来源代码★：如 amazon、tiktok_shop、shopify、eccang，创建后不可改 */
    @Column(nullable = false, length = 64, updatable = false)
    private String code;

    @Column(nullable = false, length = 128)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(name = "source_type", nullable = false, length = 16)
    private SourceType sourceType;

    /** 适配器标识（ERP 来源可空） */
    @Column(name = "adapter_id", length = 64)
    private String adapterId;

    /** 是否可在授权页授权（如 metro 仅作订单来源 → false） */
    @Column(nullable = false)
    private boolean authorizable = true;

    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public SourceType getSourceType() { return sourceType; }
    public void setSourceType(SourceType sourceType) { this.sourceType = sourceType; }
    public String getAdapterId() { return adapterId; }
    public void setAdapterId(String adapterId) { this.adapterId = adapterId; }
    public boolean isAuthorizable() { return authorizable; }
    public void setAuthorizable(boolean authorizable) { this.authorizable = authorizable; }
}
