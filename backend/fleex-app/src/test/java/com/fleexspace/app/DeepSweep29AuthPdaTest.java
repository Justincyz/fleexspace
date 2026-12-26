package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.common.error.BizException;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.masterdata.service.PdaDeviceService;
import com.fleexspace.masterdata.service.WarehouseService;
import com.fleexspace.platform.domain.AuthSession;
import com.fleexspace.platform.domain.VerificationChallenge;
import com.fleexspace.platform.repo.AuthSessionRepository;
import com.fleexspace.platform.repo.OmsAccountRepository;
import com.fleexspace.platform.repo.OmsSessionRepository;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 深挖二十九轮·认证/PDA 面：
 * ① resetPassword/changePassword 同事务吊销 AuthSession+OmsSession+未决挑战，
 *    verifyChallenge 对码后复查账号启用/客户状态/mustChangePassword；
 * ② 验证码错码计数 attempt_count 独立事务递增、达 5 置 EXPIRED，新挑战作废旧 PENDING；
 * ③ PDA 绑定令牌行锁防双花（并发恰一成功）；
 * ④ PdaScanService 编排化：REVIEW_SCAN 下游拒绝回 REJECTED 非 500 且动作日志落库。
 */
@AutoConfigureMockMvc
class DeepSweep29AuthPdaTest extends AbstractIntegrationTest {

    static final AtomicReference<String> LAST_CODE = new AtomicReference<>();

    @TestConfiguration
    static class CapturingSenderConfig {
        @Bean
        @Primary
        VerificationCodeSender capturingVerificationCodeSender() {
            return (channel, target, plainCode) -> LAST_CODE.set(plainCode);
        }
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "deep29-op";
    private static final String INIT_PW = "Init#9kQ2x";
    private static final String TMP_PW = "Tmp#8kL3!zPw";
    private static final String NEW_PW = "Nw7#zQ4!xR9p";
    private static final String PHONE = "13800004444";

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired CustomerService customerService;
    @Autowired OmsAccountService accountService;
    @Autowired OmsAccountRepository accountRepository;
    @Autowired AuthSessionRepository authSessionRepository;
    @Autowired OmsSessionRepository omsSessionRepository;
    @Autowired VerificationChallengeRepository challengeRepository;
    @Autowired WarehouseService warehouseService;
    @Autowired PdaDeviceService pdaDeviceService;
    @Autowired JdbcTemplate jdbcTemplate;

    private record Fx(long tenantId, long customerId, String adminAccount) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D29-" + n, "深挖29租户" + n, "5PAE").getId();
        String admin = "d29admin" + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "深挖29客户" + n, "公司", "US", admin, INIT_PW,
                admin + "@example.com", PHONE, true, Set.of(),
                admin + "@example.com", PHONE), OP);
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, OP);
        return new Fx(tid, c.getId(), admin);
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

    /** begin 登录（新设备）→ 回挑战 id，验证码经捕获替身取。 */
    private long beginChallenge(Fx fx, String password, String deviceId) throws Exception {
        JsonNode begin = postJson("/api/oms/auth/login/begin", fx.tenantId(),
                "{\"account\":\"" + fx.adminAccount() + "\",\"password\":\"" + password
                        + "\",\"deviceId\":\"" + deviceId + "\"}");
        assertThat(begin.path("stage").asText()).isEqualTo("VERIFICATION_REQUIRED");
        return begin.path("challengeId").asLong();
    }

    private String verifyOk(Fx fx, long challengeId, String code) throws Exception {
        JsonNode verified = postJson("/api/oms/auth/login/verify", fx.tenantId(),
                "{\"challengeId\":" + challengeId + ",\"code\":\"" + code + "\"}");
        assertThat(verified.path("stage").asText()).isEqualTo("SUCCESS");
        return verified.path("token").asText();
    }

    private String wrongCode(String correct) {
        return "000000".equals(correct) ? "000001" : "000000";
    }

    // ---------------------------------------------------------- ① 重置/改密吊销

    @Test
    void resetPassword_revokesOldTokenAndPendingChallenge() throws Exception {
        Fx fx = scenario();
        long ch1 = beginChallenge(fx, INIT_PW, "d29-dev-1");
        String token = verifyOk(fx, ch1, LAST_CODE.get());
        mockMvc.perform(get("/api/oms/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());

        // 另一新设备发起未决挑战
        long ch2 = beginChallenge(fx, INIT_PW, "d29-dev-2");
        String code2 = LAST_CODE.get();

        accountService.resetPassword(fx.tenantId(), fx.adminAccount(), TMP_PW, OP);

        // 旧令牌 401
        mockMvc.perform(get("/api/oms/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
        // 未决挑战失效：对码也过不了
        mockMvc.perform(post("/api/oms/auth/login/verify")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"challengeId\":" + ch2 + ",\"code\":\"" + code2 + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VERIFICATION_FAILED"));
        // 两套会话与挑战落库状态
        long accountId = accountRepository.findByTenantIdAndAccount(fx.tenantId(), fx.adminAccount())
                .orElseThrow().getId();
        assertThat(authSessionRepository.findByTenantIdAndPrincipalTypeAndPrincipalIdAndActiveTrue(
                fx.tenantId(), AuthSession.PrincipalType.OMS_ACCOUNT, accountId)).isEmpty();
        assertThat(omsSessionRepository.findByTenantIdAndAccountIdAndActiveTrue(
                fx.tenantId(), accountId)).isEmpty();
        assertThat(challengeRepository.findByTenantIdAndId(fx.tenantId(), ch2).orElseThrow()
                .getStatus()).isEqualTo(VerificationChallenge.Status.EXPIRED);
    }

    @Test
    void changePassword_revokesOldToken() throws Exception {
        Fx fx = scenario();
        long ch1 = beginChallenge(fx, INIT_PW, "d29-dev-3");
        String token = verifyOk(fx, ch1, LAST_CODE.get());
        mockMvc.perform(get("/api/oms/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());

        accountService.changePassword(fx.tenantId(), fx.adminAccount(), INIT_PW, NEW_PW);

        mockMvc.perform(get("/api/oms/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
        long accountId = accountRepository.findByTenantIdAndAccount(fx.tenantId(), fx.adminAccount())
                .orElseThrow().getId();
        assertThat(omsSessionRepository.findByTenantIdAndAccountIdAndActiveTrue(
                fx.tenantId(), accountId)).isEmpty();
    }

    /** 对码后复查：挑战发出后账号被停用，对码也不签发会话。 */
    @Test
    void verifyChallenge_rechecksAccountEnabledAfterCodeMatch() throws Exception {
        Fx fx = scenario();
        long ch = beginChallenge(fx, INIT_PW, "d29-dev-4");
        String code = LAST_CODE.get();
        accountService.setEnabled(fx.tenantId(), fx.adminAccount(), false, OP);

        mockMvc.perform(post("/api/oms/auth/login/verify")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"challengeId\":" + ch + ",\"code\":\"" + code + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCOUNT_DISABLED"));
    }

    // ---------------------------------------------------------- ② 错码锁定 / 旧挑战作废

    @Test
    void fiveWrongCodes_lockChallenge() throws Exception {
        Fx fx = scenario();
        long ch = beginChallenge(fx, INIT_PW, "d29-dev-5");
        String code = LAST_CODE.get();
        String wrong = wrongCode(code);
        for (int i = 0; i < 5; i++) {
            mockMvc.perform(post("/api/oms/auth/login/verify")
                            .header("X-Tenant-Id", fx.tenantId())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"challengeId\":" + ch + ",\"code\":\"" + wrong + "\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VERIFICATION_FAILED"));
        }
        // 达 5 次后对码也失效
        mockMvc.perform(post("/api/oms/auth/login/verify")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"challengeId\":" + ch + ",\"code\":\"" + code + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VERIFICATION_FAILED"));
        assertThat(challengeRepository.findByTenantIdAndId(fx.tenantId(), ch).orElseThrow()
                .getStatus()).isEqualTo(VerificationChallenge.Status.EXPIRED);
        Integer attempts = jdbcTemplate.queryForObject(
                "select attempt_count from oms_verification_challenge where id = ?",
                Integer.class, ch);
        assertThat(attempts).isEqualTo(5);
    }

    @Test
    void issueChallenge_expiresPreviousPending() throws Exception {
        Fx fx = scenario();
        long ch1 = beginChallenge(fx, INIT_PW, "d29-dev-6");
        String code1 = LAST_CODE.get();
        long ch2 = beginChallenge(fx, INIT_PW, "d29-dev-7");
        String code2 = LAST_CODE.get();
        assertThat(ch2).isNotEqualTo(ch1);

        // 旧挑战对码失效，新挑战可用
        mockMvc.perform(post("/api/oms/auth/login/verify")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"challengeId\":" + ch1 + ",\"code\":\"" + code1 + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VERIFICATION_FAILED"));
        assertThat(verifyOk(fx, ch2, code2)).isNotBlank();
    }

    // ---------------------------------------------------------- ③ 绑定令牌并发

    @Test
    void bindToken_concurrentRegister_exactlyOneSucceeds() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D29P-" + n, "深挖29PDA租户" + n, "5PAE").getId();
        Warehouse w = warehouseService.createWarehouse(tid, "D29WH" + n, "深挖29仓", "USD",
                "America/Los_Angeles", null, OP);
        String bindToken = pdaDeviceService.issueBindToken(tid, w.getId(), OP);

        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            String serial = "D29-SN-" + n + "-" + i;
            futures.add(pool.submit(() -> {
                start.await();
                try {
                    pdaDeviceService.register(tid, bindToken, serial, "UROVO", "DT50", "1.0.0", OP);
                    return true;
                } catch (BizException e) {
                    return false;
                }
            }));
        }
        start.countDown();
        int successes = 0;
        for (Future<Boolean> f : futures) {
            if (f.get(60, TimeUnit.SECONDS)) {
                successes++;
            }
        }
        pool.shutdownNow();
        assertThat(successes).isEqualTo(1);
    }

    // ---------------------------------------------------------- ④ REVIEW_SCAN 拒绝回执

    @Test
    void reviewScan_downstreamReject_returnsRejectedAndLogsAction() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D29R-" + n, "深挖29复核租户" + n, "5PAE").getId();
        Warehouse w = warehouseService.createWarehouse(tid, "D29RWH" + n, "深挖29复核仓", "USD",
                "America/Los_Angeles", null, OP);
        String bindToken = pdaDeviceService.issueBindToken(tid, w.getId(), OP);
        PdaDeviceService.RegisterResult reg = pdaDeviceService.register(
                tid, bindToken, "D29R-SN-" + n, "UROVO", "DT50", "1.0.0", OP);

        String clientActionId = "d29-review-" + n;
        String body = "{\"clientActionId\":\"" + clientActionId
                + "\",\"action\":\"REVIEW_SCAN\",\"barcode\":\"NOPE-SKU\",\"refId\":999999999}";
        // 下游 ReviewService 拒绝（出库单不存在）→ 200 REJECTED，非 500
        mockMvc.perform(post("/api/wms/pda/scan/actions")
                        .header("X-Tenant-Id", tid)
                        .header("X-Pda-Device-Id", reg.deviceId())
                        .header("X-Pda-Device-Credential", reg.deviceCredential())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.result").value("REJECTED"))
                .andExpect(jsonPath("$.data.duplicate").value(false));
        // 动作日志落库
        String logged = jdbcTemplate.queryForObject(
                "select result from wms_pda_scan_action where tenant_id = ? and client_action_id = ?",
                String.class, tid, clientActionId);
        assertThat(logged).isEqualTo("REJECTED");
        // 重发同 clientActionId 回原回执 duplicate=true
        mockMvc.perform(post("/api/wms/pda/scan/actions")
                        .header("X-Tenant-Id", tid)
                        .header("X-Pda-Device-Id", reg.deviceId())
                        .header("X-Pda-Device-Credential", reg.deviceCredential())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.result").value("REJECTED"))
                .andExpect(jsonPath("$.data.duplicate").value(true));
    }
}
