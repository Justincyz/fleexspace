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
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 后端菜单↔权限目录权威映射包：GET /api/{omp,wms,oms}/auth/menus（严格模式）。
 * 覆盖：无权限账号目录为空/仅无门叶子、典型角色目录节点集（根级授予整组、
 * 按钮级授予只显被覆盖叶子）、OMS 管理员直通全量、页内入口键可见性随授权、
 * 无令牌 401、跨主体令牌 403。过滤口径与前端 filterMenusByCatalogGrants 逐条同源。
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = "fleex.security.legacy-header-mode=false")
class AuthMenusTest extends AbstractIntegrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "menus-op";
    private static final String EMP_PW = "Emp!234567";
    private static final String CUST_PW = "Cust!234567";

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

    private record Fx(long tenantId, Warehouse w1, Customer c1) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-MENUS-" + n, "菜单租户" + n, "5PAE").getId();
        Warehouse w1 = new Warehouse();
        w1.setTenantId(tid);
        w1.setCode("MENUWH1-" + n);
        w1.setName("菜单一仓" + n);
        w1.setCurrency("USD");
        w1.setTimezone("America/Los_Angeles");
        w1.setEnabled(true);
        w1 = warehouseRepository.save(w1);
        Customer c1 = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "菜单客户-" + n, "Co.", "US", "menucust1-" + n, CUST_PW,
                "menucust1-" + n + "@example.com", "18900002222", true,
                Set.of(w1.getId()), "menucust1-" + n + "@example.com", "18900002222"), OP);
        customerService.changeStatus(tid, c1.getId(), Customer.Status.ACTIVE, OP);
        return new Fx(tid, w1, customerService.getCustomer(tid, c1.getId()));
    }

    private Employee employee(long tid, String account, Set<String> ompPerms, Set<String> wmsPerms) {
        PlatformRole role = employeeService.createRole(tid, "菜单角色-" + account, ompPerms, wmsPerms);
        return employeeService.createEmployee(tid, account, "员工" + account, EMP_PW, role.getId());
    }

    private String login(String path, long tenantId, String account, String password) throws Exception {
        boolean oms = path.startsWith("/api/oms/");
        String body = oms
                ? "{\"account\":\"" + account + "\",\"password\":\"" + password
                        + "\",\"deviceId\":\"authmenus-device\"}"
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
        assertThat(data.path("stage").asText()).isEqualTo("VERIFICATION_REQUIRED");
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

    private JsonNode menus(String path, String token) throws Exception {
        String resp = mockMvc.perform(get(path).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(resp).path("data");
    }

    private static List<String> rootCodes(JsonNode data) {
        List<String> codes = new ArrayList<>();
        data.path("menus").forEach(n -> codes.add(n.path("code").asText()));
        return codes;
    }

    private static List<String> childCodes(JsonNode data, String rootCode) {
        for (JsonNode root : data.path("menus")) {
            if (root.path("code").asText().equals(rootCode)) {
                List<String> codes = new ArrayList<>();
                root.path("children").forEach(n -> codes.add(n.path("code").asText()));
                return codes;
            }
        }
        return null;
    }

    private static int countNodes(JsonNode nodes) {
        int count = 0;
        for (JsonNode n : nodes) {
            count += 1 + countNodes(n.path("children"));
        }
        return count;
    }

    private static boolean pageEntryVisible(JsonNode data, String code) {
        for (JsonNode entry : data.path("pageEntries")) {
            if (entry.path("code").asText().equals(code)) {
                return entry.path("visible").asBoolean();
            }
        }
        throw new AssertionError("页内入口键缺失: " + code);
    }

    // ---------------------------------------------------------- 员工端

    @Test
    void ompMenus_rootGrant_showsWholeGroupPlusUngatedLeaf() throws Exception {
        Fx fx = scenario();
        int n = SEQ.incrementAndGet();
        Employee emp = employee(fx.tenantId(), "menuroot" + n, Set.of("OMP-1"), Set.of());
        String token = login("/api/omp/auth/login", fx.tenantId(), emp.getAccount(), EMP_PW);

        JsonNode data = menus("/api/omp/auth/menus", token);
        assertThat(data.path("end").asText()).isEqualTo("OMP");
        // 客户管理整组可见；产品管理仅因无门叶子（序列号管理）显形；其余一级不出现
        assertThat(rootCodes(data)).containsExactly("omp.customer", "omp.product");
        assertThat(childCodes(data, "omp.customer"))
                .containsExactly("omp.customer.list", "omp.customer.recharge-audit");
        assertThat(childCodes(data, "omp.product")).containsExactly("omp.product.serial-numbers");
        // 节点字段与前端目录同源：标题/路由/锁定/对应目录码/排序
        JsonNode serial = data.path("menus").get(1).path("children").get(0);
        assertThat(serial.path("title").asText()).isEqualTo("序列号管理");
        assertThat(serial.path("path").asText()).isEqualTo("/product/serial-numbers");
        assertThat(serial.path("locked").asBoolean()).isTrue();
        assertThat(serial.path("catalogCode").isNull()).isTrue();
        // 页内入口键均未授权 → 不可见
        assertThat(data.path("pageEntries").size()).isEqualTo(3);
        assertThat(pageEntryVisible(data, "omp.tools.audit-logs")).isFalse();
        assertThat(pageEntryVisible(data, "omp.system.warning-messages")).isFalse();
        assertThat(pageEntryVisible(data, "omp.tools.source-platforms")).isFalse();
    }

    @Test
    void ompMenus_noPermissions_onlyUngatedLeafVisible() throws Exception {
        Fx fx = scenario();
        int n = SEQ.incrementAndGet();
        // OMP 权限集为空：OMP 端登录本身会被拒（登录要求该端至少持一节点），
        // 经 WMS 端登录取令牌（员工令牌两端通用）后查 OMP 菜单
        Employee emp = employee(fx.tenantId(), "menunone" + n, Set.of(), Set.of("WMS-1"));
        String token = login("/api/wms/auth/login", fx.tenantId(), emp.getAccount(), EMP_PW);

        JsonNode data = menus("/api/omp/auth/menus", token);
        assertThat(rootCodes(data)).containsExactly("omp.product");
        assertThat(childCodes(data, "omp.product")).containsExactly("omp.product.serial-numbers");
    }

    @Test
    void ompMenus_buttonLevelGrant_showsOnlyCoveredLeaf() throws Exception {
        Fx fx = scenario();
        int n = SEQ.incrementAndGet();
        Employee emp = employee(fx.tenantId(), "menubtn" + n, Set.of("OMP-1.1.3"), Set.of());
        String token = login("/api/omp/auth/login", fx.tenantId(), emp.getAccount(), EMP_PW);

        JsonNode data = menus("/api/omp/auth/menus", token);
        assertThat(rootCodes(data)).containsExactly("omp.customer", "omp.product");
        // 按钮级授予经子孙同链覆盖只点亮客户列表，充值审核不出现
        assertThat(childCodes(data, "omp.customer")).containsExactly("omp.customer.list");
    }

    @Test
    void ompMenus_pageEntryVisibilityFollowsGrants() throws Exception {
        Fx fx = scenario();
        int n = SEQ.incrementAndGet();
        Employee emp = employee(fx.tenantId(), "menupage" + n, Set.of("OMP-11", "OMP-7.8"), Set.of());
        String token = login("/api/omp/auth/login", fx.tenantId(), emp.getAccount(), EMP_PW);

        JsonNode data = menus("/api/omp/auth/menus", token);
        // OMP-11 级联覆盖 OMP-11.1（任务中心）→ 审计日志入口可见；OMP-7.8 → 预警消息入口可见
        assertThat(pageEntryVisible(data, "omp.tools.audit-logs")).isTrue();
        assertThat(pageEntryVisible(data, "omp.system.warning-messages")).isTrue();
        assertThat(pageEntryVisible(data, "omp.tools.source-platforms")).isFalse();
        // 工具模块分组因恰授其目录节点本身（OMP-11）独立显形且子项全覆盖
        assertThat(childCodes(data, "omp.tools")).containsExactly(
                "omp.tools.trial", "omp.tools.push-records", "omp.tools.zone-test", "omp.tools.tasks");
    }

    @Test
    void wmsMenus_outboundGrant_showsWholeOutboundGroup() throws Exception {
        Fx fx = scenario();
        int n = SEQ.incrementAndGet();
        Employee emp = employee(fx.tenantId(), "menuwms" + n, Set.of("OMP-1"), Set.of("WMS-3"));
        String token = login("/api/omp/auth/login", fx.tenantId(), emp.getAccount(), EMP_PW);

        JsonNode data = menus("/api/wms/auth/menus", token);
        assertThat(data.path("end").asText()).isEqualTo("WMS");
        assertThat(rootCodes(data)).containsExactly("wms.outbound");
        assertThat(childCodes(data, "wms.outbound")).hasSize(14)
                .contains("wms.outbound.picking", "wms.outbound.waves", "wms.outbound.relabel");
        assertThat(data.path("pageEntries").size()).isEqualTo(0);
    }

    @Test
    void wmsMenus_noPermissions_emptyMenus() throws Exception {
        Fx fx = scenario();
        int n = SEQ.incrementAndGet();
        // WMS 权限集为空（该端无任何无门叶子）：经 OMP 端登录取令牌后查 WMS 菜单应为空
        Employee emp = employee(fx.tenantId(), "menuwmsnone" + n, Set.of("OMP-1"), Set.of());
        String token = login("/api/omp/auth/login", fx.tenantId(), emp.getAccount(), EMP_PW);

        JsonNode data = menus("/api/wms/auth/menus", token);
        assertThat(data.path("menus").size()).isEqualTo(0);
        assertThat(data.path("pageEntries").size()).isEqualTo(0);
    }

    // ---------------------------------------------------------- OMS 端

    @Test
    void omsMenus_subWithSingleLeafGrant_showsHomeAndThatLeafOnly() throws Exception {
        Fx fx = scenario();
        int n = SEQ.incrementAndGet();
        OmsRole role = omsRoleService.createRole(fx.tenantId(), fx.c1().getId(),
                "菜单子角色" + n, Set.of("OMS-2.1"), OP);
        String subAccount = "menusub" + n;
        omsAccountService.createSubAccount(fx.tenantId(), fx.c1().getId(), subAccount, CUST_PW,
                role.getId(), subAccount + "@example.com", "18900003333",
                false, Set.of(fx.w1().getId()));
        String token = login("/api/oms/auth/login", fx.tenantId(), subAccount, CUST_PW);

        JsonNode data = menus("/api/oms/auth/menus", token);
        assertThat(data.path("end").asText()).isEqualTo("OMS");
        // 首页无对应目录节点恒显示；仓储服务只显入库预报；库存分组虽无对应节点，
        // 但分组口径不因 catalogCode 为空恒显（子项无一可见 → 不显形）
        assertThat(rootCodes(data)).containsExactly("oms.home", "oms.warehouse-service");
        assertThat(childCodes(data, "oms.warehouse-service"))
                .containsExactly("oms.warehouse-service.inbound");
        assertThat(data.path("pageEntries").size()).isEqualTo(0);
    }

    @Test
    void omsMenus_adminSeesFullTree() throws Exception {
        Fx fx = scenario();
        String token = login("/api/oms/auth/login", fx.tenantId(), fx.c1().getAdminAccount(), CUST_PW);

        JsonNode data = menus("/api/oms/auth/menus", token);
        assertThat(rootCodes(data)).hasSize(12);
        assertThat(countNodes(data.path("menus"))).isEqualTo(45);
    }

    // ---------------------------------------------------------- 鉴权边界

    @Test
    void menus_withoutToken_returns401() throws Exception {
        mockMvc.perform(get("/api/omp/auth/menus"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_INVALID"));
        mockMvc.perform(get("/api/wms/auth/menus"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_INVALID"));
        mockMvc.perform(get("/api/oms/auth/menus"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_INVALID"));
    }

    @Test
    void omsToken_onOmpMenus_returns403() throws Exception {
        Fx fx = scenario();
        String token = login("/api/oms/auth/login", fx.tenantId(), fx.c1().getAdminAccount(), CUST_PW);
        mockMvc.perform(get("/api/omp/auth/menus").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }
}
