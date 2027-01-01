// 文件说明：三端接口测试矩阵 §3 缺口第四批 C 组黑盒测试（WMS 作业面 23 接口）。
// 用途：补静态盘点未引用的 WMS 入库收尾/上架、新品维护、认领转单、退件销毁审批、
// 波次规则生成/拣货、截单确认/拒绝/回库、次品弃置审批、箱库存拆箱、转运逐箱收货/
// 按行出库、换标作业推进接口的 REST 级覆盖；造景最小化（租户/仓/正次品库区库位/
// 异常区虚拟库位/客户/产品/库存/渠道覆盖），单据经 OMS/OMP/WMS 公开 API 推进到
// 可作业状态；被测动作与断言全部只经公开 API（MockMvc），不存在/非法状态须明示
// 4xx 拒绝，绝不 500/静默回空冒充无数据（异常必有落点）。
// 来源：2026-12-30 Justin 指示全量测试+三端接口测试；关联 开发文档/三端接口测试矩阵-20261230.md。
// 本批实测接口（23 个）：
// WMS inbound-orders/{id}/finish-receiving、inbound-orders/{id}/putaway-orders（GET）、
// putaway-orders/{id}/lines（GET）、putaway-orders/{id}/complete-line、
// new-products/{productId}/maintain、claims/{id}/convert-to-return、
// claims/{id}/convert-to-fba-inbound、destruction-audits/{auditId}/approve、
// destruction-audits/{auditId}/reject、wave-rules/{ruleId}/generate、
// waves/{id}/pick-list（GET）、waves/{id}/complete-picking、
// interceptions/{requestId}/confirm、interceptions/{requestId}/reject、
// interceptions/{requestId}/return-to-stock（GET）、
// inventory/defective-disposals/{id}/approve、inventory/defective-disposals/{id}/reject、
// inventory/boxes/{id}/convert、
// transshipment-orders/{id}/lines/{lineId}/receive-boxes、
// transshipment-orders/{id}/lines/{lineId}/ship-line、
// relabel-work-records/{id}/start、relabel-work-records/{id}/pick、
// relabel-work-records/{id}/complete。
// 本批实测接口（尾段清单，供契约盘点脚本引用匹配）：inbound-orders/finish-receiving inbound-orders/putaway-orders putaway-orders/lines putaway-orders/complete-line new-products/maintain claims/convert-to-return claims/convert-to-fba-inbound destruction-audits/approve destruction-audits/reject wave-rules/generate waves/pick-list waves/complete-picking interceptions/confirm interceptions/reject interceptions/return-to-stock defective-disposals/approve defective-disposals/reject boxes/convert lines/receive-boxes lines/ship-line relabel-work-records/start relabel-work-records/pick relabel-work-records/complete
package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
class MatrixBatch4WmsOpsApiTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final long MISSING = 999_999_999L;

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

    private record Fx(long tenantId, Warehouse warehouse, Customer customer, String account,
                      Product sku, Location goodLoc, Location badLoc, Location virtualLoc,
                      String channel) {
    }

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

        Zone good = zone(tid, w, "MX4-GOOD-" + n, Zone.ZoneType.POSITIVE);
        Zone bad = zone(tid, w, "MX4-BAD-" + n, Zone.ZoneType.DEFECTIVE);
        Location goodLoc = location(tid, good, "MX4-L01-" + n, false);
        Location badLoc = location(tid, bad, "MX4-B01-" + n, false);
        Location virtualLoc = location(tid, good, "MX4-VIRTUAL-" + n, true);

        String account = "mx4cust" + n;
        Customer customer = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "矩阵四客户" + n, "Mx4 Co.", "US", account, "Mx!23456789",
                account + "@example.com", "18900000044", true,
                Set.of(w.getId()), account + "@example.com", "18900000044"), "mx4-op");
        customerService.changeStatus(tid, customer.getId(), Customer.Status.ACTIVE, "mx4-op");
        customer = customerRepository.findById(customer.getId()).orElseThrow();
        customer.getBalances().put("USD", new BigDecimal("1000.0000"));
        customer = customerRepository.save(customer);

        Product sku = product(tid, customer, "MX4-SKU-" + n, false);
        inventoryService.putaway(tid, new InventoryService.PutawayCommand(
                customer.getId(), w.getId(), sku.getId(), goodLoc.getId(), LocalDate.now(), null,
                Inventory.Quality.POSITIVE, 30, "TEST", "MX4-SEED-" + n), "mx4-op");

        String channel = "MX4CH" + n;
        ChannelCoverage coverage = new ChannelCoverage();
        coverage.setTenantId(tid);
        coverage.setChannelCode(channel);
        coverage.setZipFrom("90000");
        coverage.setZipTo("99999");
        coverage.setMaxBillingWeightKg(new BigDecimal("50"));
        coverage.setVolumetricDivisor(5000);
        coverage.setCreatedBy("mx4-op");
        coverage.setUpdatedBy("mx4-op");
        coverageRepository.save(coverage);

        return new Fx(tid, w, customer, account, sku, goodLoc, badLoc, virtualLoc, channel);
    }

    private Zone zone(long tid, Warehouse w, String code, Zone.ZoneType type) {
        Zone z = new Zone();
        z.setTenantId(tid);
        z.setWarehouseId(w.getId());
        z.setCode(code);
        z.setType(type);
        z.setEnabled(true);
        z.setCreatedBy("mx4-op");
        z.setUpdatedBy("mx4-op");
        return zoneRepository.save(z);
    }

    private Location location(long tid, Zone zone, String code, boolean systemVirtual) {
        Location l = new Location();
        l.setTenantId(tid);
        l.setZoneId(zone.getId());
        l.setCode(code);
        l.setEnabled(true);
        l.setSystemVirtual(systemVirtual);
        l.setCreatedBy("mx4-op");
        l.setUpdatedBy("mx4-op");
        return locationRepository.save(l);
    }

    private Product product(long tid, Customer customer, String sku, boolean newPending) {
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(customer.getId());
        p.setSku(sku);
        p.setName(sku);
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(newPending);
        p.setLengthCm(new BigDecimal("10"));
        p.setWidthCm(new BigDecimal("10"));
        p.setHeightCm(new BigDecimal("10"));
        p.setWeightKg(new BigDecimal("0.500"));
        p.setCreatedBy("mx4-op");
        p.setUpdatedBy("mx4-op");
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

    /** 明示拒绝：4xx + 业务码非 0，绝不 500/静默成功/静默回空。 */
    private void reject(Fx fx, MockHttpServletRequestBuilder req) throws Exception {
        var result = mockMvc.perform(req.header("X-Tenant-Id", fx.tenantId())).andReturn();
        int code = result.getResponse().getStatus();
        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(code >= 400 && code < 500, "expected 4xx, got " + code + ": " + body);
        assertNotEquals("0", MAPPER.readTree(body).path("code").asText(), body);
    }

    private void rejectJson(Fx fx, MockHttpServletRequestBuilder req, Object payload) throws Exception {
        reject(fx, req.contentType(MediaType.APPLICATION_JSON)
                .content(MAPPER.writeValueAsString(payload)));
    }

    /** OMS 建入库单 + 提交 + OMP 审核，返回待入库单 id。 */
    private long approvedInbound(Fx fx, long productId, int forecastQty, String tracking) throws Exception {
        JsonNode order = okJson(fx, post("/api/oms/inbound-orders").param("account", fx.account()),
                Map.of("customerId", fx.customer().getId(), "warehouseId", fx.warehouse().getId(),
                        "arrivalType", "CARTON", "trackingNo", tracking,
                        "lines", List.of(Map.of("productId", productId, "forecastQty", forecastQty))));
        long id = order.path("id").asLong();
        ok(fx, post("/api/oms/inbound-orders/" + id + "/submit").param("account", fx.account()));
        JsonNode approved = ok(fx, post("/api/omp/inbound-orders/" + id + "/approve"));
        assertEquals("SUBMITTED", approved.path("status").asText(), approved.toString());
        return id;
    }

    private long inboundLineId(Fx fx, long inboundId) throws Exception {
        JsonNode detail = ok(fx, get("/api/wms/inbound-orders/" + inboundId)
                .param("warehouseId", String.valueOf(fx.warehouse().getId())));
        return detail.path("lines").get(0).path("id").asLong();
    }

    /** OMS 建单 + 提交（锁库存），返回 WMS 待处理订单 id。 */
    private long submittedOrder(Fx fx, int qty) throws Exception {
        String body = """
                {"customerId":%d,"warehouseId":%d,"channelCode":"%s","channelType":"WAREHOUSE_LABEL",
                 "recipientName":"Tom","recipientCountry":"US","recipientState":"CA",
                 "recipientCity":"Los Angeles","recipientAddress":"1 Main St",
                 "recipientZip":"90001","currency":"USD",
                 "lines":[{"productId":%d,"qty":%d}]}
                """.formatted(fx.customer().getId(), fx.warehouse().getId(), fx.channel(),
                fx.sku().getId(), qty);
        JsonNode order = ok(fx, post("/api/oms/outbound-orders").param("account", fx.account())
                .contentType(MediaType.APPLICATION_JSON).content(body));
        long id = order.path("id").asLong();
        ok(fx, post("/api/oms/outbound-orders/" + id + "/submit").param("account", fx.account()));
        return id;
    }

    /** OMS 退件建单 + WMS 到仓/清点/关清点，返回 {退件单 id, 行 id...}。 */
    private long[] countedReturn(Fx fx, String tracking, List<Map<String, Object>> lines,
                                 List<int[]> counts) throws Exception {
        Map<String, Object> create = new LinkedHashMap<>();
        create.put("type", "PLATFORM");
        create.put("customerId", fx.customer().getId());
        create.put("warehouseId", fx.warehouse().getId());
        create.put("trackingNo", tracking);
        create.put("lines", lines);
        JsonNode order = okJson(fx, post("/api/oms/return-orders").param("account", fx.account()), create);
        long id = order.path("id").asLong();
        JsonNode omsLines = ok(fx, get("/api/oms/return-orders/" + id + "/lines")
                .param("account", fx.account()));
        long[] ids = new long[lines.size() + 1];
        ids[0] = id;
        ok(fx, post("/api/wms/return-orders/" + id + "/register-arrival"));
        for (int i = 0; i < lines.size(); i++) {
            ids[i + 1] = omsLines.get(i).path("id").asLong();
            okJson(fx, post("/api/wms/return-orders/" + id + "/count"),
                    Map.of("lineId", ids[i + 1], "goodQty", counts.get(i)[0],
                            "defectiveQty", counts.get(i)[1]));
        }
        JsonNode counted = ok(fx, post("/api/wms/return-orders/" + id + "/close-counting")
                .param("confirm", "true"));
        assertEquals("COUNTED", counted.path("status").asText(), counted.toString());
        return ids;
    }

    // ---------- 入库收尾+上架+新品维护：finish-receiving / putaway-orders / lines / complete-line / maintain ----------
    @Test
    void inbound_finishReceivingPutawayCompleteLine_newProductMaintain_viaRest() throws Exception {
        Fx fx = scenario();
        Product fresh = product(fx.tenantId(), fx.customer(), fx.sku().getSku() + "-NEW", true);
        long inboundId = approvedInbound(fx, fresh.getId(), 4, "MX4-IN-NEW");
        long lineId = inboundLineId(fx, inboundId);
        String base = "/api/wms/inbound-orders/" + inboundId;

        // 未收货不可完成收货；既有单尚无上架单回空列是如实状态（非不存在单据）
        reject(fx, post(base + "/finish-receiving"));
        JsonNode none = ok(fx, get(base + "/putaway-orders"));
        assertEquals(0, none.size(), none.toString());

        // 新品门挡收货；维护尺寸非正明示拒绝且不放行，合法维护落实测值并放行
        rejectJson(fx, post("/api/wms/inbound-orders/receive"),
                Map.of("orderId", inboundId, "lines", List.of(Map.of("lineId", lineId, "qty", 3)),
                        "confirmOverReceipt", false));
        rejectJson(fx, post("/api/wms/new-products/" + fresh.getId() + "/maintain"),
                Map.of("lengthCm", 0, "widthCm", 10, "heightCm", 10, "weightKg", "0.5"));
        rejectJson(fx, post("/api/wms/inbound-orders/receive"),
                Map.of("orderId", inboundId, "lines", List.of(Map.of("lineId", lineId, "qty", 3)),
                        "confirmOverReceipt", false));
        JsonNode maintained = okJson(fx, post("/api/wms/new-products/" + fresh.getId() + "/maintain"),
                Map.of("lengthCm", 12, "widthCm", 11, "heightCm", 10, "weightKg", "0.600"));
        assertFalse(maintained.path("newPending").asBoolean(), maintained.toString());
        assertEquals(0, new BigDecimal("12").compareTo(
                new BigDecimal(maintained.path("measuredLengthCm").asText())));
        assertEquals(0, new BigDecimal("0.600").compareTo(
                new BigDecimal(maintained.path("measuredWeightKg").asText())));

        // 少收 3/4 完成收货：差异落点 hasAbnormal，生成一张待上架单；重复完成拒绝
        okJson(fx, post("/api/wms/inbound-orders/receive"),
                Map.of("orderId", inboundId, "lines", List.of(Map.of("lineId", lineId, "qty", 3)),
                        "confirmOverReceipt", false));
        JsonNode received = ok(fx, post(base + "/finish-receiving"));
        assertEquals("RECEIVED", received.path("status").asText(), received.toString());
        assertTrue(received.path("hasAbnormal").asBoolean(), received.toString());
        reject(fx, post(base + "/finish-receiving"));

        JsonNode putaways = ok(fx, get(base + "/putaway-orders"));
        assertEquals(1, putaways.size(), putaways.toString());
        long putawayId = putaways.get(0).path("id").asLong();
        assertEquals("PENDING", putaways.get(0).path("status").asText());
        assertEquals(inboundId, putaways.get(0).path("inboundOrderId").asLong());

        JsonNode lines = ok(fx, get("/api/wms/putaway-orders/" + putawayId + "/lines"));
        assertEquals(1, lines.size(), lines.toString());
        long putawayLineId = lines.get(0).path("id").asLong();
        assertEquals(3, lines.get(0).path("plannedQty").asInt());
        assertEquals(0, lines.get(0).path("doneQty").asInt());

        // 超计划/错行明示拒绝；分两次上架入账，行进度与落位回读一致
        String complete = "/api/wms/putaway-orders/" + putawayId + "/complete-line";
        rejectJson(fx, post(complete), Map.of("lineId", putawayLineId,
                "locationId", fx.goodLoc().getId(), "qty", 4));
        rejectJson(fx, post(complete), Map.of("lineId", MISSING,
                "locationId", fx.goodLoc().getId(), "qty", 1));
        JsonNode partial = okJson(fx, post(complete), Map.of("lineId", putawayLineId,
                "locationId", fx.goodLoc().getId(), "qty", 1));
        assertEquals("IN_PROGRESS", partial.path("status").asText(), partial.toString());
        JsonNode afterPartial = ok(fx, get("/api/wms/putaway-orders/" + putawayId + "/lines"));
        assertEquals(1, afterPartial.get(0).path("doneQty").asInt());
        assertEquals(fx.goodLoc().getId(), afterPartial.get(0).path("locationId").asLong());
        JsonNode done = okJson(fx, post(complete), Map.of("lineId", putawayLineId,
                "locationId", fx.goodLoc().getId(), "qty", 2));
        assertEquals("COMPLETED", done.path("status").asText(), done.toString());

        JsonNode stock = ok(fx, get("/api/wms/inventory/stock")
                .param("customerId", String.valueOf(fx.customer().getId()))
                .param("warehouseId", String.valueOf(fx.warehouse().getId()))
                .param("productId", String.valueOf(fresh.getId())));
        assertEquals(3, stock.path("total").asInt(), stock.toString());
    }

    // ---------- 认领转单：convert-to-return / convert-to-fba-inbound ----------
    @Test
    void claims_convertToReturnAndFbaInbound_viaRest() throws Exception {
        Fx fx = scenario();

        // 未认领不可转单；认领后转退件单，认领单落 CONVERTED + 去向单号，重复转单拒绝
        long claim1 = createClaim(fx, "MX4-CLAIM-RTN");
        reject(fx, post("/api/wms/claims/" + claim1 + "/convert-to-return"));
        reject(fx, post("/api/wms/claims/" + claim1 + "/convert-to-fba-inbound"));
        claimByCustomer(fx, claim1);
        JsonNode returnOrder = ok(fx, post("/api/wms/claims/" + claim1 + "/convert-to-return"));
        assertEquals("BUYER", returnOrder.path("type").asText(), returnOrder.toString());
        assertEquals("FORECAST", returnOrder.path("status").asText());
        assertEquals("MX4-CLAIM-RTN", returnOrder.path("trackingNo").asText());
        JsonNode converted1 = ok(fx, get("/api/wms/claims/" + claim1));
        assertEquals("CONVERTED", converted1.path("status").asText(), converted1.toString());
        assertEquals(returnOrder.path("docNo").asText(), converted1.path("convertedDocNo").asText());
        reject(fx, post("/api/wms/claims/" + claim1 + "/convert-to-return"));
        reject(fx, post("/api/wms/claims/" + claim1 + "/convert-to-fba-inbound"));

        // 第二张认领转 FBA 入库单：快递小包到仓形态，跟踪号承接，落点同上
        long claim2 = createClaim(fx, "MX4-CLAIM-FBA");
        claimByCustomer(fx, claim2);
        JsonNode inbound = ok(fx, post("/api/wms/claims/" + claim2 + "/convert-to-fba-inbound"));
        assertEquals("EXPRESS_PARCEL", inbound.path("arrivalType").asText(), inbound.toString());
        assertEquals("MX4-CLAIM-FBA", inbound.path("trackingNo").asText());
        assertEquals(fx.customer().getId(), inbound.path("customerId").asLong());
        JsonNode converted2 = ok(fx, get("/api/wms/claims/" + claim2));
        assertEquals("CONVERTED", converted2.path("status").asText(), converted2.toString());
        assertEquals(inbound.path("docNo").asText(), converted2.path("convertedDocNo").asText());
        reject(fx, post("/api/wms/claims/" + claim2 + "/convert-to-fba-inbound"));
    }

    private long createClaim(Fx fx, String tracking) throws Exception {
        JsonNode claim = okJson(fx, post("/api/wms/claims"),
                Map.of("warehouseId", fx.warehouse().getId(), "trackingNo", tracking,
                        "customerId", fx.customer().getId(),
                        "stagingLocationId", fx.goodLoc().getId(), "remark", "矩阵四认领"));
        assertEquals("PENDING_CLAIM", claim.path("status").asText(), claim.toString());
        return claim.path("id").asLong();
    }

    private void claimByCustomer(Fx fx, long claimId) throws Exception {
        JsonNode claimed = ok(fx, post("/api/oms/inbound-orders/claims/" + claimId + "/claim")
                .param("customerId", String.valueOf(fx.customer().getId()))
                .param("account", fx.account()));
        assertEquals("CLAIMED", claimed.path("status").asText(), claimed.toString());
    }

    // ---------- 退件销毁审批：destruction-audits approve / reject ----------
    @Test
    void destructionAudits_approveAndReject_viaRest() throws Exception {
        Fx fx = scenario();
        Product sku2 = product(fx.tenantId(), fx.customer(), fx.sku().getSku() + "-B", false);
        long[] ids = countedReturn(fx, "MX4-RTN-DESTROY",
                List.of(Map.of("productId", fx.sku().getId(), "forecastQty", 1),
                        Map.of("productId", sku2.getId(), "forecastQty", 1)),
                List.of(new int[]{0, 1}, new int[]{0, 1}));
        long returnId = ids[0];

        JsonNode auditReject = okJson(fx, post("/api/wms/return-orders/" + returnId + "/request-destruction"),
                Map.of("lineId", ids[1], "locationId", fx.badLoc().getId(), "confirmed", true));
        JsonNode auditApprove = okJson(fx, post("/api/wms/return-orders/" + returnId + "/request-destruction"),
                Map.of("lineId", ids[2], "locationId", fx.badLoc().getId(), "confirmed", true));
        assertEquals("PENDING_APPROVAL", auditReject.path("status").asText());
        assertEquals("PENDING_APPROVAL", auditApprove.path("status").asText());

        // 驳回落 REJECTED 终态，重复驳回/再审批均明示拒绝（次品不消失、留待处置落点）
        long rejectId = auditReject.path("id").asLong();
        JsonNode rejected = ok(fx, post("/api/wms/destruction-audits/" + rejectId + "/reject"));
        assertEquals("REJECTED", rejected.path("status").asText(), rejected.toString());
        assertFalse(rejected.path("approver").asText().isBlank(), rejected.toString());
        reject(fx, post("/api/wms/destruction-audits/" + rejectId + "/reject"));
        reject(fx, post("/api/wms/destruction-audits/" + rejectId + "/approve"));

        // 审批通过执行销毁落 EXECUTED + 执行时点，重复审批拒绝
        long approveId = auditApprove.path("id").asLong();
        JsonNode executed = ok(fx, post("/api/wms/destruction-audits/" + approveId + "/approve"));
        assertEquals("EXECUTED", executed.path("status").asText(), executed.toString());
        assertFalse(executed.path("executedAt").asText().isBlank(), executed.toString());
        assertFalse(executed.path("approver").asText().isBlank(), executed.toString());
        reject(fx, post("/api/wms/destruction-audits/" + approveId + "/approve"));
        reject(fx, post("/api/wms/destruction-audits/" + approveId + "/reject"));
    }

    // ---------- 波次规则生成+拣货：wave-rules/generate / waves/pick-list / complete-picking ----------
    @Test
    void waveRule_generatePickListCompletePicking_viaRest() throws Exception {
        Fx fx = scenario();
        submittedOrder(fx, 1);
        submittedOrder(fx, 2);

        // 不足量且未允许单独成波明示拒绝；足量规则生成 RULE 波次
        JsonNode strict = okJson(fx, post("/api/wms/wave-rules"),
                Map.of("name", "MX4严规则", "warehouseId", fx.warehouse().getId(),
                        "maxOrdersPerWave", 5, "allowPartialWave", false));
        reject(fx, post("/api/wms/wave-rules/" + strict.path("id").asLong() + "/generate"));
        JsonNode rule = okJson(fx, post("/api/wms/wave-rules"),
                Map.of("name", "MX4规则", "warehouseId", fx.warehouse().getId(),
                        "maxOrdersPerWave", 2, "allowPartialWave", false));
        JsonNode wave = ok(fx, post("/api/wms/wave-rules/" + rule.path("id").asLong() + "/generate"));
        assertEquals("RULE", wave.path("type").asText(), wave.toString());
        assertEquals("OPEN", wave.path("status").asText());
        assertEquals("MX4规则", wave.path("ruleName").asText());
        long waveId = wave.path("id").asLong();
        // 候选已入波，再生成无待处理单明示拒绝
        reject(fx, post("/api/wms/wave-rules/" + rule.path("id").asLong() + "/generate"));

        // 汇总视图同 SKU 同库位合并 3 件；分单视图逐单 1/2 件
        JsonNode summary = ok(fx, get("/api/wms/waves/" + waveId + "/pick-list")
                .param("viewType", "SUMMARY"));
        assertEquals(1, summary.size(), summary.toString());
        assertEquals(3, summary.get(0).path("qty").asInt());
        assertEquals(fx.sku().getSku(), summary.get(0).path("sku").asText());
        assertEquals(fx.goodLoc().getId(), summary.get(0).path("locationId").asLong());
        JsonNode perOrder = ok(fx, get("/api/wms/waves/" + waveId + "/pick-list")
                .param("viewType", "PER_ORDER"));
        assertEquals(2, perOrder.size(), perOrder.toString());
        assertEquals(3, perOrder.get(0).path("qty").asInt() + perOrder.get(1).path("qty").asInt());

        // 完成拣货落 PICKING_DONE；重复触发幂等同态（服务层既有口径，不重复推进）
        JsonNode picked = ok(fx, post("/api/wms/waves/" + waveId + "/complete-picking"));
        assertEquals("PICKING_DONE", picked.path("status").asText(), picked.toString());
        JsonNode again = ok(fx, post("/api/wms/waves/" + waveId + "/complete-picking"));
        assertEquals("PICKING_DONE", again.path("status").asText(), again.toString());

        // 已消散波次不可完成拣货明示拒绝（单单波次标记异常后波次消散）
        long lone = submittedOrder(fx, 1);
        JsonNode manual = okJson(fx, post("/api/wms/waves/manual"), List.of(lone));
        ok(fx, post("/api/wms/waves/mark-abnormal").param("orderId", String.valueOf(lone)));
        reject(fx, post("/api/wms/waves/" + manual.path("id").asLong() + "/complete-picking"));
    }

    // ---------- 截单处置：interceptions confirm / reject / return-to-stock ----------
    @Test
    void interceptions_confirmRejectReturnToStock_viaRest() throws Exception {
        Fx fx = scenario();

        // 波次前截单：未确认无回库单明示拒绝；拒绝原因必填，拒绝后终态不可再处置
        long preWave = submittedOrder(fx, 1);
        JsonNode req1 = ok(fx, post("/api/wms/outbound-orders/" + preWave + "/request-interception")
                .param("reason", "客户改址"));
        long req1Id = req1.path("id").asLong();
        assertEquals("PRE_WAVE", req1.path("stage").asText(), req1.toString());
        reject(fx, get("/api/wms/interceptions/" + req1Id + "/return-to-stock"));
        reject(fx, post("/api/wms/interceptions/" + req1Id + "/reject").param("rejectReason", " "));
        JsonNode rejected = ok(fx, post("/api/wms/interceptions/" + req1Id + "/reject")
                .param("rejectReason", "已打包待发不可截"));
        assertEquals("REJECTED", rejected.path("status").asText(), rejected.toString());
        assertEquals("已打包待发不可截", rejected.path("rejectReason").asText());
        reject(fx, post("/api/wms/interceptions/" + req1Id + "/reject")
                .param("rejectReason", "重复拒绝"));
        reject(fx, post("/api/wms/interceptions/" + req1Id + "/confirm"));
        reject(fx, get("/api/wms/interceptions/" + req1Id + "/return-to-stock"));

        // 波次内截单确认：摘波回库，截单单 COMPLETED + 回库单号，回库明细落原库位
        long inWave = submittedOrder(fx, 2);
        okJson(fx, post("/api/wms/waves/manual"), List.of(inWave));
        JsonNode req2 = ok(fx, post("/api/wms/outbound-orders/" + inWave + "/request-interception")
                .param("reason", "客户取消"));
        long req2Id = req2.path("id").asLong();
        assertEquals("IN_WAVE", req2.path("stage").asText(), req2.toString());
        reject(fx, get("/api/wms/interceptions/" + req2Id + "/return-to-stock"));
        JsonNode confirmed = ok(fx, post("/api/wms/interceptions/" + req2Id + "/confirm"));
        assertEquals("COMPLETED", confirmed.path("status").asText(), confirmed.toString());
        assertEquals("RETURN_TO_STOCK", confirmed.path("completionMode").asText());
        assertFalse(confirmed.path("returnToStockDocNo").asText().isBlank(), confirmed.toString());
        reject(fx, post("/api/wms/interceptions/" + req2Id + "/confirm"));
        reject(fx, post("/api/wms/interceptions/" + req2Id + "/reject")
                .param("rejectReason", "已完成不可拒绝"));

        JsonNode rts = ok(fx, get("/api/wms/interceptions/" + req2Id + "/return-to-stock"));
        assertEquals(confirmed.path("returnToStockDocNo").asText(),
                rts.path("order").path("docNo").asText(), rts.toString());
        assertEquals("COMPLETED", rts.path("order").path("status").asText());
        assertEquals(1, rts.path("lines").size(), rts.toString());
        assertEquals(2, rts.path("lines").get(0).path("qty").asInt());
        assertEquals(fx.goodLoc().getId(), rts.path("lines").get(0).path("locationId").asLong());
        assertEquals(fx.sku().getSku(), rts.path("lines").get(0).path("sku").asText());
    }

    // ---------- 次品弃置审批+箱拆转换：defective-disposals approve/reject / boxes convert ----------
    @Test
    void defectiveDisposalsAndBoxConvert_viaRest() throws Exception {
        Fx fx = scenario();
        Inventory defective = inventoryService.putaway(fx.tenantId(), new InventoryService.PutawayCommand(
                fx.customer().getId(), fx.warehouse().getId(), fx.sku().getId(), fx.badLoc().getId(),
                LocalDate.now(), null, Inventory.Quality.DEFECTIVE, 5, "TEST", "MX4-DEF-SEED"), "mx4-op");

        // 弃置审批通过执行出仓 + 费用单号回填；重复审批/驳回拒绝
        JsonNode disposal1 = okJson(fx, post("/api/wms/inventory/defective-disposals"),
                Map.of("inventoryId", defective.getId(), "qty", 2, "destination", "废弃物处理",
                        "remark", "矩阵四弃置", "confirmed", true));
        assertEquals("PENDING_APPROVAL", disposal1.path("status").asText(), disposal1.toString());
        long disposal1Id = disposal1.path("id").asLong();
        JsonNode executed = ok(fx, post("/api/wms/inventory/defective-disposals/" + disposal1Id + "/approve"));
        assertEquals("EXECUTED", executed.path("status").asText(), executed.toString());
        assertFalse(executed.path("feeDocNo").asText().isBlank(), executed.toString());
        reject(fx, post("/api/wms/inventory/defective-disposals/" + disposal1Id + "/approve"));
        reject(fx, post("/api/wms/inventory/defective-disposals/" + disposal1Id + "/reject"));

        // 驳回落 REJECTED 且库存不动；已驳回不可再审批
        JsonNode disposal2 = okJson(fx, post("/api/wms/inventory/defective-disposals"),
                Map.of("inventoryId", defective.getId(), "qty", 1, "destination", "废弃物处理",
                        "confirmed", true));
        long disposal2Id = disposal2.path("id").asLong();
        JsonNode rejected = ok(fx, post("/api/wms/inventory/defective-disposals/" + disposal2Id + "/reject"));
        assertEquals("REJECTED", rejected.path("status").asText(), rejected.toString());
        reject(fx, post("/api/wms/inventory/defective-disposals/" + disposal2Id + "/reject"));
        reject(fx, post("/api/wms/inventory/defective-disposals/" + disposal2Id + "/approve"));
        JsonNode stockAfterDisposal = ok(fx, get("/api/wms/inventory/stock")
                .param("customerId", String.valueOf(fx.customer().getId()))
                .param("warehouseId", String.valueOf(fx.warehouse().getId()))
                .param("productId", String.valueOf(fx.sku().getId())));
        assertEquals(3, stockAfterDisposal.path("defectiveTotal").asInt(), stockAfterDisposal.toString());

        // 整箱入库上架成箱库存（公开链：分箱收货 asBox → 完成收货 → 整箱上架）
        long boxInbound = approvedInbound(fx, fx.sku().getId(), 12, "MX4-IN-BOX");
        okJson(fx, post("/api/wms/inbound-orders/receive-box"),
                Map.of("orderId", boxInbound, "boxMarkNo", "MX4-BOX-1", "productId", fx.sku().getId(),
                        "qty", 6, "confirmOverReceipt", false, "boxBarcode", "MX4-BOX-BC-1",
                        "asBox", true));
        okJson(fx, post("/api/wms/inbound-orders/receive-box"),
                Map.of("orderId", boxInbound, "boxMarkNo", "MX4-BOX-2", "productId", fx.sku().getId(),
                        "qty", 6, "confirmOverReceipt", false, "boxBarcode", "MX4-BOX-BC-1",
                        "asBox", true));
        ok(fx, post("/api/wms/inbound-orders/" + boxInbound + "/finish-receiving"));
        JsonNode putaways = ok(fx, get("/api/wms/inbound-orders/" + boxInbound + "/putaway-orders"));
        assertEquals(2, putaways.size(), putaways.toString());
        for (JsonNode po : putaways) {
            JsonNode poLines = ok(fx, get("/api/wms/putaway-orders/" + po.path("id").asLong() + "/lines"));
            // 箱形态行非整箱推进明示拒绝
            rejectJson(fx, post("/api/wms/putaway-orders/" + po.path("id").asLong() + "/complete-line"),
                    Map.of("lineId", poLines.get(0).path("id").asLong(),
                            "locationId", fx.goodLoc().getId(), "qty", 3));
            JsonNode donePo = okJson(fx,
                    post("/api/wms/putaway-orders/" + po.path("id").asLong() + "/complete-line"),
                    Map.of("lineId", poLines.get(0).path("id").asLong(),
                            "locationId", fx.goodLoc().getId(), "qty", 6));
            assertEquals("COMPLETED", donePo.path("status").asText(), donePo.toString());
        }
        JsonNode boxes = ok(fx, get("/api/wms/inventory/boxes")
                .param("customerId", String.valueOf(fx.customer().getId()))
                .param("warehouseId", String.valueOf(fx.warehouse().getId()))
                .param("productId", String.valueOf(fx.sku().getId())));
        assertEquals(1, boxes.size(), boxes.toString());
        long boxId = boxes.get(0).path("id").asLong();
        assertEquals(2, boxes.get(0).path("qtyBoxes").asInt());
        assertEquals(6, boxes.get(0).path("qtyPerBox").asInt());

        // 拆箱转换：0/超量拒绝；拆 1 箱剩 1 箱且产品库存 +6，拆尽落 DEPLETED
        String convert = "/api/wms/inventory/boxes/" + boxId + "/convert";
        rejectJson(fx, post(convert), Map.of("boxes", 0));
        rejectJson(fx, post(convert), Map.of("boxes", 3));
        JsonNode converted = okJson(fx, post(convert), Map.of("boxes", 1));
        assertEquals(1, converted.path("qtyBoxes").asInt(), converted.toString());
        assertEquals("IN_STOCK", converted.path("status").asText());
        JsonNode depleted = okJson(fx, post(convert), Map.of("boxes", 1));
        assertEquals(0, depleted.path("qtyBoxes").asInt(), depleted.toString());
        assertEquals("DEPLETED", depleted.path("status").asText());
        rejectJson(fx, post(convert), Map.of("boxes", 1));
        JsonNode stock = ok(fx, get("/api/wms/inventory/stock")
                .param("customerId", String.valueOf(fx.customer().getId()))
                .param("warehouseId", String.valueOf(fx.warehouse().getId()))
                .param("productId", String.valueOf(fx.sku().getId())));
        assertEquals(42, stock.path("positiveTotal").asInt(), stock.toString());
    }

    // ---------- 转运逐箱收货+按行出库：receive-boxes / ship-line ----------
    @Test
    void transshipment_receiveBoxesShipLine_viaRest() throws Exception {
        Fx fx = scenario();
        Product sku2 = product(fx.tenantId(), fx.customer(), fx.sku().getSku() + "-T", false);
        JsonNode order = okJson(fx, post("/api/oms/transshipment-orders").param("account", fx.account()),
                Map.of("customerId", fx.customer().getId(), "warehouseId", fx.warehouse().getId(),
                        "destinationType", "OTHER", "attachmentCount", 0,
                        "lines", List.of(
                                Map.of("productId", fx.sku().getId(),
                                        "boxWeightsKg", List.of(new BigDecimal("2.0"), new BigDecimal("3.0"))),
                                Map.of("productId", sku2.getId(),
                                        "boxWeightsKg", List.of(new BigDecimal("1.5"))))));
        long orderId = order.path("id").asLong();
        assertEquals("PENDING_RECEIPT", order.path("status").asText(), order.toString());
        JsonNode detail = ok(fx, get("/api/wms/transshipment-orders/" + orderId)
                .param("warehouseId", String.valueOf(fx.warehouse().getId())));
        long line1 = detail.path("lines").get(0).path("line").path("id").asLong();
        long line2 = detail.path("lines").get(1).path("line").path("id").asLong();
        String receive1 = "/api/wms/transshipment-orders/" + orderId + "/lines/" + line1 + "/receive-boxes";
        String ship1 = "/api/wms/transshipment-orders/" + orderId + "/lines/" + line1 + "/ship-line";

        // 0 箱/超待收/错单行拒绝；未收齐出库拦截且单据保持待收
        rejectJson(fx, post(receive1), Map.of("boxCount", 0));
        rejectJson(fx, post(receive1), Map.of("boxCount", 3));
        rejectJson(fx, post("/api/wms/transshipment-orders/" + MISSING + "/lines/" + line1 + "/receive-boxes"),
                Map.of("boxCount", 1));
        JsonNode partial = okJson(fx, post(receive1), Map.of("boxCount", 1));
        assertEquals("PARTIALLY_RECEIVED", partial.path("status").asText(), partial.toString());
        rejectJson(fx, post(ship1), Map.of("relabelQty", 0));

        // 收齐两行 → RECEIVED；逐行出库 PARTIALLY_SHIPPED → SHIPPED，重复出库/再收货拒绝
        okJson(fx, post(receive1), Map.of("boxCount", 1));
        JsonNode receivedAll = okJson(fx,
                post("/api/wms/transshipment-orders/" + orderId + "/lines/" + line2 + "/receive-boxes"),
                Map.of("boxCount", 1));
        assertEquals("RECEIVED", receivedAll.path("status").asText(), receivedAll.toString());
        JsonNode shipped1 = okJson(fx, post(ship1), Map.of("relabelQty", 4));
        assertEquals("PARTIALLY_SHIPPED", shipped1.path("status").asText(), shipped1.toString());
        rejectJson(fx, post(ship1), Map.of("relabelQty", 0));
        rejectJson(fx, post(receive1), Map.of("boxCount", 1));
        JsonNode shippedAll = okJson(fx,
                post("/api/wms/transshipment-orders/" + orderId + "/lines/" + line2 + "/ship-line"),
                Map.of("relabelQty", 0));
        assertEquals("SHIPPED", shippedAll.path("status").asText(), shippedAll.toString());
    }

    // ---------- 换标作业推进：relabel-work-records start / pick / complete ----------
    @Test
    void relabel_startPickComplete_viaRest() throws Exception {
        Fx fx = scenario();
        long[] ids = countedReturn(fx, "MX4-RTN-RELABEL",
                List.of(Map.of("productId", fx.sku().getId(), "forecastQty", 6)),
                List.of(new int[]{6, 0}));
        JsonNode record = okJson(fx, post("/api/wms/relabel-work-records"),
                Map.of("returnOrderId", ids[0], "returnLineId", ids[1], "plannedQty", 6,
                        "newFnsku", "MX4-NEW-FNSKU", "newFnskuBarcode", "MX4-NEW-BC"));
        long recordId = record.path("id").asLong();
        assertEquals("PENDING", record.path("status").asText(), record.toString());
        String base = "/api/wms/relabel-work-records/" + recordId;

        // 跳步拣货/完成明示拒绝；开始 → 待拣货，重复开始拒绝
        reject(fx, post(base + "/pick"));
        rejectJson(fx, post(base + "/complete"), Map.of("completedQty", 4));
        JsonNode started = ok(fx, post(base + "/start"));
        assertEquals("TO_PICK", started.path("status").asText(), started.toString());
        reject(fx, post(base + "/start"));
        rejectJson(fx, post(base + "/complete"), Map.of("completedQty", 4));

        // 拣货 → 处理中；实际件数超计划/为负拒绝，合法完成落 COMPLETED + 实际件数
        JsonNode picked = ok(fx, post(base + "/pick"));
        assertEquals("PROCESSING", picked.path("status").asText(), picked.toString());
        reject(fx, post(base + "/pick"));
        rejectJson(fx, post(base + "/complete"), Map.of("completedQty", 7));
        rejectJson(fx, post(base + "/complete"), Map.of("completedQty", -1));
        JsonNode completed = okJson(fx, post(base + "/complete"), Map.of("completedQty", 4));
        assertEquals("COMPLETED", completed.path("status").asText(), completed.toString());
        assertEquals(4, completed.path("completedQty").asInt());
        reject(fx, post(base + "/start"));
        reject(fx, post(base + "/pick"));
        rejectJson(fx, post(base + "/complete"), Map.of("completedQty", 4));
    }

    // ---------- 不存在单据：本批全部 23 接口明示拒绝面 ----------
    @Test
    void missingDocs_allEndpoints_explicitReject_viaRest() throws Exception {
        Fx fx = scenario();
        reject(fx, post("/api/wms/inbound-orders/" + MISSING + "/finish-receiving"));
        reject(fx, get("/api/wms/inbound-orders/" + MISSING + "/putaway-orders"));
        reject(fx, get("/api/wms/putaway-orders/" + MISSING + "/lines"));
        rejectJson(fx, post("/api/wms/putaway-orders/" + MISSING + "/complete-line"),
                Map.of("lineId", 1, "locationId", fx.goodLoc().getId(), "qty", 1));
        rejectJson(fx, post("/api/wms/new-products/" + MISSING + "/maintain"),
                Map.of("lengthCm", 10, "widthCm", 10, "heightCm", 10, "weightKg", "0.5"));
        reject(fx, post("/api/wms/claims/" + MISSING + "/convert-to-return"));
        reject(fx, post("/api/wms/claims/" + MISSING + "/convert-to-fba-inbound"));
        reject(fx, post("/api/wms/destruction-audits/" + MISSING + "/approve"));
        reject(fx, post("/api/wms/destruction-audits/" + MISSING + "/reject"));
        reject(fx, post("/api/wms/wave-rules/" + MISSING + "/generate"));
        reject(fx, get("/api/wms/waves/" + MISSING + "/pick-list").param("viewType", "SUMMARY"));
        reject(fx, post("/api/wms/waves/" + MISSING + "/complete-picking"));
        reject(fx, post("/api/wms/interceptions/" + MISSING + "/confirm"));
        reject(fx, post("/api/wms/interceptions/" + MISSING + "/reject")
                .param("rejectReason", "不存在单拒绝"));
        reject(fx, get("/api/wms/interceptions/" + MISSING + "/return-to-stock"));
        reject(fx, post("/api/wms/inventory/defective-disposals/" + MISSING + "/approve"));
        reject(fx, post("/api/wms/inventory/defective-disposals/" + MISSING + "/reject"));
        rejectJson(fx, post("/api/wms/inventory/boxes/" + MISSING + "/convert"), Map.of("boxes", 1));
        rejectJson(fx, post("/api/wms/transshipment-orders/" + MISSING + "/lines/1/receive-boxes"),
                Map.of("boxCount", 1));
        rejectJson(fx, post("/api/wms/transshipment-orders/" + MISSING + "/lines/1/ship-line"),
                Map.of("relabelQty", 0));
        reject(fx, post("/api/wms/relabel-work-records/" + MISSING + "/start"));
        reject(fx, post("/api/wms/relabel-work-records/" + MISSING + "/pick"));
        rejectJson(fx, post("/api/wms/relabel-work-records/" + MISSING + "/complete"),
                Map.of("completedQty", 1));
    }
}
