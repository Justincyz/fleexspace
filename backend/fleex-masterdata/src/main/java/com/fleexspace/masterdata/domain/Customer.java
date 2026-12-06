package com.fleexspace.masterdata.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapKeyColumn;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
* 客户（规格 §4.1）。
* code 由系统生成（如 5PAE001）、admin_account★ 不可改；
* status 状态机：待激活 → 可用 ⇄ 停用（待激活不得直达停用，见 CustomerService）。
* 财务字段（授信/预警/限制下单/冻结）一期只建字段不执行（总控 WP-02 范围）。
* contactEmail/contactPhone 为联系方式，归客户资料层（与子账号本人联系方式分开，F5）。
*/
@Entity
@Table(name = "md_customer",
uniqueConstraints = {
@UniqueConstraint(columnNames = {"tenant_id", "code"}),
@UniqueConstraint(columnNames = {"tenant_id", "admin_account"})
})
public class Customer extends BaseEntity {

public enum Status {
/** 待激活 */
PENDING_ACTIVATION,
/** 可用 */
ACTIVE,
/** 停用：不能登录 OMS（拦截在密码校验之后，见 OmsAuthService），WMS 筛选默认隐藏 */
DISABLED
}

@Column(nullable = false, length = 32, updatable = false)
private String code;

@Column(nullable = false, length = 128)
private String name;

@Column(length = 256)
private String company;

@Column(length = 8)
private String country;

@Column(name = "admin_account", nullable = false, length = 64, updatable = false)
private String adminAccount;

@ElementCollection(fetch = FetchType.EAGER)
@CollectionTable(name = "md_customer_usable_warehouses",
joinColumns = @JoinColumn(name = "customer_id"))
@Column(name = "warehouse_id")
private Set<Long> usableWarehouseIds = new HashSet<>();

@Column(name = "product_review_exempt", nullable = false)
private boolean productReviewExempt = false;

@Enumerated(EnumType.STRING)
@Column(nullable = false, length = 24)
private Status status = Status.PENDING_ACTIVATION;

/**
 * 软删标记（TC-WP01-012 显式口径）：软删客户从一切业务列表消失，
 * 但客户代码永久保留、永不复用——唯一性校验覆盖含已删在内的全部客户，
 * 杜绝领星「删后复用同代码成功、新建却报已存在」的自相矛盾行为。
 */
@Column(nullable = false)
private boolean deleted = false;

/** 新设备二次验证通道（规格 §8.3：短信或邮箱，按客户而异） */
public enum SecondFactorChannel { SMS, EMAIL }

@Enumerated(EnumType.STRING)
@Column(name = "second_factor_channel", nullable = false, length = 8)
private SecondFactorChannel secondFactorChannel = SecondFactorChannel.SMS;

/** 多币种余额并存（规格 §4.1 balance{}）：币种 → 金额，EUR 等任意币种原生共存（TC-WP01-013） */
@ElementCollection(fetch = FetchType.EAGER)
@CollectionTable(name = "md_customer_balances",
joinColumns = @JoinColumn(name = "customer_id"))
@MapKeyColumn(name = "currency", length = 8)
@Column(name = "amount", precision = 19, scale = 6)
private Map<String, BigDecimal> balances = new HashMap<>();

/** 客户级联系方式（资料层，主账号及有权限者可见；不用于子账号个人中心回显） */
@Column(name = "contact_email", length = 128)
private String contactEmail;

@Column(name = "contact_phone", length = 32)
private String contactPhone;

// ---- 财务字段：一期只建不用（执行逻辑在二期结算包） ----
@Column(name = "credit_limit", precision = 19, scale = 6)
private BigDecimal creditLimit;

@Column(name = "credit_expiry")
private LocalDate creditExpiry;

@Column(name = "warning_balance", precision = 19, scale = 6)
private BigDecimal warningBalance;

@Column(name = "order_limit_amount", precision = 19, scale = 6)
private BigDecimal orderLimitAmount;

@Column(name = "frozen_amount", precision = 19, scale = 6)
private BigDecimal frozenAmount;

public String getCode() { return code;}
public void setCode(String code) { this.code = code;}
public String getName() { return name;}
public void setName(String name) { this.name = name;}
public String getCompany() { return company;}
public void setCompany(String company) { this.company = company;}
public String getCountry() { return country;}
public void setCountry(String country) { this.country = country;}
public String getAdminAccount() { return adminAccount;}
public void setAdminAccount(String adminAccount) { this.adminAccount = adminAccount;}
public Set<Long> getUsableWarehouseIds() { return usableWarehouseIds;}
public void setUsableWarehouseIds(Set<Long> v) { this.usableWarehouseIds = v;}
public boolean isProductReviewExempt() { return productReviewExempt;}
public void setProductReviewExempt(boolean v) { this.productReviewExempt = v;}
public Status getStatus() { return status;}
public void setStatus(Status status) { this.status = status;}
public boolean isDeleted() { return deleted;}
public void setDeleted(boolean deleted) { this.deleted = deleted;}
public SecondFactorChannel getSecondFactorChannel() { return secondFactorChannel;}
public void setSecondFactorChannel(SecondFactorChannel v) { this.secondFactorChannel = v;}
public Map<String, BigDecimal> getBalances() { return balances;}
public void setBalances(Map<String, BigDecimal> v) { this.balances = v;}
public String getContactEmail() { return contactEmail;}
public void setContactEmail(String contactEmail) { this.contactEmail = contactEmail;}
public String getContactPhone() { return contactPhone;}
public void setContactPhone(String contactPhone) { this.contactPhone = contactPhone;}
public BigDecimal getCreditLimit() { return creditLimit;}
public void setCreditLimit(BigDecimal v) { this.creditLimit = v;}
public LocalDate getCreditExpiry() { return creditExpiry;}
public void setCreditExpiry(LocalDate v) { this.creditExpiry = v;}
public BigDecimal getWarningBalance() { return warningBalance;}
public void setWarningBalance(BigDecimal v) { this.warningBalance = v;}
public BigDecimal getOrderLimitAmount() { return orderLimitAmount;}
public void setOrderLimitAmount(BigDecimal v) { this.orderLimitAmount = v;}
public BigDecimal getFrozenAmount() { return frozenAmount;}
public void setFrozenAmount(BigDecimal v) { this.frozenAmount = v;}
}
