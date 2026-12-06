package com.fleexspace.masterdata.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * 客户 API 密钥对（规格 §4.1 / §11 / TC-WP02-002）：建客户时系统自动生成 1 对。
 * 字段与 OMS「API 信息」页口径一致：App Key / Secret / 备注 / 创建时间 / 创建人。
 * 这是系统签发给客户本人的凭证，归客户管理员在 API 信息页查看（与 §4.5「客户密钥进保险库」
 * 针对的平台授权凭证不是一回事）。系统测试产品 ceshi 按规格 §4.1 明确不复刻，不在此列。
 */
@Entity
@Table(name = "md_customer_api_key",
        uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "app_key"}))
public class CustomerApiKey extends BaseEntity {

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "app_key", nullable = false, length = 64)
    private String appKey;

    @Column(name = "app_secret", nullable = false, length = 128)
    private String appSecret;

    @Column(length = 256)
    private String remark;

    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public String getAppKey() { return appKey; }
    public void setAppKey(String appKey) { this.appKey = appKey; }
    public String getAppSecret() { return appSecret; }
    public void setAppSecret(String appSecret) { this.appSecret = appSecret; }
    public String getRemark() { return remark; }
    public void setRemark(String remark) { this.remark = remark; }
}
