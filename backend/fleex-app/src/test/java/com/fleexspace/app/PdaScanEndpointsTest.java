package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.masterdata.service.PdaDeviceService;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.service.WarehouseService;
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

/**
 * PDA 扫码面一期（Justin 2026-12-20 批准开发，设计 开发文档/PDA联动设计-20261220.md §5.2）：
 * 设备注册/心跳、条码解析、动作统一提交幂等、离线批量补传、任务队列。
 * 设备凭证双因子：无凭证/错凭证 403；同 clientActionId 重发回原回执 duplicate=true 不重复落动作。
 */
@AutoConfigureMockMvc
class PdaScanEndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired WarehouseService warehouseService;
    @Autowired PdaDeviceService pdaDeviceService;

    private record Fixture(long tenantId, long warehouseId, long deviceId, String credential) {}

    private Fixture registerDevice() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-PDA-" + n, "PDA租户" + n, "5PAE").getId();
        Warehouse w = warehouseService.createWarehouse(tid, "PDAWH" + n, "PDA仓", "USD",
                "America/Los_Angeles", null, "op");
        String bindToken = pdaDeviceService.issueBindToken(tid, w.getId(), "op");
        String body = mockMvc.perform(post("/api/wms/pda/devices/register")
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bindToken\":\"" + bindToken + "\",\"deviceSerial\":\"SN-" + n
                                + "\",\"vendor\":\"UROVO\",\"model\":\"DT50\",\"appVersion\":\"1.0.0\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode data = MAPPER.readTree(body).path("data");
        return new Fixture(tid, w.getId(), data.path("deviceId").asLong(),
                data.path("deviceCredential").asText());
    }

    @Test
    void registerHeartbeatResolveAndCredentialGuard() throws Exception {
        Fixture f = registerDevice();

        // 心跳：带设备凭证通过
        mockMvc.perform(post("/api/wms/pda/devices/heartbeat")
                        .header("X-Tenant-Id", f.tenantId())
                        .header("X-Pda-Device-Id", f.deviceId())
                        .header("X-Pda-Device-Credential", f.credential())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"appVersion\":\"1.0.0\",\"batteryPercent\":88,\"pendingSyncCount\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.forceUpgrade").value(false));

        // 无设备凭证：403
        mockMvc.perform(post("/api/wms/pda/scan/resolve")
                        .header("X-Tenant-Id", f.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"warehouseId\":" + f.warehouseId() + ",\"barcode\":\"UNKNOWN-1\"}"))
                .andExpect(status().isForbidden());

        // 未知码解析：UNKNOWN + 明示 hint，不报错
        mockMvc.perform(post("/api/wms/pda/scan/resolve")
                        .header("X-Tenant-Id", f.tenantId())
                        .header("X-Pda-Device-Id", f.deviceId())
                        .header("X-Pda-Device-Credential", f.credential())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"warehouseId\":" + f.warehouseId()
                                + ",\"barcode\":\"UNKNOWN-1\",\"context\":\"RECEIVING\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.codeType").value("UNKNOWN"))
                .andExpect(jsonPath("$.data.found").value(false));

        // 绑定令牌一次性：复用已消费令牌注册回 400
        String bindToken = pdaDeviceService.issueBindToken(f.tenantId(), f.warehouseId(), "op");
        String reg = "{\"bindToken\":\"" + bindToken + "\",\"deviceSerial\":\"SN-2ND\",\"vendor\":\"PHONE\","
                + "\"model\":\"Pixel\",\"appVersion\":\"1.0.0\"}";
        mockMvc.perform(post("/api/wms/pda/devices/register").header("X-Tenant-Id", f.tenantId())
                        .contentType(MediaType.APPLICATION_JSON).content(reg))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/wms/pda/devices/register").header("X-Tenant-Id", f.tenantId())
                        .contentType(MediaType.APPLICATION_JSON).content(reg))
                .andExpect(status().isBadRequest());
    }

    @Test
    void actionIdempotencyAndBatchSyncAndTasks() throws Exception {
        Fixture f = registerDevice();
        String action = "{\"clientActionId\":\"act-1\",\"action\":\"ARRIVAL_SCAN\",\"barcode\":\"NOPE-TRACK-1\"}";

        // 到仓扫描未匹配：NEEDS_CONFIRM 明示可建认领（不静默）
        mockMvc.perform(post("/api/wms/pda/scan/actions")
                        .header("X-Tenant-Id", f.tenantId())
                        .header("X-Pda-Device-Id", f.deviceId())
                        .header("X-Pda-Device-Credential", f.credential())
                        .contentType(MediaType.APPLICATION_JSON).content(action))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.result").value("NEEDS_CONFIRM"))
                .andExpect(jsonPath("$.data.duplicate").value(false));

        // 同 clientActionId 重发：回原回执 duplicate=true
        mockMvc.perform(post("/api/wms/pda/scan/actions")
                        .header("X-Tenant-Id", f.tenantId())
                        .header("X-Pda-Device-Id", f.deviceId())
                        .header("X-Pda-Device-Credential", f.credential())
                        .contentType(MediaType.APPLICATION_JSON).content(action))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.duplicate").value(true));

        // 离线批量补传：逐条回执同序，含一条重复
        mockMvc.perform(post("/api/wms/pda/sync/batch")
                        .header("X-Tenant-Id", f.tenantId())
                        .header("X-Pda-Device-Id", f.deviceId())
                        .header("X-Pda-Device-Credential", f.credential())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"actions\":[" + action + ","
                                + "{\"clientActionId\":\"act-2\",\"action\":\"ARRIVAL_SCAN\",\"barcode\":\"NOPE-2\"}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.receipts[0].duplicate").value(true))
                .andExpect(jsonPath("$.data.receipts[1].clientActionId").value("act-2"));

        // 任务队列：空仓回空列表
        mockMvc.perform(get("/api/wms/pda/tasks/next")
                        .header("X-Tenant-Id", f.tenantId())
                        .header("X-Pda-Device-Id", f.deviceId())
                        .header("X-Pda-Device-Credential", f.credential())
                        .param("warehouseId", String.valueOf(f.warehouseId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tasks").isArray());
    }
}
