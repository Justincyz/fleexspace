package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.domain.AuthSession;
import com.fleexspace.platform.domain.Employee;
import com.fleexspace.platform.domain.PlatformRole;
import com.fleexspace.platform.repo.AuthSessionRepository;
import com.fleexspace.platform.service.EmployeeService;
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

import java.time.Instant;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 安全轮·令牌鉴权（严格模式：legacy-header-mode=false，本类以 @TestPropertySource 强制关闭过渡开关）。
 * 覆盖：未带/伪造/过期令牌 401、登录签发与跨端/跨租户口径、account 参数核对、
 * 登出失效、员工/客户停用后令牌即时失效。既有套件的 legacy 开态由测试 application.yml 保证（全量回归即覆盖）。
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = "fleex.security.legacy-header-mode=false")
class TokenAuthTest extends AbstractIntegrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "sec-op";
    private static final String EMP_PW = "Emp!234567";
    private static final String CUST_PW = "Cust!234567";

    /** OMS 登录验证码捕获（收敛后单步登录未信任设备回 VERIFICATION_REQUIRED，辅助方法经 verify 补完）。 */
    static final AtomicReference<String> LAST_CODE = new AtomicReference<>();

    @TestConfiguration
    static class CapturingSenderConfig {
        @Bean
        @Primary
        VerificationCodeSender capturingVerificationCodeSender() {
            return (channel, target, plainCode) -> LAST_CODE.set(plainCode);
        }
    }

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TenantService tenantService;
    @Autowired
    EmployeeService employeeService;
    @Autowired
    CustomerService customerService;
    @Autowired
    WarehouseRepository warehouseRepository;
    @Autowired
    AuthSessionRepository authSessionRepository;

    private record Fx(long tenantId, long warehouseId, Employee employee, Customer customer, String adminAccount) {
    }

    private Fx scenario(boolean ompPerm, boolean wmsPerm) {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-SEC-" + n, "安全轮租户" + n, "5PAE").getId();
        PlatformRole role = employeeService.createRole(tid, "安全轮角色" + n,
                ompPerm ? Set.of("SEC-OMP-NODE") : Set.of(),
                wmsPerm ? Set.of("SEC-WMS-NODE") : Set.of());
        Employee employee = employeeService.createEmployee(
                tid, "secemp" + n, "安全轮员工" + n, EMP_PW, role.getId());
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("SECWH" + n);
        w.setName("安全轮仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);
        String account = "seccust" + n;
        Customer customer = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "安全轮客户" + n, "Sec Co.", "US", account, CUST_PW,
                account + "@example.com", "18900000011", true,
                Set.of(w.getId()), account + "@example.com", "18900000011"), OP);
        customerService.changeStatus(tid, customer.getId(), Customer.Status.ACTIVE, OP);
        return new Fx(tid, w.getId(), employee, customer, customer.getAdminAccount());
    }

    private String login(String path, long tenantId, String account, String password) throws Exception {
        boolean oms = path.startsWith("/api/oms/");
        String body = oms
                ? "{\"account\":\"" + account + "\",\"password\":\"" + password
                        + "\",\"deviceId\":\"tokenauth-device\"}"
                : "{\"account\":\"" + account + "\",\"password\":\"" + password + "\"}";
        String resp = mockMvc.perform(post(path)
                        .header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andReturn().getResponse().getContentAsString();
        JsonNode data = MAPPER.readTree(resp).path("data");
        if (data.hasNonNull("token")) {
            return data.path("token").asText();
        }
        // OMS 单步登录收敛口径（2026-12-07）：未信任设备只回 VERIFICATION_REQUIRED 不发令牌
        // （旧直发口径已退役），辅助方法在此走完 verify 阶段取正式令牌
        org.assertj.core.api.Assertions.assertThat(data.path("stage").asText())
                .isEqualTo("VERIFICATION_REQUIRED");
        String verifyResp = mockMvc.perform(post("/api/oms/auth/login/verify")
                        .header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"challengeId\":" + data.path("challengeId").asLong()
                                + ",\"code\":\"" + LAST_CODE.get() + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andReturn().getResponse().getContentAsString();
        return MAPPER.readTree(verifyResp).path("data").path("token").asText();
    }

    // ---------------------------------------------------------- 401 家族

    @Test
    void noToken_returns401() throws Exception {
        Fx fx = scenario(true, true);
        mockMvc.perform(get("/api/omp/customers").header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_INVALID"));
    }

    @Test
    void forgedToken_returns401() throws Exception {
        Fx fx = scenario(true, true);
        mockMvc.perform(get("/api/omp/customers")
                        .header("X-Tenant-Id", fx.tenantId())
                        .header("Authorization", "Bearer forged-token-value"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_INVALID"));
    }

    @Test
    void expiredToken_returns401() throws Exception {
        Fx fx = scenario(true, true);
        String token = login("/api/omp/auth/login", fx.tenantId(), fx.employee().getAccount(), EMP_PW);
        AuthSession session = authSessionRepository
                .findByTenantIdAndPrincipalTypeAndPrincipalIdAndActiveTrue(
                        fx.tenantId(), AuthSession.PrincipalType.EMPLOYEE, fx.employee().getId())
                .get(0);
        session.setExpiresAt(Instant.now().minusSeconds(60));
        authSessionRepository.save(session);
        mockMvc.perform(get("/api/omp/customers")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_INVALID"));
    }

    // ---------------------------------------------------------- 登录与身份口径

    @Test
    void employeeLogin_wrongPassword_returns401AuthFailed() throws Exception {
        Fx fx = scenario(true, true);
        mockMvc.perform(post("/api/omp/auth/login")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"account\":\"" + fx.employee().getAccount() + "\",\"password\":\"Wrong!234567\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_FAILED"));
    }

    @Test
    void employeeToken_accessesOmpAndWms_withoutTenantHeader() throws Exception {
        Fx fx = scenario(true, true);
        String token = login("/api/omp/auth/login", fx.tenantId(), fx.employee().getAccount(), EMP_PW);
        // 不带 X-Tenant-Id：租户由令牌解析（包装器覆写），业务端点照常工作
        mockMvc.perform(get("/api/omp/customers").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"));
        // 员工令牌两端通用：同一令牌打 WMS 端
        mockMvc.perform(get("/api/wms/inbound-orders")
                        .param("warehouseId", String.valueOf(fx.warehouseId()))
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"));
    }

    @Test
    void employeeToken_ignoresClientReportedTenantHeader() throws Exception {
        Fx fx = scenario(true, true);
        long otherTenant = tenantService.createTenant("T-SEC-OTHER-" + SEQ.incrementAndGet(), "他租户", "5PAE").getId();
        String token = login("/api/omp/auth/login", fx.tenantId(), fx.employee().getAccount(), EMP_PW);
        // 自报他租户头必须被令牌租户覆写：仍按令牌租户范围返回（数据中 tenantId 与账号均为令牌租户的）
        String resp = mockMvc.perform(get("/api/omp/customers")
                        .header("X-Tenant-Id", otherTenant)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        org.assertj.core.api.Assertions.assertThat(resp)
                .contains("\"tenantId\":" + fx.tenantId())
                .contains("\"adminAccount\":\"" + fx.adminAccount() + "\"");
    }

    @Test
    void wmsLogin_roleWithoutWmsPermission_returns403() throws Exception {
        Fx fx = scenario(true, false);
        mockMvc.perform(post("/api/wms/auth/login")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"account\":\"" + fx.employee().getAccount() + "\",\"password\":\"" + EMP_PW + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void employeeToken_onOmsEnd_returns403() throws Exception {
        Fx fx = scenario(true, true);
        String token = login("/api/omp/auth/login", fx.tenantId(), fx.employee().getAccount(), EMP_PW);
        mockMvc.perform(get("/api/oms/outbound-orders")
                        .param("account", fx.adminAccount())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    // ---------------------------------------------------------- OMS 令牌与 account 核对

    @Test
    void omsToken_matchingAccountPasses_mismatchedAccount403() throws Exception {
        Fx fx = scenario(true, true);
        String token = login("/api/oms/auth/login", fx.tenantId(), fx.adminAccount(), CUST_PW);
        mockMvc.perform(get("/api/oms/outbound-orders")
                        .param("account", fx.adminAccount())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"));
        mockMvc.perform(get("/api/oms/outbound-orders")
                        .param("account", "someoneelse")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void omsToken_onOmpEnd_returns403() throws Exception {
        Fx fx = scenario(true, true);
        String token = login("/api/oms/auth/login", fx.tenantId(), fx.adminAccount(), CUST_PW);
        mockMvc.perform(get("/api/omp/customers").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    // ---------------------------------------------------------- 失效口径

    @Test
    void logout_invalidatesToken() throws Exception {
        Fx fx = scenario(true, true);
        String token = login("/api/omp/auth/login", fx.tenantId(), fx.employee().getAccount(), EMP_PW);
        mockMvc.perform(post("/api/omp/auth/logout").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/omp/customers").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_INVALID"));
    }

    @Test
    void employeeDisabledAfterLogin_tokenDiesImmediately() throws Exception {
        Fx fx = scenario(true, true);
        String token = login("/api/omp/auth/login", fx.tenantId(), fx.employee().getAccount(), EMP_PW);
        employeeService.setEmployeeStatus(fx.tenantId(), fx.employee().getId(), Employee.Status.DISABLED, OP);
        mockMvc.perform(get("/api/omp/customers").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCOUNT_DISABLED"));
        // 失效已独立提交：再次调用见 SESSION_INVALID（不是重复报停用）
        mockMvc.perform(get("/api/omp/customers").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_INVALID"));
    }

    @Test
    void customerDisabledAfterLogin_omsTokenDiesWithOriginalMessage() throws Exception {
        Fx fx = scenario(true, true);
        String token = login("/api/oms/auth/login", fx.tenantId(), fx.adminAccount(), CUST_PW);
        customerService.changeStatus(fx.tenantId(), fx.customer().getId(), Customer.Status.DISABLED, OP);
        mockMvc.perform(get("/api/oms/outbound-orders")
                        .param("account", fx.adminAccount())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCOUNT_DISABLED"))
                .andExpect(jsonPath("$.message").value("账号已经被停用，请联系WMS管理员"));
        mockMvc.perform(get("/api/oms/outbound-orders")
                        .param("account", fx.adminAccount())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_INVALID"));
    }
}
