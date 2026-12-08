package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * OMS 账号/角色管理 REST 面补齐包·REST 级（QA 自动化 B8 缺口①②③⑤⑥）：
 * ① GET /api/oms/permissions/tree OMS 权限树枚举（TC-WP01-001 OMS 树腿）；
 * ② OMS 角色/子账号管理整面（TC-WP01-003 建号校验、004 仓库范围设置腿、008 重置链、
 *    子账号停用/启用）+ OMP 代管重置（TC-WP01-008 的 OMP 路径）；
 * ③ OMP 员工数据范围/禁用（TC-WP01-002 / 011 对应腿）；
 * ④ GET /api/omp/audit-logs 审计日志查询（TC-WP01-015 / TC-WP09-008 同一缺口）；
 * ⑤ DELETE /api/omp/customers/{id} 客户软删（TC-WP01-012 软删腿）；
 * ⑥ POST /api/omp/customers/{id}/sso-login SSO 发起（TC-WP01-009）。
 * 造景走服务层（与 BillingGapEndpointsTest 同口径），断言只走 REST。
 * 测试 profile 为 legacy-header-mode（X-Tenant-Id + account 参数口径，与既有套件一致）。
 */
@AutoConfigureMockMvc
class OmsAccountAdminEndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String ADMIN_PW = "Init#9kQ2xYz";
    private static final String SUB_PW = "Sub#8wR3kPz9";
    private static final String NEW_PW = "New#7xQ4mZt2";

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TenantService tenantService;
    @Autowired
    CustomerService customerService;

    private record Fx(long tenantId, Customer customerA, String adminA, Customer customerB, String adminB) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-OA-" + n, "账号管理租户" + n, "5PAE").getId();
        Customer a = createCustomer(tid, n, "oa1-admin-" + n);
        Customer b = createCustomer(tid, n, "oa1-admin-b-" + n);
        return new Fx(tid, a, "oa1-admin-" + n, b, "oa1-admin-b-" + n);
    }

    private Customer createCustomer(long tid, int n, String adminAccount) {
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "账号管理客户-" + adminAccount, "OA Co.", "US", adminAccount, ADMIN_PW,
                adminAccount + "@example.com", "13800003333", true, Set.of(),
                adminAccount + "@example.com", "13800003333"), "op");
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, "op");
        return c;
    }

    private static JsonNode dataOf(ResultActions actions) throws Exception {
        return MAPPER.readTree(actions.andReturn().getResponse().getContentAsString()).path("data");
    }

    private ResultActions createRole(Fx fx, String operator, String body) throws Exception {
        return mockMvc.perform(post("/api/oms/roles").header("X-Tenant-Id", fx.tenantId())
                .param("account", operator)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private long createRoleOk(Fx fx, String name) throws Exception {
        ResultActions ra = createRole(fx, fx.adminA(),
                "{\"name\":\"" + name + "\",\"menuPermissions\":[\"OMS-3\"]}");
        ra.andExpect(status().isOk());
        return dataOf(ra).path("id").asLong();
    }

    private void createSubOk(Fx fx, String subAccount, long roleId) throws Exception {
        mockMvc.perform(post("/api/oms/accounts").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.adminA())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"account\":\"" + subAccount + "\",\"password\":\"" + SUB_PW
                                + "\",\"omsRoleId\":" + roleId + ",\"email\":\"" + subAccount + "@example.com\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.account").value(subAccount))
                .andExpect(jsonPath("$.data.type").value("SUB"));
    }

    // ---------------------------------------------------------------- ① 权限树枚举

    @Test
    void permissionTree_omsCountsMatchSpec() throws Exception {
        Fx fx = scenario();
        mockMvc.perform(get("/api/oms/permissions/tree").header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tree").value("OMS"))
                .andExpect(jsonPath("$.data.total").value(348))
                .andExpect(jsonPath("$.data.level1Count").value(17))
                .andExpect(jsonPath("$.data.level2Count").value(50))
                .andExpect(jsonPath("$.data.level3Count").value(281))
                .andExpect(jsonPath("$.data.nodes", hasSize(348)))
                .andExpect(jsonPath("$.data.nodes[0].code").value("OMS-1"));
    }

    // ---------------------------------------------------------------- ② 角色管理

    @Test
    void roleCrud_duplicateNameAndScopeGuards() throws Exception {
        Fx fx = scenario();
        long roleId = createRoleOk(fx, "运营角色");

        // 重名 → 409 DUPLICATE_CODE
        createRole(fx, fx.adminA(), "{\"name\":\"运营角色\",\"menuPermissions\":[]}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_CODE"));

        // 列表只见本客户角色；详情可回读
        mockMvc.perform(get("/api/oms/roles").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.adminA()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].name").value("运营角色"));
        mockMvc.perform(get("/api/oms/roles/" + roleId).header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.adminA()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.menuPermissions", hasSize(1)));

        // 改权 → 回读生效；改名撞已有名 → 409
        long role2 = createRoleOk(fx, "只读角色");
        mockMvc.perform(post("/api/oms/roles/" + roleId).header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.adminA())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"menuPermissions\":[\"OMS-3\",\"OMS-3.1\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("运营角色"))
                .andExpect(jsonPath("$.data.menuPermissions", hasSize(2)));
        mockMvc.perform(post("/api/oms/roles/" + role2).header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.adminA())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"运营角色\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_CODE"));

        // 他客户管理员读本客户角色 → 404（按不存在处理）
        mockMvc.perform(get("/api/oms/roles/" + roleId).header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.adminB()))
                .andExpect(status().isNotFound());
        // 他客户列表不含本客户角色
        mockMvc.perform(get("/api/oms/roles").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.adminB()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(0)));
    }

    @Test
    void managementFace_subAccountOperatorForbidden() throws Exception {
        Fx fx = scenario();
        long roleId = createRoleOk(fx, "普通角色");
        createSubOk(fx, "oa1-sub-mgmt", roleId);

        // 子账号当操作者：建角色、建子账号、列账号一律 403 FORBIDDEN
        createRole(fx, "oa1-sub-mgmt", "{\"name\":\"越权角色\",\"menuPermissions\":[]}")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.message").value(containsString("仅客户管理员账号可管理子账号与角色")));
        mockMvc.perform(post("/api/oms/accounts").header("X-Tenant-Id", fx.tenantId())
                        .param("account", "oa1-sub-mgmt")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"account\":\"oa1-sub-x\",\"password\":\"" + SUB_PW + "\",\"omsRoleId\":" + roleId + "}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/oms/accounts").header("X-Tenant-Id", fx.tenantId())
                        .param("account", "oa1-sub-mgmt"))
                .andExpect(status().isForbidden());
        // 不存在的操作者账号 → 404 ACCOUNT_NOT_FOUND
        mockMvc.perform(get("/api/oms/accounts").header("X-Tenant-Id", fx.tenantId())
                        .param("account", "oa1-ghost"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
    }

    // ---------------------------------------------------------------- ② 子账号管理

    @Test
    void createSubAccount_roleRequiredDuplicateAndNoHashLeak() throws Exception {
        Fx fx = scenario();
        long roleId = createRoleOk(fx, "建号角色");

        // 角色为空 → 400 ROLE_REQUIRED + 定案原文（DTO 不先行拦截）
        mockMvc.perform(post("/api/oms/accounts").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.adminA())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"account\":\"oa1-sub-norole\",\"password\":\"" + SUB_PW + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ROLE_REQUIRED"))
                .andExpect(jsonPath("$.message").value(containsString("角色不能为空")));

        // 角色属他客户 → 404（服务层既有口径）
        long foreignRole = createRoleOkFor(fx, fx.adminB(), "他客户角色");
        mockMvc.perform(post("/api/oms/accounts").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.adminA())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"account\":\"oa1-sub-foreign\",\"password\":\"" + SUB_PW
                                + "\",\"omsRoleId\":" + foreignRole + "}"))
                .andExpect(status().isNotFound());

        // 正常建号：视图字段齐全且绝不回密码哈希
        ResultActions ra = mockMvc.perform(post("/api/oms/accounts").header("X-Tenant-Id", fx.tenantId())
                .param("account", fx.adminA())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"account\":\"oa1-sub-ok\",\"password\":\"" + SUB_PW + "\",\"omsRoleId\":" + roleId
                        + ",\"email\":\"ok@example.com\",\"warehouseScopeAll\":false,\"warehouseIds\":[7]}"));
        ra.andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(true))
                .andExpect(jsonPath("$.data.warehouseScopeAll").value(false))
                .andExpect(jsonPath("$.data.warehouseIds", hasSize(1)));
        assertFalse(ra.andReturn().getResponse().getContentAsString().contains("passwordHash"),
                "账号视图不得回显密码哈希");

        // 账号重复 → 409 DUPLICATE_CODE
        mockMvc.perform(post("/api/oms/accounts").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.adminA())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"account\":\"oa1-sub-ok\",\"password\":\"" + SUB_PW + "\",\"omsRoleId\":" + roleId + "}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_CODE"));

        // 列表含管理员 + 两个子账号尝试中仅成功的一个（norole/foreign 未建号）
        mockMvc.perform(get("/api/oms/accounts").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.adminA()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(2)));
    }

    private long createRoleOkFor(Fx fx, String operator, String name) throws Exception {
        ResultActions ra = createRole(fx, operator,
                "{\"name\":\"" + name + "\",\"menuPermissions\":[]}");
        ra.andExpect(status().isOk());
        return dataOf(ra).path("id").asLong();
    }

    @Test
    void subAccountLifecycle_resetScopeAndStatus() throws Exception {
        Fx fx = scenario();
        long roleId = createRoleOk(fx, "生命周期角色");
        createSubOk(fx, "oa1-sub-life", roleId);

        // 重置密码 → 强制改密标记落位；旧密码登录回 AUTH_FAILED，新密码登录回 MUST_CHANGE_PASSWORD 阶段
        mockMvc.perform(post("/api/oms/accounts/oa1-sub-life/reset-password")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.adminA())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"newPassword\":\"" + NEW_PW + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mustChangePassword").value(true));
        beginLogin(fx, "oa1-sub-life", SUB_PW).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_FAILED"));
        beginLogin(fx, "oa1-sub-life", NEW_PW).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.stage").value("MUST_CHANGE_PASSWORD"));

        // 仓库范围设置 → 回读 scopeAll=false + 仓库集
        mockMvc.perform(post("/api/oms/accounts/oa1-sub-life/warehouse-scope")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.adminA())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scopeAll\":false,\"warehouseIds\":[3,5]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.warehouseScopeAll").value(false))
                .andExpect(jsonPath("$.data.warehouseIds", hasSize(2)));

        // 停用 → 登录回 403 ACCOUNT_DISABLED；启用 → 不再被停用拦截（走强制改密阶段）
        mockMvc.perform(post("/api/oms/accounts/oa1-sub-life/status")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.adminA())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(false));
        beginLogin(fx, "oa1-sub-life", NEW_PW).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCOUNT_DISABLED"));
        mockMvc.perform(post("/api/oms/accounts/oa1-sub-life/status")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.adminA())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(true));
        beginLogin(fx, "oa1-sub-life", NEW_PW).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.stage").value("MUST_CHANGE_PASSWORD"));

        // 管理员账号本身不可在此停用 → 400 明示
        mockMvc.perform(post("/api/oms/accounts/" + fx.adminA() + "/status")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.adminA())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("管理员账号不可在此停用")));

        // 跨客户：B 的管理员看/动 A 的子账号一律 404
        mockMvc.perform(get("/api/oms/accounts/oa1-sub-life").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.adminB()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
        mockMvc.perform(post("/api/oms/accounts/oa1-sub-life/reset-password")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.adminB())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"newPassword\":\"" + NEW_PW + "\"}"))
                .andExpect(status().isNotFound());
    }

    private ResultActions beginLogin(Fx fx, String account, String password) throws Exception {
        return mockMvc.perform(post("/api/oms/auth/login/begin").header("X-Tenant-Id", fx.tenantId())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"account\":\"" + account + "\",\"password\":\"" + password
                        + "\",\"deviceId\":\"oa1-device\"}"));
    }

    @Test
    void ompManagedReset_scopedToCustomer() throws Exception {
        Fx fx = scenario();
        long roleId = createRoleOk(fx, "代管角色");
        createSubOk(fx, "oa1-sub-omp", roleId);

        // OMP 代管重置（路径客户 = A）→ 成功且强制改密标记落位
        mockMvc.perform(post("/api/omp/customers/" + fx.customerA().getId()
                                + "/oms-accounts/oa1-sub-omp/reset-password")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"newPassword\":\"" + NEW_PW + "\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/oms/accounts/oa1-sub-omp").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.adminA()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mustChangePassword").value(true));

        // 路径客户 = B（账号不属 B）→ 404 ACCOUNT_NOT_FOUND，不跨客户重置
        mockMvc.perform(post("/api/omp/customers/" + fx.customerB().getId()
                                + "/oms-accounts/oa1-sub-omp/reset-password")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"newPassword\":\"" + NEW_PW + "\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
    }

    // ---------------------------------------------------------------- ③ 员工数据范围/禁用

    @Test
    void employeeDataScopeAndStatus() throws Exception {
        Fx fx = scenario();
        ResultActions ra = mockMvc.perform(post("/api/omp/employees").header("X-Tenant-Id", fx.tenantId())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"account\":\"oa1-emp\",\"name\":\"员工甲\",\"password\":\"Emp#9kQ2xYz\",\"roleId\":null}"));
        ra.andExpect(status().isOk());
        long empId = dataOf(ra).path("id").asLong();

        // 详情回读：初始 ENABLED、三维为空（不限制）
        mockMvc.perform(get("/api/omp/employees/" + empId).header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ENABLED"))
                .andExpect(jsonPath("$.data.wmsVisibleWarehouseIds", hasSize(0)));

        // 设置两维 → 回读生效且未传的 OMP 维保持不动；再只改 OMP 维 → 前两维不串扰
        mockMvc.perform(post("/api/omp/employees/" + empId + "/data-scope")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"wmsVisibleWarehouseIds\":[11,12],\"visibleCustomerIds\":[22]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.wmsVisibleWarehouseIds", hasSize(2)))
                .andExpect(jsonPath("$.data.visibleCustomerIds", hasSize(1)))
                .andExpect(jsonPath("$.data.ompVisibleWarehouseIds", hasSize(0)));
        mockMvc.perform(post("/api/omp/employees/" + empId + "/data-scope")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ompVisibleWarehouseIds\":[13]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ompVisibleWarehouseIds", hasSize(1)))
                .andExpect(jsonPath("$.data.wmsVisibleWarehouseIds", hasSize(2)));

        // 禁用 → 状态回读 DISABLED；恢复 ENABLED
        mockMvc.perform(post("/api/omp/employees/" + empId + "/status")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"DISABLED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DISABLED"));

        // 跨租户按不存在处理 → 404
        long otherTid = tenantService.createTenant("T-OA-OTHER", "他租户", "5PAE").getId();
        mockMvc.perform(get("/api/omp/employees/" + empId).header("X-Tenant-Id", otherTid))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/omp/employees/" + empId + "/data-scope")
                        .header("X-Tenant-Id", otherTid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"wmsVisibleWarehouseIds\":[1]}"))
                .andExpect(status().isNotFound());
    }

    // ---------------------------------------------------------------- ④ 审计日志查询

    @Test
    void auditLogQuery_filtersPagingAndTenantIsolation() throws Exception {
        Fx fx = scenario();
        // 经 REST 建客户产生 CUSTOMER_CREATED 审计（operator = omp-admin 硬编码口径）
        ResultActions ra = mockMvc.perform(post("/api/omp/customers").header("X-Tenant-Id", fx.tenantId())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"审计客户\",\"adminAccount\":\"oa1-audit-admin\",\"adminPassword\":\""
                        + ADMIN_PW + "\",\"adminEmail\":\"audit@example.com\"}"));
        ra.andExpect(status().isOk());
        long customerId = dataOf(ra).path("id").asLong();

        // 按 action + targetId 命中
        mockMvc.perform(get("/api/omp/audit-logs").header("X-Tenant-Id", fx.tenantId())
                        .param("action", "CUSTOMER_CREATED").param("targetId", String.valueOf(customerId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].action").value("CUSTOMER_CREATED"))
                .andExpect(jsonPath("$.data.items[0].targetType").value("Customer"))
                .andExpect(jsonPath("$.data.items[0].actorAccount").value("omp-admin"));

        // 按 targetType + actorAccount 组合筛选（夹具经服务层建两客户，operator=op → CUSTOMER_CREATED 两条）
        mockMvc.perform(get("/api/omp/audit-logs").header("X-Tenant-Id", fx.tenantId())
                        .param("targetType", "Customer").param("actorAccount", "op")
                        .param("action", "CUSTOMER_CREATED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2));
        ResultActions page = mockMvc.perform(get("/api/omp/audit-logs")
                .header("X-Tenant-Id", fx.tenantId())
                .param("page", "0").param("size", "1"));
        page.andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(1)));
        assertTrue(dataOf(page).path("total").asLong() >= 2, "租户内审计总数应 ≥2");

        // 跨租户隔离：他租户查同 action → 0
        long otherTid = tenantService.createTenant("T-OA-AUDIT-OTHER", "他租户", "5PAE").getId();
        mockMvc.perform(get("/api/omp/audit-logs").header("X-Tenant-Id", otherTid)
                        .param("action", "CUSTOMER_CREATED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));

        // 非法分页 → 400 明示
        mockMvc.perform(get("/api/omp/audit-logs").header("X-Tenant-Id", fx.tenantId())
                        .param("size", "201"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    // ---------------------------------------------------------------- ⑤ 客户软删

    @Test
    void customerSoftDelete_readBackListExclusionAndCodeNotReused() throws Exception {
        Fx fx = scenario();
        long id = fx.customerA().getId();
        String code = fx.customerA().getCode();

        mockMvc.perform(delete("/api/omp/customers/" + id).header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deleted").value(true))
                .andExpect(jsonPath("$.data.code").value(code));

        // 回读：详情仍可达且 deleted=true（软删状态回读面）
        mockMvc.perform(get("/api/omp/customers/" + id).header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deleted").value(true));
        // 业务列表不可见
        ResultActions list = mockMvc.perform(get("/api/omp/customers").header("X-Tenant-Id", fx.tenantId()));
        list.andExpect(status().isOk());
        for (JsonNode item : dataOf(list)) {
            assertNotEquals(id, item.path("id").asLong(), "软删客户不得出现在业务列表");
        }
        // 重复删除幂等
        mockMvc.perform(delete("/api/omp/customers/" + id).header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deleted").value(true));

        // 代码不复用：软删后新建客户代码必为新码（序号单调）
        ResultActions ra = mockMvc.perform(post("/api/omp/customers").header("X-Tenant-Id", fx.tenantId())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"软删后新客户\",\"adminAccount\":\"oa1-after-del\",\"adminPassword\":\""
                        + ADMIN_PW + "\",\"adminEmail\":\"after@example.com\"}"));
        ra.andExpect(status().isOk());
        assertNotEquals(code, dataOf(ra).path("code").asText(), "软删客户代码不得复用");
    }

    // ---------------------------------------------------------------- ⑥ SSO 发起

    @Test
    void ssoLogin_issuesUsableTokensAndBlocksDisabledCustomer() throws Exception {
        Fx fx = scenario();
        ResultActions ra = mockMvc.perform(post("/api/omp/customers/" + fx.customerA().getId() + "/sso-login")
                .header("X-Tenant-Id", fx.tenantId()));
        ra.andExpect(status().isOk())
                .andExpect(jsonPath("$.data.stage").value("SUCCESS"))
                .andExpect(jsonPath("$.data.account").value(fx.adminA()));
        JsonNode data = dataOf(ra);
        String sessionToken = data.path("sessionToken").asText();
        String bearer = data.path("bearerToken").asText();
        assertFalse(sessionToken.isBlank(), "SSO 须签发 OMS 会话令牌");
        assertFalse(bearer.isBlank(), "SSO 须同步签发 REST 令牌");

        // 签发的 REST 令牌可直接装配 OMS 会话（/me 回管理员本人）
        mockMvc.perform(get("/api/oms/auth/me").header("Authorization", "Bearer " + bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.account").value(fx.adminA()))
                .andExpect(jsonPath("$.data.type").value("ADMIN"));

        // 互斥：再跳客户 B 后，A 的 OMS 会话被挤下线——经 /me 无法直接验 OmsSession，
        // 改由第二次跳转本身成功且回 B 的管理员账号侧证互斥链未断（深口径由服务层既有覆盖）
        mockMvc.perform(post("/api/omp/customers/" + fx.customerB().getId() + "/sso-login")
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.account").value(fx.adminB()));

        // 停用客户 → 403 ACCOUNT_DISABLED + 定案原文
        customerService.changeStatus(fx.tenantId(), fx.customerA().getId(), Customer.Status.DISABLED, "op");
        mockMvc.perform(post("/api/omp/customers/" + fx.customerA().getId() + "/sso-login")
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCOUNT_DISABLED"))
                .andExpect(jsonPath("$.message").value("账号已经被停用，请联系WMS管理员"));
    }
}
