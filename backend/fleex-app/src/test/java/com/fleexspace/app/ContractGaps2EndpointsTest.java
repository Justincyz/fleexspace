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

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 剩余契约面补齐（frontend/README §104 登记，契约 OMP v1.0.54）：
 * ① 模板段表回读 GET /freight/templates/{id}/bands（此前模板只有段表导入、
 *    无回读，物流费段表面同形；归属不存在/他租户回 400 明示不空集冒充）；
 * ② 燃油费率段回读 GET /freight/fuel-rate-tables/{id}/rows 补不存在口径
 *    （此前费率表不存在/他租户回空列冒充无段）；
 * ③ 附加费按 id 回读 + 编辑 GET/POST /freight/surcharges/{id}（此前保存恒
 *    新建、real 编辑只能明示拒绝；编辑原地更新、freightId 不可迁挂、
 *    窗口/省州子行全量替换、calcFuel 前置校验 TC-WP08-025 不变）。
 * 造景与断言全走 REST。
 */
@AutoConfigureMockMvc
class ContractGaps2EndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;

    private long newTenant(String tag) {
        int n = SEQ.incrementAndGet();
        return tenantService.createTenant("T-CG2-" + tag + "-" + n, "剩余契约面租户" + n, "5PAE").getId();
    }

    private static JsonNode dataOf(ResultActions actions) throws Exception {
        String content = actions.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(content).path("data");
    }

    private static void assertAmount(String expected, JsonNode actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual.decimalValue()),
                "期望 " + expected + "，实际 " + actual);
    }

    private long createTemplate(long tid, String name) throws Exception {
        JsonNode data = dataOf(mockMvc.perform(post("/api/omp/freight/templates")
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name": "%s", "method": "BAND_TOTAL", "unitSystem": "KG",
                                 "divisor": 5000, "weightCarry": false}
                                """.formatted(name)))
                .andExpect(status().isOk()));
        return data.path("id").asLong();
    }

    private long createFreight(long tid, String name, String channelCode) throws Exception {
        JsonNode data = dataOf(mockMvc.perform(post("/api/omp/freight/freights")
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name": "%s", "channelCode": "%s", "method": "BAND_TOTAL",
                                 "unitSystem": "KG", "divisor": 5000, "weightCarry": false}
                                """.formatted(name, channelCode)))
                .andExpect(status().isOk()));
        return data.path("id").asLong();
    }

    @Test
    void templateBands_readbackGroupedByZone_andMissingOwnerExplicit() throws Exception {
        long tid = newTenant("bands");
        long templateId = createTemplate(tid, "CG2模板");

        // 无段模板回空聚合（模板存在、段为空 ≠ 不存在）
        JsonNode empty = dataOf(mockMvc.perform(get("/api/omp/freight/templates/{id}/bands", templateId)
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk()));
        assertEquals(0, empty.size());

        mockMvc.perform(post("/api/omp/freight/templates/{id}/bands/import", templateId)
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"targetUnit": "KG", "overwriteConfirmed": false, "rows": [
                                  {"rowNo": 1, "endWeight": 1, "unit": "KG",
                                   "priceByZone": {"Z2": 5, "Z3": 6}},
                                  {"rowNo": 2, "endWeight": 2, "unit": "KG",
                                   "priceByZone": {"Z2": 7, "Z3": 8}}
                                ]}
                                """))
                .andExpect(status().isOk());

        JsonNode bands = dataOf(mockMvc.perform(get("/api/omp/freight/templates/{id}/bands", templateId)
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk()));
        assertEquals(2, bands.path("Z2").size());
        assertEquals(2, bands.path("Z3").size());
        assertAmount("1", bands.path("Z2").get(0).path("endWeight"));
        assertAmount("5", bands.path("Z2").get(0).path("price"));
        assertAmount("8", bands.path("Z3").get(1).path("price"));
        assertEquals("TEMPLATE", bands.path("Z2").get(0).path("ownerType").asText());

        // 模板不存在 / 他租户回 400 明示，不以空聚合冒充；物流费段表面同口径
        mockMvc.perform(get("/api/omp/freight/templates/{id}/bands", 999999999L)
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("运费模板不存在")));
        long tid2 = newTenant("bands2");
        mockMvc.perform(get("/api/omp/freight/templates/{id}/bands", templateId)
                        .header("X-Tenant-Id", tid2))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/omp/freight/freights/{id}/bands", 999999999L)
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("物流费不存在")));
    }

    @Test
    void fuelRateRows_readbackSorted_andMissingTableExplicit() throws Exception {
        long tid = newTenant("fuel");
        JsonNode table = dataOf(mockMvc.perform(post("/api/omp/freight/fuel-rate-tables")
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sourceCode\": \"CG2FUEL\", \"name\": \"CG2燃油表\"}"))
                .andExpect(status().isOk()));
        long tableId = table.path("id").asLong();

        // 表存在无段回空列；追加两段（乱序追加）回读按 periodFrom 升序
        JsonNode empty = dataOf(mockMvc.perform(
                        get("/api/omp/freight/fuel-rate-tables/{id}/rows", tableId)
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk()));
        assertEquals(0, empty.size());
        mockMvc.perform(post("/api/omp/freight/fuel-rate-tables/{id}/rows", tableId)
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"periodFrom\": \"2026-02-01\", \"periodTo\": \"2026-02-28\","
                                + " \"ratePct\": 31.5}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/omp/freight/fuel-rate-tables/{id}/rows", tableId)
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"periodFrom\": \"2026-01-01\", \"periodTo\": \"2026-01-31\","
                                + " \"ratePct\": 29.25}"))
                .andExpect(status().isOk());
        JsonNode rows = dataOf(mockMvc.perform(
                        get("/api/omp/freight/fuel-rate-tables/{id}/rows", tableId)
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk()));
        assertEquals(2, rows.size());
        assertEquals("2026-01-01", rows.get(0).path("periodFrom").asText());
        assertAmount("29.25", rows.get(0).path("ratePct"));
        assertEquals("2026-02-01", rows.get(1).path("periodFrom").asText());

        // 费率表不存在 / 他租户回 400 明示，不以空列冒充无段
        mockMvc.perform(get("/api/omp/freight/fuel-rate-tables/{id}/rows", 999999999L)
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("燃油费率表不存在")));
        long tid2 = newTenant("fuel2");
        mockMvc.perform(get("/api/omp/freight/fuel-rate-tables/{id}/rows", tableId)
                        .header("X-Tenant-Id", tid2))
                .andExpect(status().isBadRequest());
    }

    @Test
    void surcharge_getByIdAndUpdateInPlace() throws Exception {
        long tid = newTenant("sur");
        long freightId = createFreight(tid, "CG2物流费", "CG2CH");
        long otherFreightId = createFreight(tid, "CG2异物流费", "CG2CH2");

        mockMvc.perform(post("/api/omp/freight/surcharges")
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"freightId": %d, "name": "偏远附加费", "category": "GENERAL",
                                 "calcType": "FIXED", "amount": 3.25, "sortOrder": 1,
                                 "windows": [{"fromDate": "2026-01-01", "toDate": "2026-12-31"}],
                                 "provinceRates": [{"province": "AK", "ratePct": 10}]}
                                """.formatted(freightId)))
                .andExpect(status().isOk());
        JsonNode views = dataOf(mockMvc.perform(
                        get("/api/omp/freight/freights/{id}/surcharges", freightId)
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk()));
        assertEquals(1, views.size());
        long surchargeId = views.get(0).path("surcharge").path("id").asLong();

        // 按 id 回读装配与按物流费回读一致
        JsonNode view = dataOf(mockMvc.perform(get("/api/omp/freight/surcharges/{id}", surchargeId)
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk()));
        assertEquals(surchargeId, view.path("surcharge").path("id").asLong());
        assertEquals("偏远附加费", view.path("surcharge").path("name").asText());
        assertEquals(1, view.path("windows").size());
        assertEquals("AK", view.path("provinceRates").get(0).path("province").asText());

        // 按 id 编辑：原地更新（同 id、清单仍一条）、子行全量替换
        mockMvc.perform(post("/api/omp/freight/surcharges/{id}", surchargeId)
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"freightId": %d, "name": "偏远附加费改", "category": "GENERAL",
                                 "calcType": "FIXED", "amount": 4.5, "sortOrder": 2,
                                 "windows": [{"fromDate": "2026-06-01", "toDate": "2026-06-30"}],
                                 "provinceRates": [{"province": "HI", "ratePct": 12},
                                                   {"province": "AK", "ratePct": 11}]}
                                """.formatted(freightId)))
                .andExpect(status().isOk());
        JsonNode after = dataOf(mockMvc.perform(
                        get("/api/omp/freight/freights/{id}/surcharges", freightId)
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk()));
        assertEquals(1, after.size(), "编辑不得新建附加费行");
        assertEquals(surchargeId, after.get(0).path("surcharge").path("id").asLong());
        assertEquals("偏远附加费改", after.get(0).path("surcharge").path("name").asText());
        assertAmount("4.5", after.get(0).path("surcharge").path("amount"));
        assertEquals(1, after.get(0).path("windows").size());
        assertEquals("2026-06-01", after.get(0).path("windows").get(0).path("fromDate").asText());
        assertEquals(2, after.get(0).path("provinceRates").size());

        // freightId 迁挂异物流费明示拒绝，原行不动
        mockMvc.perform(post("/api/omp/freight/surcharges/{id}", surchargeId)
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"freightId": %d, "name": "迁挂尝试", "calcType": "FIXED",
                                 "amount": 9, "windows": [], "provinceRates": []}
                                """.formatted(otherFreightId)))
                .andExpect(status().isBadRequest());
        JsonNode still = dataOf(mockMvc.perform(get("/api/omp/freight/surcharges/{id}", surchargeId)
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk()));
        assertEquals("偏远附加费改", still.path("surcharge").path("name").asText());

        // calcFuel 前置校验编辑面同样生效（TC-WP08-025）：无燃油规则时勾选拦截
        mockMvc.perform(post("/api/omp/freight/surcharges/{id}", surchargeId)
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"freightId": %d, "name": "偏远附加费改", "calcType": "FIXED",
                                 "amount": 4.5, "calcFuel": true, "windows": [], "provinceRates": []}
                                """.formatted(freightId)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("TC-WP08-025")));

        // 不存在 / 他租户回 400 明示（回读与编辑双面）
        mockMvc.perform(get("/api/omp/freight/surcharges/{id}", 999999999L)
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("附加费不存在")));
        long tid2 = newTenant("sur2");
        mockMvc.perform(get("/api/omp/freight/surcharges/{id}", surchargeId)
                        .header("X-Tenant-Id", tid2))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/omp/freight/surcharges/{id}", surchargeId)
                        .header("X-Tenant-Id", tid2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"freightId": %d, "name": "他租户改", "calcType": "FIXED",
                                 "amount": 1, "windows": [], "provinceRates": []}
                                """.formatted(freightId)))
                .andExpect(status().isBadRequest());
    }
}
