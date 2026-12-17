package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.integration.domain.IntegrationExceptionRecord;
import com.fleexspace.integration.domain.IntegrationMessage;
import com.fleexspace.integration.repo.IntegrationExceptionRepository;
import com.fleexspace.integration.repo.IntegrationMessageRepository;
import com.fleexspace.integration.service.CredentialCipher;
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
import com.fleexspace.outbound.domain.ChannelCoverage;
import com.fleexspace.outbound.repo.ChannelCoverageRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 订单池批量放行与接口异常批量处置（契约 OMP v1.0.44，backend/README §111）：
 * 逐单独立执行、逐单结果明示、部分失败不回滚成功单；批量拒绝（B12）不含。
 */
@AutoConfigureMockMvc
class BatchOpsEndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String OP = "batch-test-op";

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired CustomerRepository customerRepository;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired ZoneRepository zoneRepository;
    @Autowired LocationRepository locationRepository;
    @Autowired ProductRepository productRepository;
    @Autowired InventoryService inventoryService;
    @Autowired ChannelCoverageRepository coverageRepository;
    @Autowired IntegrationExceptionRepository exceptionRepository;
    @Autowired IntegrationMessageRepository messageRepository;

    private record Fx(long tid, Customer customer, Warehouse warehouse, Product product,
                      String channel) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-BATCH-" + n, "批量租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("BWH" + n);
        w.setName("批量仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);
        Zone zone = new Zone();
        zone.setTenantId(tid);
        zone.setWarehouseId(w.getId());
        zone.setCode("BZP" + n);
        zone.setType(Zone.ZoneType.POSITIVE);
        zone.setEnabled(true);
        zone = zoneRepository.save(zone);
        Location loc = new Location();
        loc.setTenantId(tid);
        loc.setZoneId(zone.getId());
        loc.setCode("BKW" + n);
        loc.setEnabled(true);
        loc = locationRepository.save(loc);
        Customer c = new Customer();
        c.setTenantId(tid);
        c.setCode("5PAE9" + String.format("%02d", n));
        c.setName("批量客户" + n);
        c.setAdminAccount("batchcust" + n);
        c.setStatus(Customer.Status.ACTIVE);
        c.getBalances().put("USD", new BigDecimal("1000.0000"));
        c = customerRepository.save(c);
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(c.getId());
        p.setSku("BATCH-SKU-" + n);
        p.setName("批量产品" + n);
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        p.setLengthCm(new BigDecimal("10"));
        p.setWidthCm(new BigDecimal("10"));
        p.setHeightCm(new BigDecimal("10"));
        p.setWeightKg(new BigDecimal("0.500"));
        p = productRepository.save(p);
        inventoryService.putaway(tid, new InventoryService.PutawayCommand(
                c.getId(), w.getId(), p.getId(), loc.getId(), LocalDate.now(), null,
                Inventory.Quality.POSITIVE, 20, "TEST", "SEED-" + p.getSku()), OP);
        String channel = "BCH" + n;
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
        return new Fx(tid, c, w, p, channel);
    }

    private JsonNode omp(long tid, MockHttpServletRequestBuilder req) throws Exception {
        String resp = mockMvc.perform(req.header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(resp).path("data");
    }

    private record Cred(long connectionId, String appKey, String secret) {
    }

    private Cred openConnection(Fx fx) throws Exception {
        String body = MAPPER.writeValueAsString(Map.of(
                "customerId", fx.customer().getId(),
                "sourceSystemCode", "ERP-BATCH",
                "warehouseIds", List.of(fx.warehouse().getId()),
                "directRelease", false,
                "callbackUrl", ""));
        JsonNode created = omp(fx.tid(), post("/api/omp/integration/connections")
                .contentType(MediaType.APPLICATION_JSON).content(body));
        long id = created.path("id").asLong();
        JsonNode issued = omp(fx.tid(), post("/api/omp/integration/connections/" + id + "/approve"));
        return new Cred(id, issued.path("appKey").asText(), issued.path("secret").asText());
    }

    private long pushOrder(Fx fx, Cred cred, String externalNo, String sku) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("externalOrderNo", externalNo);
        body.put("businessIdentityKey", externalNo);
        body.put("platformOrderNo", externalNo);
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
        body.put("lines", List.of(Map.of("externalSku", sku, "qty", 1)));
        String json = MAPPER.writeValueAsString(body);
        String ts = String.valueOf(Instant.now().getEpochSecond());
        String resp = mockMvc.perform(post("/openapi/v1/orders")
                        .contentType(MediaType.APPLICATION_JSON).content(json)
                        .header("X-App-Key", cred.appKey())
                        .header("X-Timestamp", ts)
                        .header("X-Signature", CredentialCipher.sign(cred.secret(), ts, json)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(resp.contains(externalNo), resp);
        JsonNode pool = omp(fx.tid(), get("/api/omp/integration/order-pool"));
        for (JsonNode e : pool) {
            if (externalNo.equals(e.path("externalOrderNo").asText())) {
                return e.path("id").asLong();
            }
        }
        throw new AssertionError("池单未找到: " + externalNo + " pool=" + pool);
    }

    private JsonNode batch(long tid, String path, Object body) throws Exception {
        return omp(tid, post(path).contentType(MediaType.APPLICATION_JSON)
                .content(MAPPER.writeValueAsString(body)));
    }

    @Test
    void batchReleasePartialFailureDoesNotRollbackSuccess() throws Exception {
        Fx fx = scenario();
        Cred cred = openConnection(fx);
        long ok1 = pushOrder(fx, cred, "B-OK-1", fx.product().getSku());
        long ok2 = pushOrder(fx, cred, "B-OK-2", fx.product().getSku());
        long held = pushOrder(fx, cred, "B-HELD-1", "UNKNOWN-SKU-X");
        JsonNode r = batch(fx.tid(), "/api/omp/integration/order-pool/batch-release",
                Map.of("ids", List.of(ok1, held, ok2, ok1, 999999999L)));
        assertEquals(4, r.path("total").asInt(), "重复 id 去重保序: " + r);
        assertEquals(2, r.path("succeeded").asInt(), r.toString());
        assertEquals(2, r.path("failed").asInt(), r.toString());
        JsonNode items = r.path("items");
        assertEquals(ok1, items.get(0).path("id").asLong());
        assertTrue(items.get(0).path("success").asBoolean());
        assertEquals("RELEASED", items.get(0).path("status").asText());
        assertFalse(items.get(1).path("success").asBoolean());
        assertTrue(items.get(1).path("message").asText().contains("SKU"), items.get(1).toString());
        assertTrue(items.get(2).path("success").asBoolean(), "失败单之后成功单不回滚/不中断");
        assertFalse(items.get(3).path("success").asBoolean());
        assertEquals("NOT_FOUND", items.get(3).path("errorCode").asText());
        // 成功单状态落库核对
        JsonNode detail = omp(fx.tid(), get("/api/omp/integration/order-pool/" + ok2));
        assertEquals("RELEASED", detail.path("entry").path("status").asText());
    }

    @Test
    void batchResolveAndReplayPartialFailure() throws Exception {
        Fx fx = scenario();
        Cred cred = openConnection(fx);
        IntegrationExceptionRecord e1 = newException(fx, cred, "异常一");
        IntegrationExceptionRecord e2 = newException(fx, cred, "异常二");
        e2.setStatus(IntegrationExceptionRecord.Status.RESOLVED);
        exceptionRepository.save(e2);
        JsonNode r = batch(fx.tid(), "/api/omp/integration/exceptions/batch-resolve",
                Map.of("ids", List.of(e1.getId(), e2.getId(), 999999998L),
                        "resolution", "批量确认"));
        assertEquals(3, r.path("total").asInt());
        assertEquals(1, r.path("succeeded").asInt(), r.toString());
        assertEquals(2, r.path("failed").asInt(), r.toString());
        assertEquals("RESOLVED", r.path("items").get(0).path("status").asText());
        assertEquals("ILLEGAL_STATE_TRANSITION",
                r.path("items").get(1).path("errorCode").asText());
        assertEquals("NOT_FOUND", r.path("items").get(2).path("errorCode").asText());
        assertEquals(IntegrationExceptionRecord.Status.RESOLVED,
                exceptionRepository.findById(e1.getId()).orElseThrow().getStatus());

        IntegrationMessage m1 = newMessage(fx, cred, IntegrationMessage.Status.DEAD_LETTER, "m1");
        IntegrationMessage m2 = newMessage(fx, cred, IntegrationMessage.Status.SENT, "m2");
        JsonNode rr = batch(fx.tid(), "/api/omp/integration/messages/batch-replay",
                Map.of("ids", List.of(m1.getId(), m2.getId())));
        assertEquals(1, rr.path("succeeded").asInt(), rr.toString());
        assertEquals(1, rr.path("failed").asInt(), rr.toString());
        assertEquals("PENDING", rr.path("items").get(0).path("status").asText());
        assertEquals(IntegrationMessage.Status.PENDING,
                messageRepository.findById(m1.getId()).orElseThrow().getStatus());
    }

    @Test
    void batchValidationRejectsEmptyAndOversize() throws Exception {
        Fx fx = scenario();
        mockMvc.perform(post("/api/omp/integration/order-pool/batch-release")
                        .header("X-Tenant-Id", fx.tid())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ids\":[]}"))
                .andExpect(status().isBadRequest());
        StringBuilder sb = new StringBuilder("{\"ids\":[");
        for (int i = 1; i <= 201; i++) {
            if (i > 1) sb.append(',');
            sb.append(i);
        }
        sb.append("]}");
        mockMvc.perform(post("/api/omp/integration/exceptions/batch-resolve")
                        .header("X-Tenant-Id", fx.tid())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(sb.toString()))
                .andExpect(status().isBadRequest());
    }

    private IntegrationExceptionRecord newException(Fx fx, Cred cred, String reason) {
        IntegrationExceptionRecord e = new IntegrationExceptionRecord();
        e.setTenantId(fx.tid());
        e.setConnectionId(cred.connectionId());
        e.setWarehouseId(fx.warehouse().getId());
        e.setType(IntegrationExceptionRecord.Type.CALLBACK_FAILED);
        e.setReason(reason);
        e.setOwnerAccount(OP);
        e.setCreatedBy(OP);
        e.setUpdatedBy(OP);
        return exceptionRepository.save(e);
    }

    private IntegrationMessage newMessage(Fx fx, Cred cred, IntegrationMessage.Status st,
                                          String suffix) {
        IntegrationMessage m = new IntegrationMessage();
        m.setTenantId(fx.tid());
        m.setDirection(IntegrationMessage.Direction.OUTBOUND);
        m.setConnectionId(cred.connectionId());
        m.setMessageType("ORDER_RELEASED");
        m.setDedupKey("batch-" + suffix + "-" + fx.tid());
        m.setExternalRef(suffix);
        m.setStatus(st);
        m.setAttempts(3);
        m.setOwnerAccount(OP);
        m.setCreatedBy(OP);
        m.setUpdatedBy(OP);
        return messageRepository.save(m);
    }
}
