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
import jakarta.persistence.UniqueConstraint;

import java.util.HashSet;
import java.util.Set;

/**
* OMS 客户侧账号（规格 §4.1）：客户管理员账号 + 子账号，同一表、type 区分。
*
* F5 定案（2026-12-04 复核并入规格 §4.1）：子账号个人中心回显的
* email / phone —— 本实体把联系方式做成账号自身字段，禁止回落到主账号或客户级联系方式。
* 客户级联系方式归 Customer 资料层，不在本表。
*/
@Entity
@Table(name = "oms_account",
uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "account"}))
public class OmsAccount extends BaseEntity {

public enum Type { ADMIN, SUB}

@Column(name = "customer_id", nullable = false)
private Long customerId;

@Column(nullable = false, length = 64, updatable = false)
private String account;

@Column(name = "password_hash", nullable = false, length = 100)
private String passwordHash;

@Enumerated(EnumType.STRING)
@Column(nullable = false, length = 8)
private Type type;

/** 子账号绑定的客户内角色；管理员账号为空 */
@Column(name = "oms_role_id")
private Long omsRoleId;

/** 本人邮箱（个人中心回显口径 = 本人字段，F5） */
@Column(length = 128)
private String email;

/** 本人手机号（个人中心回显口径 = 本人字段，F5；验证码路由：有本人电话投本人、无则回落主账号） */
@Column(length = 32)
private String phone;

@Column(nullable = false)
private boolean enabled = true;

/** 密码被重置后置 true：下一次登录必须先完成强制改密（规格 §8.3），改密成功后清零 */
@Column(name = "must_change_password", nullable = false)
private boolean mustChangePassword = false;

/** 子账号仓库数据范围：true = 全部可用仓库；false = 仅 warehouseIds 子集（批次 S 实测口径） */
@Column(name = "warehouse_scope_all", nullable = false)
private boolean warehouseScopeAll = true;

@ElementCollection(fetch = FetchType.EAGER)
@CollectionTable(name = "oms_account_warehouses",
joinColumns = @JoinColumn(name = "account_id"))
@Column(name = "warehouse_id")
private Set<Long> warehouseIds = new HashSet<>();

public Long getCustomerId() { return customerId;}
public void setCustomerId(Long customerId) { this.customerId = customerId;}
public String getAccount() { return account;}
public void setAccount(String account) { this.account = account;}
public String getPasswordHash() { return passwordHash;}
public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash;}
public Type getType() { return type;}
public void setType(Type type) { this.type = type;}
public Long getOmsRoleId() { return omsRoleId;}
public void setOmsRoleId(Long omsRoleId) { this.omsRoleId = omsRoleId;}
public String getEmail() { return email;}
public void setEmail(String email) { this.email = email;}
public String getPhone() { return phone;}
public void setPhone(String phone) { this.phone = phone;}
public boolean isEnabled() { return enabled;}
public void setEnabled(boolean enabled) { this.enabled = enabled;}
public boolean isMustChangePassword() { return mustChangePassword;}
public void setMustChangePassword(boolean v) { this.mustChangePassword = v;}
public boolean isWarehouseScopeAll() { return warehouseScopeAll;}
public void setWarehouseScopeAll(boolean v) { this.warehouseScopeAll = v;}
public Set<Long> getWarehouseIds() { return warehouseIds;}
public void setWarehouseIds(Set<Long> v) { this.warehouseIds = v;}
}
