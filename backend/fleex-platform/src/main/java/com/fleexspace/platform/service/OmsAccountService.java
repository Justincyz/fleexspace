package com.fleexspace.platform.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.repo.OmsAccountRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Set;

/**
* OMS 账号骨架（WP-01）：管理员账号与子账号的创建、个人资料口径。
* F5 定案：个人中心回显联系方式 —— profile 只读账号自身字段，永不回落主账号。
* 验证码投递路由与显示口径分离：本人有电话投本人、无则回落同客户管理员账号（规格 §4.1）。
*/
@Service
public class OmsAccountService {

private final OmsAccountRepository repository;
private final PasswordEncoder passwordEncoder;
private final AuditService auditService;

public OmsAccountService(OmsAccountRepository repository,
PasswordEncoder passwordEncoder,
AuditService auditService) {
this.repository = repository;
this.passwordEncoder = passwordEncoder;
this.auditService = auditService;
}

/** 个人中心视图：字段全部来自账号本人（F5）。 */
public record ProfileView(String account, String type, String email, String phone) {
}

@Transactional
public OmsAccount createAdminAccount(Long tenantId, Long customerId, String account,
String rawPassword, String email, String phone) {
assertAccountFree(tenantId, account);
OmsAccount acc = new OmsAccount();
acc.setTenantId(tenantId);
acc.setCustomerId(customerId);
acc.setAccount(account);
acc.setPasswordHash(passwordEncoder.encode(rawPassword));
acc.setType(OmsAccount.Type.ADMIN);
acc.setEmail(email);
acc.setPhone(phone);
acc.setWarehouseScopeAll(true);
OmsAccount saved = repository.save(acc);
auditService.record(tenantId, "OMS_ACCOUNT", account, "OMS_ADMIN_CREATED",
"Customer", String.valueOf(customerId), null);
return saved;
}

@Transactional
public OmsAccount createSubAccount(Long tenantId, Long customerId, String account,
String rawPassword, Long omsRoleId,
String email, String phone,
boolean warehouseScopeAll, Set<Long> warehouseIds) {
assertAccountFree(tenantId, account);
OmsAccount acc = new OmsAccount();
acc.setTenantId(tenantId);
acc.setCustomerId(customerId);
acc.setAccount(account);
acc.setPasswordHash(passwordEncoder.encode(rawPassword));
acc.setType(OmsAccount.Type.SUB);
acc.setOmsRoleId(omsRoleId);
acc.setEmail(email);
acc.setPhone(phone);
acc.setWarehouseScopeAll(warehouseScopeAll);
if (warehouseIds!= null) {
acc.setWarehouseIds(warehouseIds);
}
OmsAccount saved = repository.save(acc);
auditService.record(tenantId, "OMS_ACCOUNT", account, "OMS_SUB_CREATED",
"Customer", String.valueOf(customerId), null);
return saved;
}

private void assertAccountFree(Long tenantId, String account) {
if (repository.existsByTenantIdAndAccount(tenantId, account)) {
throw new BizException(ErrorCode.DUPLICATE_CODE, "OMS 账号已存在: " + account);
}
}

@Transactional(readOnly = true)
public OmsAccount getAccount(Long tenantId, String account) {
return repository.findByTenantIdAndAccount(tenantId, account)
.orElseThrow(() -> new BizException(ErrorCode.ACCOUNT_NOT_FOUND, "账号不存在: " + account));
}

/** 个人中心：回显本人 email/phone（F5 定案，禁止回显主账号）。 */
@Transactional(readOnly = true)
public ProfileView getProfile(Long tenantId, String account) {
OmsAccount acc = getAccount(tenantId, account);
return new ProfileView(acc.getAccount(), acc.getType().name(), acc.getEmail(), acc.getPhone());
}

/** 本人修改本人联系方式。 */
@Transactional
public void updateOwnContact(Long tenantId, String account, String email, String phone) {
OmsAccount acc = getAccount(tenantId, account);
acc.setEmail(email);
acc.setPhone(phone);
repository.save(acc);
}

/**
* 验证码投递目标（与显示口径分离，规格 §4.1）：
* 本人有电话 → 本人电话；本人无电话 → 同客户管理员账号电话；都没有 → null（无可用通道）。
*/
@Transactional(readOnly = true)
public String resolveVerificationPhone(Long tenantId, String account) {
OmsAccount acc = getAccount(tenantId, account);
if (acc.getPhone()!= null &&!acc.getPhone().isBlank()) {
return acc.getPhone();
}
return repository.findByTenantIdAndCustomerIdAndType(tenantId, acc.getCustomerId(), OmsAccount.Type.ADMIN)
.map(OmsAccount::getPhone)
.orElse(null);
}
}
