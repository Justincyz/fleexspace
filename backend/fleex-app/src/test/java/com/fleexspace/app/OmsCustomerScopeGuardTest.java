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

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 深挖二轮·后端：OMS 客户范围守卫。
 * 令牌身份已定归属客户，但多处 OMS 端点仍接受自报 customerId（query/body），
 * 同租户客户 A 的令牌可读客户 B 的流水/账单/API 密钥、替 B 建单——跨客户隔离缺口。
 * 口径同 account 参数守卫：customerId 与令牌归属不一致回 403。
 */
@AutoConfigureMockMvc
class OmsCustomerScopeGuardTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String ADMIN_PW = "Init#9kQ2xYz";

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TenantService tenantService;
    @Autowired
    CustomerService customerService;

    private Customer createCustomer(long tid, String adminAccount) {
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "守卫客户-" + adminAccount, "Guard Co.", "US", adminAccount, ADMIN_PW,
                adminAccount + "@example.com", "13800003333", true, Set.of(),
                adminAccount + "@example.com", "13800003333"), "op");
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, "op");
        return c;
    }

    private String ssoBearer(long tid, long customerId) throws Exception {
        ResultActions ra = mockMvc.perform(post("/api/omp/customers/" + customerId + "/sso-login")
                .header("X-Tenant-Id", tid));
        ra.andExpect(status().isOk());
        JsonNode data = MAPPER.readTree(ra.andReturn().getResponse().getContentAsString()).path("data");
        return data.path("bearerToken").asText();
    }

    @Test
    void omsToken_cannotUseOtherCustomerId_queryOrBody() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-GUARD-" + n, "守卫租户" + n, "5PAE").getId();
        Customer a = createCustomer(tid, "guard-admin-a-" + n);
        Customer b = createCustomer(tid, "guard-admin-b-" + n);
        String bearerA = ssoBearer(tid, a.getId());

        // query 自报他客户：流水面回 403（修复前 200 泄漏 B 的流水）
        mockMvc.perform(get("/api/oms/billing/flows")
                        .header("Authorization", "Bearer " + bearerA)
                        .param("customerId", String.valueOf(b.getId())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        // body 自报他客户：建入库单回 403（过滤器在控制器前拦截，不落单）
        mockMvc.perform(post("/api/oms/inbound-orders")
                        .header("Authorization", "Bearer " + bearerA)
                        .param("account", "guard-admin-a-" + n)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerId\":" + b.getId() + ",\"warehouseId\":1,\"lines\":[]}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        // 本客户 customerId 不受影响
        mockMvc.perform(get("/api/oms/billing/flows")
                        .header("Authorization", "Bearer " + bearerA)
                        .param("customerId", String.valueOf(a.getId())))
                .andExpect(status().isOk());
    }
}
