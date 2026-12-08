package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.masterdata.service.OmsSessionService;
import com.fleexspace.platform.domain.VerificationChallenge;
import com.fleexspace.platform.repo.VerificationChallengeRepository;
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
 * 安全轮·鉴权缺口补齐②：OMS 多阶段登录链 REST 暴露（严格模式，公开端点口径）。
 * 链本体为 WP-01 既有 OmsSessionService，本类只验 REST 适配：
 * begin 回阶段、强制改密全链（旧密错/弱密拦截 → 改密成功 → 新设备挑战 → 错码拦截 →
 * 对码签发正式令牌 → 令牌可打业务端点）、设备信任后 begin 直达 SUCCESS、
 * 普通账号新设备验证链。验证码经捕获型 VerificationCodeSender 替身取得（既有桩口径），不走真实通道；
 * 挑战落库只存哈希在本类一并断言。
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = "fleex.security.legacy-header-mode=false")
class OmsStagedLoginRestTest extends AbstractIntegrationTest {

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
    private static final String OP = "stage-op";
    private static final String INIT_PW = "Init#9kQ2x";
    private static final String TMP_PW = "Tmp#8kL3!zPw";
    private static final String NEW_PW = "Nw7#zQ4!xR9p";
    private static final String PHONE = "13800003333";

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TenantService tenantService;
    @Autowired
    CustomerService customerService;
    @Autowired
    OmsAccountService accountService;
    @Autowired
    VerificationChallengeRepository challengeRepository;

    private record Fx(long tenantId, String adminAccount) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-STG-" + n, "多阶段租户" + n, "5PAE").getId();
        String admin = "stgadmin" + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "多阶段客户" + n, "公司", "US", admin, INIT_PW,
                admin + "@example.com", PHONE, true, Set.of(),
                admin + "@example.com", PHONE), OP);
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, OP);
        return new Fx(tid, admin);
    }

    private JsonNode postJson(String path, long tenantId, String body) throws Exception {
        String resp = mockMvc.perform(post(path)
                        .header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andReturn().getResponse().getContentAsString();
        return MAPPER.readTree(resp).path("data");
    }

    private String wrongCode() {
        String captured = LAST_CODE.get();
        return "000000".equals(captured) ? "000001" : "000000";
    }

    // ---------------------------------------------------------- 强制改密全链

    @Test
    void forcedChangeFullChain_viaRest() throws Exception {
        Fx fx = scenario();
        SEND_COUNT.set(0);
        LAST_CODE.set(null);
        // 造须改密状态：OMP 重置密码的服务层落点（置 mustChangePassword）
        accountService.resetPassword(fx.tenantId(), fx.adminAccount(), TMP_PW, OP);

        // 单步 /login 已收敛到多阶段链口径（总控裁定 2026-12-07）：须改密账号回
        // 200 + stage=MUST_CHANGE_PASSWORD 且不发令牌（旧口径为 400 错误码直回），页面据此切入多阶段链
        JsonNode single = postJson("/api/oms/auth/login", fx.tenantId(),
                "{\"account\":\"" + fx.adminAccount() + "\",\"password\":\"" + TMP_PW
                        + "\",\"deviceId\":\"stage-dev-1\"}");
        assertThat(single.path("stage").asText()).isEqualTo("MUST_CHANGE_PASSWORD");
        assertThat(single.path("token").isNull()).isTrue();

        // begin：密码通过 → 阶段 MUST_CHANGE_PASSWORD，不发挑战、不发令牌
        JsonNode begin = postJson("/api/oms/auth/login/begin", fx.tenantId(),
                "{\"account\":\"" + fx.adminAccount() + "\",\"password\":\"" + TMP_PW
                        + "\",\"deviceId\":\"stage-dev-1\"}");
        assertThat(begin.path("stage").asText()).isEqualTo("MUST_CHANGE_PASSWORD");
        assertThat(begin.path("token").isNull()).isTrue();
        assertThat(SEND_COUNT.get()).isEqualTo(0);

        // 改密：旧密码错 → AUTH_FAILED；新密码弱 → PASSWORD_POLICY_VIOLATION
        mockMvc.perform(post("/api/oms/auth/login/change-password")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"account\":\"" + fx.adminAccount() + "\",\"oldPassword\":\"Wrong#12345\""
                                + ",\"newPassword\":\"" + NEW_PW + "\",\"deviceId\":\"stage-dev-1\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_FAILED"));
        mockMvc.perform(post("/api/oms/auth/login/change-password")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"account\":\"" + fx.adminAccount() + "\",\"oldPassword\":\"" + TMP_PW
                                + "\",\"newPassword\":\"weak\",\"deviceId\":\"stage-dev-1\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PASSWORD_POLICY_VIOLATION"));

        // 改密成功 → 新设备推进到二次验证：回挑战 id + 通道 + 掩码目标（不回明文目标）
        JsonNode changed = postJson("/api/oms/auth/login/change-password", fx.tenantId(),
                "{\"account\":\"" + fx.adminAccount() + "\",\"oldPassword\":\"" + TMP_PW
                        + "\",\"newPassword\":\"" + NEW_PW + "\",\"deviceId\":\"stage-dev-1\"}");
        assertThat(changed.path("stage").asText()).isEqualTo("VERIFICATION_REQUIRED");
        long challengeId = changed.path("challengeId").asLong();
        assertThat(challengeId).isPositive();
        assertThat(changed.path("channel").asText()).isEqualTo("SMS");
        assertThat(changed.path("targetMasked").asText()).isEqualTo("138****3333");
        assertThat(changed.path("token").isNull()).isTrue();
        assertThat(SEND_COUNT.get()).isEqualTo(1);
        String code = LAST_CODE.get();
        assertThat(code).isNotBlank();

        // 挑战只存哈希：落库 codeHash 不等于明文码
        VerificationChallenge challenge = challengeRepository
                .findByTenantIdAndId(fx.tenantId(), challengeId).orElseThrow();
        assertThat(challenge.getCodeHash()).isNotEqualTo(code).isNotBlank();

        // 错码 → VERIFICATION_FAILED；不存在的挑战 → VERIFICATION_FAILED
        mockMvc.perform(post("/api/oms/auth/login/verify")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"challengeId\":" + challengeId + ",\"code\":\"" + wrongCode() + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VERIFICATION_FAILED"));
        mockMvc.perform(post("/api/oms/auth/login/verify")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"challengeId\":999999999,\"code\":\"" + code + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VERIFICATION_FAILED"));

        // 对码 → SUCCESS + 正式令牌；令牌可打 /me 与业务端点
        JsonNode verified = postJson("/api/oms/auth/login/verify", fx.tenantId(),
                "{\"challengeId\":" + challengeId + ",\"code\":\"" + code + "\"}");
        assertThat(verified.path("stage").asText()).isEqualTo("SUCCESS");
        String token = verified.path("token").asText();
        assertThat(token).isNotBlank();
        mockMvc.perform(get("/api/oms/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.account").value(fx.adminAccount()));
        mockMvc.perform(get("/api/oms/outbound-orders")
                        .param("account", fx.adminAccount())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());

        // 同码重放 → VERIFICATION_FAILED（挑战已用）
        mockMvc.perform(post("/api/oms/auth/login/verify")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"challengeId\":" + challengeId + ",\"code\":\"" + code + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VERIFICATION_FAILED"));
    }

    @Test
    void afterForcedChange_trustedDeviceBeginSucceedsDirectly() throws Exception {
        Fx fx = scenario();
        accountService.resetPassword(fx.tenantId(), fx.adminAccount(), TMP_PW, OP);
        JsonNode changed = postJson("/api/oms/auth/login/change-password", fx.tenantId(),
                "{\"account\":\"" + fx.adminAccount() + "\",\"oldPassword\":\"" + TMP_PW
                        + "\",\"newPassword\":\"" + NEW_PW + "\",\"deviceId\":\"stage-dev-2\"}");
        long challengeId = changed.path("challengeId").asLong();
        postJson("/api/oms/auth/login/verify", fx.tenantId(),
                "{\"challengeId\":" + challengeId + ",\"code\":\"" + LAST_CODE.get() + "\"}");
        int sendsAfterVerify = SEND_COUNT.get();

        // 同设备再 begin（新密码）→ 设备已信任，直达 SUCCESS，不再发挑战
        JsonNode begin = postJson("/api/oms/auth/login/begin", fx.tenantId(),
                "{\"account\":\"" + fx.adminAccount() + "\",\"password\":\"" + NEW_PW
                        + "\",\"deviceId\":\"stage-dev-2\"}");
        assertThat(begin.path("stage").asText()).isEqualTo(OmsSessionService.LoginStage.SUCCESS.name());
        assertThat(begin.path("token").asText()).isNotBlank();
        assertThat(SEND_COUNT.get()).isEqualTo(sendsAfterVerify);
    }

    // ---------------------------------------------------------- 普通账号新设备验证链

    @Test
    void normalAccount_newDeviceVerificationChain() throws Exception {
        Fx fx = scenario();
        // 密码错 → AUTH_FAILED（阶段端点与单步登录同口径）
        mockMvc.perform(post("/api/oms/auth/login/begin")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"account\":\"" + fx.adminAccount() + "\",\"password\":\"Wrong#12345\""
                                + ",\"deviceId\":\"stage-dev-3\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_FAILED"));

        JsonNode begin = postJson("/api/oms/auth/login/begin", fx.tenantId(),
                "{\"account\":\"" + fx.adminAccount() + "\",\"password\":\"" + INIT_PW
                        + "\",\"deviceId\":\"stage-dev-3\"}");
        assertThat(begin.path("stage").asText()).isEqualTo("VERIFICATION_REQUIRED");
        long challengeId = begin.path("challengeId").asLong();
        assertThat(begin.path("channel").asText()).isEqualTo("SMS");

        JsonNode verified = postJson("/api/oms/auth/login/verify", fx.tenantId(),
                "{\"challengeId\":" + challengeId + ",\"code\":\"" + LAST_CODE.get() + "\"}");
        assertThat(verified.path("stage").asText()).isEqualTo("SUCCESS");
        String token = verified.path("token").asText();
        mockMvc.perform(get("/api/oms/outbound-orders")
                        .param("account", fx.adminAccount())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
    }
}
