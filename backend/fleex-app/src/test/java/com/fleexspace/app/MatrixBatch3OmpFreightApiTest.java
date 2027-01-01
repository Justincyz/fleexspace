// 文件说明：三端接口测试矩阵 §3 缺口第三批黑盒测试（OMP freight 分区/模板/物流费/燃油表）。
// 用途：补静态盘点未引用的 OMP freight 13 个接口的 REST 级覆盖；造景最小化
// （仅租户经 TenantService，其余分区方案/模板/段表/物流费/附加费/燃油表全部
// 经公开 API 建立），被测动作与断言全部只经公开 API（MockMvc），不直连仓储、
// 不调服务层造数。同步状态按既定结构面口径断言（方式/除数/分区行数/段数，
// 纯段价漂移不触发未同步——backend §40.2 定案维持现状，非缺陷）。
// 来源：2026-12-30 Justin 指示全量测试+三端接口测试；关联 开发文档/三端接口测试矩阵-20261230.md §3。
// 本批实测接口（13）：
// GET  /api/omp/freight/zone-schemes/{id}/rows
// POST /api/omp/freight/templates/{id}/zone-params
// GET  /api/omp/freight/templates/{id}/zone-params
// GET  /api/omp/freight/templates/{id}/bands
// POST /api/omp/freight/freights/{id}/zone-params
// GET  /api/omp/freight/freights/{id}/zone-params
// GET  /api/omp/freight/freights/{id}/surcharges
// POST /api/omp/freight/freights/{id}/zone-rows
// GET  /api/omp/freight/freights/{id}/bands
// GET  /api/omp/freight/freights/{id}/sync-status
// POST /api/omp/freight/freights/{id}/sync-from-template
// POST /api/omp/freight/fuel-rate-tables/{id}/rows
// GET  /api/omp/freight/fuel-rate-tables/{id}/rows
// 本批实测接口（尾段清单，供契约盘点脚本引用匹配）：zone-schemes/rows templates/zone-params templates/bands freights/zone-params freights/surcharges freights/zone-rows freights/bands freights/sync-status freights/sync-from-template fuel-rate-tables/rows
package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
class MatrixBatch3OmpFreightApiTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final long MISSING = 999999999L;

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;

    /** 造景定位：分区方案/模板/物流费 id 均由公开 API 回执取得。 */
    private record Fx(long tenantId, long schemeId, long templateId, long freightId) {
    }

    private long newTenant() {
        int n = SEQ.incrementAndGet();
        return tenantService.createTenant("T-MX3-" + n, "矩阵三批租户" + n, "5PAE").getId();
    }

    private JsonNode ok(long tid, MockHttpServletRequestBuilder req) throws Exception {
        String body = mockMvc.perform(req.header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode root = MAPPER.readTree(body);
        assertEquals(0, root.path("code").asInt(), body);
        return root.path("data");
    }

    private JsonNode okJson(long tid, MockHttpServletRequestBuilder req, Object payload) throws Exception {
        return ok(tid, req.contentType(MediaType.APPLICATION_JSON)
                .content(MAPPER.writeValueAsString(payload)));
    }

    /** 期望 400 明示拒绝（不静默成功、不以空集冒充、不撞库 500），且文案含关键片段。 */
    private void bad(long tid, MockHttpServletRequestBuilder req, Object payload, String contains)
            throws Exception {
        MockHttpServletRequestBuilder full = payload == null ? req
                : req.contentType(MediaType.APPLICATION_JSON)
                        .content(MAPPER.writeValueAsString(payload));
        String body = mockMvc.perform(full.header("X-Tenant-Id", tid))
                .andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(body.contains(contains), "400 文案应含「" + contains + "」，实际：" + body);
    }

    private static void assertAmount(String expected, JsonNode node) {
        assertTrue(node.isNumber(), "应为数值节点: " + node);
        assertEquals(0, new BigDecimal(expected).compareTo(node.decimalValue()),
                "金额应为 " + expected + "，实际 " + node.decimalValue());
    }

    private static JsonNode byZone(JsonNode array, String zoneCode) {
        for (JsonNode e : array) {
            if (zoneCode.equals(e.path("zoneCode").asText())) {
                return e;
            }
        }
        throw new AssertionError("zone " + zoneCode + " not found in " + array);
    }

    /** 公开 API 造景：分区方案（Z2/Z3 两行）→ 模板 → 模板段表/分区参数 → 物流费快照。 */
    private Fx scenario() throws Exception {
        long tid = newTenant();
        JsonNode scheme = okJson(tid, post("/api/omp/freight/zone-schemes"), Map.of(
                "name", "矩阵三批分区", "country", "US",
                "rows", List.of(
                        Map.of("zoneCode", "Z2", "zipFrom", "90000", "zipTo", "94999"),
                        Map.of("zoneCode", "Z3", "zipFrom", "95000", "zipTo", "99999"))));
        long schemeId = scheme.path("scheme").path("id").asLong();
        JsonNode template = okJson(tid, post("/api/omp/freight/templates"), Map.of(
                "name", "矩阵三批模板", "method", "BAND_TOTAL", "unitSystem", "KG",
                "divisor", 5000, "weightCarry", false, "zoneSchemeId", schemeId));
        long templateId = template.path("id").asLong();
        okJson(tid, post("/api/omp/freight/templates/" + templateId + "/bands/import"), Map.of(
                "targetUnit", "KG", "overwriteConfirmed", false,
                "rows", List.of(
                        Map.of("rowNo", 1, "endWeight", 1, "unit", "KG",
                                "priceByZone", Map.of("Z2", 5, "Z3", 6)),
                        Map.of("rowNo", 2, "endWeight", 2, "unit", "KG",
                                "priceByZone", Map.of("Z2", 7, "Z3", 8)))));
        okJson(tid, post("/api/omp/freight/templates/" + templateId + "/zone-params"),
                Map.of("zoneCode", "Z2", "baseFee", 2, "unitPrice", 3.5, "minCharge", 5));
        JsonNode freight = okJson(tid, post("/api/omp/freight/freights/from-template"),
                Map.of("templateId", templateId, "name", "矩阵三批物流费", "channelCode", "MX3CH"));
        return new Fx(tid, schemeId, templateId, freight.path("id").asLong());
    }

    // ---------- 分区方案行回读：三匹配方式 + 空方案 ≠ 不存在 ----------
    @Test
    void zoneSchemeRows_threeMatchTypesAndMissingExplicit_viaRest() throws Exception {
        long tid = newTenant();
        Map<String, Object> range = new LinkedHashMap<>();
        range.put("zoneCode", "Z2");
        range.put("zipFrom", "90000");
        range.put("zipTo", "94999");
        range.put("matchType", "RANGE");
        Map<String, Object> prefix = new LinkedHashMap<>();
        prefix.put("zoneCode", "Z3");
        prefix.put("zipFrom", "95");
        prefix.put("matchType", "PREFIX");
        Map<String, Object> list = new LinkedHashMap<>();
        list.put("zoneCode", "Z4");
        list.put("matchType", "LIST");
        list.put("listValues", List.of("10001", "10002"));
        JsonNode saved = okJson(tid, post("/api/omp/freight/zone-schemes"), Map.of(
                "name", "矩阵三批三方式分区", "country", "US",
                "rows", List.of(range, prefix, list)));
        long schemeId = saved.path("scheme").path("id").asLong();
        assertEquals(0, saved.path("warnings").size(), saved.toString());

        JsonNode rows = ok(tid, get("/api/omp/freight/zone-schemes/" + schemeId + "/rows"));
        assertEquals(3, rows.size(), rows.toString());
        assertEquals("Z2", rows.get(0).path("zoneCode").asText());
        assertEquals("RANGE", rows.get(0).path("matchType").asText());
        assertEquals("90000", rows.get(0).path("zipFrom").asText());
        assertEquals("94999", rows.get(0).path("zipTo").asText());
        assertEquals(schemeId, rows.get(0).path("schemeId").asLong());
        assertEquals("Z3", rows.get(1).path("zoneCode").asText());
        assertEquals("PREFIX", rows.get(1).path("matchType").asText());
        assertEquals("95", rows.get(1).path("zipFrom").asText());
        assertTrue(rows.get(1).path("zipTo").isNull(), rows.get(1).toString());
        assertEquals("Z4", rows.get(2).path("zoneCode").asText());
        assertEquals("LIST", rows.get(2).path("matchType").asText());
        assertTrue(rows.get(2).path("matchValues").asText().contains("10001"), rows.get(2).toString());
        assertTrue(rows.get(2).path("matchValues").asText().contains("10002"), rows.get(2).toString());

        // 方案存在但无行 → 空列（与不存在严格区分）
        JsonNode emptyScheme = okJson(tid, post("/api/omp/freight/zone-schemes"),
                Map.of("name", "矩阵三批空分区", "country", "US", "rows", List.of()));
        long emptyId = emptyScheme.path("scheme").path("id").asLong();
        assertEquals(0, ok(tid, get("/api/omp/freight/zone-schemes/" + emptyId + "/rows")).size());

        // 方案不存在 / 他租户 → 400 明示，不以空列冒充无行（与段表/燃油行回读同口径）
        bad(tid, get("/api/omp/freight/zone-schemes/" + MISSING + "/rows"), null, "分区方案不存在");
        long otherTid = newTenant();
        bad(otherTid, get("/api/omp/freight/zone-schemes/" + schemeId + "/rows"), null, "分区方案不存在");
    }

    // ---------- 模板/物流费分区参数 upsert、段表回读、附加费装配、快照独立 ----------
    @Test
    void zoneParamsBandsSurcharges_templateAndFreightSnapshot_viaRest() throws Exception {
        Fx fx = scenario();
        long tid = fx.tenantId();

        // 模板分区参数：造景已存 Z2，再存 Z3 首续重 → 回读 2 行
        JsonNode savedParam = okJson(tid,
                post("/api/omp/freight/templates/" + fx.templateId() + "/zone-params"),
                Map.of("zoneCode", "Z3", "firstWeight", 1, "firstPrice", 4,
                        "continuedUnitPrice", 1.5));
        assertEquals("Z3", savedParam.path("zoneCode").asText());
        assertEquals("TEMPLATE", savedParam.path("ownerType").asText());
        JsonNode templateParams = ok(tid,
                get("/api/omp/freight/templates/" + fx.templateId() + "/zone-params"));
        assertEquals(2, templateParams.size(), templateParams.toString());
        assertAmount("3.5", byZone(templateParams, "Z2").path("unitPrice"));
        assertAmount("4", byZone(templateParams, "Z3").path("firstPrice"));
        assertAmount("1.5", byZone(templateParams, "Z3").path("continuedUnitPrice"));

        // 同分区重复保存 upsert 更新既有行，不产生重复行
        okJson(tid, post("/api/omp/freight/templates/" + fx.templateId() + "/zone-params"),
                Map.of("zoneCode", "Z2", "baseFee", 2, "unitPrice", 3.8, "minCharge", 5));
        templateParams = ok(tid,
                get("/api/omp/freight/templates/" + fx.templateId() + "/zone-params"));
        assertEquals(2, templateParams.size(), templateParams.toString());
        assertAmount("3.8", byZone(templateParams, "Z2").path("unitPrice"));

        // 守卫：负单价 / 空分区编码 / 模板不存在 / 他租户
        bad(tid, post("/api/omp/freight/templates/" + fx.templateId() + "/zone-params"),
                Map.of("zoneCode", "Z2", "unitPrice", -1), "单价");
        bad(tid, post("/api/omp/freight/templates/" + fx.templateId() + "/zone-params"),
                Map.of("unitPrice", 1), "分区编码不能为空");
        bad(tid, post("/api/omp/freight/templates/" + MISSING + "/zone-params"),
                Map.of("zoneCode", "Z2", "unitPrice", 1), "运费模板不存在");
        bad(tid, get("/api/omp/freight/templates/" + MISSING + "/zone-params"), null, "运费模板不存在");
        bad(newTenant(), get("/api/omp/freight/templates/" + fx.templateId() + "/zone-params"),
                null, "运费模板不存在");

        // 模板段表回读：按分区聚合、组内段末升序
        JsonNode templateBands = ok(tid,
                get("/api/omp/freight/templates/" + fx.templateId() + "/bands"));
        assertEquals(2, templateBands.path("Z2").size(), templateBands.toString());
        assertEquals(2, templateBands.path("Z3").size());
        assertAmount("5", templateBands.path("Z2").get(0).path("price"));
        assertAmount("7", templateBands.path("Z2").get(1).path("price"));
        assertAmount("8", templateBands.path("Z3").get(1).path("price"));
        assertEquals("TEMPLATE", templateBands.path("Z2").get(0).path("ownerType").asText());
        bad(tid, get("/api/omp/freight/templates/" + MISSING + "/bands"), null, "运费模板不存在");

        // 物流费快照：分区参数/段表随模板深拷贝（造景时 Z2 单价 3.5，模板后改 3.8 不传播）
        JsonNode freightParams = ok(tid,
                get("/api/omp/freight/freights/" + fx.freightId() + "/zone-params"));
        assertEquals(1, freightParams.size(), freightParams.toString());
        assertAmount("3.5", byZone(freightParams, "Z2").path("unitPrice"));
        JsonNode freightBands = ok(tid,
                get("/api/omp/freight/freights/" + fx.freightId() + "/bands"));
        assertEquals(2, freightBands.path("Z2").size(), freightBands.toString());
        assertAmount("5", freightBands.path("Z2").get(0).path("price"));
        assertEquals("FREIGHT", freightBands.path("Z2").get(0).path("ownerType").asText());
        bad(tid, get("/api/omp/freight/freights/" + MISSING + "/bands"), null, "物流费不存在");
        bad(tid, get("/api/omp/freight/freights/" + MISSING + "/zone-params"), null, "物流费不存在");

        // 物流费侧改参数 upsert 且不回写模板（快照独立）
        okJson(tid, post("/api/omp/freight/freights/" + fx.freightId() + "/zone-params"),
                Map.of("zoneCode", "Z2", "baseFee", 2, "unitPrice", 9.9, "minCharge", 5));
        freightParams = ok(tid, get("/api/omp/freight/freights/" + fx.freightId() + "/zone-params"));
        assertEquals(1, freightParams.size());
        assertAmount("9.9", byZone(freightParams, "Z2").path("unitPrice"));
        templateParams = ok(tid,
                get("/api/omp/freight/templates/" + fx.templateId() + "/zone-params"));
        assertAmount("3.8", byZone(templateParams, "Z2").path("unitPrice"));
        bad(tid, post("/api/omp/freight/freights/" + MISSING + "/zone-params"),
                Map.of("zoneCode", "Z2", "unitPrice", 1), "物流费不存在");

        // 附加费回读：无附加费空列 → 存两条（乱序 sortOrder）→ 按 sortOrder 升序装配回读
        assertEquals(0, ok(tid,
                get("/api/omp/freight/freights/" + fx.freightId() + "/surcharges")).size());
        okJson(tid, post("/api/omp/freight/surcharges"), Map.of(
                "freightId", fx.freightId(), "name", "矩阵三批后附加费", "category", "GENERAL",
                "calcType", "FIXED", "amount", 1.25, "sortOrder", 2));
        okJson(tid, post("/api/omp/freight/surcharges"), Map.of(
                "freightId", fx.freightId(), "name", "矩阵三批偏远附加费", "category", "GENERAL",
                "calcType", "FIXED", "amount", 3.25, "sortOrder", 1,
                "windows", List.of(Map.of("fromDate", "2026-01-01", "toDate", "2026-12-31")),
                "provinceRates", List.of(Map.of("province", "AK", "ratePct", 10))));
        JsonNode views = ok(tid, get("/api/omp/freight/freights/" + fx.freightId() + "/surcharges"));
        assertEquals(2, views.size(), views.toString());
        assertEquals("矩阵三批偏远附加费", views.get(0).path("surcharge").path("name").asText());
        assertAmount("3.25", views.get(0).path("surcharge").path("amount"));
        assertEquals(1, views.get(0).path("windows").size());
        assertEquals("2026-01-01", views.get(0).path("windows").get(0).path("fromDate").asText());
        assertEquals("AK", views.get(0).path("provinceRates").get(0).path("province").asText());
        assertEquals("矩阵三批后附加费", views.get(1).path("surcharge").path("name").asText());
        bad(tid, get("/api/omp/freight/freights/" + MISSING + "/surcharges"), null, "物流费不存在");
        bad(newTenant(), get("/api/omp/freight/freights/" + fx.freightId() + "/surcharges"),
                null, "物流费不存在");
    }

    // ---------- 物流费分区行替换 + 同步状态 + 一键同步（含无模板口径） ----------
    @Test
    void zoneRowsReplace_syncStatusAndSyncFromTemplate_viaRest() throws Exception {
        Fx fx = scenario();
        long tid = fx.tenantId();
        String freightBase = "/api/omp/freight/freights/" + fx.freightId();

        JsonNode status0 = ok(tid, get(freightBase + "/sync-status"));
        assertEquals("SYNCED", status0.path("status").asText(), status0.toString());

        // 非法替换整批拒绝且原分区行不动：空分区编码、邮编起止倒置（与分区方案保存同口径）
        bad(tid, post(freightBase + "/zone-rows"),
                List.of(Map.of("zipFrom", "90000", "zipTo", "94999")), "分区");
        bad(tid, post(freightBase + "/zone-rows"),
                List.of(Map.of("zoneCode", "Z2", "zipFrom", "94999", "zipTo", "90000")), "倒置");
        assertEquals("SYNCED", ok(tid, get(freightBase + "/sync-status")).path("status").asText(),
                "非法替换被拒后分区行快照不得被删改");

        // 合法整表替换为 1 行 → 回执物流费本体 + 受影响方案空列；行数与模板 2 行漂移 → 未同步
        JsonNode replaced = okJson(tid, post(freightBase + "/zone-rows"),
                List.of(Map.of("zoneCode", "Z2", "zipFrom", "90000", "zipTo", "99999")));
        assertEquals(fx.freightId(), replaced.path("freight").path("id").asLong());
        assertEquals(0, replaced.path("affectedPlanCodes").size(), replaced.toString());
        JsonNode drifted = ok(tid, get(freightBase + "/sync-status"));
        assertEquals("OUT_OF_SYNC", drifted.path("status").asText(), drifted.toString());
        assertTrue(drifted.path("summary").asText().contains("分区行"), drifted.toString());

        // 模板侧再改除数/段价/分区参数（快照不传播）→ 一键同步整体覆盖回模板当前内容
        okJson(tid, post("/api/omp/freight/templates"), Map.of(
                "templateId", fx.templateId(), "name", "矩阵三批模板", "method", "BAND_TOTAL",
                "unitSystem", "KG", "divisor", 6000, "weightCarry", false,
                "zoneSchemeId", fx.schemeId()));
        okJson(tid, post("/api/omp/freight/templates/" + fx.templateId() + "/bands/import"), Map.of(
                "targetUnit", "KG", "overwriteConfirmed", true,
                "rows", List.of(
                        Map.of("rowNo", 1, "endWeight", 1, "unit", "KG",
                                "priceByZone", Map.of("Z2", 11, "Z3", 12)),
                        Map.of("rowNo", 2, "endWeight", 2, "unit", "KG",
                                "priceByZone", Map.of("Z2", 13, "Z3", 14)))));
        okJson(tid, post("/api/omp/freight/templates/" + fx.templateId() + "/zone-params"),
                Map.of("zoneCode", "Z2", "baseFee", 2, "unitPrice", 4.4, "minCharge", 5));
        JsonNode beforeSync = ok(tid, get(freightBase + "/sync-status"));
        assertEquals("OUT_OF_SYNC", beforeSync.path("status").asText(), beforeSync.toString());
        assertTrue(beforeSync.path("summary").asText().contains("体积除数"), beforeSync.toString());

        JsonNode synced = ok(tid, post(freightBase + "/sync-from-template"));
        assertEquals(fx.freightId(), synced.path("freight").path("id").asLong());
        assertEquals(6000, synced.path("freight").path("divisor").asInt(), synced.toString());
        assertEquals("SYNCED", ok(tid, get(freightBase + "/sync-status")).path("status").asText());
        JsonNode bands = ok(tid, get(freightBase + "/bands"));
        assertAmount("11", bands.path("Z2").get(0).path("price"));
        assertAmount("14", bands.path("Z3").get(1).path("price"));
        JsonNode params = ok(tid, get(freightBase + "/zone-params"));
        assertAmount("4.4", byZone(params, "Z2").path("unitPrice"));

        // 守卫：物流费不存在 / 他租户
        bad(tid, post("/api/omp/freight/freights/" + MISSING + "/zone-rows"),
                List.of(Map.of("zoneCode", "Z2", "zipFrom", "90000", "zipTo", "94999")),
                "物流费不存在");
        bad(tid, get("/api/omp/freight/freights/" + MISSING + "/sync-status"), null, "物流费不存在");
        bad(tid, post("/api/omp/freight/freights/" + MISSING + "/sync-from-template"),
                null, "物流费不存在");
        bad(newTenant(), get(freightBase + "/sync-status"), null, "物流费不存在");

        // 直建物流费无来源模板：状态明示 NO_TEMPLATE，一键同步明示拒绝
        JsonNode direct = okJson(tid, post("/api/omp/freight/freights"), Map.of(
                "name", "矩阵三批直建物流费", "channelCode", "MX3DIR", "method", "BAND_TOTAL",
                "unitSystem", "KG", "divisor", 5000, "weightCarry", false));
        long directId = direct.path("id").asLong();
        JsonNode noTemplate = ok(tid,
                get("/api/omp/freight/freights/" + directId + "/sync-status"));
        assertEquals("NO_TEMPLATE", noTemplate.path("status").asText(), noTemplate.toString());
        bad(tid, post("/api/omp/freight/freights/" + directId + "/sync-from-template"),
                null, "无来源模板");
    }

    // ---------- 燃油费率行追加/回读：排序、开放区间、重叠与非法区间拦截 ----------
    @Test
    void fuelRateRows_appendReadbackSortedOverlapAndMissing_viaRest() throws Exception {
        long tid = newTenant();
        JsonNode table = okJson(tid, post("/api/omp/freight/fuel-rate-tables"),
                Map.of("sourceCode", "MX3FUEL", "name", "矩阵三批燃油表"));
        long tableId = table.path("id").asLong();
        String rowsPath = "/api/omp/freight/fuel-rate-tables/" + tableId + "/rows";

        // 表存在无行 → 空列（与不存在严格区分）
        assertEquals(0, ok(tid, get(rowsPath)).size());

        // 乱序追加两段 + 开放区间一段 → 回读按 periodFrom 升序，开放区间落哨兵截止日
        JsonNode feb = okJson(tid, post(rowsPath), Map.of(
                "periodFrom", "2026-02-01", "periodTo", "2026-02-28", "ratePct", 31.5));
        assertEquals(tableId, feb.path("tableId").asLong());
        assertAmount("31.5", feb.path("ratePct"));
        okJson(tid, post(rowsPath), Map.of(
                "periodFrom", "2026-01-01", "periodTo", "2026-01-31", "ratePct", 29.25));
        okJson(tid, post(rowsPath), Map.of("periodFrom", "2026-03-01", "ratePct", 33));
        JsonNode rows = ok(tid, get(rowsPath));
        assertEquals(3, rows.size(), rows.toString());
        assertEquals("2026-01-01", rows.get(0).path("periodFrom").asText());
        assertAmount("29.25", rows.get(0).path("ratePct"));
        assertEquals("2026-02-01", rows.get(1).path("periodFrom").asText());
        assertEquals("2026-03-01", rows.get(2).path("periodFrom").asText());
        assertEquals("9999-12-31", rows.get(2).path("periodTo").asText());

        // 守卫：区间重叠 / 负费率 / 起止倒置 / 费率省略（DTO）/ 表不存在 / 他租户
        bad(tid, post(rowsPath), Map.of(
                "periodFrom", "2026-02-15", "periodTo", "2026-02-20", "ratePct", 30), "重叠");
        bad(tid, post(rowsPath), Map.of(
                "periodFrom", "2025-12-01", "periodTo", "2025-12-31", "ratePct", -1), "费率");
        bad(tid, post(rowsPath), Map.of(
                "periodFrom", "2025-12-10", "periodTo", "2025-12-01", "ratePct", 30), "区间非法");
        bad(tid, post(rowsPath), Map.of("periodFrom", "2025-11-01"), "燃油费率不能为空");
        bad(tid, post("/api/omp/freight/fuel-rate-tables/" + MISSING + "/rows"), Map.of(
                "periodFrom", "2026-01-01", "ratePct", 30), "燃油费率表不存在");
        bad(tid, get("/api/omp/freight/fuel-rate-tables/" + MISSING + "/rows"),
                null, "燃油费率表不存在");
        bad(newTenant(), get(rowsPath), null, "燃油费率表不存在");
        // 被拒追加不落行
        assertEquals(3, ok(tid, get(rowsPath)).size());
    }
}
