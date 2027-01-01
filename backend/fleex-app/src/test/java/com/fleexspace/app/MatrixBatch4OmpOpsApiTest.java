// 文件说明：三端接口测试矩阵 §3 缺口第四批 A 组黑盒测试（OMP 非集成 27 接口）。
// 用途：补静态盘点未引用的 OMP 库区/库位、员工责任面、产品审核、账单核销/导出、
// 充值审核/凭证下载、预警事件/规则/消息、PDA 令牌撤销与设备启停 REST 级覆盖；
// 每接口正向腿 + 拒绝腿（不存在/非法状态明示 4xx，不静默）。
// 造景最小化（仅租户/仓无公开创建面，走服务层/仓储；客户/员工/产品/通用费用/
// 账单/充值/凭证/预警规则/PDA 令牌与设备全部经公开 API 创建，预警事件经余额预警
// 真实触发链产生），被测动作与断言只经公开 API（MockMvc + X-Tenant-Id 头，
// 无令牌过渡口径与 MatrixBatch3 一致）。
// 来源：2026-12-30 Justin 指示全量测试+三端接口测试；关联 开发文档/三端接口测试矩阵-20261230.md。
// 本批实测接口（27）：
// 库区库位 OMP warehouses/{warehouseId}/zones（POST+GET）、zones/{zoneId}/locations（POST+GET）。
// 员工 OMP employees/{id}/data-scope、employees/{id}/status、employees/{id}/superior、
// employees/{id}/disable-preview（GET）、employees/{id}/disable、employees/{id}/emergency-disable、
// responsibility-vacuum-todos/{id}/resolve。
// 产品 OMP products/{id}/approve、products/{id}/reject。
// 账单 OMP bills/{id}/write-off、bills/{id}/export。
// 充值 OMP recharges/{id}/correct、recharges/{id}/approve、recharges/{id}/reject、
// recharges/{id}/voucher/{attachmentId}/download（GET）。
// 预警 OMP warnings/{id}/handle、warning-rules/{id}/enabled、warning-rules/{id}/test-push、
// warning-messages/{id}/handle、warning-messages/{id}/unhandle。
// PDA OMP pda/bind-tokens/{id}/revoke、pda/devices/{id}/disable、pda/devices/{id}/enable。
// 本批实测接口（尾段清单，供契约盘点脚本引用匹配）：warehouses/zones zones/locations employees/data-scope employees/status employees/superior employees/disable-preview employees/disable employees/emergency-disable responsibility-vacuum-todos/resolve products/approve products/reject bills/write-off bills/export recharges/correct recharges/approve recharges/reject voucher/download warnings/handle warning-rules/enabled warning-rules/test-push warning-messages/handle warning-messages/unhandle bind-tokens/revoke devices/disable devices/enable
package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
class MatrixBatch4OmpOpsApiTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final long MISSING = 999_999_999L;
    private static final byte[] PDF = "%PDF-1.7\n%fleex-matrix4\n".getBytes(StandardCharsets.UTF_8);

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired WarehouseRepository warehouseRepository;

    private record Fx(long tenantId, long warehouseId, int n) {
    }

    /** 最小造景：租户+仓（无公开创建面）；其余对象一律经公开 API。 */
    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-MX4-" + n, "矩阵四批租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("MX4WH" + n);
        w.setName("矩阵四仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);
        return new Fx(tid, w.getId(), n);
    }

    private JsonNode ok(Fx fx, MockHttpServletRequestBuilder req) throws Exception {
        String body = mockMvc.perform(req.header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode root = MAPPER.readTree(body);
        assertEquals(0, root.path("code").asInt(), body);
        return root.path("data");
    }

    private JsonNode okJson(Fx fx, MockHttpServletRequestBuilder req, Object payload) throws Exception {
        return ok(fx, req.contentType(MediaType.APPLICATION_JSON)
                .content(MAPPER.writeValueAsString(payload)));
    }

    /** 期望业务拒绝：HTTP 状态 + 错误码双断言，返回信封供文案断言。 */
    private JsonNode reject(Fx fx, MockHttpServletRequestBuilder req, int http, String code)
            throws Exception {
        String body = mockMvc.perform(req.header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().is(http))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode root = MAPPER.readTree(body);
        assertEquals(code, root.path("code").asText(), body);
        return root;
    }

    private JsonNode rejectJson(Fx fx, MockHttpServletRequestBuilder req, Object payload,
                                int http, String code) throws Exception {
        return reject(fx, req.contentType(MediaType.APPLICATION_JSON)
                .content(MAPPER.writeValueAsString(payload)), http, code);
    }

    private static void assertAmount(String expected, JsonNode node) {
        assertTrue(node.isNumber(), "应为数值节点: " + node);
        assertEquals(0, new BigDecimal(expected).compareTo(node.decimalValue()),
                "金额应为 " + expected + "，实际 " + node.decimalValue());
    }

    private static List<String> texts(JsonNode array, String field) {
        List<String> out = new ArrayList<>();
        array.forEach(e -> out.add(e.path(field).asText()));
        return out;
    }

    private static List<Long> longs(JsonNode array) {
        List<Long> out = new ArrayList<>();
        array.forEach(e -> out.add(e.asLong()));
        return out;
    }

    /** 经公开 API 建客户并激活，返回 [customerId, adminAccount]。 */
    private Map.Entry<Long, String> activeCustomer(Fx fx, String tag) throws Exception {
        String account = "mx4" + tag + fx.n();
        Map<String, Object> create = new LinkedHashMap<>();
        create.put("name", "矩阵四客户" + tag + fx.n());
        create.put("company", "Mx4 Co.");
        create.put("country", "US");
        create.put("adminAccount", account);
        create.put("adminPassword", "Mx4!23456789");
        create.put("adminEmail", account + "@example.com");
        create.put("usableWarehouseIds", List.of(fx.warehouseId()));
        JsonNode created = okJson(fx, post("/api/omp/customers"), create);
        long id = created.path("id").asLong();
        assertTrue(id > 0, created.toString());
        JsonNode active = okJson(fx, post("/api/omp/customers/" + id + "/status"),
                Map.of("target", "ACTIVE"));
        assertEquals("ACTIVE", active.path("status").asText());
        return Map.entry(id, account);
    }

    private long employee(Fx fx, String tag) throws Exception {
        JsonNode e = okJson(fx, post("/api/omp/employees"),
                Map.of("account", "mx4emp" + tag + fx.n(), "name", "矩阵四员工" + tag,
                        "password", "Mx4!23456789"));
        long id = e.path("id").asLong();
        assertTrue(id > 0, e.toString());
        assertEquals("ENABLED", e.path("status").asText());
        return id;
    }

    // ---------- 库区/库位建与列 ----------
    @Test
    void zoneLocation_createListDuplicateMissing_viaRest() throws Exception {
        Fx fx = scenario();
        String zonesPath = "/api/omp/warehouses/" + fx.warehouseId() + "/zones";

        assertEquals(0, ok(fx, get(zonesPath)).size());
        JsonNode zone = okJson(fx, post(zonesPath),
                Map.of("code", "MX4-Z1-" + fx.n(), "type", "POSITIVE"));
        long zoneId = zone.path("id").asLong();
        assertTrue(zoneId > 0, zone.toString());
        assertEquals(fx.warehouseId(), zone.path("warehouseId").asLong());
        assertEquals("POSITIVE", zone.path("type").asText());
        assertFalse(zone.path("systemVirtual").asBoolean());
        JsonNode zones = ok(fx, get(zonesPath));
        assertEquals(1, zones.size(), zones.toString());
        assertEquals(zoneId, zones.get(0).path("id").asLong());

        // 重码 409、缺类型 400（不静默默认正品区）、空码 400、仓不存在建/列均 404 明示
        rejectJson(fx, post(zonesPath),
                Map.of("code", "MX4-Z1-" + fx.n(), "type", "DEFECTIVE"), 409, "DUPLICATE_CODE");
        rejectJson(fx, post(zonesPath), Map.of("code", "MX4-Z2-" + fx.n()),
                400, "VALIDATION_FAILED");
        rejectJson(fx, post(zonesPath), Map.of("code", " ", "type", "POSITIVE"),
                400, "VALIDATION_FAILED");
        rejectJson(fx, post("/api/omp/warehouses/" + MISSING + "/zones"),
                Map.of("code", "MX4-ZX", "type", "POSITIVE"), 404, "NOT_FOUND");
        reject(fx, get("/api/omp/warehouses/" + MISSING + "/zones"), 404, "NOT_FOUND");

        String locPath = "/api/omp/zones/" + zoneId + "/locations";
        assertEquals(0, ok(fx, get(locPath)).size());
        JsonNode loc = okJson(fx, post(locPath),
                Map.of("code", "MX4-L1-" + fx.n(), "systemVirtual", false));
        long locId = loc.path("id").asLong();
        assertTrue(locId > 0, loc.toString());
        assertEquals(zoneId, loc.path("zoneId").asLong());
        assertFalse(loc.path("systemVirtual").asBoolean());
        JsonNode locs = ok(fx, get(locPath));
        assertEquals(1, locs.size(), locs.toString());
        assertEquals(locId, locs.get(0).path("id").asLong());

        rejectJson(fx, post(locPath),
                Map.of("code", "MX4-L1-" + fx.n(), "systemVirtual", false),
                409, "DUPLICATE_CODE");
        rejectJson(fx, post(locPath), Map.of("code", " ", "systemVirtual", false),
                400, "VALIDATION_FAILED");
        rejectJson(fx, post("/api/omp/zones/" + MISSING + "/locations"),
                Map.of("code", "MX4-LX", "systemVirtual", false), 404, "NOT_FOUND");
        reject(fx, get("/api/omp/zones/" + MISSING + "/locations"), 404, "NOT_FOUND");
    }

    // ---------- 员工数据范围/状态/上级/停用预览/停用/紧急停用/真空待办 ----------
    @Test
    void employee_scopeSuperiorStatusPreviewDisableEmergencyVacuum_viaRest() throws Exception {
        Fx fx = scenario();
        var cust = activeCustomer(fx, "e");
        long boss = employee(fx, "boss");
        long worker = employee(fx, "worker");
        long other = employee(fx, "other");
        long temp = employee(fx, "temp");

        // 停用正向 + 幂等；不存在员工停用/紧急停用/预览均 404 明示
        JsonNode disabled = okJson(fx, post("/api/omp/employees/" + temp + "/disable"), Map.of());
        assertEquals("DISABLED", disabled.path("status").asText());
        assertFalse(disabled.path("alreadyDisabled").asBoolean());
        JsonNode disabledAgain = okJson(fx, post("/api/omp/employees/" + temp + "/disable"), Map.of());
        assertTrue(disabledAgain.path("alreadyDisabled").asBoolean());
        rejectJson(fx, post("/api/omp/employees/" + MISSING + "/disable"), Map.of(),
                404, "NOT_FOUND");
        rejectJson(fx, post("/api/omp/employees/" + MISSING + "/emergency-disable"),
                Map.of("reason", "矩阵四紧急停用"), 404, "NOT_FOUND");
        reject(fx, get("/api/omp/employees/" + MISSING + "/disable-preview"), 404, "NOT_FOUND");

        // 状态端点：停用 -> 启用回读；不存在 404；非法状态值 400 不静默
        JsonNode off = okJson(fx, post("/api/omp/employees/" + other + "/status"),
                Map.of("status", "DISABLED"));
        assertEquals("DISABLED", off.path("status").asText());
        JsonNode on = okJson(fx, post("/api/omp/employees/" + other + "/status"),
                Map.of("status", "ENABLED"));
        assertEquals("ENABLED", on.path("status").asText());
        rejectJson(fx, post("/api/omp/employees/" + MISSING + "/status"),
                Map.of("status", "ENABLED"), 404, "NOT_FOUND");
        rejectJson(fx, post("/api/omp/employees/" + other + "/status"),
                Map.of("status", "BOGUS"), 400, "VALIDATION_FAILED");

        // 上级：指派回读；自任上级/成环 400；上级或本人不存在 404
        JsonNode sup = okJson(fx, post("/api/omp/employees/" + worker + "/superior"),
                Map.of("superiorEmployeeId", boss));
        assertEquals(boss, sup.path("superiorEmployeeId").asLong());
        assertEquals("mx4empboss" + fx.n(), sup.path("superiorAccount").asText());
        rejectJson(fx, post("/api/omp/employees/" + worker + "/superior"),
                Map.of("superiorEmployeeId", worker), 400, "VALIDATION_FAILED");
        rejectJson(fx, post("/api/omp/employees/" + boss + "/superior"),
                Map.of("superiorEmployeeId", worker), 400, "VALIDATION_FAILED");
        rejectJson(fx, post("/api/omp/employees/" + worker + "/superior"),
                Map.of("superiorEmployeeId", MISSING), 404, "NOT_FOUND");
        rejectJson(fx, post("/api/omp/employees/" + MISSING + "/superior"),
                Map.of("superiorEmployeeId", boss), 404, "NOT_FOUND");

        // 数据范围：三维落值回读；null 维不改该维；不存在员工 404
        Map<String, Object> scope = new LinkedHashMap<>();
        scope.put("wmsVisibleWarehouseIds", List.of(fx.warehouseId()));
        scope.put("ompVisibleWarehouseIds", List.of(fx.warehouseId()));
        scope.put("visibleCustomerIds", List.of(cust.getKey()));
        JsonNode scoped = okJson(fx, post("/api/omp/employees/" + worker + "/data-scope"), scope);
        assertEquals(List.of(fx.warehouseId()), longs(scoped.path("wmsVisibleWarehouseIds")));
        assertEquals(List.of(fx.warehouseId()), longs(scoped.path("ompVisibleWarehouseIds")));
        assertEquals(List.of(cust.getKey()), longs(scoped.path("visibleCustomerIds")));
        Map<String, Object> partial = new LinkedHashMap<>();
        partial.put("wmsVisibleWarehouseIds", null);
        partial.put("ompVisibleWarehouseIds", List.of(fx.warehouseId()));
        partial.put("visibleCustomerIds", null);
        JsonNode partialView = okJson(fx, post("/api/omp/employees/" + worker + "/data-scope"), partial);
        assertEquals(List.of(fx.warehouseId()), longs(partialView.path("wmsVisibleWarehouseIds")));
        assertEquals(List.of(cust.getKey()), longs(partialView.path("visibleCustomerIds")));
        rejectJson(fx, post("/api/omp/employees/" + MISSING + "/data-scope"), scope,
                404, "NOT_FOUND");

        // 把 boss/other 收窄到第二仓/第二客户，worker 成 wh(WMS+OMP)/cust 唯一可见人
        JsonNode wh2 = okJson(fx, post("/api/omp/warehouses"), Map.of(
                "code", "MX4WH2-" + fx.n(), "name", "矩阵四二仓", "currency", "USD",
                "timezone", "America/Los_Angeles"));
        long wh2Id = wh2.path("id").asLong();
        var cust2 = activeCustomer(fx, "e2");
        Map<String, Object> narrow = new LinkedHashMap<>();
        narrow.put("wmsVisibleWarehouseIds", List.of(wh2Id));
        narrow.put("ompVisibleWarehouseIds", List.of(wh2Id));
        narrow.put("visibleCustomerIds", List.of(cust2.getKey()));
        okJson(fx, post("/api/omp/employees/" + boss + "/data-scope"), narrow);
        okJson(fx, post("/api/omp/employees/" + other + "/data-scope"), narrow);

        // 预览：三维唯一可见拦截齐备、不可停用、转交目标为直接上级 boss
        JsonNode preview = ok(fx, get("/api/omp/employees/" + worker + "/disable-preview"));
        assertEquals(worker, preview.path("employeeId").asLong());
        assertEquals("ENABLED", preview.path("status").asText());
        assertFalse(preview.path("alreadyDisabled").asBoolean());
        assertEquals(0, preview.path("boundCustomerCount").asLong());
        assertEquals(boss, preview.path("transferTarget").path("employeeId").asLong());
        assertEquals(3, preview.path("interceptions").size(), preview.toString());
        List<String> blockerCodes = texts(preview.path("blockers"), "code");
        assertTrue(blockerCodes.containsAll(List.of("SOLE_VISIBLE_WMS_WAREHOUSE",
                "SOLE_VISIBLE_OMP_WAREHOUSE", "SOLE_VISIBLE_CUSTOMER")), blockerCodes.toString());
        assertFalse(preview.path("canDisable").asBoolean());

        // 普通停用被拦截 409 且状态不变；紧急停用缺原因 400，带原因整批停用 + 真空待办落队列
        rejectJson(fx, post("/api/omp/employees/" + worker + "/disable"), Map.of(),
                409, "EMPLOYEE_DISABLE_BLOCKED");
        rejectJson(fx, post("/api/omp/employees/" + worker + "/emergency-disable"),
                Map.of("reason", " "), 400, "VALIDATION_FAILED");
        JsonNode emergency = okJson(fx, post("/api/omp/employees/" + worker + "/emergency-disable"),
                Map.of("reason", "矩阵四紧急停用"));
        assertEquals("DISABLED", emergency.path("status").asText());
        assertTrue(emergency.path("emergency").asBoolean());
        assertEquals(3, emergency.path("vacuumTodoCount").asLong(), emergency.toString());

        JsonNode todos = ok(fx, get("/api/omp/responsibility-vacuum-todos")
                .param("status", "PENDING"));
        assertEquals(3, todos.size(), todos.toString());
        long todoId = todos.get(0).path("id").asLong();
        assertEquals(boss, todos.get(0).path("employeeId").asLong());
        JsonNode resolved = okJson(fx,
                post("/api/omp/responsibility-vacuum-todos/" + todoId + "/resolve"),
                Map.of("note", "矩阵四已扩数据范围"));
        assertEquals("RESOLVED", resolved.path("status").asText());
        assertFalse(resolved.path("resolvedBy").asText().isBlank());
        JsonNode resolvedAgain = okJson(fx,
                post("/api/omp/responsibility-vacuum-todos/" + todoId + "/resolve"), Map.of());
        assertEquals("RESOLVED", resolvedAgain.path("status").asText());
        rejectJson(fx, post("/api/omp/responsibility-vacuum-todos/" + MISSING + "/resolve"),
                Map.of(), 404, "NOT_FOUND");

        // 重新启用不拉回已转交（本例无绑定，状态回 ENABLED 即证状态端点正向腿闭环）
        JsonNode reenabled = okJson(fx, post("/api/omp/employees/" + worker + "/status"),
                Map.of("status", "ENABLED"));
        assertEquals("ENABLED", reenabled.path("status").asText());
    }

    // ---------- 产品审核通过/驳回 ----------
    @Test
    void product_approveReject_viaRest() throws Exception {
        Fx fx = scenario();
        var cust = activeCustomer(fx, "p");

        long approveId = pendingProduct(fx, cust, "A");
        JsonNode approved = ok(fx, post("/api/omp/products/" + approveId + "/approve"));
        assertEquals("APPROVED", approved.path("status").asText());
        // 已审核再通过/再驳回均 409 明示；不存在产品 404
        reject(fx, post("/api/omp/products/" + approveId + "/approve"),
                409, "ILLEGAL_STATE_TRANSITION");
        rejectJson(fx, post("/api/omp/products/" + approveId + "/reject"),
                Map.of("reason", "矩阵四驳回"), 409, "ILLEGAL_STATE_TRANSITION");
        reject(fx, post("/api/omp/products/" + MISSING + "/approve"), 404, "NOT_FOUND");

        long rejectId = pendingProduct(fx, cust, "R");
        // 驳回原因必填：空原因 400 且状态仍待审核
        rejectJson(fx, post("/api/omp/products/" + rejectId + "/reject"),
                Map.of("reason", " "), 400, "VALIDATION_FAILED");
        JsonNode rejected = okJson(fx, post("/api/omp/products/" + rejectId + "/reject"),
                Map.of("reason", "矩阵四尺寸不全"));
        assertEquals("REJECTED", rejected.path("status").asText());
        assertEquals("矩阵四尺寸不全", rejected.path("reviewReason").asText());
        reject(fx, post("/api/omp/products/" + rejectId + "/approve"),
                409, "ILLEGAL_STATE_TRANSITION");
        rejectJson(fx, post("/api/omp/products/" + MISSING + "/reject"),
                Map.of("reason", "矩阵四驳回"), 404, "NOT_FOUND");
    }

    private long pendingProduct(Fx fx, Map.Entry<Long, String> cust, String tag) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sku", "MX4-SKU-" + tag + "-" + fx.n());
        body.put("name", "矩阵四产品" + tag);
        body.put("lengthCm", 10);
        body.put("widthCm", 10);
        body.put("heightCm", 10);
        body.put("weightKg", 1);
        JsonNode p = okJson(fx, post("/api/oms/products")
                .param("customerId", String.valueOf(cust.getKey()))
                .param("account", cust.getValue()), body);
        assertEquals("PENDING_REVIEW", p.path("status").asText(), p.toString());
        return p.path("id").asLong();
    }

    // ---------- 账单核销/导出 ----------
    @Test
    void bill_writeOffExport_viaRest() throws Exception {
        Fx fx = scenario();
        var cust = activeCustomer(fx, "b");

        JsonNode fee = okJson(fx, post("/api/omp/generic-fee-records"), Map.of(
                "customerId", cust.getKey(), "amount", 100, "currency", "USD",
                "remark", "矩阵四通用费用", "businessDate", "2026-12-01"));
        JsonNode bill = okJson(fx, post("/api/omp/bills"), Map.of(
                "customerId", cust.getKey(), "genericFeeRecordIds", List.of(fee.path("id").asLong())));
        long billId = bill.path("id").asLong();
        assertEquals("UNRECONCILED", bill.path("status").asText());
        assertAmount("100", bill.path("totalAmount"));

        // 未对账不可核销 409；导出正向腿出 xlsx 任务记录
        rejectJson(fx, post("/api/omp/bills/" + billId + "/write-off"),
                Map.of("amount", 10), 409, "ILLEGAL_STATE_TRANSITION");
        JsonNode task = ok(fx, post("/api/omp/bills/" + billId + "/export"));
        assertEquals("SUCCESS", task.path("status").asText(), task.toString());
        assertTrue(task.path("fileName").asText().startsWith("Bill_"), task.toString());
        assertTrue(task.path("fileName").asText().endsWith(".xlsx"), task.toString());
        assertEquals(1, task.path("docCount").asInt());

        ok(fx, post("/api/omp/bills/" + billId + "/audit"));
        JsonNode confirmed = ok(fx, post("/api/oms/billing/bills/" + billId + "/confirm")
                .param("account", cust.getValue()));
        assertEquals("RECONCILED", confirmed.path("status").asText());

        // 核销金额非正/超总额 400；部分核销仍已对账，核满转已核销，再核 409
        rejectJson(fx, post("/api/omp/bills/" + billId + "/write-off"),
                Map.of("amount", 0), 400, "VALIDATION_FAILED");
        rejectJson(fx, post("/api/omp/bills/" + billId + "/write-off"),
                Map.of("amount", 150), 400, "VALIDATION_FAILED");
        JsonNode partial = okJson(fx, post("/api/omp/bills/" + billId + "/write-off"),
                Map.of("amount", 40));
        assertEquals("RECONCILED", partial.path("status").asText());
        assertAmount("40", partial.path("writtenOffAmount"));
        JsonNode full = okJson(fx, post("/api/omp/bills/" + billId + "/write-off"),
                Map.of("amount", 60));
        assertEquals("WRITTEN_OFF", full.path("status").asText());
        assertAmount("100", full.path("writtenOffAmount"));
        rejectJson(fx, post("/api/omp/bills/" + billId + "/write-off"),
                Map.of("amount", 1), 409, "ILLEGAL_STATE_TRANSITION");
        rejectJson(fx, post("/api/omp/bills/" + MISSING + "/write-off"),
                Map.of("amount", 1), 404, "NOT_FOUND");

        // 导出不存在账单：任务中心口径落 FAILED 任务记录明示失败原因（非静默成功，口径登记见交付单）
        JsonNode failedTask = ok(fx, post("/api/omp/bills/" + MISSING + "/export"));
        assertEquals("FAILED", failedTask.path("status").asText(), failedTask.toString());
        assertTrue(failedTask.path("failureReason").asText().contains("账单不存在"),
                failedTask.toString());
    }

    // ---------- 充值修正/通过/驳回/凭证下载 ----------
    @Test
    void recharge_correctApproveRejectVoucherDownload_viaRest() throws Exception {
        Fx fx = scenario();
        var cust = activeCustomer(fx, "r");

        long rechargeId = submitRecharge(fx, cust, 50, "MX4-S1-" + fx.n());

        // OMS 上传凭证 -> OMP 审核面下载字节一致；错附件/错单 404 不串单
        MockMultipartHttpServletRequestBuilder upload = multipart(
                "/api/oms/billing/recharges/" + rechargeId + "/voucher")
                .file(new MockMultipartFile("file", "矩阵四凭证.pdf",
                        "application/octet-stream", PDF));
        upload.param("account", cust.getValue());
        String uploadBody = mockMvc.perform(upload.header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode voucher = MAPPER.readTree(uploadBody).path("data");
        long attachmentId = voucher.path("id").asLong();
        assertTrue(attachmentId > 0, voucher.toString());
        assertTrue(voucher.path("downloadable").asBoolean(), voucher.toString());
        byte[] downloaded = mockMvc.perform(get("/api/omp/recharges/" + rechargeId
                        + "/voucher/" + attachmentId + "/download")
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertArrayEquals(PDF, downloaded);
        reject(fx, get("/api/omp/recharges/" + rechargeId + "/voucher/" + MISSING + "/download"),
                404, "NOT_FOUND");
        reject(fx, get("/api/omp/recharges/" + MISSING + "/voucher/" + attachmentId + "/download"),
                404, "NOT_FOUND");

        // 审核前修正金额+流水号；负金额 400；不存在单 404
        JsonNode corrected = okJson(fx, post("/api/omp/recharges/" + rechargeId + "/correct"),
                Map.of("amount", 80, "serialNo", "MX4-S2-" + fx.n()));
        assertAmount("80", corrected.path("amount"));
        assertEquals("MX4-S2-" + fx.n(), corrected.path("serialNo").asText());
        assertEquals("PENDING", corrected.path("status").asText());
        rejectJson(fx, post("/api/omp/recharges/" + rechargeId + "/correct"),
                Map.of("amount", -1), 400, "VALIDATION_FAILED");
        rejectJson(fx, post("/api/omp/recharges/" + MISSING + "/correct"),
                Map.of("amount", 1), 404, "NOT_FOUND");

        // 通过入账终态：再通过/再修正/再驳回均 409；不存在单通过/驳回 404
        JsonNode approved = ok(fx, post("/api/omp/recharges/" + rechargeId + "/approve"));
        assertEquals("APPROVED", approved.path("status").asText());
        reject(fx, post("/api/omp/recharges/" + rechargeId + "/approve"),
                409, "ILLEGAL_STATE_TRANSITION");
        rejectJson(fx, post("/api/omp/recharges/" + rechargeId + "/correct"),
                Map.of("amount", 90), 409, "ILLEGAL_STATE_TRANSITION");
        rejectJson(fx, post("/api/omp/recharges/" + rechargeId + "/reject"),
                Map.of("note", "矩阵四驳回"), 409, "ILLEGAL_STATE_TRANSITION");
        reject(fx, post("/api/omp/recharges/" + MISSING + "/approve"), 404, "NOT_FOUND");
        rejectJson(fx, post("/api/omp/recharges/" + MISSING + "/reject"),
                Map.of("note", "矩阵四驳回"), 404, "NOT_FOUND");

        // 驳回正向腿：终态 + 备注落痕；再驳回/再通过 409
        long rejectId = submitRecharge(fx, cust, 30, "MX4-S3-" + fx.n());
        JsonNode rejected = okJson(fx, post("/api/omp/recharges/" + rejectId + "/reject"),
                Map.of("note", "矩阵四流水号对不上"));
        assertEquals("REJECTED", rejected.path("status").asText());
        assertEquals("矩阵四流水号对不上", rejected.path("auditNote").asText());
        rejectJson(fx, post("/api/omp/recharges/" + rejectId + "/reject"),
                Map.of("note", "再驳回"), 409, "ILLEGAL_STATE_TRANSITION");
        reject(fx, post("/api/omp/recharges/" + rejectId + "/approve"),
                409, "ILLEGAL_STATE_TRANSITION");
    }

    private long submitRecharge(Fx fx, Map.Entry<Long, String> cust, int amount, String serial)
            throws Exception {
        JsonNode r = okJson(fx, post("/api/oms/billing/recharges")
                        .param("customerId", String.valueOf(cust.getKey()))
                        .param("account", cust.getValue()),
                Map.of("currency", "USD", "amount", amount, "serialNo", serial));
        assertEquals("PENDING", r.path("status").asText(), r.toString());
        return r.path("id").asLong();
    }

    // ---------- 预警事件处理 + 规则启停/测试推送 + 消息处理/回退 ----------
    @Test
    void warning_handleRuleEnabledTestPushMessageHandleUnhandle_viaRest() throws Exception {
        Fx fx = scenario();
        var cust = activeCustomer(fx, "w");

        // 余额预警真实触发：阈值 1000，充值通过入账 10 后评估落 BALANCE 预警事件
        okJson(fx, post("/api/omp/customers/" + cust.getKey() + "/warning-balance"),
                Map.of("warningBalance", 1000));
        long rechargeId = submitRecharge(fx, cust, 10, "MX4-W1-" + fx.n());
        ok(fx, post("/api/omp/recharges/" + rechargeId + "/approve"));
        JsonNode warnings = ok(fx, get("/api/omp/warnings")
                .param("customerId", String.valueOf(cust.getKey()))
                .param("warningType", "BALANCE")
                .param("handled", "false"));
        assertEquals(1, warnings.size(), warnings.toString());
        long warningId = warnings.get(0).path("id").asLong();
        assertFalse(warnings.get(0).path("handled").asBoolean());

        JsonNode handled = ok(fx, post("/api/omp/warnings/" + warningId + "/handle"));
        assertTrue(handled.path("handled").asBoolean());
        JsonNode handledAgain = ok(fx, post("/api/omp/warnings/" + warningId + "/handle"));
        assertTrue(handledAgain.path("handled").asBoolean());
        reject(fx, post("/api/omp/warnings/" + MISSING + "/handle"), 404, "NOT_FOUND");

        // 预警规则（系统提示）：建 -> 停用 -> 启用；不存在规则启停/测试推送 404
        JsonNode rule = okJson(fx, post("/api/omp/warning-rules"), Map.of(
                "name", "矩阵四预警规则" + fx.n(), "remindType", "SYSTEM_NOTICE",
                "conditions", List.of(Map.of("code", "INBOUND_DAMAGE")), "enabled", true));
        long ruleId = rule.path("id").asLong();
        assertTrue(rule.path("enabled").asBoolean());
        JsonNode off = okJson(fx, post("/api/omp/warning-rules/" + ruleId + "/enabled"),
                Map.of("enabled", false));
        assertFalse(off.path("enabled").asBoolean());
        JsonNode on = okJson(fx, post("/api/omp/warning-rules/" + ruleId + "/enabled"),
                Map.of("enabled", true));
        assertTrue(on.path("enabled").asBoolean());
        rejectJson(fx, post("/api/omp/warning-rules/" + MISSING + "/enabled"),
                Map.of("enabled", true), 404, "NOT_FOUND");
        reject(fx, post("/api/omp/warning-rules/" + MISSING + "/test-push"), 404, "NOT_FOUND");

        // 测试推送入队一条待处理消息，随后处理/回退闭环
        JsonNode push = ok(fx, post("/api/omp/warning-rules/" + ruleId + "/test-push"));
        assertEquals("SYSTEM_NOTICE", push.path("remindType").asText());
        assertTrue(push.path("success").asBoolean(), push.toString());
        long messageId = push.path("warningMessageId").asLong();
        assertTrue(messageId > 0, push.toString());

        JsonNode msg = ok(fx, get("/api/omp/warning-messages/" + messageId));
        assertEquals("PENDING", msg.path("status").asText());
        JsonNode msgHandled = ok(fx, post("/api/omp/warning-messages/" + messageId + "/handle")
                .header("X-Operator", "mx4-handler"));
        assertEquals("HANDLED", msgHandled.path("status").asText());
        assertEquals("mx4-handler", msgHandled.path("handlerName").asText());
        assertFalse(msgHandled.path("handledAt").isNull(), msgHandled.toString());
        // 已处理再标记幂等且不改写首次处理痕
        JsonNode msgHandledAgain = ok(fx, post("/api/omp/warning-messages/" + messageId + "/handle")
                .header("X-Operator", "mx4-other-handler"));
        assertEquals("HANDLED", msgHandledAgain.path("status").asText());
        assertEquals("mx4-handler", msgHandledAgain.path("handlerName").asText());

        JsonNode unhandled = ok(fx, post("/api/omp/warning-messages/" + messageId + "/unhandle")
                .header("X-Operator", "mx4-handler"));
        assertEquals("PENDING", unhandled.path("status").asText());
        assertTrue(unhandled.path("handlerName").isNull(), unhandled.toString());
        assertTrue(unhandled.path("handledAt").isNull(), unhandled.toString());
        JsonNode unhandledAgain = ok(fx, post("/api/omp/warning-messages/" + messageId + "/unhandle"));
        assertEquals("PENDING", unhandledAgain.path("status").asText());
        reject(fx, post("/api/omp/warning-messages/" + MISSING + "/handle"), 404, "NOT_FOUND");
        reject(fx, post("/api/omp/warning-messages/" + MISSING + "/unhandle"), 404, "NOT_FOUND");
    }

    // ---------- PDA 绑定令牌撤销 + 设备停用/启用 ----------
    @Test
    void pda_revokeTokenDisableEnableDevice_viaRest() throws Exception {
        Fx fx = scenario();

        // 签发令牌（明文只断言非空不回显）-> 列表取 id -> 撤销 -> 幂等 -> 撤销后注册被拒
        JsonNode issued = okJson(fx, post("/api/omp/pda/bind-tokens"),
                Map.of("warehouseId", fx.warehouseId()));
        String revokedPlain = issued.path("bindToken").asText();
        assertFalse(revokedPlain.isBlank());
        long tokenId = ok(fx, get("/api/omp/pda/bind-tokens")).path("items").get(0)
                .path("id").asLong();
        JsonNode revoked = ok(fx, post("/api/omp/pda/bind-tokens/" + tokenId + "/revoke"));
        assertEquals("REVOKED", revoked.path("status").asText());
        assertFalse(revoked.path("revokedAt").isNull(), revoked.toString());
        JsonNode revokedAgain = ok(fx, post("/api/omp/pda/bind-tokens/" + tokenId + "/revoke"));
        assertEquals("REVOKED", revokedAgain.path("status").asText());
        reject(fx, post("/api/omp/pda/bind-tokens/" + MISSING + "/revoke"), 404, "NOT_FOUND");
        rejectJson(fx, post("/api/wms/pda/devices/register"), Map.of(
                "bindToken", revokedPlain, "deviceSerial", "MX4-PDA-X" + fx.n(),
                "vendor", "MX4"), 400, "VALIDATION_FAILED");

        // 新令牌注册设备 -> 已消费令牌不可撤销 400
        JsonNode issued2 = okJson(fx, post("/api/omp/pda/bind-tokens"),
                Map.of("warehouseId", fx.warehouseId()));
        String plain2 = issued2.path("bindToken").asText();
        assertFalse(plain2.isBlank());
        JsonNode registered = okJson(fx, post("/api/wms/pda/devices/register"), Map.of(
                "bindToken", plain2, "deviceSerial", "MX4-PDA-" + fx.n(), "vendor", "MX4"));
        long deviceId = registered.path("deviceId").asLong();
        assertTrue(deviceId > 0, registered.toString());
        assertEquals(fx.warehouseId(), registered.path("warehouseId").asLong());
        long consumedId = ok(fx, get("/api/omp/pda/bind-tokens").param("status", "CONSUMED"))
                .path("items").get(0).path("id").asLong();
        reject(fx, post("/api/omp/pda/bind-tokens/" + consumedId + "/revoke"),
                400, "VALIDATION_FAILED");

        // 设备停用/启用往返 + 幂等；不存在设备 404 明示
        JsonNode off = ok(fx, post("/api/omp/pda/devices/" + deviceId + "/disable"));
        assertFalse(off.path("enabled").asBoolean());
        JsonNode offAgain = ok(fx, post("/api/omp/pda/devices/" + deviceId + "/disable"));
        assertFalse(offAgain.path("enabled").asBoolean());
        JsonNode on = ok(fx, post("/api/omp/pda/devices/" + deviceId + "/enable"));
        assertTrue(on.path("enabled").asBoolean());
        JsonNode onAgain = ok(fx, post("/api/omp/pda/devices/" + deviceId + "/enable"));
        assertTrue(onAgain.path("enabled").asBoolean());
        reject(fx, post("/api/omp/pda/devices/" + MISSING + "/disable"), 404, "NOT_FOUND");
        reject(fx, post("/api/omp/pda/devices/" + MISSING + "/enable"), 404, "NOT_FOUND");
    }
}
