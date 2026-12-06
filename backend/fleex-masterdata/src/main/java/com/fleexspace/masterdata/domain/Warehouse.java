package com.fleexspace.masterdata.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * 仓库（规格 §4.1）：code★ 与 currency★ 创建后不可改；一期只做自营仓。
 */
@Entity
@Table(name = "md_warehouse",
        uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "code"}))
public class Warehouse extends BaseEntity {

    @Column(nullable = false, length = 32, updatable = false)
    private String code;

    @Column(nullable = false, length = 128)
    private String name;

    /** 一期固定自营仓 */
    @Column(nullable = false, length = 16)
    private String type = "SELF_OPERATED";

    @Column(nullable = false, length = 8, updatable = false)
    private String currency;

    @Column(nullable = false, length = 64)
    private String timezone;

    @Column(length = 512)
    private String address;

    @Column(nullable = false)
    private boolean enabled = true;

    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }
    public String getTimezone() { return timezone; }
    public void setTimezone(String timezone) { this.timezone = timezone; }
    public String getAddress() { return address; }
    public void setAddress(String address) { this.address = address; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
}
