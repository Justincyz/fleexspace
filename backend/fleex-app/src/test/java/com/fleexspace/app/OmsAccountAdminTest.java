package com.fleexspace.app;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * TC-WP01-003：子账号建号必须选角色（空角色拒绝且不建号）；
 * 管理员重置子账号密码只动目标账号——兄弟账号密码不受影响（密码独立性）。
 */
class OmsAccountAdminTest extends AbstractIntegrationTest {

    @Autowired
    TenantService tenantService;
    @Autowired
    CustomerService customerService;
    @Autowired
    OmsAccountService accountService;
    @Autowired
    OmsRoleService roleService;

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String NEW_PW = "Zt7!wR4&nB3s";

    private record Fixture(Long tenantId, Long customerId, Long roleId) {
    }

    private Fixture fixture() {
        int n = SEQ.incrementAndGet();
        Tenant t = tenantService.createTenant("T-OA-" + n, "账号租户" + n, "5PAE");
        Customer c = customerService.createCustomer(t.getId(), new CustomerService.CreateCustomerCommand(
                "账号客户" + n, "公司", "US", "oa-admin-" + n, "Init#9kQ2x",
                "oa-admin-" + n + "@example.com", "13800001111", true, Set.of(),
                "cust@example.com", "13800001111"), "op");
        OmsRole role = roleService.createRole(t.getId(), c.getId(), "子账号角色" + n, Set.of(), "op");
        return new Fixture(t.getId(), c.getId(), role.getId());
    }

    @Test
    void createSubAccount_withoutRole_isRejectedAndNotCreated() {
        Fixture f = fixture();
        assertThatThrownBy(() -> accountService.createSubAccount(f.tenantId(), f.customerId(),
                "oa-sub-norole", "Sub#1234x", null, "s@example.com", null, true, Set.of()))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("角色不能为空")
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.ROLE_REQUIRED);
        // 未建号：按账号查询应为 NOT_FOUND
        assertThatThrownBy(() -> accountService.getAccount(f.tenantId(), "oa-sub-norole"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.ACCOUNT_NOT_FOUND);
    }

    @Test
    void createSubAccount_withRoleOfAnotherCustomer_isRejected() {
        Fixture f = fixture();
        int n = SEQ.incrementAndGet();
        Customer other = customerService.createCustomer(f.tenantId(), new CustomerService.CreateCustomerCommand(
                "别家客户" + n, "公司", "US", "oa-admin-other-" + n, "Init#9kQ2x",
                "other@example.com", "13800002222", true, Set.of(),
                "other-cust@example.com", "13800002222"), "op");
        OmsRole foreignRole = roleService.createRole(f.tenantId(), other.getId(), "别家角色" + n, Set.of(), "op");
        assertThatThrownBy(() -> accountService.createSubAccount(f.tenantId(), f.customerId(),
                "oa-sub-foreign", "Sub#1234x", foreignRole.getId(), "s@example.com", null, true, Set.of()))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    void resetPassword_onlyAffectsTargetAccount() {
        Fixture f = fixture();
        String shared = "Same#1234x";
        accountService.createSubAccount(f.tenantId(), f.customerId(), "oa-sub-a", shared,
                f.roleId(), "a@example.com", null, true, Set.of());
        accountService.createSubAccount(f.tenantId(), f.customerId(), "oa-sub-b", shared,
                f.roleId(), "b@example.com", null, true, Set.of());

        accountService.resetPassword(f.tenantId(), "oa-sub-a", "Tmp#9kQ2x", "op");

        // 目标账号：旧密码失效（改密校验旧密码 → AUTH_FAILED），且被置强制改密标记
        assertThatThrownBy(() -> accountService.changePassword(f.tenantId(), "oa-sub-a", shared, NEW_PW))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.AUTH_FAILED);
        assertThat(accountService.getAccount(f.tenantId(), "oa-sub-a").isMustChangePassword()).isTrue();
        // 兄弟账号：密码原样可用（用旧密码成功完成一次改密即证明未受影响）
        accountService.changePassword(f.tenantId(), "oa-sub-b", shared, NEW_PW);
        assertThat(accountService.getAccount(f.tenantId(), "oa-sub-b").isMustChangePassword()).isFalse();
    }
}
