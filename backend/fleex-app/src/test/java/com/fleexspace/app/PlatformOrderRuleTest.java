package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.integration.domain.IntegrationConnection;
import com.fleexspace.integration.domain.OrderPoolEntry;
import com.fleexspace.integration.repo.OrderPoolEntryRepository;
import com.fleexspace.integration.service.IntegrationConnectionService;
import com.fleexspace.integration.service.OrderPoolService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 平台订单规则引擎 TC-WP10-012（规格 §11.1.5）：规则 CRUD/优先级/批量启停删除、
 * 摄入首命中分仓分物流、延时生效与到期应用、自动审核触发放行链（校验不绕过）。
 * 造景走服务层，规则面与断言走 REST/仓储回读。
 */
@AutoConfigureMockMvc
class PlatformOrderRuleTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "rule-op";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired CustomerService customerService;
    @Autowired ProductRepository productRepository;
    @Autowired IntegrationConnectionService connectionService;
    @Autowired OrderPoolService poolService;
    @Autowired OrderPoolEntryRepository poolRepository;

    private record Fx(long tenantId, Warehouse whA, Warehouse whB, Customer customer,
                      String account) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-RULE-" + n, "规则租户" + n, "5PAE").getId();
        Warehouse a = warehouse(tid, "RULEWHA" + n);
        Warehouse b = warehouse(tid, "RULEWHB" + n);
        String account = "rulecust" + n;
        Customer customer = customerService.createCustomer(tid,
                new CustomerService.CreateCustomerCommand(
                        "规则客户" + n, "Rule Co.", "US", account, "Rule!234567",
                        account + "@example.com", "18900000031", true,
                        Set.of(a.getId(), b.getId()), account + "@example.com", "18900000031"), OP);
        customerService.changeStatus(tid, customer.getId(), Customer.Status.ACTIVE, OP);
        return new Fx(tid, a, b, customer, account);
    }

    private Warehouse warehouse(long tid, String code) {
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode(code);
        w.setName(code);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        return warehouseRepository.save(w);
    }

    private static JsonNode dataOf(ResultActions actions) throws Exception {
        String content = actions.andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(content).path("data");
    }

    private String ruleJson(Fx fx, String name, String scope, String conditions,
                            long warehouseId, String channel, boolean autoAudit, int delay) {
        return """
                {"customerId":%d,"name":"%s","enabled":true,"delayHours":%d,
                 "applyScope":"%s","conditions":%s,
                 "deliveryMode":"DROP_SHIPPING","warehouseId":%d,"channelCode":"%s",
                 "labelType":"WAREHOUSE_LABEL","autoAudit":%s}
                """.formatted(fx.customer().getId(), name, delay, scope, conditions,
                warehouseId, channel, autoAudit);
    }

    private JsonNode createRule(Fx fx, String json) throws Exception {
        return dataOf(mockMvc.perform(post("/api/oms/platform-order-rules")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.account())
                        .contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isOk()));
    }

    private IntegrationConnection backing(Fx fx, String shop) {
        return connectionService.createPlatformBacking(fx.tenantId(), fx.customer().getId(),
                "SHOPIFY", shop, List.of(fx.whA().getId(), fx.whB().getId()), false, OP);
    }

    private OrderPoolService.PushReceipt push(Fx fx, IntegrationConnection conn, String extNo,
                                              String zip, String sku) {
        var cmd = new OrderPoolService.PushOrderCommand(
                extNo, "SHOPIFY:shop:" + extNo, extNo, "shop",
                null, null, "收件人", "US", "CA", "LA", "1 Main St", zip,
                new BigDecimal("10"), "USD",
                List.of(new OrderPoolService.PushLine(sku, 1, null,
                        null, null, null, new BigDecimal("0.5"), null)));
        return poolService.push(conn, cmd, "payload-" + extNo);
    }

    private OrderPoolEntry entry(Fx fx, IntegrationConnection conn, String extNo) {
        return poolRepository.findByTenantIdAndConnectionIdAndExternalOrderNo(
                fx.tenantId(), conn.getId(), extNo).orElseThrow();
    }

    @Test
    void ruleCrud_validationReorderBatch() throws Exception {
        Fx fx = scenario();
        JsonNode r1 = createRule(fx, ruleJson(fx, "加州仓", "CONDITIONS",
                "{\"platformCodes\":[\"shopify\"],\"recipientZips\":[\"90\"]}",
                fx.whA().getId(), "UPS", false, 0));
        JsonNode r2 = createRule(fx, ruleJson(fx, "兜底仓", "ALL", "{}",
                fx.whB().getId(), "USPS", false, 0));
        assertTrue(r1.path("priority").asInt() < r2.path("priority").asInt(),
                "新建规则按序排后: " + r1 + r2);
        assertEquals("90", r1.path("conditions").path("recipientZips").get(0).asText());

        // 延时超 24h 拒绝
        mockMvc.perform(post("/api/oms/platform-order-rules")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.account())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(ruleJson(fx, "坏延时", "ALL", "{}", fx.whA().getId(),
                                "UPS", false, 25)))
                .andExpect(status().isBadRequest());
        // 邮编行数超 2000 拒绝
        StringBuilder zips = new StringBuilder("{\"recipientZips\":[");
        for (int i = 0; i < 2001; i++) {
            zips.append(i == 0 ? "" : ",").append("\"9\"");
        }
        zips.append("]}");
        mockMvc.perform(post("/api/oms/platform-order-rules")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.account())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(ruleJson(fx, "坏邮编", "CONDITIONS", zips.toString(),
                                fx.whA().getId(), "UPS", false, 0)))
                .andExpect(status().isBadRequest());

        // 拖拽重排：兜底仓提到最前
        JsonNode reordered = dataOf(mockMvc.perform(put("/api/oms/platform-order-rules/order")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.account())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerId\":%d,\"ruleIds\":[%d,%d]}".formatted(
                                fx.customer().getId(), r2.path("id").asLong(),
                                r1.path("id").asLong())))
                .andExpect(status().isOk()));
        assertEquals(r2.path("id").asLong(), reordered.get(0).path("id").asLong());

        // 批量禁用 + 批量删除
        JsonNode disabled = dataOf(mockMvc.perform(post("/api/oms/platform-order-rules/batch-status")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.account())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerId\":%d,\"ruleIds\":[%d],\"enabled\":false}".formatted(
                                fx.customer().getId(), r2.path("id").asLong())))
                .andExpect(status().isOk()));
        assertEquals(false, disabled.get(0).path("enabled").asBoolean());
        mockMvc.perform(post("/api/oms/platform-order-rules/batch-delete")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.account())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerId\":%d,\"ruleIds\":[%d]}".formatted(
                                fx.customer().getId(), r2.path("id").asLong())))
                .andExpect(status().isOk());
        JsonNode list = dataOf(mockMvc.perform(get("/api/oms/platform-order-rules")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.account())
                        .param("customerId", String.valueOf(fx.customer().getId())))
                .andExpect(status().isOk()));
        assertEquals(1, list.size());
        assertEquals(r1.path("id").asLong(), list.get(0).path("id").asLong());
    }

    @Test
    void ingest_firstMatchAssignsWarehouseAndChannel() throws Exception {
        Fx fx = scenario();
        JsonNode r1 = createRule(fx, ruleJson(fx, "加州仓", "CONDITIONS",
                "{\"platformCodes\":[\"shopify\"],\"recipientCountries\":[\"US\"],"
                        + "\"recipientZips\":[\"90\"]}",
                fx.whA().getId(), "UPS", false, 0));
        JsonNode r2 = createRule(fx, ruleJson(fx, "兜底仓", "ALL", "{}",
                fx.whB().getId(), "USPS", false, 0));
        IntegrationConnection conn = backing(fx, "shop-rule-1");

        var receipt = push(fx, conn, "EXT-RULE-1", "90210", "SKU-RULE-UNKNOWN");
        assertEquals("ACCEPTED_HELD", receipt.outcome(),
                "未知 SKU 仍挂起待审（规则不绕过审核）: " + receipt);
        OrderPoolEntry e1 = entry(fx, conn, "EXT-RULE-1");
        assertEquals(fx.whA().getId(), e1.getWarehouseId(), "首命中规则分仓");
        assertEquals("UPS", e1.getChannelCode(), "首命中规则分物流");

        push(fx, conn, "EXT-RULE-2", "10001", "SKU-RULE-UNKNOWN");
        OrderPoolEntry e2 = entry(fx, conn, "EXT-RULE-2");
        assertEquals(fx.whB().getId(), e2.getWarehouseId(), "未命中条件落兜底规则");
        assertEquals("USPS", e2.getChannelCode());

        // 订单池呈现命中规则留痕
        JsonNode pool = dataOf(mockMvc.perform(get("/api/omp/integration/order-pool")
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk()));
        boolean seen = false;
        for (JsonNode row : pool) {
            if ("EXT-RULE-1".equals(row.path("externalOrderNo").asText())) {
                assertEquals(r1.path("id").asLong(), row.path("matchedRuleId").asLong());
                assertEquals("WAREHOUSE_LABEL", row.path("labelType").asText());
                seen = true;
            }
            if ("EXT-RULE-2".equals(row.path("externalOrderNo").asText())) {
                assertEquals(r2.path("id").asLong(), row.path("matchedRuleId").asLong());
            }
        }
        assertTrue(seen, "订单池应含规则命中单");
    }

    @Test
    void ingest_noRuleNoWarehouse_stillRejected() throws Exception {
        Fx fx = scenario();
        IntegrationConnection conn = backing(fx, "shop-rule-2");
        var receipt = push(fx, conn, "EXT-RULE-3", "90210", "SKU-RULE-UNKNOWN");
        assertEquals("REJECTED", receipt.outcome(), "无规则且无仓仍拦截不静默: " + receipt);
        assertEquals(OrderPoolEntry.Status.REJECTED, entry(fx, conn, "EXT-RULE-3").getStatus());
    }

    @Test
    void delayRule_appliesOnlyWhenDue_andAutoAuditAttemptsRelease() throws Exception {
        Fx fx = scenario();
        // 已审核产品（无库存/方案：自动审核触发放行链但校验不绕过，落受阻明示）
        Product p = new Product();
        p.setTenantId(fx.tenantId());
        p.setCustomerId(fx.customer().getId());
        p.setSku("SKU-RULE-KNOWN");
        p.setName("规则已知品");
        p.setWeightKg(new BigDecimal("0.5"));
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        productRepository.save(p);

        createRule(fx, ruleJson(fx, "延时自动审核", "ALL", "{}",
                fx.whA().getId(), "UPS", true, 2));
        IntegrationConnection conn = backing(fx, "shop-rule-3");
        var receipt = push(fx, conn, "EXT-RULE-4", "90210", "SKU-RULE-KNOWN");
        assertEquals("ACCEPTED", receipt.outcome(), "延时规则命中单进池待运行: " + receipt);
        OrderPoolEntry e = entry(fx, conn, "EXT-RULE-4");
        assertEquals(OrderPoolEntry.Status.PENDING_RELEASE, e.getStatus());
        assertNull(e.getWarehouseId(), "延时未到动作不运行");

        // 未到期应用面无动作
        JsonNode early = dataOf(mockMvc.perform(post("/api/oms/platform-order-rules/apply-due")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.account())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerId\":%d}".formatted(fx.customer().getId())))
                .andExpect(status().isOk()));
        assertEquals(0, early.path("applied").asInt());
        assertNull(entry(fx, conn, "EXT-RULE-4").getWarehouseId());

        // 到期（夹具拨到期时刻）后应用 + 自动审核触发放行链
        e = entry(fx, conn, "EXT-RULE-4");
        e.setRuleDueAt(Instant.now().minusSeconds(60));
        poolRepository.save(e);
        JsonNode due = dataOf(mockMvc.perform(post("/api/oms/platform-order-rules/apply-due")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.account())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerId\":%d}".formatted(fx.customer().getId())))
                .andExpect(status().isOk()));
        assertEquals(1, due.path("applied").asInt());
        OrderPoolEntry after = entry(fx, conn, "EXT-RULE-4");
        assertEquals(fx.whA().getId(), after.getWarehouseId(), "到期运行规则分仓");
        assertEquals("UPS", after.getChannelCode());
        assertTrue(after.getStatus() == OrderPoolEntry.Status.RELEASED
                        || after.getStatus() == OrderPoolEntry.Status.RELEASE_HELD,
                "自动审核应触发放行链（成功或受阻明示）: " + after.getStatus()
                        + " " + after.getHoldReason());
        assertNotNull(after.getMatchedRuleId());
    }
}
