package com.fleexspace.app;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.masterdata.service.OmsSessionService;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.repo.AuditLogRepository;
import com.fleexspace.platform.repo.VerificationChallengeRepository;
import com.fleexspace.platform.service.OmsAccountService;
import com.fleexspace.platform.service.OmsRoleService;
import com.fleexspace.platform.service.TenantService;
import com.fleexspace.platform.service.VerificationCodeSender;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * TC-WP01-008/009/010：OMS 登录链路确定性——
 * 008 重置 → 强制改密（密码策略逐项）→ 二步验证（错码拒绝/对码放行）→ 设备信任免验证；
 * 009 OMP「跳转OMS登录」SSO 免密免验证 + 同一操作员会话互斥（后登挤掉先登）；
 * 010 客户停用拦截在二步验证发起之前（不产生验证码挑战），且已登录会话失效须有明确提示而非静默掉线。
 * 验证码经捕获型 VerificationCodeSender 测试替身取得，不落任何真实通道。
 */
class OmsLoginFlowTest extends AbstractIntegrationTest {

    static final AtomicReference<String> LAST_CODE = new AtomicReference<>();
    static final AtomicInteger SEND_COUNT = new AtomicInteger();

    @TestConfiguration
    static class CapturingSenderConfig {
        @Bean
        @Primary
        VerificationCodeSender capturingVerificationCodeSender() {
            return (channel, target, plainCode) -> {
                LAST_CODE.set(plainCode);
                SEND_COUNT.incrementAndGet();
            };
        }
    }

    @Autowired
    TenantService tenantService;
    @Autowired
    CustomerService customerService;
    @Autowired
    OmsAccountService accountService;
    @Autowired
    OmsRoleService roleService;
    @Autowired
    OmsSessionService sessionService;
    @Autowired
    VerificationChallengeRepository challengeRepository;
    @Autowired
    AuditLogRepository auditLogRepository;

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String GOOD_PW = "Kx9#mQ2$vL8p";
    private static final String DISABLED_MSG = "账号已经被停用，请联系WMS管理员";

    private Customer activeCustomer(Long tenantId, String tag, String adminAccount) {
        Customer c = customerService.createCustomer(tenantId, new CustomerService.CreateCustomerCommand(
                "登录客户" + tag, "公司", "US", adminAccount, "Init#9kQ2x",
                adminAccount + "@example.com", "13800003333", true, Set.of(),
                "cust@example.com", "13800003333"), "op");
        customerService.changeStatus(tenantId, c.getId(), Customer.Status.ACTIVE, "op");
        return customerService.getCustomer(tenantId, c.getId());
    }

    private Long newTenantId() {
        int n = SEQ.incrementAndGet();
        Tenant t = tenantService.createTenant("T-LF-" + n, "登录租户" + n, "5PAE");
        return t.getId();
    }

    private String createSub(Long tenantId, Long customerId, String account, String rawPassword) {
        var role = roleService.createRole(tenantId, customerId, "登录角色" + SEQ.incrementAndGet(), Set.of(), "op");
        accountService.createSubAccount(tenantId, customerId, account, rawPassword,
                role.getId(), account + "@example.com", null, true, Set.of());
        return account;
    }

    // ------------------------------------------------------------------ TC-WP01-008

    @Test
    void resetThenForcedChangeThenVerification_fullChain() {
        Long tid = newTenantId();
        Customer c = activeCustomer(tid, "a", "lf-admin-a-" + SEQ.incrementAndGet());
        String sub = createSub(tid, c.getId(), "lf-sub-a-" + SEQ.incrementAndGet(), "Init#9kQ2x");

        accountService.resetPassword(tid, sub, "Tmp#9kQ2x", "op");
        assertThat(auditLogRepository.findByTenantIdAndActionOrderByCreatedAtAsc(tid, "OMS_PASSWORD_RESET"))
                .isNotEmpty();

        // 临时密码登录 → 卡在强制改密，不发会话
        OmsSessionService.LoginOutcome step1 = sessionService.beginLogin(tid, sub, "Tmp#9kQ2x", "dev-1");
        assertThat(step1.stage()).isEqualTo(OmsSessionService.LoginStage.MUST_CHANGE_PASSWORD);
        assertThat(step1.sessionToken()).isNull();

        // 改密（旧密码错误 → AUTH_FAILED）
        assertThatThrownBy(() -> sessionService.completeForcedChange(tid, sub, "Wrong#123x", GOOD_PW, "dev-1"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.AUTH_FAILED);

        // 改密成功 → 新设备未信任 → 进入二步验证
        int sendsBefore = SEND_COUNT.get();
        OmsSessionService.LoginOutcome step2 =
                sessionService.completeForcedChange(tid, sub, "Tmp#9kQ2x", GOOD_PW, "dev-1");
        assertThat(step2.stage()).isEqualTo(OmsSessionService.LoginStage.VERIFICATION_REQUIRED);
        assertThat(step2.challengeId()).isNotNull();
        assertThat(SEND_COUNT.get()).isGreaterThan(sendsBefore);
        String code = LAST_CODE.get();
        assertThat(code).isNotNull().hasSize(6);

        // 错码拒绝
        String wrong = "000000".equals(code) ? "000001" : "000000";
        assertThatThrownBy(() -> sessionService.verifyChallenge(tid, step2.challengeId(), wrong))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.VERIFICATION_FAILED);

        // 对码放行 → 会话可用
        OmsSessionService.LoginOutcome step3 = sessionService.verifyChallenge(tid, step2.challengeId(), code);
        assertThat(step3.stage()).isEqualTo(OmsSessionService.LoginStage.SUCCESS);
        assertThat(step3.sessionToken()).isNotBlank();
        assertThat(sessionService.requireActiveSession(tid, step3.sessionToken()).getAccount()).isEqualTo(sub);

        // 设备已信任：同设备再登录直达成功，不再发码
        int sendsAfterTrust = SEND_COUNT.get();
        OmsSessionService.LoginOutcome step4 = sessionService.beginLogin(tid, sub, GOOD_PW, "dev-1");
        assertThat(step4.stage()).isEqualTo(OmsSessionService.LoginStage.SUCCESS);
        assertThat(SEND_COUNT.get()).isEqualTo(sendsAfterTrust);

        // 临时密码与初始密码均已失效
        assertThatThrownBy(() -> sessionService.beginLogin(tid, sub, "Tmp#9kQ2x", "dev-2"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.AUTH_FAILED);
        assertThatThrownBy(() -> sessionService.beginLogin(tid, sub, "Init#9kQ2x", "dev-2"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.AUTH_FAILED);
    }

    @Test
    void passwordPolicy_rejectsEachViolationClass() {
        Long tid = newTenantId();
        Customer c = activeCustomer(tid, "b", "lf-admin-b-" + SEQ.incrementAndGet());
        String sub = createSub(tid, c.getId(), "lf-sub-b-" + SEQ.incrementAndGet(), "Init#9kQ2x");
        accountService.resetPassword(tid, sub, "Tmp#9kQ2x", "op");

        String[] bad = {
                "Kx9#mQ",              // 长度不足（<12）
                "Kx9mQ2vL8pZw3",       // 缺特殊字符
                "LF-SUB-B-" + SEQ.get() + "#kQ9x", // 含账号名（大小写不敏感）——见下方替换
                "Abc9#mQ2vL8pZ",       // 含递增连续段 Abc
                "Zyx9#mQ2vL8pK"        // 含递减连续段 Zyx
        };
        // 含账号名用例按实际账号名拼装，确保命中 contains 校验
        bad[2] = sub.toUpperCase() + "#kQ9xW";
        for (String pw : bad) {
            assertThatThrownBy(() -> sessionService.completeForcedChange(tid, sub, "Tmp#9kQ2x", pw, "dev-p"))
                    .as("应拒绝密码: %s", pw)
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).errorCode())
                    .isEqualTo(ErrorCode.PASSWORD_POLICY_VIOLATION);
        }
        // 全部拒绝后强制改密标记仍在，合规密码可一次通过
        OmsSessionService.LoginOutcome ok =
                sessionService.completeForcedChange(tid, sub, "Tmp#9kQ2x", GOOD_PW, "dev-p");
        assertThat(ok.stage()).isEqualTo(OmsSessionService.LoginStage.VERIFICATION_REQUIRED);
    }

    // ------------------------------------------------------------------ TC-WP01-009

    @Test
    void ssoLogin_skipsPasswordAndVerification_andSessionsAreMutuallyExclusivePerOperator() {
        Long tid = newTenantId();
        Customer ca = activeCustomer(tid, "c", "lf-admin-c-" + SEQ.incrementAndGet());
        Customer cb = activeCustomer(tid, "d", "lf-admin-d-" + SEQ.incrementAndGet());

        OmsSessionService.LoginOutcome o1 = sessionService.ssoLogin(tid, ca.getId(), "omp-op");
        assertThat(o1.stage()).isEqualTo(OmsSessionService.LoginStage.SUCCESS);
        assertThat(sessionService.requireActiveSession(tid, o1.sessionToken()).getAccount())
                .isEqualTo(ca.getAdminAccount());

        // 同一操作员跳转另一客户 → 先前 SSO 会话被挤掉
        OmsSessionService.LoginOutcome o2 = sessionService.ssoLogin(tid, cb.getId(), "omp-op");
        assertThatThrownBy(() -> sessionService.requireActiveSession(tid, o1.sessionToken()))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.SESSION_INVALID);
        assertThat(sessionService.requireActiveSession(tid, o2.sessionToken()).getAccount())
                .isEqualTo(cb.getAdminAccount());

        // 不同操作员互不影响
        OmsSessionService.LoginOutcome o3 = sessionService.ssoLogin(tid, ca.getId(), "omp-op-2");
        assertThat(sessionService.requireActiveSession(tid, o2.sessionToken()).getAccount())
                .isEqualTo(cb.getAdminAccount());
        assertThat(sessionService.requireActiveSession(tid, o3.sessionToken()).getAccount())
                .isEqualTo(ca.getAdminAccount());

        // SSO 免密免验证：即使管理员被重置置了强制改密标记，SSO 仍直达
        accountService.resetPassword(tid, ca.getAdminAccount(), "Tmp#9kQ2x", "op");
        OmsSessionService.LoginOutcome o4 = sessionService.ssoLogin(tid, ca.getId(), "omp-op-3");
        assertThat(o4.stage()).isEqualTo(OmsSessionService.LoginStage.SUCCESS);
    }

    // ------------------------------------------------------------------ TC-WP01-010

    @Test
    void disabledCustomer_blockedBeforeVerification_withExactPrompt() {
        Long tid = newTenantId();
        String admin = "lf-admin-e-" + SEQ.incrementAndGet();
        Customer c = activeCustomer(tid, "e", admin);
        customerService.changeStatus(tid, c.getId(), Customer.Status.DISABLED, "op");

        int sendsBefore = SEND_COUNT.get();
        assertThatThrownBy(() -> sessionService.beginLogin(tid, admin, "Init#9kQ2x", "dev-9"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining(DISABLED_MSG)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.ACCOUNT_DISABLED);
        // 拦截在验证之前：没有发出任何验证码、没有落任何挑战记录
        assertThat(SEND_COUNT.get()).isEqualTo(sendsBefore);
        OmsAccount acc = accountService.getAccount(tid, admin);
        assertThat(challengeRepository.findByTenantIdAndAccountId(tid, acc.getId())).isEmpty();

        // 密码错误时不泄露停用状态（先校验密码）
        assertThatThrownBy(() -> sessionService.beginLogin(tid, admin, "Wrong#123x", "dev-9"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.AUTH_FAILED);

        // SSO 对停用客户同样拒绝
        assertThatThrownBy(() -> sessionService.ssoLogin(tid, c.getId(), "omp-op"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.ACCOUNT_DISABLED);
    }

    @Test
    void pendingCustomer_cannotLogin() {
        Long tid = newTenantId();
        String admin = "lf-admin-f-" + SEQ.incrementAndGet();
        customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "待激活客户", "公司", "US", admin, "Init#9kQ2x",
                admin + "@example.com", "13800003333", true, Set.of(),
                "cust@example.com", "13800003333"), "op");
        assertThatThrownBy(() -> sessionService.beginLogin(tid, admin, "Init#9kQ2x", "dev-1"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.ACCOUNT_PENDING_ACTIVATION);
    }

    @Test
    void midSessionDisable_invalidatesSessionWithExplicitNotice() {
        Long tid = newTenantId();
        Customer c = activeCustomer(tid, "g", "lf-admin-g-" + SEQ.incrementAndGet());
        OmsSessionService.LoginOutcome o = sessionService.ssoLogin(tid, c.getId(), "omp-op");
        assertThat(sessionService.requireActiveSession(tid, o.sessionToken())).isNotNull();

        customerService.changeStatus(tid, c.getId(), Customer.Status.DISABLED, "op");
        // 会话失效必须有明确提示（领星原行为是刷新静默掉线、无提示——复刻口径为显式报错）
        assertThatThrownBy(() -> sessionService.requireActiveSession(tid, o.sessionToken()))
                .isInstanceOf(BizException.class)
                .hasMessageContaining(DISABLED_MSG)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.ACCOUNT_DISABLED);
        // 会话已被注销：再次访问是会话无效，而非重复报停用
        assertThatThrownBy(() -> sessionService.requireActiveSession(tid, o.sessionToken()))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.SESSION_INVALID);
    }
}
