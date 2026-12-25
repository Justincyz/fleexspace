package com.fleexspace.app;

import com.fleexspace.masterdata.service.AuthTokenService;
import com.fleexspace.platform.domain.AuthSession;
import com.fleexspace.platform.domain.Employee;
import com.fleexspace.platform.repo.AuditLogRepository;
import com.fleexspace.platform.service.EmployeeService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 深挖二十五轮·operator 硬编码真实化：OMP 内联面（建客户审计 actor）、
 * OMP 常量面（公告 createdBy）、WMS 面（处置状态 createdBy）带令牌时落痕
 * 须为员工账号；legacy 无令牌统一回落 omp-admin / wms-admin
 * （公告等旧 omp-operator 口径一并统一）。
 */
@AutoConfigureMockMvc
class DeepSweep25OperatorTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String EMP_PW = "Emp#9kQ2xYz";

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired EmployeeService employeeService;
    @Autowired AuthTokenService authTokenService;
    @Autowired AuditLogRepository auditLogRepository;

    private record Fx(long tid, String account, String token) {
    }

    private Fx scenario(String tag) {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D25-" + tag + "-" + n,
                "深挖二十五租户" + tag + n, "5PAE").getId();
        String account = "d25" + tag.toLowerCase() + n;
        var role = employeeService.createRole(tid, "深挖二十五角色" + tag + n, Set.of(), Set.of());
        Employee e = employeeService.createEmployee(tid, account, "员工" + tag + n, EMP_PW, role.getId());
        String token = authTokenService.issueForEmployee(tid, e, AuthSession.ClientEnd.OMP, "test").rawToken();
        return new Fx(tid, account, token);
    }

    private String customerBody(String adminAccount) {
        return "{\"name\":\"深挖二十五客户" + adminAccount + "\",\"company\":\"D25 Co.\",\"country\":\"US\","
                + "\"adminAccount\":\"" + adminAccount + "\",\"adminPassword\":\"Ann!23456789\"}";
    }

    @Test
    void ompInlineFace_customerCreate_auditActorIsEmployee_legacyFallsBackOmpAdmin() throws Exception {
        Fx fx = scenario("C");
        mockMvc.perform(post("/api/omp/customers").header("X-Tenant-Id", fx.tid())
                        .header("Authorization", "Bearer " + fx.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(customerBody("d25cust-a" + fx.tid())))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/omp/customers").header("X-Tenant-Id", fx.tid())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(customerBody("d25cust-b" + fx.tid())))
                .andExpect(status().isOk());

        var actors = auditLogRepository.findAll().stream()
                .filter(l -> l.getTenantId() != null && l.getTenantId() == fx.tid()
                        && "CUSTOMER_CREATED".equals(l.getAction()))
                .map(l -> l.getActorAccount())
                .toList();
        assertEquals(2, actors.size());
        assertEquals(fx.account(), actors.get(0), "带令牌建客户审计 actor 须为员工账号");
        assertEquals("omp-admin", actors.get(1), "legacy 无令牌回落 omp-admin");
    }

    @Test
    void ompConstantFace_announcement_createdByEmployee_legacyFallsBackOmpAdmin() throws Exception {
        Fx fx = scenario("A");
        String body = "{\"title\":\"深挖二十五公告\",\"contentHtml\":\"<p>x</p>\",\"audience\":\"ALL\"}";
        mockMvc.perform(post("/api/omp/announcements").header("X-Tenant-Id", fx.tid())
                        .header("Authorization", "Bearer " + fx.token())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.createdBy").value(fx.account()));
        mockMvc.perform(post("/api/omp/announcements").header("X-Tenant-Id", fx.tid())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.createdBy").value("omp-admin"));
    }

    @Test
    void wmsFace_dispositionState_createdByEmployee_legacyFallsBackWmsAdmin() throws Exception {
        Fx fx = scenario("W");
        String bodyA = "{\"code\":\"D25_A\",\"name\":\"深挖二十五态A\",\"actionType\":\"PUTAWAY_DEFECTIVE\","
                + "\"targetPart\":\"DEFECTIVE\",\"destinationRequired\":false,\"sortOrder\":10}";
        String bodyB = "{\"code\":\"D25_B\",\"name\":\"深挖二十五态B\",\"actionType\":\"PUTAWAY_DEFECTIVE\","
                + "\"targetPart\":\"DEFECTIVE\",\"destinationRequired\":false,\"sortOrder\":11}";
        mockMvc.perform(post("/api/wms/disposition-states").header("X-Tenant-Id", fx.tid())
                        .header("Authorization", "Bearer " + fx.token())
                        .contentType(MediaType.APPLICATION_JSON).content(bodyA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.createdBy").value(fx.account()));
        mockMvc.perform(post("/api/wms/disposition-states").header("X-Tenant-Id", fx.tid())
                        .contentType(MediaType.APPLICATION_JSON).content(bodyB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.createdBy").value("wms-admin"));
    }
}
