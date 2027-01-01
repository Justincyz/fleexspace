// 文件说明：三端接口测试矩阵 §3 缺口第三批黑盒测试（OMP 客户管理 + 报价方案）。
// 用途：补静态盘点未引用的 OMP customers 与 pricing-plans 子资源接口 REST 级覆盖；
// 造景最小化（仅租户/仓无公开创建面，走服务层/仓储；客户/员工/方案/费用项/物流费
// 全部经公开 API 创建），被测动作与断言只经公开 API（MockMvc + X-Tenant-Id 头，
// 无令牌过渡口径与 MatrixBatch2 一致）。
// 来源：2026-12-30 Justin 指示全量测试+三端接口测试；关联 开发文档/三端接口测试矩阵-20261230.md。
// 本批实测接口（19）：
// 客户 OMP customers/{id}/status、customers/{id}/warning-balance、
// customers/{id}/credit-limits（GET+POST）、
// customers/{id}/oms-accounts/{account}/reset-password、
// customers/{id}/sso-login、customers/{id}/responsible-employee（GET+POST）。
// 方案 OMP pricing-plans/{id}/fee-items（GET+POST+DELETE）、
// pricing-plans/{id}/approve、pricing-plans/{id}/discard、
// pricing-plans/{id}/validity、pricing-plans/{id}/rent-tables（GET+POST）、
// pricing-plans/{id}/freights（GET+POST+DELETE）。
// 本批实测接口（尾段清单，供契约盘点脚本引用匹配）：customers/status customers/warning-balance customers/credit-limits oms-accounts/reset-password customers/sso-login customers/responsible-employee pricing-plans/fee-items pricing-plans/approve pricing-plans/discard pricing-plans/validity pricing-plans/rent-tables pricing-plans/freights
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
class MatrixBatch3OmpCustomerPricingApiTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired WarehouseRepository warehouseRepository;

    private record Fx(long tenantId, long warehouseId, int n) {
    }

    /** 最小造景：租户+仓（无公开创建面）；其余对象一律经公开 API。 */
    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-MX3-" + n, "矩阵三批租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("MX3WH" + n);
        w.setName("矩阵三仓" + n);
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

    /** 经公开 API 建客户并激活，返回 [customerId, adminAccount]。 */
    private Map.Entry<Long, String> activeCustomer(Fx fx, String tag) throws Exception {
        String account = "mx3" + tag + fx.n();
        Map<String, Object> create = new LinkedHashMap<>();
        create.put("name", "矩阵三客户" + tag + fx.n());
        create.put("company", "Mx3 Co.");
        create.put("country", "US");
        create.put("adminAccount", account);
        create.put("adminPassword", "Mx3!23456789");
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

    // ---------- 客户状态/预警余额/授信/责任员工/重置密码/SSO ----------
    @Test
    void customer_statusWarningCreditResponsibleResetSso_viaRest() throws Exception {
        Fx fx = scenario();
        var cust = activeCustomer(fx, "a");
        long id = cust.getKey();
        String admin = cust.getValue();

        // 非法流转 ACTIVE -> PENDING_ACTIVATION 明示 409，不静默
        rejectJson(fx, post("/api/omp/customers/" + id + "/status"),
                Map.of("target", "PENDING_ACTIVATION"), 409, "ILLEGAL_STATE_TRANSITION");

        // 预警余额：设值回读 -> 传 null 清除为未配置
        JsonNode warned = okJson(fx, post("/api/omp/customers/" + id + "/warning-balance"),
                Map.of("warningBalance", 250.5));
        assertAmount("250.5", warned.path("warningBalance"));
        JsonNode cleared = okJson(fx, post("/api/omp/customers/" + id + "/warning-balance"),
                Collections.singletonMap("warningBalance", null));
        assertTrue(cleared.path("warningBalance").isNull(), cleared.toString());

        // 授信：初始空 -> USD/EUR 两行 -> USD 覆盖不影响 EUR -> 负额度 DTO 拦截
        assertEquals(0, ok(fx, get("/api/omp/customers/" + id + "/credit-limits")).size());
        JsonNode usd = okJson(fx, post("/api/omp/customers/" + id + "/credit-limits"),
                Map.of("currency", "USD", "limitAmount", 5000, "expiryDate", "2027-06-30"));
        assertEquals("USD", usd.path("currency").asText());
        assertAmount("5000", usd.path("limitAmount"));
        assertEquals("2027-06-30", usd.path("expiryDate").asText());
        okJson(fx, post("/api/omp/customers/" + id + "/credit-limits"),
                Map.of("currency", "EUR", "limitAmount", 3000));
        okJson(fx, post("/api/omp/customers/" + id + "/credit-limits"),
                Map.of("currency", "USD", "limitAmount", 8000));
        JsonNode limits = ok(fx, get("/api/omp/customers/" + id + "/credit-limits"));
        assertEquals(2, limits.size(), limits.toString());
        for (JsonNode line : limits) {
            if ("USD".equals(line.path("currency").asText())) {
                assertAmount("8000", line.path("limitAmount"));
            } else {
                assertEquals("EUR", line.path("currency").asText());
                assertAmount("3000", line.path("limitAmount"));
            }
        }
        rejectJson(fx, post("/api/omp/customers/" + id + "/credit-limits"),
                Map.of("currency", "USD", "limitAmount", -1), 400, "VALIDATION_FAILED");
        // 客户不存在查授信 -> 404 明示
        reject(fx, get("/api/omp/customers/999999999/credit-limits"), 404, "NOT_FOUND");

        // 责任员工：未绑定读面 -> 建员工 -> 绑定 -> 回读一致
        JsonNode unbound = ok(fx, get("/api/omp/customers/" + id + "/responsible-employee"));
        assertEquals(id, unbound.path("customerId").asLong());
        assertTrue(unbound.path("employeeId").isNull(), unbound.toString());
        String empAccount = "mx3emp" + fx.n();
        JsonNode employee = okJson(fx, post("/api/omp/employees"),
                Map.of("account", empAccount, "name", "矩阵三责任员工",
                        "password", "Mx3!23456789"));
        long employeeId = employee.path("id").asLong();
        assertTrue(employeeId > 0, employee.toString());
        JsonNode bound = okJson(fx, post("/api/omp/customers/" + id + "/responsible-employee"),
                Map.of("employeeId", employeeId));
        assertEquals(employeeId, bound.path("employeeId").asLong());
        assertEquals(empAccount, bound.path("employeeAccount").asText());
        JsonNode reread = ok(fx, get("/api/omp/customers/" + id + "/responsible-employee"));
        assertEquals(employeeId, reread.path("employeeId").asLong());

        // SSO：可用客户签发双令牌（只断言非空，不回显令牌值）
        JsonNode sso = ok(fx, post("/api/omp/customers/" + id + "/sso-login"));
        assertEquals(admin, sso.path("account").asText());
        assertEquals("SUCCESS", sso.path("stage").asText());
        assertFalse(sso.path("sessionToken").asText().isBlank());
        assertFalse(sso.path("bearerToken").asText().isBlank());

        // OMP 代管重置管理员密码 -> 强制改密标记落位；跨客户路径重置 404 不串户
        okJson(fx, post("/api/omp/customers/" + id + "/oms-accounts/" + admin + "/reset-password"),
                Map.of("newPassword", "Mx3!NewPass123"));
        JsonNode accountView = ok(fx, get("/api/oms/accounts/" + admin).param("account", admin));
        assertTrue(accountView.path("mustChangePassword").asBoolean(), accountView.toString());
        var other = activeCustomer(fx, "b");
        rejectJson(fx, post("/api/omp/customers/" + other.getKey()
                        + "/oms-accounts/" + admin + "/reset-password"),
                Map.of("newPassword", "Mx3!NewPass123"), 404, "ACCOUNT_NOT_FOUND");

        // 停用 -> SSO 403 原文拦截 -> 重新启用恢复
        JsonNode disabled = okJson(fx, post("/api/omp/customers/" + id + "/status"),
                Map.of("target", "DISABLED"));
        assertEquals("DISABLED", disabled.path("status").asText());
        JsonNode ssoBlocked = reject(fx, post("/api/omp/customers/" + id + "/sso-login"),
                403, "ACCOUNT_DISABLED");
        assertEquals("账号已经被停用，请联系WMS管理员", ssoBlocked.path("message").asText());
        JsonNode reactivated = okJson(fx, post("/api/omp/customers/" + id + "/status"),
                Map.of("target", "ACTIVE"));
        assertEquals("ACTIVE", reactivated.path("status").asText());
    }

    // ---------- 方案费用项/物流费挂摘、审核、仓租表、有效期、废弃 ----------
    @Test
    void pricingPlan_feeFreightApproveRentValidityDiscard_viaRest() throws Exception {
        Fx fx = scenario();
        var cust = activeCustomer(fx, "p");

        Map<String, Object> planBody = new LinkedHashMap<>();
        planBody.put("code", "MX3-PLAN-" + fx.n());
        planBody.put("name", "矩阵三方案");
        planBody.put("type", "RECEIVABLE");
        planBody.put("customerId", cust.getKey());
        planBody.put("warehouseId", fx.warehouseId());
        planBody.put("currency", "USD");
        planBody.put("validFrom", "2026-01-01");
        planBody.put("validTo", "2026-12-31");
        JsonNode plan = okJson(fx, post("/api/omp/pricing-plans"), planBody);
        long planId = plan.path("id").asLong();
        assertEquals("DRAFT", plan.path("status").asText());

        // 费用项：空清单 -> 建项 -> 乘百分比未确认拦截明示换算 -> 确认挂载 -> 回读 -> 摘除 -> 再摘明示
        assertEquals(0, ok(fx, get("/api/omp/pricing-plans/" + planId + "/fee-items")).size());
        JsonNode feeItem = okJson(fx, post("/api/omp/fee-items"), Map.of(
                "name", "矩阵三操作费", "category", "OUTBOUND_OPERATION",
                "calcVariable", "QTY", "pricingMode", "PER_UNIT",
                "applicableChannels", List.of("ALL_CHANNELS"),
                "rules", List.of(Map.of("conditions", List.of(),
                        "tiers", List.of(Map.of("unitPrice", 2))))));
        long feeItemId = feeItem.path("id").asLong();
        Map<String, Object> attach = new LinkedHashMap<>();
        attach.put("feeItemId", feeItemId);
        attach.put("adjustmentType", "MULTIPLY");
        attach.put("adjustmentValue", 1.2);
        attach.put("adjustmentInput", "PERCENT");
        attach.put("confirmed", false);
        JsonNode confirmRequired = rejectJson(fx,
                post("/api/omp/pricing-plans/" + planId + "/fee-items"), attach,
                400, "CONFIRMATION_REQUIRED");
        assertTrue(confirmRequired.path("message").asText().contains("0.012"),
                confirmRequired.toString());
        attach.put("confirmed", true);
        JsonNode attached = okJson(fx, post("/api/omp/pricing-plans/" + planId + "/fee-items"), attach);
        assertEquals(feeItemId, attached.path("feeItemId").asLong());
        assertEquals(planId, attached.path("planId").asLong());
        JsonNode feeItems = ok(fx, get("/api/omp/pricing-plans/" + planId + "/fee-items"));
        assertEquals(1, feeItems.size());
        assertEquals(feeItemId, feeItems.get(0).path("feeItemId").asLong());
        JsonNode detached = ok(fx, delete(
                "/api/omp/pricing-plans/" + planId + "/fee-items/" + feeItemId));
        assertEquals(feeItemId, detached.path("feeItemId").asLong());
        assertEquals(0, ok(fx, get("/api/omp/pricing-plans/" + planId + "/fee-items")).size());
        reject(fx, delete("/api/omp/pricing-plans/" + planId + "/fee-items/" + feeItemId),
                400, "VALIDATION_FAILED");

        // 物流费：空清单 -> 建费 -> 挂载 -> 回读 -> 解绑 -> 再解绑明示
        assertEquals(0, ok(fx, get("/api/omp/pricing-plans/" + planId + "/freights")).size());
        JsonNode freight = okJson(fx, post("/api/omp/freight/freights"), Map.of(
                "name", "矩阵三物流费", "channelCode", "MX3CH" + fx.n(),
                "method", "BAND_TOTAL", "unitSystem", "KG", "divisor", 5000,
                "weightCarry", false));
        long freightId = freight.path("id").asLong();
        JsonNode freightAttached = okJson(fx,
                post("/api/omp/pricing-plans/" + planId + "/freights"),
                Map.of("freightId", freightId));
        assertEquals(freightId, freightAttached.path("freightId").asLong());
        assertEquals(planId, freightAttached.path("planId").asLong());
        JsonNode freights = ok(fx, get("/api/omp/pricing-plans/" + planId + "/freights"));
        assertEquals(1, freights.size());
        assertEquals(freightId, freights.get(0).path("freightId").asLong());
        JsonNode freightDetached = ok(fx, delete(
                "/api/omp/pricing-plans/" + planId + "/freights/" + freightId));
        assertEquals(freightId, freightDetached.path("freightId").asLong());
        assertEquals(0, ok(fx, get("/api/omp/pricing-plans/" + planId + "/freights")).size());
        reject(fx, delete("/api/omp/pricing-plans/" + planId + "/freights/" + freightId),
                400, "VALIDATION_FAILED");

        // 审核：草稿 -> 已审核；重复审核 409 明示
        JsonNode approved = ok(fx, post("/api/omp/pricing-plans/" + planId + "/approve"));
        assertEquals("APPROVED", approved.path("status").asText());
        reject(fx, post("/api/omp/pricing-plans/" + planId + "/approve"),
                409, "ILLEGAL_STATE_TRANSITION");

        // 仓租表：未配置 404 -> 整表保存（全年费率无缺月报警）-> 回读一致
        reject(fx, get("/api/omp/pricing-plans/" + planId + "/rent-tables")
                .param("inventoryType", "PRODUCT"), 404, "NOT_FOUND");
        Map<String, Object> rates = new LinkedHashMap<>();
        for (int m = 1; m <= 12; m++) {
            rates.put(String.valueOf(m), 1.5);
        }
        Map<String, Object> tier = new LinkedHashMap<>();
        tier.put("fromAgeDays", 1);
        tier.put("toAgeDays", null);
        tier.put("monthlyRates", rates);
        JsonNode saved = okJson(fx, post("/api/omp/pricing-plans/" + planId + "/rent-tables"),
                Map.of("inventoryType", "PRODUCT", "minBillableVolumeCbm", 0.01,
                        "tiers", List.of(tier)));
        assertEquals("PRODUCT", saved.path("table").path("inventoryType").asText());
        assertEquals(0, saved.path("missingMonthWarnings").size(), saved.toString());
        JsonNode rentView = ok(fx, get("/api/omp/pricing-plans/" + planId + "/rent-tables")
                .param("inventoryType", "PRODUCT"));
        assertEquals(1, rentView.path("tiers").size());
        assertEquals(12, rentView.path("tiers").get(0).path("monthlyRates").size());
        assertAmount("1.5", rentView.path("tiers").get(0).path("monthlyRates").path("6"));

        // 有效期：缩短未确认拦截 -> 确认缩短落位；止早于起校验拦截
        rejectJson(fx, post("/api/omp/pricing-plans/" + planId + "/validity"),
                Map.of("validFrom", "2026-01-01", "validTo", "2026-06-30", "confirmed", false),
                400, "CONFIRMATION_REQUIRED");
        JsonNode shortened = okJson(fx, post("/api/omp/pricing-plans/" + planId + "/validity"),
                Map.of("validFrom", "2026-01-01", "validTo", "2026-06-30", "confirmed", true));
        assertEquals("2026-06-30", shortened.path("validTo").asText());
        rejectJson(fx, post("/api/omp/pricing-plans/" + planId + "/validity"),
                Map.of("validFrom", "2026-07-01", "validTo", "2026-06-30", "confirmed", true),
                400, "VALIDATION_FAILED");

        // 废弃：未确认拦截 -> 确认废弃终态 -> 重复废弃 409
        reject(fx, post("/api/omp/pricing-plans/" + planId + "/discard"),
                400, "CONFIRMATION_REQUIRED");
        JsonNode discarded = ok(fx, post("/api/omp/pricing-plans/" + planId + "/discard")
                .param("confirmed", "true"));
        assertEquals("DISCARDED", discarded.path("status").asText());
        reject(fx, post("/api/omp/pricing-plans/" + planId + "/discard")
                .param("confirmed", "true"), 409, "ILLEGAL_STATE_TRANSITION");
    }
}
