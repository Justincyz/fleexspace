package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.service.OmsAccountService;
import com.fleexspace.platform.service.TenantService;
import com.fleexspace.platform.service.VerificationCodeSender;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * OMS 单步登录口径收敛（总控裁定，2026-12-07；契约 OMS v1.0.6）：POST /api/oms/auth/login
 * 内部委托多阶段链 begin 语义，响应与 /login/begin 同形（StageView）。
 * 覆盖：已信任设备单步直达 SUCCESS 并发正式令牌（可打业务端点）；未信任设备单步只回
 * VERIFICATION_REQUIRED 且不发令牌（无令牌打业务端点 401）；须改密账号单步回
 * MUST_CHANGE_PASSWORD 阶段且不发令牌、不发挑战；错密/停用错误口径与拦截顺序不变
 * （AUTH_FAILED 先于停用判定、停用文案原文）。验证码经捕获型发送替身取得，不走真实通道。
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = "fleex.security.legacy-header-mode=false")
class OmsLoginConvergeTest extends AbstractIntegrationTest {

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

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "conv-op";
    private static final String INIT_PW = "Init#9kQ2x";
    private static final String TMP_PW = "Tmp#8kL3!zPw";
    private static final String PHONE = "13800003333";

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TenantService tenantService;
    @Autowired
    CustomerService customerService;
    @Autowired
    OmsAccountService accountService;

    private record Fx(long tenantId, long customerId, String adminAccount) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-CNV-" + n, "收敛租户" + n, "5PAE").getId();
        String admin = "cnvadmin" + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "收敛客户" + n, "公司", "US", admin, INIT_PW,
                admin + "@example.com", PHONE, true, Set.of(),
                admin + "@example.com", PHONE), OP);
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, OP);
        return new Fx(tid, c.getId(), admin);
    }

    private JsonNode postLogin(String path, long tenantId, String body) throws Exception {
        String resp = mockMvc.perform(post(path)
                        .header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andReturn().getResponse().getContentAsString();
        return MAPPER.readTree(resp).path("data");
    }

    private String loginBody(String account, String password, String deviceId) {
        return "{\"account\":\"" + account + "\",\"password\":\"" + password
                + "\",\"deviceId\":\"" + deviceId + "\"}";
    }

    // ---------------------------------------------------------- 已信任设备：一步到位

    @Test
    void trustedDevice_singleStepLoginSucceedsDirectly() throws Exception {
        Fx fx = scenario();
        // 先经 begin + verify 在设备 conv-dev-1 上完成一次验证 → 设备被信任
        JsonNode begin = postLogin("/api/oms/auth/login/begin", fx.tenantId(),
                loginBody(fx.adminAccount(), INIT_PW, "conv-dev-1"));
        assertThat(begin.path("stage").asText()).isEqualTo("VERIFICATION_REQUIRED");
        JsonNode verified = postLogin("/api/oms/auth/login/verify", fx.tenantId(),
                "{\"challengeId\":" + begin.path("challengeId").asLong()
                        + ",\"code\":\"" + LAST_CODE.get() + "\"}");
        assertThat(verified.path("stage").asText()).isEqualTo("SUCCESS");
        int sendsAfterVerify = SEND_COUNT.get();

        // 单步 /login 同设备 → 直达 SUCCESS 带正式令牌，不再发挑战
        JsonNode single = postLogin("/api/oms/auth/login", fx.tenantId(),
                loginBody(fx.adminAccount(), INIT_PW, "conv-dev-1"));
        assertThat(single.path("stage").asText()).isEqualTo("SUCCESS");
        assertThat(single.path("account").asText()).isEqualTo(fx.adminAccount());
        String token = single.path("token").asText();
        assertThat(token).isNotBlank();
        assertThat(SEND_COUNT.get()).isEqualTo(sendsAfterVerify);

        // 令牌可打 /me 与业务端点
        mockMvc.perform(get("/api/oms/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.account").value(fx.adminAccount()));
        mockMvc.perform(get("/api/oms/outbound-orders")
                        .param("account", fx.adminAccount())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
    }

    // ---------------------------------------------------------- 未信任设备：不发令牌

    @Test
    void untrustedDevice_singleStepReturnsVerificationRequiredWithoutToken() throws Exception {
        Fx fx = scenario();
        JsonNode single = postLogin("/api/oms/auth/login", fx.tenantId(),
                loginBody(fx.adminAccount(), INIT_PW, "conv-dev-new"));
        assertThat(single.path("stage").asText()).isEqualTo("VERIFICATION_REQUIRED");
        assertThat(single.path("token").isNull()).isTrue();
        assertThat(single.path("challengeId").asLong()).isPositive();
        assertThat(single.path("channel").asText()).isEqualTo("SMS");
        assertThat(single.path("targetMasked").asText()).isEqualTo("138****3333");

        // 响应里没有可用令牌：不带 Authorization 打业务端点 → 401 SESSION_INVALID（严格模式）
        mockMvc.perform(get("/api/oms/outbound-orders").param("account", fx.adminAccount()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_INVALID"));
    }

    // ---------------------------------------------------------- 须改密：回阶段不发令牌

    @Test
    void mustChangePassword_singleStepReturnsStageWithoutToken() throws Exception {
        Fx fx = scenario();
        accountService.resetPassword(fx.tenantId(), fx.adminAccount(), TMP_PW, OP);
        SEND_COUNT.set(0);

        JsonNode single = postLogin("/api/oms/auth/login", fx.tenantId(),
                loginBody(fx.adminAccount(), TMP_PW, "conv-dev-3"));
        assertThat(single.path("stage").asText()).isEqualTo("MUST_CHANGE_PASSWORD");
        assertThat(single.path("token").isNull()).isTrue();
        assertThat(single.path("challengeId").isNull()).isTrue();
        // 改密阶段不发验证挑战
        assertThat(SEND_COUNT.get()).isEqualTo(0);
    }

    // ---------------------------------------------------------- 错误口径不变

    @Test
    void wrongPasswordAndDisabled_errorCaliberUnchanged() throws Exception {
        Fx fx = scenario();
        // 错密 → 401 AUTH_FAILED
        mockMvc.perform(post("/api/oms/auth/login")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(fx.adminAccount(), "Wrong#12345", "conv-dev-4")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_FAILED"));

        customerService.changeStatus(fx.tenantId(), fx.customerId(), Customer.Status.DISABLED, OP);
        // 停用客户 + 正确密码 → 403 ACCOUNT_DISABLED，文案原文（拦截在密码之后、验证发起之前）
        mockMvc.perform(post("/api/oms/auth/login")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(fx.adminAccount(), INIT_PW, "conv-dev-4")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCOUNT_DISABLED"))
                .andExpect(jsonPath("$.message").value("账号已经被停用，请联系WMS管理员"));
        // 停用客户 + 错密 → 只报 AUTH_FAILED，不提前泄露停用状态（§33 corner case）
        mockMvc.perform(post("/api/oms/auth/login")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(fx.adminAccount(), "Wrong#12345", "conv-dev-4")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_FAILED"));
    }
}
