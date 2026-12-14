package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.integration.service.CredentialCipher;
import com.fleexspace.integration.service.IntegrationOutboxService;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.repo.LocationRepository;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.repo.ZoneRepository;
import com.fleexspace.masterdata.service.ProductService;
import com.fleexspace.outbound.domain.ChannelCoverage;
import com.fleexspace.outbound.repo.ChannelCoverageRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 外部对接一期·ERP 推单通用管道 REST 级（Justin 2026-12-13 批准五项默认，
 * 契约 integration v1.0.0 / OMP v1.0.27）：
 * ① 连接运营审核开通（待审核不发凭证、开通 secret 仅回一次、列表不回显）；
 * ② 推单鉴权（签名错 401、暂停 403）；③ 推单进池/重复幂等/内容冲突/
 * 业务身份键跨连接去重/结构校验结构化拒绝；④ 未知 SKU 自动建档待审核
 * 挂起→审核+上架→放行；⑤ 放行转出库（双标记回填）/直通连接自动放行；
 * ⑥ 状态回查/库存查询/取消口径；⑦ 回传 outbox（替身传输：成功/死信/
 * 重放/WAITING_ENDPOINT 后配置续发）。造景走仓储/服务层，断言走 REST。
 */
@AutoConfigureMockMvc
class IntegrationPipelineEndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String OP = "int-test-op";

    /** 回调传输替身：记录发送，可切换返回码（不伪造已对接真实对方）。 */
    static final List<String> CALLBACK_BODIES = new CopyOnWriteArrayList<>();
    static volatile int callbackStatus = 200;

    @TestConfiguration
    static class StubTransportConfig {
        @Bean
        @Primary
        IntegrationOutboxService.CallbackTransport stubTransport() {
            return (url, headers, body) -> {
                CALLBACK_BODIES.add(body);
                return callbackStatus;
            };
        }
    }

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired CustomerRepository customerRepository;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired ZoneRepository zoneRepository;
    @Autowired LocationRepository locationRepository;
    @Autowired ProductRepository productRepository;
    @Autowired ProductService productService;
    @Autowired InventoryService inventoryService;
    @Autowired ChannelCoverageRepository coverageRepository;

    private record Fx(long tid, Customer customer, Warehouse warehouse, Location location,
                      Product product, String channel) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-INT-" + n, "对接租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("INTWH" + n);
        w.setName("对接仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);
        Zone zone = new Zone();
        zone.setTenantId(tid);
        zone.setWarehouseId(w.getId());
        zone.setCode("ZP" + n);
        zone.setType(Zone.ZoneType.POSITIVE);
        zone.setEnabled(true);
        zone = zoneRepository.save(zone);
        Location loc = new Location();
        loc.setTenantId(tid);
        loc.setZoneId(zone.getId());
        loc.setCode("KW" + n);
        loc.setEnabled(true);
        loc = locationRepository.save(loc);

        Customer c = new Customer();
        c.setTenantId(tid);
        c.setCode("5PAE8" + String.format("%02d", n));
        c.setName("对接客户" + n);
        c.setAdminAccount("intcust" + n);
        c.setStatus(Customer.Status.ACTIVE);
        c.getBalances().put("USD", new BigDecimal("1000.0000"));
        c = customerRepository.save(c);

        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(c.getId());
        p.setSku("INT-SKU-" + n);
        p.setName("对接产品" + n);
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        p.setLengthCm(new BigDecimal("10"));
        p.setWidthCm(new BigDecimal("10"));
        p.setHeightCm(new BigDecimal("10"));
        p.setWeightKg(new BigDecimal("0.500"));
        p = productRepository.save(p);
        stock(tid, c, w, loc, p, 20);

        String channel = "INTCH" + n;
        ChannelCoverage coverage = new ChannelCoverage();
        coverage.setTenantId(tid);
        coverage.setChannelCode(channel);
        coverage.setZipFrom("90000");
        coverage.setZipTo("99999");
        coverage.setMaxBillingWeightKg(new BigDecimal("50"));
        coverage.setVolumetricDivisor(5000);
        coverage.setCreatedBy(OP);
        coverage.setUpdatedBy(OP);
        coverageRepository.save(coverage);
        return new Fx(tid, c, w, loc, p, channel);
    }

    private void stock(long tid, Customer c, Warehouse w, Location loc, Product p, int qty) {
        inventoryService.putaway(tid, new InventoryService.PutawayCommand(
                c.getId(), w.getId(), p.getId(), loc.getId(), LocalDate.now(), null,
                Inventory.Quality.POSITIVE, qty, "TEST", "SEED-" + p.getSku()), OP);
    }

    private JsonNode omp(long tid, MockHttpServletRequestBuilder req) throws Exception {
        String resp = mockMvc.perform(req.header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(resp).path("data");
    }

    private record Cred(long connectionId, String appKey, String secret) {
    }

    private Cred openConnection(Fx fx, String source, boolean directRelease,
                                String callbackUrl) throws Exception {
        String body = MAPPER.writeValueAsString(Map.of(
                "customerId", fx.customer().getId(),
                "sourceSystemCode", source,
                "warehouseIds", List.of(fx.warehouse().getId()),
                "directRelease", directRelease,
                "callbackUrl", callbackUrl == null ? "" : callbackUrl));
        JsonNode created = omp(fx.tid(), post("/api/omp/integration/connections")
                .contentType(MediaType.APPLICATION_JSON).content(body));
        assertEquals("PENDING_REVIEW", created.path("status").asText());
        long id = created.path("id").asLong();
        JsonNode issued = omp(fx.tid(), post("/api/omp/integration/connections/" + id + "/approve"));
        assertEquals("ACTIVE", issued.path("connection").path("status").asText());
        return new Cred(id, issued.path("appKey").asText(), issued.path("secret").asText());
    }

    private MockHttpServletRequestBuilder signed(Cred cred, MockHttpServletRequestBuilder req,
                                                 String body) {
        String ts = String.valueOf(Instant.now().getEpochSecond());
        req.header("X-App-Key", cred.appKey())
                .header("X-Timestamp", ts)
                .header("X-Signature", CredentialCipher.sign(cred.secret(), ts, body));
        return req;
    }

    private JsonNode push(Cred cred, String body) throws Exception {
        var result = mockMvc.perform(signed(cred, post("/openapi/v1/orders")
                        .contentType(MediaType.APPLICATION_JSON).content(body), body))
                .andReturn();
        String resp = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertEquals(200, result.getResponse().getStatus(), "push 响应: " + resp);
        return MAPPER.readTree(resp).path("data");
    }

    private String orderBody(Fx fx, String externalNo, String identityKey, String sku, int qty)
            throws Exception {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("externalOrderNo", externalNo);
        body.put("businessIdentityKey", identityKey);
        body.put("platformOrderNo", identityKey);
        body.put("externalWarehouseCode", fx.warehouse().getCode());
        body.put("externalChannelCode", fx.channel());
        body.put("recipientName", "Buyer");
        body.put("recipientCountry", "US");
        body.put("recipientState", "CA");
        body.put("recipientCity", "Los Angeles");
        body.put("recipientAddress", "1 Main St");
        body.put("recipientZip", "90001");
        body.put("declaredAmount", 19.99);
        body.put("declaredCurrency", "USD");
        body.put("lines", List.of(Map.of("externalSku", sku, "qty", qty)));
        return MAPPER.writeValueAsString(body);
    }

    @Test
    void pushPoolReleaseAndIdempotency() throws Exception {
        Fx fx = scenario();
        Cred cred = openConnection(fx, "ERP-A", false, "http://callback.test/hook");

        // 列表不回显 secret
        JsonNode list = omp(fx.tid(), get("/api/omp/integration/connections"));
        assertTrue(list.toString().contains(cred.appKey()));
        assertTrue(!list.toString().contains(cred.secret()));

        // 签名错 401
        String body = orderBody(fx, "ERP-1001", "PLAT-1001", fx.product().getSku(), 2);
        mockMvc.perform(post("/openapi/v1/orders").contentType(MediaType.APPLICATION_JSON)
                        .header("X-App-Key", cred.appKey())
                        .header("X-Timestamp", String.valueOf(Instant.now().getEpochSecond()))
                        .header("X-Signature", "deadbeef").content(body))
                .andExpect(status().isUnauthorized());

        // 推单进池（定案①：接单≠已提交仓库）
        JsonNode receipt = push(cred, body);
        assertEquals("ACCEPTED", receipt.path("outcome").asText());
        assertEquals("PENDING_RELEASE", receipt.path("status").asText());
        String poolDocNo = receipt.path("poolDocNo").asText();
        assertTrue(poolDocNo.startsWith("POOL"));

        // 重复推单返回原单
        JsonNode dup = push(cred, body);
        assertEquals("DUPLICATE", dup.path("outcome").asText());
        assertTrue(dup.path("duplicate").asBoolean());
        assertEquals(poolDocNo, dup.path("poolDocNo").asText());

        // 内容变更重推：冲突明示、不覆盖
        JsonNode conflict = push(cred, orderBody(fx, "ERP-1001", "PLAT-1001",
                fx.product().getSku(), 5));
        assertEquals("DUPLICATE_CONFLICT", conflict.path("outcome").asText());

        // 业务身份键跨连接去重（定案⑤）
        Cred cred2 = openConnection(fx, "ERP-B", false, null);
        JsonNode crossDup = push(cred2, orderBody(fx, "ERP-2001", "PLAT-1001",
                fx.product().getSku(), 1));
        assertEquals("DUPLICATE_CONFLICT", crossDup.path("outcome").asText());
        assertEquals(poolDocNo, crossDup.path("poolDocNo").asText());

        // 缺业务身份键结构化拒绝
        String noKey = MAPPER.writeValueAsString(Map.of(
                "externalOrderNo", "ERP-1002",
                "externalWarehouseCode", fx.warehouse().getCode(),
                "lines", List.of(Map.of("externalSku", fx.product().getSku(), "qty", 1))));
        JsonNode rejected = push(cred, noKey);
        assertEquals("REJECTED", rejected.path("outcome").asText());
        assertTrue(rejected.path("errors").toString().contains("businessIdentityKey"));

        // 运营放行转出库
        JsonNode poolList = omp(fx.tid(), get("/api/omp/integration/order-pool")
                .param("status", "PENDING_RELEASE"));
        long poolId = poolList.get(0).path("id").asLong();
        JsonNode released = omp(fx.tid(), post("/api/omp/integration/order-pool/" + poolId + "/release"));
        assertEquals("RELEASED", released.path("status").asText());
        assertTrue(released.path("outboundDocNo").asText().startsWith("OBS"));

        // 状态回查 + 库存查询（锁定后正品可用减少）
        String statusResp = mockMvc.perform(signed(cred, get("/openapi/v1/orders/ERP-1001"), ""))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode statusView = MAPPER.readTree(statusResp).path("data");
        assertEquals("RELEASED", statusView.path("poolStatus").asText());
        assertEquals("WAREHOUSE_PROCESSING", statusView.path("outboundOmsStatus").asText());

        String invResp = mockMvc.perform(signed(cred, get("/openapi/v1/inventory")
                        .param("warehouseCode", fx.warehouse().getCode())
                        .param("skus", fx.product().getSku()), ""))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode inv = MAPPER.readTree(invResp).path("data").get(0);
        assertEquals(18, inv.path("positiveAvailable").asInt());
        assertEquals(2, inv.path("positiveLocked").asInt());
        assertEquals("POSITIVE_AVAILABLE", inv.path("caliber").asText());

        // 已提交取消拒绝
        String cancelResp = mockMvc.perform(signed(cred,
                        post("/openapi/v1/orders/ERP-1001/cancel"), ""))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertEquals("CANCEL_REJECTED",
                MAPPER.readTree(cancelResp).path("data").path("outcome").asText());

        // 回传 outbox：接单+放行事件经替身发送
        callbackStatus = 200;
        CALLBACK_BODIES.clear();
        JsonNode dispatch = omp(fx.tid(), post("/api/omp/integration/dispatch"));
        assertTrue(dispatch.path("sent").asInt() >= 2);
        assertTrue(CALLBACK_BODIES.stream().anyMatch(b -> b.contains("ORDER_ACCEPTED_TO_POOL")));
        assertTrue(CALLBACK_BODIES.stream().anyMatch(b -> b.contains("ORDER_RELEASED")));
    }

    @Test
    void unknownSkuHeldThenApprovedReleaseAndDirectRelease() throws Exception {
        Fx fx = scenario();
        Cred cred = openConnection(fx, "ERP-C", false, null);

        // 未知 SKU 自动建档待审核挂起（定案②）
        String body = MAPPER.writeValueAsString(Map.of(
                "externalOrderNo", "ERP-3001",
                "businessIdentityKey", "PLAT-3001",
                "externalWarehouseCode", fx.warehouse().getCode(),
                "externalChannelCode", fx.channel(),
                "recipientZip", "90001",
                "lines", List.of(Map.of("externalSku", "NEW-SKU-X", "qty", 1,
                        "declaredName", "新品X", "declaredLengthCm", 10, "declaredWidthCm", 10,
                        "declaredHeightCm", 10, "declaredWeightKg", 0.5))));
        JsonNode receipt = push(cred, body);
        assertEquals("ACCEPTED_HELD", receipt.path("outcome").asText());
        assertEquals("HELD_SKU_REVIEW", receipt.path("status").asText());

        Product created = productRepository.findByTenantIdAndCustomerId(fx.tid(),
                        fx.customer().getId()).stream()
                .filter(p -> p.getSku().equals("NEW-SKU-X")).findFirst().orElseThrow();
        assertEquals(Product.Status.PENDING_REVIEW, created.getStatus());

        JsonNode poolList = omp(fx.tid(), get("/api/omp/integration/order-pool")
                .param("status", "HELD_SKU_REVIEW"));
        long poolId = poolList.get(0).path("id").asLong();
        // 未审核放行被拦
        mockMvc.perform(post("/api/omp/integration/order-pool/" + poolId + "/release")
                        .header("X-Tenant-Id", fx.tid()))
                .andExpect(status().isBadRequest());

        // 审核通过 + 上架后放行成功
        productService.approveProduct(fx.tid(), created.getId(), OP);
        stock(fx.tid(), fx.customer(), fx.warehouse(), fx.location(), created, 5);
        JsonNode released = omp(fx.tid(), post("/api/omp/integration/order-pool/" + poolId + "/release"));
        assertEquals("RELEASED", released.path("status").asText());

        // 接口异常队列有 SKU 挂起落点
        JsonNode exceptions = omp(fx.tid(), get("/api/omp/integration/exceptions")
                .param("status", "OPEN"));
        assertTrue(exceptions.toString().contains("SKU_PENDING_REVIEW"));

        // 直通连接自动放行（定案①规则可配直通）
        Cred direct = openConnection(fx, "ERP-D", true, null);
        JsonNode directReceipt = push(direct,
                orderBody(fx, "ERP-3002", "PLAT-3002", fx.product().getSku(), 1));
        assertEquals("RELEASED", directReceipt.path("status").asText());
        assertTrue(directReceipt.path("outboundDocNo").asText().startsWith("OBS"));

        // 暂停连接推单 403
        omp(fx.tid(), post("/api/omp/integration/connections/" + direct.connectionId() + "/suspend"));
        String suspendedBody = orderBody(fx, "ERP-3003", "PLAT-3003", fx.product().getSku(), 1);
        mockMvc.perform(signed(direct, post("/openapi/v1/orders")
                        .contentType(MediaType.APPLICATION_JSON).content(suspendedBody), suspendedBody))
                .andExpect(status().isForbidden());
    }

    @Test
    void callbackDeadLetterReplayAndWaitingEndpoint() throws Exception {
        Fx fx = scenario();
        // 无回调端点：回传停 WAITING_ENDPOINT，不伪造已对接
        Cred cred = openConnection(fx, "ERP-E", false, null);
        push(cred, orderBody(fx, "ERP-4001", "PLAT-4001", fx.product().getSku(), 1));
        JsonNode messages = omp(fx.tid(), get("/api/omp/integration/messages"));
        assertTrue(messages.toString().contains("WAITING_ENDPOINT"));

        // 配置端点后对方 400（不可重试）→ 死信 + 异常队列
        omp(fx.tid(), put("/api/omp/integration/connections/" + cred.connectionId())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"callbackUrl\":\"http://callback.test/hook\"}"));
        callbackStatus = 400;
        JsonNode dispatch = omp(fx.tid(), post("/api/omp/integration/dispatch"));
        assertEquals(1, dispatch.path("deadLettered").asInt());
        JsonNode exceptions = omp(fx.tid(), get("/api/omp/integration/exceptions")
                .param("status", "OPEN"));
        assertTrue(exceptions.toString().contains("DEAD_LETTER"));

        // 重放后对方恢复 → 发送成功
        JsonNode msgs = omp(fx.tid(), get("/api/omp/integration/messages"));
        long deadId = -1;
        for (JsonNode m : msgs) {
            if ("DEAD_LETTER".equals(m.path("status").asText())) {
                deadId = m.path("id").asLong();
            }
        }
        assertTrue(deadId > 0);
        omp(fx.tid(), post("/api/omp/integration/messages/" + deadId + "/replay"));
        callbackStatus = 200;
        JsonNode dispatch2 = omp(fx.tid(), post("/api/omp/integration/dispatch"));
        assertEquals(1, dispatch2.path("sent").asInt());
    }

    @Test
    void operatorRejectPoolEntry() throws Exception {
        Fx fx = scenario();
        Cred cred = openConnection(fx, "ERP-F", false, "http://callback.test/hook");

        // 待放行拒绝：原因必填（空原因 400）、拒绝留痕、终态不可逆
        push(cred, orderBody(fx, "ERP-5001", "PLAT-5001", fx.product().getSku(), 1));
        JsonNode pending = omp(fx.tid(), get("/api/omp/integration/order-pool")
                .param("status", "PENDING_RELEASE"));
        long poolId = pending.get(0).path("id").asLong();
        mockMvc.perform(post("/api/omp/integration/order-pool/" + poolId + "/reject")
                        .header("X-Tenant-Id", fx.tid())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"  \"}"))
                .andExpect(status().isBadRequest());
        JsonNode rejected = omp(fx.tid(), post("/api/omp/integration/order-pool/" + poolId + "/reject")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"地址不完整，退回 ERP 修正\"}"));
        assertEquals("REJECTED", rejected.path("status").asText());
        assertTrue(rejected.path("holdReason").asText().startsWith("运营拒绝: "));
        // 重复拒绝 409、拒绝后放行 409（终态不可逆）
        mockMvc.perform(post("/api/omp/integration/order-pool/" + poolId + "/reject")
                        .header("X-Tenant-Id", fx.tid())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"再拒一次\"}"))
                .andExpect(status().isConflict());
        mockMvc.perform(post("/api/omp/integration/order-pool/" + poolId + "/release")
                        .header("X-Tenant-Id", fx.tid()))
                .andExpect(status().isConflict());

        // 挂起待审拒绝：名下 OPEN 异常随单出清
        String heldBody = MAPPER.writeValueAsString(Map.of(
                "externalOrderNo", "ERP-5002",
                "businessIdentityKey", "PLAT-5002",
                "externalWarehouseCode", fx.warehouse().getCode(),
                "externalChannelCode", fx.channel(),
                "recipientZip", "90001",
                "lines", List.of(Map.of("externalSku", "NEW-SKU-Y", "qty", 1,
                        "declaredName", "新品Y", "declaredLengthCm", 10, "declaredWidthCm", 10,
                        "declaredHeightCm", 10, "declaredWeightKg", 0.5))));
        push(cred, heldBody);
        JsonNode held = omp(fx.tid(), get("/api/omp/integration/order-pool")
                .param("status", "HELD_SKU_REVIEW"));
        long heldId = held.get(0).path("id").asLong();
        JsonNode openBefore = omp(fx.tid(), get("/api/omp/integration/exceptions")
                .param("status", "OPEN"));
        assertTrue(openBefore.toString().contains("SKU_PENDING_REVIEW"));
        JsonNode heldRejected = omp(fx.tid(),
                post("/api/omp/integration/order-pool/" + heldId + "/reject")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"新品资料不全，不予接收\"}"));
        assertEquals("REJECTED", heldRejected.path("status").asText());
        JsonNode openAfter = omp(fx.tid(), get("/api/omp/integration/exceptions")
                .param("status", "OPEN"));
        assertTrue(!openAfter.toString().contains("SKU_PENDING_REVIEW"),
                "拒绝后 SKU 挂起异常应随单出清: " + openAfter);
        JsonNode resolved = omp(fx.tid(), get("/api/omp/integration/exceptions")
                .param("status", "RESOLVED"));
        assertTrue(resolved.toString().contains("订单池运营拒绝出清"));

        // 已放行不可拒绝 409
        push(cred, orderBody(fx, "ERP-5003", "PLAT-5003", fx.product().getSku(), 1));
        JsonNode pending2 = omp(fx.tid(), get("/api/omp/integration/order-pool")
                .param("status", "PENDING_RELEASE"));
        long releasedId = pending2.get(0).path("id").asLong();
        omp(fx.tid(), post("/api/omp/integration/order-pool/" + releasedId + "/release"));
        mockMvc.perform(post("/api/omp/integration/order-pool/" + releasedId + "/reject")
                        .header("X-Tenant-Id", fx.tid())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"放行后反悔\"}"))
                .andExpect(status().isConflict());

        // 回传 ORDER_REJECTED 经 outbox 送达（含拒绝原因）
        callbackStatus = 200;
        CALLBACK_BODIES.clear();
        omp(fx.tid(), post("/api/omp/integration/dispatch"));
        assertTrue(CALLBACK_BODIES.stream().anyMatch(b -> b.contains("ORDER_REJECTED")
                && b.contains("地址不完整")));
    }
}
