package com.fleexspace.app;

import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.domain.OmsRole;
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.service.OmsAccountService;
import com.fleexspace.platform.service.OmsRoleService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
* F5 定案回归（2026-12-04 并入规格 §4.1/§4.2）：
* 子账号个人中心回显联系方式，不得回显主账号（领星实测为主账号回显，属疑似 bug，不复刻）。
* 验证码路由与显示分离：本人无电话时回落主账号电话。
*/
class OmsProfileF5Test extends AbstractIntegrationTest {

@Autowired
TenantService tenantService;
@Autowired
CustomerService customerService;
@Autowired
OmsAccountService accountService;
@Autowired
OmsRoleService roleService;

private static final AtomicInteger SEQ = new AtomicInteger();

private record Fixture(Long tenantId, Long customerId, Long roleId) {
}

private Fixture newCustomerWithAdmin() {
int n = SEQ.incrementAndGet();
Tenant t = tenantService.createTenant("T-F5-" + n, "F5租户" + n, "5PAE");
Customer c = customerService.createCustomer(t.getId(),
new CustomerService.CreateCustomerCommand("F5客户", "Co", "CN", "f5-admin-" + n, "InitPass1!",
"boss@example.com", "18900001111", false, Set.of(), null, null), "op");
// 建号须绑角色（TC-WP01-003 口径，2026-12-06 覆盖深化轮补齐）：先建客户内角色再建子账号
OmsRole role = roleService.createRole(t.getId(), c.getId(), "F5角色", Set.of(), "op");
return new Fixture(t.getId(), c.getId(), role.getId());
}

@Test
void subAccountProfile_showsOwnContact_notAdmins() {
Fixture f = newCustomerWithAdmin();
accountService.createSubAccount(f.tenantId(), f.customerId(), "f5-sub-1", "SubPass1!",
f.roleId(), "sub.own@example.com", "13700002222", true, Set.of());
OmsAccountService.ProfileView profile = accountService.getProfile(f.tenantId(), "f5-sub-1");
// 断言回显的是子账号本人，而非主账号的 boss@example.com / 18900001111
assertThat(profile.email()).isEqualTo("sub.own@example.com");
assertThat(profile.phone()).isEqualTo("13700002222");
}

@Test
void subAccountProfile_afterOwnUpdate_reflectsOwnNewValues() {
Fixture f = newCustomerWithAdmin();
accountService.createSubAccount(f.tenantId(), f.customerId(), "f5-sub-2", "SubPass1!",
f.roleId(), "old@example.com", "13700003333", true, Set.of());
accountService.updateOwnContact(f.tenantId(), "f5-sub-2", "new@example.com", "13700004444");
OmsAccountService.ProfileView profile = accountService.getProfile(f.tenantId(), "f5-sub-2");
assertThat(profile.email()).isEqualTo("new@example.com");
assertThat(profile.phone()).isEqualTo("13700004444");
}

@Test
void verificationPhone_prefersOwn_fallsBackToAdmin() {
Fixture f = newCustomerWithAdmin();
// 有本人电话 → 本人
accountService.createSubAccount(f.tenantId(), f.customerId(), "f5-sub-3", "SubPass1!",
f.roleId(), "s3@example.com", "13700005555", true, Set.of());
assertThat(accountService.resolveVerificationPhone(f.tenantId(), "f5-sub-3"))
.isEqualTo("13700005555");
// 无本人电话 → 回落主账号电话（客户管理员在建客户时登记的 18900001111）
accountService.createSubAccount(f.tenantId(), f.customerId(), "f5-sub-4", "SubPass1!",
f.roleId(), "s4@example.com", null, true, Set.of());
assertThat(accountService.resolveVerificationPhone(f.tenantId(), "f5-sub-4"))
.isEqualTo("18900001111");
}
}
