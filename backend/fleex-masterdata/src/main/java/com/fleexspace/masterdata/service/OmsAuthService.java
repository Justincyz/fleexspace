package com.fleexspace.masterdata.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.repo.OmsAccountRepository;
import com.fleexspace.platform.service.AuditService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
* OMS 登录（WP-01/WP-02 衔接口径）。
* 停用拦截顺序照开发文档 §33 定论（2026-11-23 实测）：
* ① 账号不存在或密码错误 → AUTH_FAILED（不区分，避免账号枚举）；
* ② 密码校验、二步验证才判客户状态：
* 客户停用 → ACCOUNT_DISABLED，提示原文「账号已经被停用，请联系WMS管理员」；
* 客户待激活 → ACCOUNT_PENDING_ACTIVATION。
* corner case：停用客户用密码登录，只报密码错误，不得提前泄露停用状态。
*/
@Service
public class OmsAuthService {

private final OmsAccountRepository accountRepository;
private final CustomerRepository customerRepository;
private final PasswordEncoder passwordEncoder;
private final AuditService auditService;

public OmsAuthService(OmsAccountRepository accountRepository,
CustomerRepository customerRepository,
PasswordEncoder passwordEncoder,
AuditService auditService) {
this.accountRepository = accountRepository;
this.customerRepository = customerRepository;
this.passwordEncoder = passwordEncoder;
this.auditService = auditService;
}

@Transactional
public OmsAccount login(Long tenantId, String account, String rawPassword) {
OmsAccount acc = accountRepository.findByTenantIdAndAccount(tenantId, account)
.orElseThrow(() -> new BizException(ErrorCode.AUTH_FAILED));
// 第一步：密码校验（先于一切状态判断）
if (!passwordEncoder.matches(rawPassword, acc.getPasswordHash())) {
throw new BizException(ErrorCode.AUTH_FAILED);
}
// 第二步：账号自身启停
if (!acc.isEnabled()) {
throw new BizException(ErrorCode.ACCOUNT_DISABLED);
}
// 第二步半：密码被重置过 → 必须先走强制改密（规格 §8.3），本路径不得绕过
if (acc.isMustChangePassword()) {
throw new BizException(ErrorCode.MUST_CHANGE_PASSWORD);
}
// 第三步：客户状态（停用拦截点 = 密码之后、二步之前）
Customer customer = customerRepository.findByTenantIdAndId(tenantId, acc.getCustomerId())
.orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "客户不存在: " + acc.getCustomerId()));
switch (customer.getStatus()) {
case DISABLED -> throw new BizException(ErrorCode.ACCOUNT_DISABLED,
"账号已经被停用，请联系WMS管理员");
case PENDING_ACTIVATION -> throw new BizException(ErrorCode.ACCOUNT_PENDING_ACTIVATION);
case ACTIVE -> {
// 放行
}
}
auditService.record(tenantId, "OMS_ACCOUNT", account, "OMS_LOGIN",
"OmsAccount", String.valueOf(acc.getId()), null);
return acc;
}
}
