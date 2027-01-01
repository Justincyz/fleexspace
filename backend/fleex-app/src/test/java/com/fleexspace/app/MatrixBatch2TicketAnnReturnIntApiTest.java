// 文件说明：三端接口测试矩阵 §3 缺口第二批黑盒测试（工单/公告/退货/集成主链）。
// 用途：补静态盘点未引用的三端工单、公告、退货处置与集成连接/池/异常/消息、
// 开放接口费用与预报取消等接口的 REST 级覆盖；造景最小化（租户/仓/客户/产品/
// 库存/渠道），被测动作与断言全部只经公开 API（MockMvc + 签名开放接口），
// 费用单与池单据 ID 仅作造景定位。回调传输用替身，不伪造真实对方已对接。
// 来源：2026-12-30 Justin 指示全量测试+三端接口测试；关联 开发文档/三端接口测试矩阵-20261230.md。
// 本批实测接口：
// 工单 OMP tickets/assign、tickets/replies、tickets/status、
// tickets/attachments、tickets/attachments/download；
// OMS tickets/replies、tickets/close、tickets/rating、
// tickets/attachments、tickets/attachments/download；
// WMS tickets/replies、tickets/status、tickets/attachments、
// tickets/attachments/download。
// 公告 OMP announcements/publish、announcements/discard、
// announcements/attachments、announcements/attachments、
// announcements/attachments/download；
// OMS announcements/ack、announcements/attachments/download。
// 退货 OMS return-orders/lines、return-orders/request-return-outbound；
// WMS return-orders/register-arrival、return-orders/count、
// return-orders/close-counting、return-orders/process-good、
// return-orders/lines/location-candidates、
// return-orders/process-good-lines、return-orders/process-defective、
// return-orders/process-defective-lines、return-orders/request-destruction。
// 集成 OMP integration/connections/approve、connections/rotate-secret、
// connections/suspend、connections/activate、connections/disable、
// connections/pairings（PUT/GET）、integration/order-pool/release、
// order-pool/reject、integration/forecast-pool/release、
// forecast-pool/reject、integration/exceptions/resolve、
// integration/messages/replay、messages/abandon。
// 开放接口 orders/fees、
// inbound-forecasts/cancel、
// return-forecasts/cancel、
// inbound-forecasts/fees、
// return-forecasts/fees。
package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.domain.FeeDocumentLine;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.integration.repo.ForecastPoolEntryRepository;
import com.fleexspace.integration.repo.OrderPoolEntryRepository;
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
import com.fleexspace.masterdata.service.CustomerService;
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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
class MatrixBatch2TicketAnnReturnIntApiTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final byte[] PDF = "%PDF-1.7\n%fleex-matrix2\n".getBytes(StandardCharsets.UTF_8);
    private static volatile int callbackStatus = 200;

    /** 回调传输替身：只切换返回码验证死信/重放/放弃，不发真实网络请求。 */
    @TestConfiguration
    static class StubTransportConfig {
        @Bean
        @Primary
        IntegrationOutboxService.CallbackTransport stubTransport() {
            return (url, headers, body) -> callbackStatus;
        }
    }

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired ZoneRepository zoneRepository;
    @Autowired LocationRepository locationRepository;
    @Autowired CustomerService customerService;
    @Autowired CustomerRepository customerRepository;
    @Autowired ProductRepository productRepository;
    @Autowired InventoryService inventoryService;
    @Autowired ChannelCoverageRepository coverageRepository;
    @Autowired FeeDocumentRepository feeDocumentRepository;
    @Autowired OrderPoolEntryRepository orderPoolRepository;
    @Autowired ForecastPoolEntryRepository forecastPoolRepository;

    private record Fx(long tenantId, Warehouse warehouse, Customer customer, String account,
                      Product sku, Location goodLoc, Location goodLoc2, Location badLoc,
                      String channel) {
    }

    private record Cred(long connectionId, String appKey, String secret) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-MX2-" + n, "矩阵二批租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("MX2WH" + n);
        w.setName("矩阵二仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);

        Zone good = zone(tid, w, "MX2-GOOD-" + n, Zone.ZoneType.POSITIVE);
        Zone bad = zone(tid, w, "MX2-BAD-" + n, Zone.ZoneType.DEFECTIVE);
        Location goodLoc = location(tid, good, "MX2-L01-" + n);
        Location goodLoc2 = location(tid, good, "MX2-L02-" + n);
        Location badLoc = location(tid, bad, "MX2-B01-" + n);

        String account = "mx2cust" + n;
        Customer customer = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "矩阵二客户" + n, "Mx2 Co.", "US", account, "Mx!23456789",
                account + "@example.com", "18900000042", true,
                Set.of(w.getId()), account + "@example.com", "18900000042"), "mx2-op");
        customerService.changeStatus(tid, customer.getId(), Customer.Status.ACTIVE, "mx2-op");
        customer = customerRepository.findById(customer.getId()).orElseThrow();
        customer.getBalances().put("USD", new BigDecimal("1000.0000"));
        customer = customerRepository.save(customer);

        Product sku = product(tid, customer, "MX2-SKU-" + n);
        inventoryService.putaway(tid, new InventoryService.PutawayCommand(
                customer.getId(), w.getId(), sku.getId(), goodLoc.getId(), LocalDate.now(), null,
                Inventory.Quality.POSITIVE, 30, "TEST", "MX2-SEED-" + n), "mx2-op");

        String channel = "MX2CH" + n;
        ChannelCoverage coverage = new ChannelCoverage();
        coverage.setTenantId(tid);
        coverage.setChannelCode(channel);
        coverage.setZipFrom("90000");
        coverage.setZipTo("99999");
        coverage.setMaxBillingWeightKg(new BigDecimal("50"));
        coverage.setVolumetricDivisor(5000);
        coverage.setCreatedBy("mx2-op");
        coverage.setUpdatedBy("mx2-op");
        coverageRepository.save(coverage);

        return new Fx(tid, w, customer, account, sku, goodLoc, goodLoc2, badLoc, channel);
    }

    private Zone zone(long tid, Warehouse w, String code, Zone.ZoneType type) {
        Zone z = new Zone();
        z.setTenantId(tid);
        z.setWarehouseId(w.getId());
        z.setCode(code);
        z.setType(type);
        z.setEnabled(true);
        z.setCreatedBy("mx2-op");
        z.setUpdatedBy("mx2-op");
        return zoneRepository.save(z);
    }

    private Location location(long tid, Zone zone, String code) {
        Location l = new Location();
        l.setTenantId(tid);
        l.setZoneId(zone.getId());
        l.setCode(code);
        l.setEnabled(true);
        l.setSystemVirtual(false);
        l.setCreatedBy("mx2-op");
        l.setUpdatedBy("mx2-op");
        return locationRepository.save(l);
    }

    private Product product(long tid, Customer customer, String sku) {
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(customer.getId());
        p.setSku(sku);
        p.setName(sku);
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        p.setLengthCm(new BigDecimal("10"));
        p.setWidthCm(new BigDecimal("10"));
        p.setHeightCm(new BigDecimal("10"));
        p.setWeightKg(new BigDecimal("0.500"));
        p.setCreatedBy("mx2-op");
        p.setUpdatedBy("mx2-op");
        return productRepository.save(p);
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

    private byte[] downloadOk(Fx fx, MockHttpServletRequestBuilder req) throws Exception {
        return mockMvc.perform(req.header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
    }

    private JsonNode uploadOk(Fx fx, String path, Map<String, String> params) throws Exception {
        MockMultipartHttpServletRequestBuilder req = multipart(path)
                .file(new MockMultipartFile("file", "矩阵附件.pdf", "application/octet-stream", PDF));
        params.forEach(req::param);
        String body = mockMvc.perform(req.header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(body).path("data");
    }

    // ---------- 工单三端主链 + 三端附件 ----------
    @Test
    void ticket_threeEndsLifecycleAndAttachments_viaRest() throws Exception {
        Fx fx = scenario();
        JsonNode ticket = okJson(fx, post("/api/oms/tickets").param("account", fx.account()),
                Map.of("warehouseId", fx.warehouse().getId(), "category", "INVENTORY",
                        "priority", "HIGH", "title", "矩阵二工单", "description", "库存核对"));
        long id = ticket.path("id").asLong();
        assertEquals("OPEN", ticket.path("status").asText());

        JsonNode omsAtt = uploadOk(fx, "/api/oms/tickets/" + id + "/attachments",
                Map.of("account", fx.account()));
        long omsAttId = omsAtt.path("id").asLong();
        assertEquals(1, ok(fx, get("/api/oms/tickets/" + id + "/attachments")
                .param("account", fx.account())).size());
        assertArrayEquals(PDF, downloadOk(fx,
                get("/api/oms/tickets/" + id + "/attachments/" + omsAttId + "/download")
                        .param("account", fx.account())));

        JsonNode assigned = okJson(fx, post("/api/omp/tickets/" + id + "/assign"),
                Map.of("assignee", "mx2-handler"));
        assertEquals("mx2-handler", assigned.path("assignee").asText());
        // 先显式流转再回复：运营回复会把 OPEN 自动推进 IN_PROGRESS，
        // 若回复在前，同态流转会被状态机明示 409（非产品缺陷）。
        JsonNode inProgress = okJson(fx, post("/api/omp/tickets/" + id + "/status"),
                Map.of("status", "IN_PROGRESS"));
        assertEquals("IN_PROGRESS", inProgress.path("status").asText());
        okJson(fx, post("/api/omp/tickets/" + id + "/replies"), Map.of("content", "运营已收到"));

        JsonNode ompAtt = uploadOk(fx, "/api/omp/tickets/" + id + "/attachments", Map.of());
        long ompAttId = ompAtt.path("id").asLong();
        assertTrue(ok(fx, get("/api/omp/tickets/" + id + "/attachments")).size() >= 2);
        assertArrayEquals(PDF, downloadOk(fx,
                get("/api/omp/tickets/" + id + "/attachments/" + ompAttId + "/download")));

        String wh = String.valueOf(fx.warehouse().getId());
        okJson(fx, post("/api/wms/tickets/" + id + "/replies").param("warehouseId", wh),
                Map.of("content", "仓内核查中"));
        JsonNode waiting = okJson(fx, post("/api/wms/tickets/" + id + "/status")
                .param("warehouseId", wh), Map.of("status", "WAITING_CUSTOMER"));
        assertEquals("WAITING_CUSTOMER", waiting.path("status").asText());

        JsonNode wmsAtt = uploadOk(fx, "/api/wms/tickets/" + id + "/attachments",
                Map.of("warehouseId", wh));
        long wmsAttId = wmsAtt.path("id").asLong();
        assertTrue(ok(fx, get("/api/wms/tickets/" + id + "/attachments")
                .param("warehouseId", wh)).size() >= 3);
        assertArrayEquals(PDF, downloadOk(fx,
                get("/api/wms/tickets/" + id + "/attachments/" + wmsAttId + "/download")
                        .param("warehouseId", wh)));

        JsonNode custReply = okJson(fx, post("/api/oms/tickets/" + id + "/replies")
                .param("account", fx.account()), Map.of("content", "补充说明"));
        assertEquals("IN_PROGRESS", custReply.path("status").asText());

        JsonNode resolved = okJson(fx, post("/api/wms/tickets/" + id + "/status")
                .param("warehouseId", wh),
                Map.of("status", "RESOLVED", "resolution", "库存已核对一致"));
        assertEquals("RESOLVED", resolved.path("status").asText());

        JsonNode rated = okJson(fx, post("/api/oms/tickets/" + id + "/rating")
                .param("account", fx.account()), Map.of("score", 5, "comment", "处理及时"));
        assertEquals(5, rated.path("satisfactionScore").asInt());
        JsonNode closed = ok(fx, post("/api/oms/tickets/" + id + "/close")
                .param("account", fx.account()));
        assertEquals("CLOSED", closed.path("status").asText());
    }

    // ---------- 公告发布/确认/附件/废弃 ----------
    @Test
    void announcement_publishAckAttachmentsDiscard_viaRest() throws Exception {
        Fx fx = scenario();
        JsonNode draft = okJson(fx, post("/api/omp/announcements"),
                Map.of("title", "矩阵二公告", "contentHtml", "<p>截单通知</p>", "audience", "ALL"));
        long id = draft.path("id").asLong();
        JsonNode att = uploadOk(fx, "/api/omp/announcements/" + id + "/attachments", Map.of());
        long attId = att.path("id").asLong();
        assertEquals("READY", att.path("status").asText());

        JsonNode published = ok(fx, post("/api/omp/announcements/" + id + "/publish"));
        assertEquals("PUBLISHED", published.path("status").asText());
        JsonNode ack = ok(fx, post("/api/oms/announcements/" + id + "/ack")
                .param("account", fx.account()));
        assertEquals(id, ack.path("announcementId").asLong());
        assertEquals(fx.account(), ack.path("account").asText());
        assertArrayEquals(PDF, downloadOk(fx,
                get("/api/oms/announcements/" + id + "/attachments/" + attId + "/download")
                        .param("account", fx.account())));
        assertArrayEquals(PDF, downloadOk(fx,
                get("/api/omp/announcements/" + id + "/attachments/" + attId + "/download")));

        JsonNode draft2 = okJson(fx, post("/api/omp/announcements"),
                Map.of("title", "矩阵二废弃公告", "contentHtml", "<p>x</p>", "audience", "ALL"));
        long id2 = draft2.path("id").asLong();
        JsonNode att2 = uploadOk(fx, "/api/omp/announcements/" + id2 + "/attachments", Map.of());
        long att2Id = att2.path("id").asLong();
        JsonNode removed = ok(fx, delete("/api/omp/announcements/" + id2 + "/attachments/" + att2Id));
        assertEquals(att2Id, removed.path("id").asLong());
        JsonNode discarded = ok(fx, post("/api/omp/announcements/" + id2 + "/discard"));
        assertEquals("DISCARDED", discarded.path("status").asText());
    }

    // ---------- 退货 OMS 申请 + WMS 到仓/清点/正次品处置/销毁申请 ----------
    @Test
    void return_omsAndWmsDispositionChain_viaRest() throws Exception {
        Fx fx = scenario();
        Product sku2 = product(fx.tenantId(), fx.customer(), fx.sku().getSku() + "-B");
        Product sku3 = product(fx.tenantId(), fx.customer(), fx.sku().getSku() + "-C");
        Map<String, Object> create = new LinkedHashMap<>();
        create.put("type", "PLATFORM");
        create.put("customerId", fx.customer().getId());
        create.put("warehouseId", fx.warehouse().getId());
        create.put("trackingNo", "MX2-RTN-TRK");
        create.put("removalOrderNo", "MX2-RM-1");
        create.put("fba", true);
        create.put("lines", List.of(
                Map.of("productId", fx.sku().getId(), "forecastQty", 3),
                Map.of("productId", sku2.getId(), "forecastQty", 2),
                Map.of("productId", sku3.getId(), "forecastQty", 1)));
        JsonNode order = okJson(fx, post("/api/oms/return-orders").param("account", fx.account()), create);
        long id = order.path("id").asLong();

        JsonNode lines = ok(fx, get("/api/oms/return-orders/" + id + "/lines")
                .param("account", fx.account()));
        assertEquals(3, lines.size());
        long line1 = lines.get(0).path("id").asLong();
        long line2 = lines.get(1).path("id").asLong();
        long line3 = lines.get(2).path("id").asLong();

        JsonNode requested = ok(fx, post("/api/oms/return-orders/" + id + "/request-return-outbound")
                .param("account", fx.account()));
        assertTrue(requested.path("returnOutboundRequested").asBoolean());

        JsonNode arrived = ok(fx, post("/api/wms/return-orders/" + id + "/register-arrival"));
        assertEquals("RECEIVED", arrived.path("status").asText());
        okJson(fx, post("/api/wms/return-orders/" + id + "/count"),
                Map.of("lineId", line1, "goodQty", 2, "defectiveQty", 1));
        okJson(fx, post("/api/wms/return-orders/" + id + "/count"),
                Map.of("lineId", line2, "goodQty", 1, "defectiveQty", 1));
        okJson(fx, post("/api/wms/return-orders/" + id + "/count"),
                Map.of("lineId", line3, "goodQty", 0, "defectiveQty", 1));
        JsonNode counted = ok(fx, post("/api/wms/return-orders/" + id + "/close-counting")
                .param("confirm", "true"));
        assertEquals("COUNTED", counted.path("status").asText());

        JsonNode candidates = ok(fx, get("/api/wms/return-orders/" + id
                + "/lines/" + line1 + "/location-candidates"));
        assertEquals(2, candidates.path("countedQty").asInt());
        assertTrue(candidates.path("candidates").size() >= 2);

        okJson(fx, post("/api/wms/return-orders/" + id + "/process-good"),
                Map.of("lineId", line1, "locationId", fx.goodLoc().getId()));
        okJson(fx, post("/api/wms/return-orders/" + id + "/process-good-lines"),
                Map.of("lines", List.of(
                        Map.of("lineId", line2, "locationId", fx.goodLoc2().getId()),
                        Map.of("lineId", line3, "locationId", fx.goodLoc().getId()))));

        okJson(fx, post("/api/wms/return-orders/" + id + "/process-defective"),
                Map.of("lineId", line1, "dispositionCode", "REPAIR_RETURN",
                        "destination", "矩阵返修商家"));
        okJson(fx, post("/api/wms/return-orders/" + id + "/process-defective-lines"),
                Map.of("lines", List.of(Map.of("lineId", line2,
                        "dispositionCode", "REPAIR_RETURN", "destination", "矩阵返修商家"))));

        JsonNode audit = okJson(fx, post("/api/wms/return-orders/" + id + "/request-destruction"),
                Map.of("lineId", line3, "locationId", fx.badLoc().getId(), "confirmed", true));
        assertEquals("PENDING_APPROVAL", audit.path("status").asText());
        assertEquals(1, audit.path("qty").asInt());
    }

    // ---------- 集成连接生命周期/配对/订单池/费用 ----------
    @Test
    void integration_connectionPairingOrderPoolFees_viaRest() throws Exception {
        Fx fx = scenario();
        Cred cred = openConnection(fx, "MX2-ERP-A", "http://callback.test/hook");

        JsonNode pairing = okJson(fx, put("/api/omp/integration/connections/"
                        + cred.connectionId() + "/pairings"),
                Map.of("pairingType", "WAREHOUSE", "externalCode", "EXT-WH",
                        "internalRefId", fx.warehouse().getId(),
                        "internalCode", fx.warehouse().getCode()));
        assertEquals("EXT-WH", pairing.path("externalCode").asText());
        JsonNode pairings = ok(fx, get("/api/omp/integration/connections/"
                + cred.connectionId() + "/pairings"));
        assertEquals(1, pairings.size());

        pushOrder(fx, cred, "MX2-ORD-1", "MX2-ID-1");
        long poolId = poolIdByExternal(fx, "MX2-ORD-1");
        JsonNode released = ok(fx, post("/api/omp/integration/order-pool/" + poolId + "/release"));
        assertEquals("RELEASED", released.path("status").asText());

        var pool = orderPoolRepository.findByTenantIdAndConnectionIdAndExternalOrderNo(
                fx.tenantId(), cred.connectionId(), "MX2-ORD-1").orElseThrow();
        seedFee(fx, "FEE-MX2-ORD-1", FeeDocument.SourceType.OUTBOUND,
                pool.getOutboundOrderId(), pool.getOutboundDocNo());
        JsonNode fees = signedGet(cred, "/openapi/v1/orders/MX2-ORD-1/fees");
        assertEquals(1, fees.size());
        assertEquals("FEE-MX2-ORD-1", fees.get(0).path("feeDocNo").asText());
        assertEquals(1, fees.get(0).path("lines").size());

        pushOrder(fx, cred, "MX2-ORD-2", "MX2-ID-2");
        long pool2Id = poolIdByExternal(fx, "MX2-ORD-2");
        JsonNode rejected = okJson(fx, post("/api/omp/integration/order-pool/" + pool2Id + "/reject"),
                Map.of("reason", "矩阵二运营拒绝"));
        assertEquals("REJECTED", rejected.path("status").asText());

        JsonNode rotated = ok(fx, post("/api/omp/integration/connections/"
                + cred.connectionId() + "/rotate-secret"));
        String newSecret = rotated.path("secret").asText();
        assertNotEquals(cred.secret(), newSecret);
        Cred rotatedCred = new Cred(cred.connectionId(), rotated.path("appKey").asText(), newSecret);
        assertEquals(1, signedGet(rotatedCred, "/openapi/v1/orders/MX2-ORD-1/fees").size());

        assertEquals("SUSPENDED", ok(fx, post("/api/omp/integration/connections/"
                + cred.connectionId() + "/suspend")).path("status").asText());
        assertEquals("ACTIVE", ok(fx, post("/api/omp/integration/connections/"
                + cred.connectionId() + "/activate")).path("status").asText());
        assertEquals("DISABLED", ok(fx, post("/api/omp/integration/connections/"
                + cred.connectionId() + "/disable")).path("status").asText());
    }

    // ---------- 集成预报池/异常/消息 + 开放接口预报费用与取消 ----------
    @Test
    void integration_forecastExceptionMessageAndOpenApi_viaRest() throws Exception {
        Fx fx = scenario();
        callbackStatus = 200;
        Cred cred = openConnection(fx, "MX2-ERP-B", "http://callback.test/hook");

        pushForecast(fx, cred, "/openapi/v1/inbound-forecasts",
                forecastBody(fx, "MX2-IB-1", "MX2-IB-ID-1", fx.sku().getSku(), 5, null));
        long inboundPoolId = forecastPoolIdByExternal(fx, "MX2-IB-1");
        JsonNode inboundReleased = ok(fx,
                post("/api/omp/integration/forecast-pool/" + inboundPoolId + "/release"));
        assertEquals("RELEASED", inboundReleased.path("status").asText());
        var inboundPool = forecastPoolRepository.findById(inboundPoolId).orElseThrow();
        seedFee(fx, "FEE-MX2-IB-1", FeeDocument.SourceType.INBOUND,
                inboundPool.getDocumentId(), inboundPool.getDocumentDocNo());
        JsonNode inboundFees = signedGet(cred, "/openapi/v1/inbound-forecasts/MX2-IB-1/fees");
        assertEquals(1, inboundFees.size());
        assertEquals("FEE-MX2-IB-1", inboundFees.get(0).path("feeDocNo").asText());
        JsonNode inboundCancelled = signedPost(cred, "/openapi/v1/inbound-forecasts/MX2-IB-1/cancel");
        assertEquals("CANCELLED", inboundCancelled.path("outcome").asText());

        pushForecast(fx, cred, "/openapi/v1/return-forecasts",
                forecastBody(fx, "MX2-RI-1", "MX2-RI-ID-1", fx.sku().getSku(), 2, "BUYER"));
        long returnPoolId = forecastPoolIdByExternal(fx, "MX2-RI-1");
        JsonNode returnReleased = ok(fx,
                post("/api/omp/integration/forecast-pool/" + returnPoolId + "/release"));
        assertEquals("RELEASED", returnReleased.path("status").asText());
        var returnPool = forecastPoolRepository.findById(returnPoolId).orElseThrow();
        seedFee(fx, "FEE-MX2-RI-1", FeeDocument.SourceType.RETURN,
                returnPool.getDocumentId(), returnPool.getDocumentDocNo());
        JsonNode returnFees = signedGet(cred, "/openapi/v1/return-forecasts/MX2-RI-1/fees");
        assertEquals(1, returnFees.size());
        assertEquals("FEE-MX2-RI-1", returnFees.get(0).path("feeDocNo").asText());
        JsonNode returnCancel = signedPost(cred, "/openapi/v1/return-forecasts/MX2-RI-1/cancel");
        assertEquals("CANCEL_REJECTED", returnCancel.path("outcome").asText());

        pushForecast(fx, cred, "/openapi/v1/return-forecasts",
                forecastBody(fx, "MX2-RI-2", "MX2-RI-ID-2", fx.sku().getSku(), 1, "BUYER"));
        long rejectPoolId = forecastPoolIdByExternal(fx, "MX2-RI-2");
        JsonNode forecastRejected = okJson(fx,
                post("/api/omp/integration/forecast-pool/" + rejectPoolId + "/reject"),
                Map.of("reason", "矩阵二预报拒绝"));
        assertEquals("REJECTED", forecastRejected.path("status").asText());

        // 未知 SKU 挂起产生接口异常，运营确认出清
        pushUnknownSkuOrder(fx, cred);
        JsonNode exceptions = ok(fx, get("/api/omp/integration/exceptions").param("status", "OPEN"));
        long exceptionId = -1;
        for (JsonNode e : exceptions) {
            if ("SKU_PENDING_REVIEW".equals(e.path("type").asText())) {
                exceptionId = e.path("id").asLong();
            }
        }
        assertTrue(exceptionId > 0, exceptions.toString());
        JsonNode resolved = okJson(fx,
                post("/api/omp/integration/exceptions/" + exceptionId + "/resolve"),
                Map.of("resolution", "矩阵二已核对新品资料"));
        assertEquals("RESOLVED", resolved.path("status").asText());

        // 回调不可重试失败进死信，重放后恢复发送
        callbackStatus = 400;
        ok(fx, post("/api/omp/integration/dispatch"));
        long deadId = deadLetterId(fx);
        JsonNode replayed = ok(fx, post("/api/omp/integration/messages/" + deadId + "/replay"));
        assertNotEquals("DEAD_LETTER", replayed.path("status").asText());
        callbackStatus = 200;
        JsonNode dispatch = ok(fx, post("/api/omp/integration/dispatch"));
        assertTrue(dispatch.path("sent").asInt() >= 1, dispatch.toString());

        // 新事件再进死信后放弃，终态明示
        pushOrder(fx, cred, "MX2-ORD-9", "MX2-ID-9");
        callbackStatus = 400;
        ok(fx, post("/api/omp/integration/dispatch"));
        long dead2Id = deadLetterId(fx);
        JsonNode abandoned = ok(fx, post("/api/omp/integration/messages/" + dead2Id + "/abandon"));
        assertEquals("ABANDONED", abandoned.path("status").asText());
        callbackStatus = 200;
    }

    private Cred openConnection(Fx fx, String source, String callbackUrl) throws Exception {
        JsonNode created = okJson(fx, post("/api/omp/integration/connections"),
                Map.of("customerId", fx.customer().getId(), "sourceSystemCode", source,
                        "warehouseIds", List.of(fx.warehouse().getId()),
                        "directRelease", false, "callbackUrl", callbackUrl));
        long id = created.path("id").asLong();
        JsonNode issued = ok(fx, post("/api/omp/integration/connections/" + id + "/approve"));
        assertEquals("ACTIVE", issued.path("connection").path("status").asText());
        return new Cred(id, issued.path("appKey").asText(), issued.path("secret").asText());
    }

    private MockHttpServletRequestBuilder signed(Cred cred, MockHttpServletRequestBuilder req,
                                                 String body) {
        String ts = String.valueOf(Instant.now().getEpochSecond());
        return req.header("X-App-Key", cred.appKey())
                .header("X-Timestamp", ts)
                .header("X-Signature", CredentialCipher.sign(cred.secret(), ts, body));
    }

    private JsonNode signedGet(Cred cred, String path) throws Exception {
        String body = mockMvc.perform(signed(cred, get(path), ""))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(body).path("data");
    }

    private JsonNode signedPost(Cred cred, String path) throws Exception {
        String body = mockMvc.perform(signed(cred, post(path), ""))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(body).path("data");
    }

    private void pushOrder(Fx fx, Cred cred, String externalNo, String identityKey) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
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
        body.put("lines", List.of(Map.of("externalSku", fx.sku().getSku(), "qty", 1)));
        pushSigned(cred, "/openapi/v1/orders", MAPPER.writeValueAsString(body));
    }

    private void pushUnknownSkuOrder(Fx fx, Cred cred) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("externalOrderNo", "MX2-ORD-UNKNOWN");
        body.put("businessIdentityKey", "MX2-ID-UNKNOWN");
        body.put("externalWarehouseCode", fx.warehouse().getCode());
        body.put("externalChannelCode", fx.channel());
        body.put("recipientZip", "90001");
        body.put("lines", List.of(Map.of("externalSku", "MX2-NEW-SKU", "qty", 1,
                "declaredName", "矩阵新品", "declaredLengthCm", 10, "declaredWidthCm", 10,
                "declaredHeightCm", 10, "declaredWeightKg", 0.5)));
        JsonNode receipt = pushSigned(cred, "/openapi/v1/orders", MAPPER.writeValueAsString(body));
        assertEquals("HELD_SKU_REVIEW", receipt.path("status").asText());
    }

    private Map<String, Object> forecastBody(Fx fx, String externalNo, String identityKey,
                                             String sku, int qty, String returnType) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("externalForecastNo", externalNo);
        body.put("businessIdentityKey", identityKey);
        body.put("externalWarehouseCode", fx.warehouse().getCode());
        body.put("trackingNo", "TRK-" + externalNo);
        if (returnType == null) {
            body.put("arrivalType", "CARTON");
            body.put("expectedArrivalDate", "2026-12-31");
        } else {
            body.put("returnType", returnType);
        }
        body.put("lines", List.of(Map.of("externalSku", sku, "qty", qty)));
        return body;
    }

    private void pushForecast(Fx fx, Cred cred, String path, Map<String, Object> payload)
            throws Exception {
        pushSigned(cred, path, MAPPER.writeValueAsString(payload));
    }

    private JsonNode pushSigned(Cred cred, String path, String body) throws Exception {
        String resp = mockMvc.perform(signed(cred, post(path)
                        .contentType(MediaType.APPLICATION_JSON).content(body), body))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(resp).path("data");
    }

    private long poolIdByExternal(Fx fx, String externalNo) throws Exception {
        JsonNode pool = ok(fx, get("/api/omp/integration/order-pool"));
        for (JsonNode e : pool) {
            if (externalNo.equals(e.path("externalOrderNo").asText())) {
                return e.path("id").asLong();
            }
        }
        throw new AssertionError("order pool entry not found: " + externalNo + " in " + pool);
    }

    private long forecastPoolIdByExternal(Fx fx, String externalNo) throws Exception {
        JsonNode pool = ok(fx, get("/api/omp/integration/forecast-pool"));
        for (JsonNode e : pool) {
            if (externalNo.equals(e.path("externalForecastNo").asText())) {
                return e.path("id").asLong();
            }
        }
        throw new AssertionError("forecast pool entry not found: " + externalNo + " in " + pool);
    }

    private long deadLetterId(Fx fx) throws Exception {
        JsonNode messages = ok(fx, get("/api/omp/integration/messages"));
        long id = -1;
        for (JsonNode m : messages) {
            if ("DEAD_LETTER".equals(m.path("status").asText())) {
                id = m.path("id").asLong();
            }
        }
        assertTrue(id > 0, messages.toString());
        return id;
    }

    private void seedFee(Fx fx, String docNo, FeeDocument.SourceType sourceType,
                         Long sourceId, String sourceDocNo) {
        FeeDocument fee = new FeeDocument();
        fee.setTenantId(fx.tenantId());
        fee.setDocNo(docNo);
        fee.setSourceType(sourceType);
        fee.setSourceId(sourceId);
        fee.setSourceDocNo(sourceDocNo);
        fee.setCustomerId(fx.customer().getId());
        fee.setWarehouseId(fx.warehouse().getId());
        fee.setCurrency("USD");
        fee.setTotalAmount(new BigDecimal("12.5000"));
        fee.setBusinessDate(LocalDate.now());
        fee.setStatus(FeeDocument.Status.BILLED);
        FeeDocumentLine line = new FeeDocumentLine();
        line.setTenantId(fx.tenantId());
        line.setSide(FeeDocumentLine.Side.RECEIVABLE);
        line.setFeeItemName("矩阵二操作费");
        line.setQty(1);
        line.setUnitPrice(new BigDecimal("12.5000"));
        line.setAmount(new BigDecimal("12.5000"));
        fee.getLines().add(line);
        FeeDocumentLine cost = new FeeDocumentLine();
        cost.setTenantId(fx.tenantId());
        cost.setSide(FeeDocumentLine.Side.COST);
        cost.setFeeItemName("成本行不对外");
        cost.setQty(1);
        cost.setUnitPrice(new BigDecimal("9.0000"));
        cost.setAmount(new BigDecimal("9.0000"));
        fee.getLines().add(cost);
        feeDocumentRepository.save(fee);
    }
}
