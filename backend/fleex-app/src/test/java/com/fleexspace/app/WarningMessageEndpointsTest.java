package com.fleexspace.app;

import com.fleexspace.masterdata.service.AuthTokenService;
import com.fleexspace.platform.domain.AuthSession;
import com.fleexspace.platform.domain.WarningCondition;
import com.fleexspace.platform.domain.WarningConditionSpec;
import com.fleexspace.platform.domain.WarningRule;
import com.fleexspace.platform.service.TenantService;
import com.fleexspace.platform.service.WarningEvaluationService;
import com.fleexspace.platform.service.WarningRuleService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 预警消息队列 REST 面（P0009 / 契约 OMP v1.0.16）：组合筛选 + 处理闭环
 * （标记已处理落处理人/时间、回退清空）+ 处理人解析（令牌身份优先、X-Operator 过渡）+ 租户隔离。
 * 消息造景走评估服务（与业务事件点同一入口），断言只走 REST。
 */
@AutoConfigureMockMvc
class WarningMessageEndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TenantService tenantService;
    @Autowired
    WarningRuleService ruleService;
    @Autowired
    WarningEvaluationService evaluationService;

    private long newTenant() {
        int n = SEQ.incrementAndGet();
        return tenantService.createTenant("T-WM-" + n, "预警消息租户" + n, "5PAE").getId();
    }

    /** 每租户建一条系统提示规则（差异条件）；seedMessage 只负责经评估产生消息。 */
    private void ensureRule(long tid) {
        ruleService.create(tid, new WarningRuleService.SaveCommand("消息规则",
                WarningRule.RemindType.SYSTEM_NOTICE, null,
                List.of(new WarningConditionSpec(WarningCondition.INBOUND_DISCREPANCY, null)), true), "test");
    }

    /** 经评估产生一条差异预警消息，返回消息 id（须先 ensureRule）。 */
    private long seedMessage(long tid, String docNo, long warehouseId, long customerId) {
        evaluationService.evaluate(tid, new WarningEvaluationService.Fact(
                WarningCondition.INBOUND_DISCREPANCY, docNo, "INBOUND_ORDER", warehouseId, customerId,
                WarningEvaluationService.JobTimestamps.empty()), "test");
        return evaluationServiceMessages(tid, docNo);
    }

    private long evaluationServiceMessages(long tid, String docNo) {
        // 经 REST 列表反查 id（造景与断言同口径）
        try {
            String resp = mockMvc.perform(get("/api/omp/warning-messages").header("X-Tenant-Id", tid)
                            .param("docNo", docNo))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            return new com.fasterxml.jackson.databind.ObjectMapper().readTree(resp)
                    .path("data").get(0).path("id").asLong();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void list_filtersByTypeStatusDocNoAndWarehouse() throws Exception {
        long tid = newTenant();
        ensureRule(tid);
        seedMessage(tid, "WM-IN-1", 501L, 601L);
        seedMessage(tid, "WM-IN-2", 502L, 601L);
        mockMvc.perform(get("/api/omp/warning-messages").header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(2)))
                .andExpect(jsonPath("$.data[0].warningType").value("INBOUND_DISCREPANCY"))
                .andExpect(jsonPath("$.data[0].status").value("PENDING"))
                .andExpect(jsonPath("$.data[0].pushStatus").value("NOT_REQUIRED"));
        mockMvc.perform(get("/api/omp/warning-messages").header("X-Tenant-Id", tid)
                        .param("docNo", "WM-IN-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)));
        mockMvc.perform(get("/api/omp/warning-messages").header("X-Tenant-Id", tid)
                        .param("warehouseId", "502"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].docNo").value("WM-IN-2"));
        mockMvc.perform(get("/api/omp/warning-messages").header("X-Tenant-Id", tid)
                        .param("status", "HANDLED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(0)));
        // 他租户隔离
        long other = newTenant();
        mockMvc.perform(get("/api/omp/warning-messages").header("X-Tenant-Id", other))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(0)));
    }

    @Test
    void handle_withOperatorHeader_recordsHandlerAndUnhandleClears() throws Exception {
        long tid = newTenant();
        ensureRule(tid);
        long mid = seedMessage(tid, "WM-IN-H", 501L, 601L);
        mockMvc.perform(post("/api/omp/warning-messages/" + mid + "/handle")
                        .header("X-Tenant-Id", tid).header("X-Operator", "ops-zhang"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("HANDLED"))
                .andExpect(jsonPath("$.data.handlerName").value("ops-zhang"))
                .andExpect(jsonPath("$.data.handledAt").isNotEmpty());
        // 已处理再标记：幂等不改写首次处理痕
        mockMvc.perform(post("/api/omp/warning-messages/" + mid + "/handle")
                        .header("X-Tenant-Id", tid).header("X-Operator", "ops-li"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.handlerName").value("ops-zhang"));
        // 回退：状态回 PENDING、处理痕清空
        mockMvc.perform(post("/api/omp/warning-messages/" + mid + "/unhandle")
                        .header("X-Tenant-Id", tid).header("X-Operator", "ops-li"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PENDING"))
                .andExpect(jsonPath("$.data.handlerName").doesNotExist())
                .andExpect(jsonPath("$.data.handledAt").doesNotExist());
        // 他租户处理 → 404
        long other = newTenant();
        mockMvc.perform(post("/api/omp/warning-messages/" + mid + "/handle").header("X-Tenant-Id", other))
                .andExpect(status().isNotFound());
    }

    @Test
    void handle_withTokenPrincipal_recordsEmployeeIdentity() throws Exception {
        long tid = newTenant();
        ensureRule(tid);
        long mid = seedMessage(tid, "WM-IN-P", 501L, 601L);
        AuthTokenService.AuthPrincipal principal = new AuthTokenService.AuthPrincipal(
                tid, AuthSession.PrincipalType.EMPLOYEE, 777L, "boss01", null, AuthSession.ClientEnd.OMP, 1L);
        mockMvc.perform(post("/api/omp/warning-messages/" + mid + "/handle")
                        .header("X-Tenant-Id", tid)
                        .requestAttr("com.fleexspace.auth.principal", principal))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.handlerId").value(777))
                .andExpect(jsonPath("$.data.handlerName").value("boss01"));
    }
}
