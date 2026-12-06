package com.fleexspace.platform.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * OMS 登录会话（规格 §8.3）：密码登录与 OMP→OMS SSO 跳转共用。
 * SSO 会话带 ssoOperator（发起跳转的员工账号）：同一员工对多个客户的 SSO 会话互斥，
 * 跳新客户即挤掉旧客户的 SSO 会话。active=false 表示已失效（登出/被挤/客户停用连带）。
 */
@Entity
@Table(name = "oms_session")
public class OmsSession extends BaseEntity {

    public enum LoginType { PASSWORD, SSO }

    @Column(nullable = false, length = 64, unique = true)
    private String token;

    @Column(name = "account_id", nullable = false)
    private Long accountId;

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Enumerated(EnumType.STRING)
    @Column(name = "login_type", nullable = false, length = 16)
    private LoginType loginType;

    /** SSO 发起人（员工账号）；密码登录为空 */
    @Column(name = "sso_operator", length = 64)
    private String ssoOperator;

    @Column(name = "device_id", length = 128)
    private String deviceId;

    @Column(nullable = false)
    private boolean active = true;

    public String getToken() { return token; }
    public void setToken(String token) { this.token = token; }
    public Long getAccountId() { return accountId; }
    public void setAccountId(Long accountId) { this.accountId = accountId; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public LoginType getLoginType() { return loginType; }
    public void setLoginType(LoginType loginType) { this.loginType = loginType; }
    public String getSsoOperator() { return ssoOperator; }
    public void setSsoOperator(String ssoOperator) { this.ssoOperator = ssoOperator; }
    public String getDeviceId() { return deviceId; }
    public void setDeviceId(String deviceId) { this.deviceId = deviceId; }
    public boolean isActive() { return active; }
    public void setActive(boolean active) { this.active = active; }
}
