package com.fleexspace.app;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.masterdata.service.OmsAuthService;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
* OMS 登录 corner case —— 证据：开发文档 §33（2026-11-23 定论）。
* 停用拦截发生在，提示原文「账号已经被停用，请联系WMS管理员」。
*/
class OmsAuthCornerCaseTest extends AbstractIntegrationTest {

@Autowired
TenantService tenantService;
@Autowired
CustomerService customerService;
@Autowired
OmsAuthService authService;

private static final AtomicInteger SEQ = new AtomicInteger();
private static final String PASSWORD = "InitPass1!";

private record Fixture(Long tenantId, Long customerId, String adminAccount) {
}

private Fixture newCustomer(Customer.Status targetStatus) {
int n = SEQ.incrementAndGet();
Tenant t = tenantService.createTenant("T-AUTH-" + n, "登录租户" + n, "5PAE");
String admin = "auth-admin-" + n;
Customer c = customerService.createCustomer(t.getId(),
new CustomerService.CreateCustomerCommand("登录客户", "Co", "US", admin, PASSWORD,
"a@example.com", "13800000000", false, Set.of(), null, null), "op");
if (targetStatus!= Customer.Status.PENDING_ACTIVATION) {
customerService.changeStatus(t.getId(), c.getId(), Customer.Status.ACTIVE, "op");
if (targetStatus == Customer.Status.DISABLED) {
customerService.changeStatus(t.getId(), c.getId(), Customer.Status.DISABLED, "op");
}
}
return new Fixture(t.getId(), c.getId(), admin);
}

@Test
void activeCustomer_loginSucceeds() {
Fixture f = newCustomer(Customer.Status.ACTIVE);
OmsAccount acc = authService.login(f.tenantId(), f.adminAccount(), PASSWORD);
assertThat(acc.getAccount()).isEqualTo(f.adminAccount());
}

@Test
void disabledCustomer_correctPassword_rejectedWithExactLingxingMessage() {
Fixture f = newCustomer(Customer.Status.DISABLED);
assertThatThrownBy(() -> authService.login(f.tenantId(), f.adminAccount(), PASSWORD))
.isInstanceOf(BizException.class)
.satisfies(e -> {
BizException be = (BizException) e;
assertThat(be.errorCode()).isEqualTo(ErrorCode.ACCOUNT_DISABLED);
assertThat(be.getMessage()).isEqualTo("账号已经被停用，请联系WMS管理员");
});
}

@Test
void disabledCustomer_wrongPassword_reportsAuthFailed_notDisabled() {
// 关键 corner：停用状态不得在密码校验之前泄露 —— 错密码只报 AUTH_FAILED
Fixture f = newCustomer(Customer.Status.DISABLED);
assertThatThrownBy(() -> authService.login(f.tenantId(), f.adminAccount(), "WrongPass9!"))
.isInstanceOf(BizException.class)
.extracting(e -> ((BizException) e).errorCode())
.isEqualTo(ErrorCode.AUTH_FAILED);
}

@Test
void pendingActivationCustomer_correctPassword_rejectedAsPending() {
Fixture f = newCustomer(Customer.Status.PENDING_ACTIVATION);
assertThatThrownBy(() -> authService.login(f.tenantId(), f.adminAccount(), PASSWORD))
.isInstanceOf(BizException.class)
.extracting(e -> ((BizException) e).errorCode())
.isEqualTo(ErrorCode.ACCOUNT_PENDING_ACTIVATION);
}

@Test
void unknownAccount_andWrongPassword_bothAuthFailed() {
Fixture f = newCustomer(Customer.Status.ACTIVE);
assertThatThrownBy(() -> authService.login(f.tenantId(), "no-such-account", PASSWORD))
.isInstanceOf(BizException.class)
.extracting(e -> ((BizException) e).errorCode())
.isEqualTo(ErrorCode.AUTH_FAILED);
assertThatThrownBy(() -> authService.login(f.tenantId(), f.adminAccount(), "WrongPass9!"))
.isInstanceOf(BizException.class)
.extracting(e -> ((BizException) e).errorCode())
.isEqualTo(ErrorCode.AUTH_FAILED);
}
}
