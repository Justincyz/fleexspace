package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * OMS 处置状态配置只读面·REST 级（契约 OMS v1.0.17）：
 * 前端 OMS 异常件只读页（frontend/README §36）登记限制——real 模式自定义处置状态
 * 名称 OMS 侧不可解析（配置端点此前仅 WMS 端），页面回落代码原文。本面包补 OMS
 * 只读面 GET /api/oms/disposition-states：
 * ① 回读字段集与 WMS 配置面同源一致——同租户经 WMS 面造自定义态（含两面各一）后，
 * 两端按 code 逐项比对客户可见子集（code/name/scope/actionType/enabled/sortOrder）
 * 且呈现顺序一致（sortOrder 升序、同序 id 升序，与 WMS 面同一服务出口）；
 * ② 最小披露——运营侧字段（billingAction 计费标识 / destinationRequired /
 * builtIn / targetPart / tenantId）不出 OMS 回读面；
 * ③ scope 筛选与 WMS 面同口径；停用态仍回读（enabled=false，名称解析不断链）；
 * ④ 只读面无写端点：集合路径写方法回 405（路径有 GET 映射、方法不支持）；
 * /{id} 单条路径在 OMS 面根本无映射，写方法回 404（与异常件面 /{id} 有 GET
 * 映射故回 405 的口径区别在此——本面连单条读路径都不设）。
 * 造景走 WMS 配置面 REST，断言只走 REST。
 */
@AutoConfigureMockMvc
class OmsDispositionStateFacesTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TenantService tenantService;

    private long newTenant() {
        int n = SEQ.incrementAndGet();
        return tenantService.createTenant("T-ODS-" + n, "处置只读面租户" + n, "5PAE").getId();
    }

    private JsonNode getJson(String path, long tenantId) throws Exception {
        String resp = mockMvc.perform(get(path).header("X-Tenant-Id", tenantId))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(resp).path("data");
    }

    private JsonNode postWmsState(long tenantId, String body) throws Exception {
        String resp = mockMvc.perform(post("/api/wms/disposition-states")
                        .header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(resp).path("data");
    }

    private static Map<String, JsonNode> byCode(JsonNode array) {
        Map<String, JsonNode> map = new LinkedHashMap<>();
        array.forEach(node -> map.put(node.path("code").asText(), node));
        return map;
    }

    private static List<String> codesOf(JsonNode array) {
        List<String> codes = new ArrayList<>();
        array.forEach(node -> codes.add(node.path("code").asText()));
        return codes;
    }

    // ---------------------------------------------------------- ① 同源一致 + 最小披露

    @Test
    void omsDispositionStates_sameSourceAsWmsFace_customerSubsetOnly() throws Exception {
        long tid = newTenant();

        // WMS 面首访懒种子（两面内置 7 态）后，OMS 面回读与之逐项同源
        JsonNode wmsSeeded = getJson("/api/wms/disposition-states", tid);
        assertEquals(7, wmsSeeded.size(), "WMS 面懒种子应为两面内置 7 态");
        JsonNode omsSeeded = getJson("/api/oms/disposition-states", tid);
        assertEquals(codesOf(wmsSeeded), codesOf(omsSeeded), "OMS 面呈现顺序与 WMS 面一致");

        // 经 WMS 面造两面各一自定义态（异常件面带计费标识与去向要求、退货面带计费标识）
        JsonNode excCustom = postWmsState(tid, """
                {"code":"ODSC_HOLD","name":"客户暂存观察","actionType":"RESTORE",
                 "targetPart":"DEFECTIVE","scope":"EXCEPTION_PARCEL","billingAction":"HOLD_QTY",
                 "destinationRequired":true,"sortOrder":77}
                """);
        postWmsState(tid, """
                {"code":"ODSC_REPAIR_PLUS","name":"返修加强","actionType":"RETURN_TO_MERCHANT",
                 "targetPart":"DEFECTIVE","scope":"RETURN_LINE","billingAction":"REPAIR_QTY",
                 "destinationRequired":true,"sortOrder":78}
                """);

        JsonNode wmsAll = getJson("/api/wms/disposition-states", tid);
        JsonNode omsAll = getJson("/api/oms/disposition-states", tid);
        assertEquals(9, wmsAll.size());
        assertEquals(9, omsAll.size());
        assertEquals(codesOf(wmsAll), codesOf(omsAll), "造态后两端顺序仍一致（sortOrder 升序）");

        Map<String, JsonNode> wmsByCode = byCode(wmsAll);
        for (JsonNode omsNode : omsAll) {
            String code = omsNode.path("code").asText();
            JsonNode wmsNode = wmsByCode.get(code);
            assertTrue(wmsNode != null, "OMS 回读 code 应在 WMS 面存在: " + code);
            // 客户可见子集逐项同源
            assertEquals(wmsNode.path("name").asText(), omsNode.path("name").asText(), code + " name");
            assertEquals(wmsNode.path("scope").asText(), omsNode.path("scope").asText(), code + " scope");
            assertEquals(wmsNode.path("actionType").asText(), omsNode.path("actionType").asText(),
                    code + " actionType（落点动作）");
            assertEquals(wmsNode.path("enabled").asBoolean(), omsNode.path("enabled").asBoolean(),
                    code + " enabled");
            assertEquals(wmsNode.path("sortOrder").asInt(), omsNode.path("sortOrder").asInt(),
                    code + " sortOrder");
            // 最小披露：运营侧字段不出客户面（WMS 面同一状态上这些字段非空/有值，对照成立）
            assertFalse(omsNode.has("billingAction"), code + " billingAction 不得出 OMS 面");
            assertFalse(omsNode.has("destinationRequired"), code + " destinationRequired 不得出 OMS 面");
            assertFalse(omsNode.has("builtIn"), code + " builtIn 不得出 OMS 面");
            assertFalse(omsNode.has("targetPart"), code + " targetPart 不得出 OMS 面");
            assertFalse(omsNode.has("tenantId"), code + " tenantId 不得出 OMS 面");
        }
        // 对照钉：自定义态在 WMS 面确带计费标识（最小披露的对照前提成立，非两面皆空）
        assertEquals("HOLD_QTY", wmsByCode.get("ODSC_HOLD").path("billingAction").asText());

        // scope 筛选与 WMS 面同口径：异常件面 5 态（4 内置 + 1 自定义）、退货面 4 态（3 内置 + 1 自定义）
        JsonNode omsExc = getJson("/api/oms/disposition-states?scope=EXCEPTION_PARCEL", tid);
        assertEquals(5, omsExc.size());
        omsExc.forEach(node -> assertEquals("EXCEPTION_PARCEL", node.path("scope").asText()));
        assertTrue(codesOf(omsExc).contains("ODSC_HOLD"));
        JsonNode omsRet = getJson("/api/oms/disposition-states?scope=RETURN_LINE", tid);
        assertEquals(4, omsRet.size());
        assertTrue(codesOf(omsRet).contains("ODSC_REPAIR_PLUS"));

        // 停用态仍回读：经 WMS 面停用自定义态后，OMS 面 enabled=false 且名称仍可解析
        long excId = excCustom.path("id").asLong();
        mockMvc.perform(put("/api/wms/disposition-states/" + excId)
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                .andExpect(status().isOk());
        JsonNode omsAfterDisable = getJson("/api/oms/disposition-states?scope=EXCEPTION_PARCEL", tid);
        JsonNode hold = byCode(omsAfterDisable).get("ODSC_HOLD");
        assertTrue(hold != null, "停用态仍应在 OMS 回读面（名称解析不断链）");
        assertFalse(hold.path("enabled").asBoolean());
        assertEquals("客户暂存观察", hold.path("name").asText());
    }

    // ---------------------------------------------------------- ② 只读面无写端点

    @Test
    void omsDispositionStates_readOnly_noWriteEndpoints() throws Exception {
        long tid = newTenant();

        // 集合路径：有 GET 映射、写方法不支持 → 405
        mockMvc.perform(post("/api/oms/disposition-states").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isMethodNotAllowed());
        mockMvc.perform(put("/api/oms/disposition-states").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isMethodNotAllowed());
        mockMvc.perform(delete("/api/oms/disposition-states").header("X-Tenant-Id", tid))
                .andExpect(status().isMethodNotAllowed());
        // 单条路径：OMS 面根本无映射（连单条读都不设）→ 404
        mockMvc.perform(get("/api/oms/disposition-states/1").header("X-Tenant-Id", tid))
                .andExpect(status().isNotFound());
        mockMvc.perform(put("/api/oms/disposition-states/1").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/oms/disposition-states/1").header("X-Tenant-Id", tid))
                .andExpect(status().isNotFound());
    }
}
