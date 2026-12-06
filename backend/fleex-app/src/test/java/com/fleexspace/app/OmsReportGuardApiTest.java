package com.fleexspace.app;

import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.domain.OmsRole;
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.permission.PermissionCatalog;
import com.fleexspace.platform.service.OmsAccountService;
import com.fleexspace.platform.service.OmsRoleService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * TC-WP01-005 ★：菜单隐藏 ≠ 权限——无「产品库存」菜单的子账号直链访问报表接口，
 * 服务端必须 403 拦截（领星原行为直链可达为缺陷，复刻口径为服务端校验，规格 §8.2）。
 */
@AutoConfigureMockMvc
class OmsReportGuardApiTest extends AbstractIntegrationTest {

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TenantService tenantService;
    @Autowired
    CustomerService customerService;
    @Autowired
    OmsAccountService accountService;
    @Autowired
    OmsRoleService roleService;
    @Autowired
    PermissionCatalog permissionCatalog;

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Test
    void directLinkWithoutMenu_isForbiddenByServer() throws Exception {
        int n = SEQ.incrementAndGet();
        Tenant t = tenantService.createTenant("T-RG-" + n, "直链租户" + n, "5PAE");
        Long tid = t.getId();
        String admin = "rg-admin-" + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "直链客户", "公司", "US", admin, "Init#9kQ2x",
                admin + "@example.com", "13800008888", true, Set.of(),
                "cust@example.com", "13800008888"), "op");

        OmsRole noStockRole = roleService.createRole(tid, c.getId(), "无库存菜单角色" + n,
                Set.of("oms:unrelated"), "op");
        String subNo = "rg-sub-no-" + n;
        accountService.createSubAccount(tid, c.getId(), subNo, "Sub#1234x",
                noStockRole.getId(), subNo + "@example.com", null, true, Set.of());

        String stockNodeCode = permissionCatalog.findByPath(
                PermissionCatalog.Tree.OMS, "仓储服务", "产品库存").code();
        OmsRole stockRole = roleService.createRole(tid, c.getId(), "有库存菜单角色" + n,
                Set.of(stockNodeCode), "op");
        String subYes = "rg-sub-yes-" + n;
        accountService.createSubAccount(tid, c.getId(), subYes, "Sub#1234x",
                stockRole.getId(), subYes + "@example.com", null, true, Set.of());

        // 无菜单子账号直链 → 服务端 403
        mockMvc.perform(get("/api/oms/report/stock")
                        .header("X-Tenant-Id", tid)
                        .param("account", subNo))
                .andExpect(status().isForbidden());
        // 有菜单子账号 → 放行
        mockMvc.perform(get("/api/oms/report/stock")
                        .header("X-Tenant-Id", tid)
                        .param("account", subYes))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.report").value("stock"));
        // 管理员直通
        mockMvc.perform(get("/api/oms/report/stock")
                        .header("X-Tenant-Id", tid)
                        .param("account", admin))
                .andExpect(status().isOk());
    }
}
