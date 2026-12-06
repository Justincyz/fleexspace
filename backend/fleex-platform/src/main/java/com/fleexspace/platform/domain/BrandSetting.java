package com.fleexspace.platform.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * 品牌设置（TC-WP01-014）：Logo / 自定义域名 / 主题色，租户级一份。
 * 设置真实生效于 OMS 登录页/页眉由前端读取本设置渲染（领星实测主题色即时生效为正确行为）。
 */
@Entity
@Table(name = "platform_brand_setting",
        uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id"}))
public class BrandSetting extends BaseEntity {

    @Column(name = "logo_url", length = 512)
    private String logoUrl;

    @Column(length = 256)
    private String domain;

    @Column(name = "theme_color", length = 16)
    private String themeColor;

    public String getLogoUrl() { return logoUrl; }
    public void setLogoUrl(String logoUrl) { this.logoUrl = logoUrl; }
    public String getDomain() { return domain; }
    public void setDomain(String domain) { this.domain = domain; }
    public String getThemeColor() { return themeColor; }
    public void setThemeColor(String themeColor) { this.themeColor = themeColor; }
}
