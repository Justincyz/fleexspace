package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.domain.Employee;
import com.fleexspace.platform.domain.OmsRole;
import com.fleexspace.platform.domain.PlatformRole;
import com.fleexspace.platform.service.EmployeeService;
import com.fleexspace.platform.service.OmsAccountService;
import com.fleexspace.platform.service.OmsRoleService;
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

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 安全轮·鉴权缺口补齐①：会话装配端点 GET /api/{omp,wms,oms}/auth/me（严格模式）。
 * 覆盖：三端装配内容（身份/角色/按端权限集）、不同角色权限集不同、§8.2 数据范围过滤
 * （员工三维独立、OMS 账号仓库范围）、无令牌 401、跨端令牌 403。
 * 权限节点用目录外自由名（createRole 对自由名原样保留），保证断言集合精确。
 * OMS 取令牌口径（单步登录收敛，2026-12-07）：/login 未信任设备回 VERIFICATION_REQUIRED
 * 不发令牌，login 辅助经 /login/verify 补完阶段后取令牌（验证码经捕获型发送替身取得）。
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = "fleex.security.legacy-header-mode=false")
class AuthMeTest extends AbstractIntegrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "me-op";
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
    OmsAccountService omsAccountService;
    @Autowired
    OmsRoleService omsRoleService;

    private record Fx(long tenantId, Warehouse w1, Warehouse w2, Customer c1, Customer c2) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-ME-" + n, "装配租户" + n, "5PAE").getId();
        Warehouse w1 = saveWarehouse(tid, "MEWH1-" + n, "装配一仓" + n, "America/Los_Angeles");
        Warehouse w2 = saveWarehouse(tid, "MEWH2-" + n, "装配二仓" + n, "Europe/Berlin");
        Customer c1 = activeCustomer(tid, "mecust1-" + n, Set.of(w1.getId(), w2.getId()));
        Customer c2 = activeCustomer(tid, "mecust2-" + n, Set.of(w2.getId()));
        return new Fx(tid, w1, w2, c1, c2);
    }

    private Warehouse saveWarehouse(long tid, String code, String name, String timezone) {
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode(code);
        w.setName(name);
        w.setCurrency("USD");
        w.setTimezone(timezone);
        w.setEnabled(true);
        return warehouseRepository.save(w);
    }

    private Customer activeCustomer(long tid, String adminAccount, Set<Long> usableWarehouses) {
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "装配客户-" + adminAccount, "Co.", "US", adminAccount, CUST_PW,
                adminAccount + "@example.com", "18900002222", true,
                usableWarehouses, adminAccount + "@example.com", "18900002222"), OP);
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, OP);
        return customerService.getCustomer(tid, c.getId());
    }

    private Employee employee(long tid, String account, Set<String> ompPerms, Set<String> wmsPerms) {
        PlatformRole role = employeeService.createRole(tid, "装配角色-" + account, ompPerms, wmsPerms);
        return employeeService.createEmployee(tid, account, "员工" + account, EMP_PW, role.getId());
    }

    private String login(String path, long tenantId, String account, String password) throws Exception {
        boolean oms = path.startsWith("/api/oms/");
        String body = oms
                ? "{\"account\":\"" + account + "\",\"password\":\"" + password
                        + "\",\"deviceId\":\"authme-device\"}"
                : "{\"account\":\"" + account + "\",\"password\":\"" + password + "\"}";
        String resp = mockMvc.perform(post(path)
                        .header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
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
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(verifyResp).path("data").path("token").asText();
    }

    private JsonNode me(String path, String token) throws Exception {
        String resp = mockMvc.perform(get(path).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(resp).path("data");
    }

    // ---------------------------------------------------------- 员工装配

    @Test
    void ompMe_returnsIdentityRoleAndOmpPermissionsSorted() throws Exception {
        Fx fx = scenario();
        int n = SEQ.incrementAndGet();
        Employee emp = employee(fx.tenantId(), "meemp" + n,
                Set.of("ME-B-NODE", "ME-A-NODE"), Set.of("ME-W-NODE"));
        String token = login("/api/omp/auth/login", fx.tenantId(), emp.getAccount(), EMP_PW);

        JsonNode data = me("/api/omp/auth/me", token);
        org.assertj.core.api.Assertions.assertThat(data.path("end").asText()).isEqualTo("OMP");
        org.assertj.core.api.Assertions.assertThat(data.path("account").asText()).isEqualTo(emp.getAccount());
        org.assertj.core.api.Assertions.assertThat(data.path("name").asText()).isEqualTo("员工" + emp.getAccount());
        org.assertj.core.api.Assertions.assertThat(data.path("roleName").asText())
                .isEqualTo("装配角色-" + emp.getAccount());
        // OMP 端只回 OMP 权限集（排序后），不串 WMS 节点
        org.assertj.core.api.Assertions.assertThat(data.path("permissions").toString())
                .isEqualTo("[\"ME-A-NODE\",\"ME-B-NODE\"]");
    }

    @Test
    void wmsMe_returnsWmsPermissionSetForSameEmployeeToken() throws Exception {
        Fx fx = scenario();
        int n = SEQ.incrementAndGet();
        Employee emp = employee(fx.tenantId(), "meempw" + n,
                Set.of("ME-O-NODE"), Set.of("ME-W2-NODE", "ME-W1-NODE"));
        // 员工令牌两端通用：OMP 登录签发的令牌直接打 WMS 装配
        String token = login("/api/omp/auth/login", fx.tenantId(), emp.getAccount(), EMP_PW);

        JsonNode data = me("/api/wms/auth/me", token);
        org.assertj.core.api.Assertions.assertThat(data.path("end").asText()).isEqualTo("WMS");
        org.assertj.core.api.Assertions.assertThat(data.path("permissions").toString())
                .isEqualTo("[\"ME-W1-NODE\",\"ME-W2-NODE\"]");
    }

    @Test
    void differentRoles_returnDifferentPermissionSets() throws Exception {
        Fx fx = scenario();
        int n = SEQ.incrementAndGet();
        Employee e1 = employee(fx.tenantId(), "mediff1-" + n, Set.of("ME-ONE"), Set.of());
        Employee e2 = employee(fx.tenantId(), "mediff2-" + n, Set.of("ME-TWO", "ME-THREE"), Set.of());
        String t1 = login("/api/omp/auth/login", fx.tenantId(), e1.getAccount(), EMP_PW);
        String t2 = login("/api/omp/auth/login", fx.tenantId(), e2.getAccount(), EMP_PW);

        org.assertj.core.api.Assertions.assertThat(me("/api/omp/auth/me", t1).path("permissions").toString())
                .isEqualTo("[\"ME-ONE\"]");
        org.assertj.core.api.Assertions.assertThat(me("/api/omp/auth/me", t2).path("permissions").toString())
                .isEqualTo("[\"ME-THREE\",\"ME-TWO\"]");
    }

    @Test
    void dataScope_filtersWarehousesAndCustomersPerEndDimension() throws Exception {
        Fx fx = scenario();
        int n = SEQ.incrementAndGet();
        Employee emp = employee(fx.tenantId(), "mescope" + n, Set.of("ME-O"), Set.of("ME-W"));
        // 只收窄 OMP 维：OMP 可见仓 = {W1}、可见客户 = {C1}；WMS 维留空 = 不限制
        employeeService.updateDataScope(fx.tenantId(), emp.getId(),
                null, Set.of(fx.w1().getId()), Set.of(fx.c1().getId()), OP);
        String token = login("/api/omp/auth/login", fx.tenantId(), emp.getAccount(), EMP_PW);

        JsonNode omp = me("/api/omp/auth/me", token);
        org.assertj.core.api.Assertions.assertThat(omp.path("warehouses").size()).isEqualTo(1);
        org.assertj.core.api.Assertions.assertThat(omp.path("warehouses").get(0).path("code").asText())
                .isEqualTo(fx.w1().getCode());
        org.assertj.core.api.Assertions.assertThat(omp.path("customers").size()).isEqualTo(1);
        org.assertj.core.api.Assertions.assertThat(omp.path("customers").get(0).path("code").asText())
                .isEqualTo(fx.c1().getCode());

        // WMS 维未收窄：同令牌在 WMS 端回全部仓库（三维独立，不被 OMP 维串扰）
        JsonNode wms = me("/api/wms/auth/me", token);
        org.assertj.core.api.Assertions.assertThat(wms.path("warehouses").size()).isEqualTo(2);
    }

    @Test
    void unscopedEmployee_seesAllWarehousesAndCustomers() throws Exception {
        Fx fx = scenario();
        int n = SEQ.incrementAndGet();
        Employee emp = employee(fx.tenantId(), "meall" + n, Set.of("ME-O"), Set.of("ME-W"));
        String token = login("/api/omp/auth/login", fx.tenantId(), emp.getAccount(), EMP_PW);

        JsonNode data = me("/api/omp/auth/me", token);
        org.assertj.core.api.Assertions.assertThat(data.path("warehouses").size()).isEqualTo(2);
        org.assertj.core.api.Assertions.assertThat(data.path("customers").size()).isEqualTo(2);
    }

    // ---------------------------------------------------------- OMS 装配

    @Test
    void omsMe_adminReturnsCustomerAndUsableWarehouses() throws Exception {
        Fx fx = scenario();
        String admin = fx.c1().getAdminAccount();
        String token = login("/api/oms/auth/login", fx.tenantId(), admin, CUST_PW);

        JsonNode data = me("/api/oms/auth/me", token);
        org.assertj.core.api.Assertions.assertThat(data.path("account").asText()).isEqualTo(admin);
        org.assertj.core.api.Assertions.assertThat(data.path("type").asText()).isEqualTo("ADMIN");
        // 管理员无客户内角色：roleName 为空、权限集为空（前端按管理员口径呈现）
        org.assertj.core.api.Assertions.assertThat(data.path("roleName").isNull()).isTrue();
        org.assertj.core.api.Assertions.assertThat(data.path("permissions").size()).isEqualTo(0);
        org.assertj.core.api.Assertions.assertThat(data.path("customer").path("code").asText())
                .isEqualTo(fx.c1().getCode());
        org.assertj.core.api.Assertions.assertThat(data.path("customer").path("status").asText())
                .isEqualTo("ACTIVE");
        // scopeAll → 客户可用仓全量（C1 可用 W1+W2）
        org.assertj.core.api.Assertions.assertThat(data.path("warehouses").size()).isEqualTo(2);
    }

    @Test
    void omsMe_subReturnsRolePermissionsAndScopedWarehouses() throws Exception {
        Fx fx = scenario();
        int n = SEQ.incrementAndGet();
        OmsRole role = omsRoleService.createRole(fx.tenantId(), fx.c1().getId(),
                "装配子角色" + n, Set.of("ME-M2", "ME-M1"), OP);
        String subAccount = "mesub" + n;
        omsAccountService.createSubAccount(fx.tenantId(), fx.c1().getId(), subAccount, CUST_PW,
                role.getId(), subAccount + "@example.com", "18900003333",
                false, Set.of(fx.w2().getId()));
        String token = login("/api/oms/auth/login", fx.tenantId(), subAccount, CUST_PW);

        JsonNode data = me("/api/oms/auth/me", token);
        org.assertj.core.api.Assertions.assertThat(data.path("type").asText()).isEqualTo("SUB");
        org.assertj.core.api.Assertions.assertThat(data.path("roleName").asText()).isEqualTo("装配子角色" + n);
        org.assertj.core.api.Assertions.assertThat(data.path("permissions").toString())
                .isEqualTo("[\"ME-M1\",\"ME-M2\"]");
        // 本人联系方式回本人字段（F5），不回落主账号
        org.assertj.core.api.Assertions.assertThat(data.path("email").asText())
                .isEqualTo(subAccount + "@example.com");
        org.assertj.core.api.Assertions.assertThat(data.path("phone").asText()).isEqualTo("18900003333");
        // 仓库范围 = 账号限定子集 {W2}，不放大到客户可用仓
        org.assertj.core.api.Assertions.assertThat(data.path("warehouses").size()).isEqualTo(1);
        org.assertj.core.api.Assertions.assertThat(data.path("warehouses").get(0).path("code").asText())
                .isEqualTo(fx.w2().getCode());
    }

    /**
     * D-53-02 后端腿（QA 第 53 轮，S2）：/me 装配仓库清单须下发仓库时区——
     * 此前 WarehouseView 只有 id/code/name，前端 real 装配只能置空时区，
     * WMS 首页以空时区格式化当地时间抛 RangeError 整卡消失。
     * 三端同源：员工 OMP/WMS 与 OMS 账号的 warehouses 逐仓带实体 timezone 原值。
     */
    @Test
    void me_warehousesCarryWarehouseTimezoneOnAllEnds() throws Exception {
        Fx fx = scenario();
        int n = SEQ.incrementAndGet();
        Employee emp = employee(fx.tenantId(), "metz" + n, Set.of("ME-O"), Set.of("ME-W"));
        String empToken = login("/api/omp/auth/login", fx.tenantId(), emp.getAccount(), EMP_PW);

        for (String path : new String[]{"/api/omp/auth/me", "/api/wms/auth/me"}) {
            JsonNode warehouses = me(path, empToken).path("warehouses");
            org.assertj.core.api.Assertions.assertThat(warehouses.size()).isEqualTo(2);
            // 按 id 排序下发：W1 美西、W2 柏林，逐仓时区与实体原值一致、非空
            org.assertj.core.api.Assertions.assertThat(warehouses.get(0).path("code").asText())
                    .isEqualTo(fx.w1().getCode());
            org.assertj.core.api.Assertions.assertThat(warehouses.get(0).path("timezone").asText())
                    .isEqualTo("America/Los_Angeles");
            org.assertj.core.api.Assertions.assertThat(warehouses.get(1).path("code").asText())
                    .isEqualTo(fx.w2().getCode());
            org.assertj.core.api.Assertions.assertThat(warehouses.get(1).path("timezone").asText())
                    .isEqualTo("Europe/Berlin");
        }

        String omsToken = login("/api/oms/auth/login", fx.tenantId(),
                fx.c1().getAdminAccount(), CUST_PW);
        JsonNode omsWarehouses = me("/api/oms/auth/me", omsToken).path("warehouses");
        org.assertj.core.api.Assertions.assertThat(omsWarehouses.size()).isEqualTo(2);
        org.assertj.core.api.Assertions.assertThat(omsWarehouses.get(0).path("timezone").asText())
                .isEqualTo("America/Los_Angeles");
        org.assertj.core.api.Assertions.assertThat(omsWarehouses.get(1).path("timezone").asText())
                .isEqualTo("Europe/Berlin");
    }

    // ---------------------------------------------------------- 鉴权边界

    @Test
    void me_withoutToken_returns401() throws Exception {
        mockMvc.perform(get("/api/omp/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_INVALID"));
        mockMvc.perform(get("/api/oms/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_INVALID"));
    }

    @Test
    void omsToken_onOmpMe_returns403() throws Exception {
        Fx fx = scenario();
        String token = login("/api/oms/auth/login", fx.tenantId(), fx.c1().getAdminAccount(), CUST_PW);
        mockMvc.perform(get("/api/omp/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }
}
