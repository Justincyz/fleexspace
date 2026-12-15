package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.service.AuthTokenService;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.domain.AuthSession;
import com.fleexspace.platform.domain.Employee;
import com.fleexspace.platform.domain.PlatformRole;
import com.fleexspace.platform.service.EmployeeService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 通用费用记录·REST 级（决策 D0003 / P0012 项三 c / 规格 §7.8，契约 OMP v1.0.24）：
 * ① 创建/列表/详情/作废全链 + 无删除面（DELETE 405）；② 权限挂点——创建须
 * 创建补入费用 OMP-10.1.7、列表/详情须搜索 OMP-10.1.1、作废须 OMP-10.1.7
 * 或手动调整费用 OMP-10.1.5，无权限令牌 403 FORBIDDEN；③ 账单汇集面——
 * 可出账候选、只含通用费用生成账单、账单内记录回查；④ 校验原文——客户
 * 必填 BV、关联单据不存在 404。造景走服务层，断言只走 REST。
 */
@AutoConfigureMockMvc
class GenericFeeRecordEndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String OP = "gf-test-op";
    private static final String EMP_PW = "Emp#9kQ2xYz";

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired CustomerService customerService;
    @Autowired EmployeeService employeeService;
    @Autowired AuthTokenService authTokenService;

    private record Fx(long tid, Customer customer) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-GF-" + n, "通用费用租户" + n, "5PAE").getId();
        String account = "gfcust" + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "通用费用客户" + n, "GF Co.", "US", account, "Gf!23456789",
                account + "@example.com", "18900000052", true,
                Set.of(), account + "@example.com", "18900000052"), OP);
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, OP);
        return new Fx(tid, c);
    }

    private String tokenWith(long tid, String tag, Set<String> ompPermissions) {
        PlatformRole role = employeeService.createRole(tid, "GF角色" + tag, ompPermissions, Set.of());
        Employee e = employeeService.createEmployee(tid, "gf-" + tag, "员工" + tag, EMP_PW, role.getId());
        return authTokenService.issueForEmployee(tid, e, AuthSession.ClientEnd.OMP, "test").rawToken();
    }

    private JsonNode createOk(Fx fx, String token, String body) throws Exception {
        var req = post("/api/omp/generic-fee-records")
                .header("X-Tenant-Id", fx.tid()).contentType(MediaType.APPLICATION_JSON).content(body);
        if (token != null) {
            req.header("Authorization", "Bearer " + token);
        }
        String resp = mockMvc.perform(req).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(resp).path("data");
    }

    @Test
    void restChain_createListGetVoid_noDelete() throws Exception {
        Fx fx = scenario();
        JsonNode created = createOk(fx, null,
                "{\"customerId\":" + fx.customer().getId()
                        + ",\"amount\":120.5,\"currency\":\"usd\",\"remark\":\"头程海运费\"}");
        long id = created.path("id").asLong();
        assertEquals("UNBILLED", created.path("status").asText());
        assertEquals("USD", created.path("currency").asText());
        assertEquals(120.5, created.path("amount").asDouble(), 0.0001);

        mockMvc.perform(get("/api/omp/generic-fee-records")
                        .header("X-Tenant-Id", fx.tid()).param("customerId", String.valueOf(fx.customer().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].docNo").value(created.path("docNo").asText()));
        mockMvc.perform(get("/api/omp/generic-fee-records/" + id).header("X-Tenant-Id", fx.tid()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.remark").value("头程海运费"));

        // 作废终态 + 无删除面
        mockMvc.perform(post("/api/omp/generic-fee-records/" + id + "/void")
                        .header("X-Tenant-Id", fx.tid()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"记错\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("VOIDED"))
                .andExpect(jsonPath("$.data.voidReason").value("记错"));
        mockMvc.perform(post("/api/omp/generic-fee-records/" + id + "/void")
                        .header("X-Tenant-Id", fx.tid()).contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isConflict());
        mockMvc.perform(delete("/api/omp/generic-fee-records/" + id).header("X-Tenant-Id", fx.tid()))
                .andExpect(status().isMethodNotAllowed());
        // 状态筛选
        mockMvc.perform(get("/api/omp/generic-fee-records")
                        .header("X-Tenant-Id", fx.tid())
                        .param("customerId", String.valueOf(fx.customer().getId()))
                        .param("status", "UNBILLED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void permissionGates_createSearchVoid() throws Exception {
        Fx fx = scenario();
        String body = "{\"customerId\":" + fx.customer().getId() + ",\"amount\":10,\"currency\":\"USD\"}";
        // 无任何业务费用权限：创建/列表均 403
        String noPerm = tokenWith(fx.tid(), "noperm", Set.of("OMP-1.1.1"));
        mockMvc.perform(post("/api/omp/generic-fee-records")
                        .header("X-Tenant-Id", fx.tid()).header("Authorization", "Bearer " + noPerm)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(get("/api/omp/generic-fee-records")
                        .header("X-Tenant-Id", fx.tid()).header("Authorization", "Bearer " + noPerm)
                        .param("customerId", String.valueOf(fx.customer().getId())))
                .andExpect(status().isForbidden());

        // 只有搜索权限：可列表、不可创建
        String searchOnly = tokenWith(fx.tid(), "search", Set.of("OMP-10.1.1"));
        mockMvc.perform(get("/api/omp/generic-fee-records")
                        .header("X-Tenant-Id", fx.tid()).header("Authorization", "Bearer " + searchOnly)
                        .param("customerId", String.valueOf(fx.customer().getId())))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/omp/generic-fee-records")
                        .header("X-Tenant-Id", fx.tid()).header("Authorization", "Bearer " + searchOnly)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());

        // 创建补入费用权限：可创建可作废；手动调整费用权限：可作废
        String creator = tokenWith(fx.tid(), "creator", Set.of("OMP-10.1.7"));
        JsonNode created = createOk(fx, creator, body);
        long id = created.path("id").asLong();
        mockMvc.perform(post("/api/omp/generic-fee-records/" + id + "/void")
                        .header("X-Tenant-Id", fx.tid()).header("Authorization", "Bearer " + searchOnly)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        String adjuster = tokenWith(fx.tid(), "adjuster", Set.of("OMP-10.1.5"));
        mockMvc.perform(post("/api/omp/generic-fee-records/" + id + "/void")
                        .header("X-Tenant-Id", fx.tid()).header("Authorization", "Bearer " + adjuster)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("VOIDED"));
    }

    @Test
    void billAggregation_billableGenerateAndInnerRecords() throws Exception {
        Fx fx = scenario();
        JsonNode r1 = createOk(fx, null,
                "{\"customerId\":" + fx.customer().getId() + ",\"amount\":300,\"currency\":\"USD\",\"remark\":\"头程\"}");
        createOk(fx, null,
                "{\"customerId\":" + fx.customer().getId() + ",\"amount\":25.5,\"currency\":\"USD\"}");

        mockMvc.perform(get("/api/omp/bills/billable-generic-fee-records")
                        .header("X-Tenant-Id", fx.tid())
                        .param("customerId", String.valueOf(fx.customer().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2));

        String resp = mockMvc.perform(post("/api/omp/bills")
                        .header("X-Tenant-Id", fx.tid()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerId\":" + fx.customer().getId()
                                + ",\"genericFeeRecordIds\":[" + r1.path("id").asLong() + "]}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode bill = MAPPER.readTree(resp).path("data");
        assertEquals(300.0, bill.path("totalAmount").asDouble(), 0.0001);
        long billId = bill.path("id").asLong();

        mockMvc.perform(get("/api/omp/bills/" + billId + "/generic-fee-records")
                        .header("X-Tenant-Id", fx.tid()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].status").value("BILLED"))
                .andExpect(jsonPath("$.data[0].billId").value(billId));
        // 已出账退出候选集
        mockMvc.perform(get("/api/omp/bills/billable-generic-fee-records")
                        .header("X-Tenant-Id", fx.tid())
                        .param("customerId", String.valueOf(fx.customer().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));
    }

    @Test
    void validation_customerRequired_relatedDocNotFound() throws Exception {
        Fx fx = scenario();
        mockMvc.perform(post("/api/omp/generic-fee-records")
                        .header("X-Tenant-Id", fx.tid()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":10,\"currency\":\"USD\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/omp/generic-fee-records")
                        .header("X-Tenant-Id", fx.tid()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerId\":" + fx.customer().getId()
                                + ",\"amount\":10,\"currency\":\"USD\""
                                + ",\"relatedDocType\":\"INBOUND_ORDER\",\"relatedDocNo\":\"IB-NOPE\"}"))
                .andExpect(status().isNotFound());
    }

    /** A27 租户隔离腿：他租户不可见/不可作废本租户记录，关联他人客户单据拒绝。 */
    @Test
    void tenantIsolation_crossTenantInvisibleAndVoidRejected() throws Exception {
        Fx a = scenario();
        Fx b = scenario();
        JsonNode created = createOk(a, null,
                "{\"customerId\":" + a.customer().getId()
                        + ",\"amount\":88,\"currency\":\"USD\",\"remark\":\"隔离腿\"}");
        long id = created.path("id").asLong();
        // 他租户详情 404、列表空、作废 404
        mockMvc.perform(get("/api/omp/generic-fee-records/" + id).header("X-Tenant-Id", b.tid()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/omp/generic-fee-records").header("X-Tenant-Id", b.tid())
                        .param("customerId", String.valueOf(a.customer().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
        mockMvc.perform(post("/api/omp/generic-fee-records/" + id + "/void")
                        .header("X-Tenant-Id", b.tid()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"越权\"}"))
                .andExpect(status().isNotFound());
        // 本租户记录未被动过
        mockMvc.perform(get("/api/omp/generic-fee-records/" + id).header("X-Tenant-Id", a.tid()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("UNBILLED"));
        // 以他租户客户 id 在本租户建单拒绝（客户不属本租户）
        mockMvc.perform(post("/api/omp/generic-fee-records")
                        .header("X-Tenant-Id", a.tid()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerId\":" + b.customer().getId()
                                + ",\"amount\":10,\"currency\":\"USD\"}"))
                .andExpect(status().isNotFound());
    }
}
