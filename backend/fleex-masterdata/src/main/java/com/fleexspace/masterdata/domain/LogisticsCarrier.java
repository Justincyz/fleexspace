package com.fleexspace.masterdata.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * 物流商账号（规格 §4.4 CarrierAccount，深挖三十四轮补实体面）：
 * 官方承运商（SYSTEM 平台预置）/ 自定义物流商（CUSTOM 仓方自建）。
 * 打单 API 凭证（credentials）不在本实体落明文——保险库口径已评估登记
 * （开发文档/物流商打单凭证面评估-20261226.md，深挖三十五轮）：后续只加
 * credential_ref 引用、write-only 录入/轮换、永不回显，连接器立项时整包落地。
 */
@Entity
@Table(name = "md_logistics_carrier",
        uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "code"}))
public class LogisticsCarrier extends BaseEntity {

    public enum Kind { CUSTOM, SYSTEM }

    @Column(nullable = false, length = 64)
    private String code;

    @Column(nullable = false, length = 128)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Kind kind = Kind.CUSTOM;

    @Column(nullable = false)
    private boolean enabled = true;

    public String getCode() { return code; }
    public void setCode(String v) { this.code = v; }
    public String getName() { return name; }
    public void setName(String v) { this.name = v; }
    public Kind getKind() { return kind; }
    public void setKind(Kind v) { this.kind = v; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean v) { this.enabled = v; }
}
