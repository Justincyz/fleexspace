package com.fleexspace.billing.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * 看板勾选配置（决策 D0017 B5 / 补丁 P0017 / 规格 §9.2）：客户在 UI 端
 * 按需求自定义勾选的看板字段/顺序/显隐/参数，按（端 × 配置归属）保存——
 * OMS 以客户账号为归属（owner_key=账号），OMP 以租户为归属
 * （owner_key=TENANT），WMS 以仓库为归属（owner_key=仓库 id）。
 * items_json 为勾选项数组 JSON 文本：[{key,visible,sortOrder,params}]，
 * key 必须在字段目录内且适用于本端（服务层校验）；无保存记录时回目录
 * 默认勾选，不落空行冒充已自定义。
 */
@Entity
@Table(name = "bl_dashboard_config",
        uniqueConstraints = @UniqueConstraint(name = "uq_bl_dashboard_config_owner",
                columnNames = {"tenant_id", "end_code", "owner_key"}))
public class DashboardConfig extends BaseEntity {

    /** 端：OMP / OMS / WMS。 */
    @Column(name = "end_code", nullable = false, length = 8)
    private String endCode;

    /** 配置归属键：OMS=客户账号，OMP=TENANT，WMS=仓库 id 字符串。 */
    @Column(name = "owner_key", nullable = false, length = 128)
    private String ownerKey;

    /** 勾选项 JSON 数组文本（字段 key/显隐/排序/参数）。 */
    @Column(name = "items_json", nullable = false, columnDefinition = "text")
    private String itemsJson;

    public String getEndCode() { return endCode; }
    public void setEndCode(String v) { this.endCode = v; }
    public String getOwnerKey() { return ownerKey; }
    public void setOwnerKey(String v) { this.ownerKey = v; }
    public String getItemsJson() { return itemsJson; }
    public void setItemsJson(String v) { this.itemsJson = v; }
}
