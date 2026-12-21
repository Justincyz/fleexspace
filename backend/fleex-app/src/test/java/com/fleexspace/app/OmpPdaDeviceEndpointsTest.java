package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.service.WarehouseService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * OMP 设备管理面（承接 backend/README §124 登记「OMP 绑定令牌签发端点/设备管理页」）：
 * OMP 签发一次性绑定令牌（明文仅回一次）→ 设备扫码注册 → OMP 设备列表（不回凭证哈希）
 * → 停用后心跳 403 → 启用后恢复；他租户设备 id 一律 404 不泄露存在性。
 */
@AutoConfigureMockMvc
class OmpPdaDeviceEndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired WarehouseService warehouseService;

    @Test
    void issueBindTokenListDisableEnableAndTenantIsolation() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-PDADEV-" + n, "PDA设备租户" + n, "5PAE").getId();
        Warehouse w = warehouseService.createWarehouse(tid, "PDADEVWH" + n, "PDA设备仓", "USD",
                "America/Los_Angeles", null, "op");

        // 未知仓库签发：404 明示
        mockMvc.perform(post("/api/omp/pda/bind-tokens").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"warehouseId\":99999999}"))
                .andExpect(status().isNotFound());

        // OMP 签发绑定令牌：明文 + 仓库 + 过期时间
        String issued = mockMvc.perform(post("/api/omp/pda/bind-tokens").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"warehouseId\":" + w.getId() + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.warehouseId").value(w.getId()))
                .andExpect(jsonPath("$.data.expiresAt").exists())
                .andReturn().getResponse().getContentAsString();
        String bindToken = MAPPER.readTree(issued).path("data").path("bindToken").asText();
        org.junit.jupiter.api.Assertions.assertFalse(bindToken.isBlank());

        // 设备凭令牌注册
        String reg = mockMvc.perform(post("/api/wms/pda/devices/register").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bindToken\":\"" + bindToken + "\",\"deviceSerial\":\"SN-DEV-" + n
                                + "\",\"vendor\":\"UROVO\",\"model\":\"DT50\",\"appVersion\":\"1.0.0\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode regData = MAPPER.readTree(reg).path("data");
        long deviceId = regData.path("deviceId").asLong();
        String credential = regData.path("deviceCredential").asText();

        // OMP 设备列表：分页视图、含设备、不回凭证哈希
        mockMvc.perform(get("/api/omp/pda/devices").header("X-Tenant-Id", tid)
                        .param("warehouseId", String.valueOf(w.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(deviceId))
                .andExpect(jsonPath("$.data.items[0].deviceSerial").value("SN-DEV-" + n))
                .andExpect(jsonPath("$.data.items[0].enabled").value(true))
                .andExpect(content().string(not(containsString("credentialHash"))));

        // 停用 → 心跳 403；列表 enabled=false 筛选命中
        mockMvc.perform(post("/api/omp/pda/devices/" + deviceId + "/disable")
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(false));
        mockMvc.perform(post("/api/wms/pda/devices/heartbeat").header("X-Tenant-Id", tid)
                        .header("X-Pda-Device-Id", deviceId)
                        .header("X-Pda-Device-Credential", credential)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"appVersion\":\"1.0.0\",\"batteryPercent\":50,\"pendingSyncCount\":0}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/omp/pda/devices").header("X-Tenant-Id", tid)
                        .param("enabled", "false"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1));
        mockMvc.perform(get("/api/omp/pda/devices").header("X-Tenant-Id", tid)
                        .param("enabled", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));

        // 他租户停用本设备：404 不泄露
        long otherTid = tenantService.createTenant("T-PDADEV-X" + n, "他租户" + n, "5PAE").getId();
        mockMvc.perform(post("/api/omp/pda/devices/" + deviceId + "/enable")
                        .header("X-Tenant-Id", otherTid))
                .andExpect(status().isNotFound());

        // 启用 → 心跳恢复
        mockMvc.perform(post("/api/omp/pda/devices/" + deviceId + "/enable")
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(true));
        mockMvc.perform(post("/api/wms/pda/devices/heartbeat").header("X-Tenant-Id", tid)
                        .header("X-Pda-Device-Id", deviceId)
                        .header("X-Pda-Device-Credential", credential)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"appVersion\":\"1.0.0\",\"batteryPercent\":49,\"pendingSyncCount\":0}"))
                .andExpect(status().isOk());
    }
}
