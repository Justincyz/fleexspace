package com.fleexspace.app;

import com.fleexspace.platform.domain.WarningEvent;
import com.fleexspace.platform.service.TenantService;
import com.fleexspace.platform.service.WarningEventService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 预警消息 REST 契约测试（契约 v1.0.2 新增 warnings 端点，前端第 5 波登记的契约缺口）：
 * OMP 预警消息列表按 客户/类型/处理状态 组合筛选 + 标记已处理，经 MockMvc 行为级断言。
 * 预警产生侧（余额预警/方案到期）在 WP-07/09 已落 WarningEventService.record，本类只验读与标记路径。
 */
@AutoConfigureMockMvc
class WarningsEndpointTest extends AbstractIntegrationTest {

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TenantService tenantService;
    @Autowired
    WarningEventService warningEventService;

    private static final AtomicInteger SEQ = new AtomicInteger();

    private long newTenant() {
        int n = SEQ.incrementAndGet();
        return tenantService.createTenant("T-WARN-" + n, "预警租户" + n, "5PAE").getId();
    }

    // ---------------------------------------------------------- 列表筛选

    @Test
    void omp_warnings_list_filtersByCustomerTypeAndHandled() throws Exception {
        long tid = newTenant();
        WarningEvent e1 = warningEventService.record(tid, "BALANCE", 101L, "[USD] 客户余额预警一");
        warningEventService.record(tid, "BALANCE", 102L, "[USD] 客户余额预警二");
        warningEventService.record(tid, "PLAN_EXPIRED", 101L, "报价方案即将到期");
        WarningEvent e4 = warningEventService.record(tid, "BALANCE", 101L, "[USD] 客户余额预警三");
        warningEventService.markHandled(tid, e4.getId());

        // 无筛选：本租户全部 4 条，字段与前端 WarningMessageRecord 对齐
        mockMvc.perform(get("/api/omp/warnings").header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andExpect(jsonPath("$.data.length()").value(4))
                .andExpect(jsonPath("$.data[0].id").value(e1.getId()))
                .andExpect(jsonPath("$.data[0].warningType").value("BALANCE"))
                .andExpect(jsonPath("$.data[0].customerId").value(101))
                .andExpect(jsonPath("$.data[0].message").value("[USD] 客户余额预警一"))
                .andExpect(jsonPath("$.data[0].handled").value(false))
                .andExpect(jsonPath("$.data[0].createdAt").exists());

        // 按客户筛选
        mockMvc.perform(get("/api/omp/warnings").header("X-Tenant-Id", tid)
                        .param("customerId", "101"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(3))
                .andExpect(jsonPath("$.data[*].customerId", everyItem(is(101))));

        // 按类型筛选
        mockMvc.perform(get("/api/omp/warnings").header("X-Tenant-Id", tid)
                        .param("warningType", "BALANCE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(3))
                .andExpect(jsonPath("$.data[*].warningType", everyItem(is("BALANCE"))));

        // 按处理状态筛选
        mockMvc.perform(get("/api/omp/warnings").header("X-Tenant-Id", tid)
                        .param("handled", "false"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(3))
                .andExpect(jsonPath("$.data[*].handled", everyItem(is(false))));
        mockMvc.perform(get("/api/omp/warnings").header("X-Tenant-Id", tid)
                        .param("handled", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(e4.getId()));

        // 组合筛选：客户 + 类型 + 未处理 → 仅 e1
        mockMvc.perform(get("/api/omp/warnings").header("X-Tenant-Id", tid)
                        .param("customerId", "101")
                        .param("warningType", "BALANCE")
                        .param("handled", "false"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(e1.getId()));

        // 租户隔离：另一租户看不到本租户预警
        long otherTid = newTenant();
        mockMvc.perform(get("/api/omp/warnings").header("X-Tenant-Id", otherTid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    // ---------------------------------------------------------- 标记已处理

    @Test
    void omp_warnings_markHandled_viaRest() throws Exception {
        long tid = newTenant();
        WarningEvent e1 = warningEventService.record(tid, "BALANCE", 101L, "[USD] 客户余额预警");

        // 标记已处理：回显实体 handled=true
        mockMvc.perform(post("/api/omp/warnings/" + e1.getId() + "/handle")
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andExpect(jsonPath("$.data.id").value(e1.getId()))
                .andExpect(jsonPath("$.data.handled").value(true));

        // 标记后未处理列表出清、已处理列表可见
        mockMvc.perform(get("/api/omp/warnings").header("X-Tenant-Id", tid)
                        .param("handled", "false"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
        mockMvc.perform(get("/api/omp/warnings").header("X-Tenant-Id", tid)
                        .param("handled", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(e1.getId()));

        // 不存在的预警：404 + NOT_FOUND + 明示文案原文
        mockMvc.perform(post("/api/omp/warnings/999999/handle").header("X-Tenant-Id", tid))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("预警事件不存在: 999999"));

        // 跨租户标记：他租户的预警在本租户视角不存在
        long otherTid = newTenant();
        WarningEvent e2 = warningEventService.record(otherTid, "BALANCE", 102L, "[USD] 他租户预警");
        mockMvc.perform(post("/api/omp/warnings/" + e2.getId() + "/handle")
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }
}
