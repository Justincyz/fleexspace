package com.fleexspace.app;

import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.concurrent.atomic.AtomicInteger;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** API 冒烟：健康检查 + 统一响应结构 + 统一异常结构（三端共用 GlobalExceptionHandler）。 */
@AutoConfigureMockMvc
class ApiSmokeTest extends AbstractIntegrationTest {

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TenantService tenantService;

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Test
    void healthEndpoint_isUp() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void ompWarehouseApi_usesUnifiedResponse_andErrorStructure() throws Exception {
        Tenant t = tenantService.createTenant("T-API-" + SEQ.incrementAndGet(), "API租户", "5PAE");
        String body = """
                {"code":"APIWH01","name":"接口仓","currency":"USD","timezone":"UTC","address":"LA"}
                """;
        mockMvc.perform(post("/api/omp/warehouses")
                        .header("X-Tenant-Id", t.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andExpect(jsonPath("$.data.code").value("APIWH01"));
        // 重复 code → 统一错误结构 + 409
        mockMvc.perform(post("/api/omp/warehouses")
                        .header("X-Tenant-Id", t.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_CODE"));
    }

    @Test
    void missingTenantHeader_returnsUnifiedErrorStructure() throws Exception {
        // 回归（2026-12-05 实测缺口）：缺 X-Tenant-Id 时曾漏出 Spring 默认错误体，现必须走统一结构
        mockMvc.perform(post("/api/oms/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"account\":\"x\",\"password\":\"y\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void omsLoginApi_disabledCustomerReturnsExactMessage() throws Exception {
        // 经 API 层验证 §33 提示原文透传
        Tenant t = tenantService.createTenant("T-API-" + SEQ.incrementAndGet(), "API租户2", "5PAE");
        String createCustomer = """
                {"name":"API客户","adminAccount":"api-admin","adminPassword":"InitPass1!","productReviewExempt":false}
                """;
        String created = mockMvc.perform(post("/api/omp/customers")
                        .header("X-Tenant-Id", t.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createCustomer))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        // 提取客户 id（响应 data.id）
        long customerId = Long.parseLong(created.replaceAll(".*\"id\":(\\d+).*", "$1"));
        mockMvc.perform(post("/api/omp/customers/" + customerId + "/status")
                        .header("X-Tenant-Id", t.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"target\":\"ACTIVE\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/omp/customers/" + customerId + "/status")
                        .header("X-Tenant-Id", t.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"target\":\"DISABLED\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/oms/auth/login")
                        .header("X-Tenant-Id", t.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"account\":\"api-admin\",\"password\":\"InitPass1!\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCOUNT_DISABLED"))
                .andExpect(jsonPath("$.message").value("账号已经被停用，请联系WMS管理员"));
    }
}
