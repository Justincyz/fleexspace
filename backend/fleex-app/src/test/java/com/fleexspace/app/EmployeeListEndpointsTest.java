package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * OMP 员工列表端点小包·REST 级（契约 OMP v1.0.15）：GET /api/omp/employees——
 * 账号簇前端包登记缺口（此前只有建员工 + 详情面，前端 real 模式只能按 ID 直查）。
 * 覆盖：分页（page/size、id 升序、total 同口径）、keyword 筛选（账号/姓名包含、
 * 大小写不敏感）、status 筛选、租户隔离、响应不含 passwordHash、非法分页 400 明示。
 * 造景走 REST 建员工（与 OmsAccountAdminEndpointsTest 同口径），断言只走 REST。
 */
@AutoConfigureMockMvc
class EmployeeListEndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String EMP_PW = "Emp#9kQ2xYz";

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TenantService tenantService;

    private long newTenant() {
        int n = SEQ.incrementAndGet();
        return tenantService.createTenant("T-EL-" + n, "员工列表租户" + n, "5PAE").getId();
    }

    private long createEmployee(long tenantId, String account, String name) throws Exception {
        ResultActions ra = mockMvc.perform(post("/api/omp/employees").header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"account\":\"" + account + "\",\"name\":\"" + name
                                + "\",\"password\":\"" + EMP_PW + "\",\"roleId\":null}"))
                .andExpect(status().isOk());
        return MAPPER.readTree(ra.andReturn().getResponse().getContentAsString()).path("data").path("id").asLong();
    }

    private ResultActions list(long tenantId) throws Exception {
        return mockMvc.perform(get("/api/omp/employees").header("X-Tenant-Id", tenantId));
    }

    @Test
    void list_pagingOrderAndTotals() throws Exception {
        long tid = newTenant();
        for (int i = 1; i <= 5; i++) {
            createEmployee(tid, "el-pg-" + i, "分页员工" + i);
        }
        // 默认分页（page=0、size=50）：全量 5 条、id 升序 = 创建序
        list(tid).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(5))
                .andExpect(jsonPath("$.data.page").value(0))
                .andExpect(jsonPath("$.data.size").value(50))
                .andExpect(jsonPath("$.data.items", hasSize(5)))
                .andExpect(jsonPath("$.data.items[0].account").value("el-pg-1"))
                .andExpect(jsonPath("$.data.items[4].account").value("el-pg-5"));
        // size=2 逐页：2 / 2 / 1，total 恒为 5
        mockMvc.perform(get("/api/omp/employees").header("X-Tenant-Id", tid)
                        .param("page", "0").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(5))
                .andExpect(jsonPath("$.data.items", hasSize(2)))
                .andExpect(jsonPath("$.data.items[0].account").value("el-pg-1"));
        mockMvc.perform(get("/api/omp/employees").header("X-Tenant-Id", tid)
                        .param("page", "1").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(2)))
                .andExpect(jsonPath("$.data.items[0].account").value("el-pg-3"));
        mockMvc.perform(get("/api/omp/employees").header("X-Tenant-Id", tid)
                        .param("page", "2").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].account").value("el-pg-5"));
    }

    @Test
    void list_keywordFilterMatchesAccountOrNameCaseInsensitive() throws Exception {
        long tid = newTenant();
        createEmployee(tid, "el-alpha", "张三");
        createEmployee(tid, "el-beta", "李四");

        // 账号包含匹配 + 大小写不敏感
        mockMvc.perform(get("/api/omp/employees").header("X-Tenant-Id", tid).param("keyword", "ALPHA"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].account").value("el-alpha"));
        // 姓名包含匹配
        mockMvc.perform(get("/api/omp/employees").header("X-Tenant-Id", tid).param("keyword", "李"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].account").value("el-beta"));
        // 共同前缀命中两条；无命中回空页
        mockMvc.perform(get("/api/omp/employees").header("X-Tenant-Id", tid).param("keyword", "el-"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2));
        mockMvc.perform(get("/api/omp/employees").header("X-Tenant-Id", tid).param("keyword", "不存在"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0))
                .andExpect(jsonPath("$.data.items", hasSize(0)));
    }

    @Test
    void list_statusFilter() throws Exception {
        long tid = newTenant();
        long disabledId = createEmployee(tid, "el-off", "停用员工");
        createEmployee(tid, "el-on", "在职员工");
        mockMvc.perform(post("/api/omp/employees/" + disabledId + "/status").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"DISABLED\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/omp/employees").header("X-Tenant-Id", tid).param("status", "DISABLED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].account").value("el-off"))
                .andExpect(jsonPath("$.data.items[0].status").value("DISABLED"));
        mockMvc.perform(get("/api/omp/employees").header("X-Tenant-Id", tid).param("status", "ENABLED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].account").value("el-on"));
    }

    @Test
    void list_tenantIsolation() throws Exception {
        long tidA = newTenant();
        long tidB = newTenant();
        createEmployee(tidA, "el-a1", "甲租户一");
        createEmployee(tidA, "el-a2", "甲租户二");
        createEmployee(tidB, "el-b1", "乙租户一");

        list(tidA).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2));
        // B 的列表只见自己租户的员工，A 的账号不出现
        ResultActions rb = list(tidB).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].account").value("el-b1"));
        String bodyB = rb.andReturn().getResponse().getContentAsString();
        assertFalse(bodyB.contains("el-a1"), "跨租户员工账号不得出现在列表响应中");
    }

    @Test
    void list_responseNeverContainsPasswordHash() throws Exception {
        long tid = newTenant();
        createEmployee(tid, "el-sec", "安全员工");
        ResultActions ra = list(tid).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].account").value("el-sec"))
                // EmployeeView 字段面与详情一致（数据范围三维在场）
                .andExpect(jsonPath("$.data.items[0].wmsVisibleWarehouseIds", hasSize(0)));
        String body = ra.andReturn().getResponse().getContentAsString();
        assertFalse(body.contains("passwordHash"), "员工列表响应不得含 passwordHash 字段");
    }

    @Test
    void list_invalidPaginationRejected400() throws Exception {
        long tid = newTenant();
        createEmployee(tid, "el-p1", "分页校验");
        // size 合法域 1~200、page ≥ 0：越界回 400 VALIDATION_FAILED 明示（与审计日志端点同口径）
        mockMvc.perform(get("/api/omp/employees").header("X-Tenant-Id", tid).param("size", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mockMvc.perform(get("/api/omp/employees").header("X-Tenant-Id", tid).param("size", "201"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mockMvc.perform(get("/api/omp/employees").header("X-Tenant-Id", tid).param("page", "-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        // 非法 status 值走类型不匹配信封 → 400
        mockMvc.perform(get("/api/omp/employees").header("X-Tenant-Id", tid).param("status", "NOPE"))
                .andExpect(status().isBadRequest());
        // 边界值合法：size=200、size=1 均放行
        mockMvc.perform(get("/api/omp/employees").header("X-Tenant-Id", tid).param("size", "200"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/omp/employees").header("X-Tenant-Id", tid).param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(1)));
    }
}
