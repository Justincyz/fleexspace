package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.domain.ReturnLine;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.inbound.repo.ReturnLineRepository;
import com.fleexspace.inbound.repo.ReturnOrderRepository;
import com.fleexspace.inventory.repo.InventoryRepository;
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
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.domain.TransshipmentOrder;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.repo.TransshipmentOrderRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 深挖三十五轮（§154 接续）：全局订单非认领面（到货/出库/备货/退件统一监管
 * 列表+详情）、退件逐行选位（候选库位面 + 逐行批量上架原子面）、物流商
 * 打单凭证保险库口径守卫（响应永不回显凭证字段）。TDD 先红后绿。
 */
@AutoConfigureMockMvc
class DeepSweep35Test extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "d35-op";
    private final ObjectMapper json = new ObjectMapper();

    @Autowired MockMvc mockMvc;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired CustomerRepository customerRepository;
    @Autowired ZoneRepository zoneRepository;
    @Autowired LocationRepository locationRepository;
    @Autowired InboundOrderRepository inboundRepository;
    @Autowired OutboundOrderRepository outboundRepository;
    @Autowired TransshipmentOrderRepository transshipmentRepository;
    @Autowired ReturnOrderRepository returnOrderRepository;
    @Autowired ReturnLineRepository returnLineRepository;
    @Autowired InventoryRepository inventoryRepository;
    @Autowired ProductRepository productRepository;

    private long tenant() {
        return 990_350_000L + SEQ.incrementAndGet();
    }

    private JsonNode call(MockHttpServletRequestBuilder req, long tid) throws Exception {
        String resp = mockMvc.perform(req.header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return json.readTree(resp);
    }

    private JsonNode callErr(MockHttpServletRequestBuilder req, long tid) throws Exception {
        String resp = mockMvc.perform(req.header("X-Tenant-Id", tid))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return json.readTree(resp);
    }

    private Warehouse warehouse(long tid, String code) {
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode(code);
        w.setName(code + "仓");
        w.setCurrency("USD");
        w.setTimezone("UTC");
        w.setCreatedBy(OP);
        w.setUpdatedBy(OP);
        return warehouseRepository.save(w);
    }

    private Customer customer(long tid, String code) {
        Customer c = new Customer();
        c.setTenantId(tid);
        c.setCode(code);
        c.setName(code + "客户");
        c.setAdminAccount(code.toLowerCase() + "-admin");
        c.setStatus(Customer.Status.ACTIVE);
        c.setCreatedBy(OP);
        c.setUpdatedBy(OP);
        return customerRepository.save(c);
    }

    @Test
    void globalOrders_fourKindsListDetailAndFilters() throws Exception {
        long tid = tenant();
        Warehouse wh = warehouse(tid, "D35WH01");
        Customer cust = customer(tid, "D35CUST");

        InboundOrder inbound = new InboundOrder();
        inbound.setTenantId(tid);
        inbound.setDocNo("D35-IN-001");
        inbound.setCustomerId(cust.getId());
        inbound.setWarehouseId(wh.getId());
        inbound.setArrivalType(InboundOrder.ArrivalType.CARTON);
        inbound.setTrackingNo("D35-TRK-IN");
        inbound.setStatus(InboundOrder.Status.RECEIVING);
        inbound.setCreatedBy(OP);
        inbound.setUpdatedBy(OP);
        inbound = inboundRepository.save(inbound);

        OutboundOrder outbound = new OutboundOrder();
        outbound.setTenantId(tid);
        outbound.setDocNo("D35-OUT-001");
        outbound.setCustomerId(cust.getId());
        outbound.setWarehouseId(wh.getId());
        outbound.setChannelCode("D35-CH");
        outbound.setOmsStatus(OutboundOrder.OmsStatus.WAREHOUSE_PROCESSING);
        outbound.setWmsStatus(OutboundOrder.WmsStatus.PICKING);
        outbound.setRoutingCarrier("UPS");
        outbound.setRoutingZone(2);
        outbound.setRoutingTrace("D35 选仓留痕");
        outbound.setCreatedBy(OP);
        outbound.setUpdatedBy(OP);
        outbound = outboundRepository.save(outbound);

        TransshipmentOrder stocking = new TransshipmentOrder();
        stocking.setTenantId(tid);
        stocking.setDocNo("D35-STK-001");
        stocking.setCustomerId(cust.getId());
        stocking.setWarehouseId(wh.getId());
        stocking.setDestinationType("FBA");
        stocking.setStatus(TransshipmentOrder.Status.PARTIALLY_RECEIVED);
        stocking.setCreatedBy(OP);
        stocking.setUpdatedBy(OP);
        transshipmentRepository.save(stocking);

        ReturnOrder returns = new ReturnOrder();
        returns.setTenantId(tid);
        returns.setDocNo("D35-RTN-001");
        returns.setType(ReturnOrder.Type.BUYER);
        returns.setCustomerId(cust.getId());
        returns.setWarehouseId(wh.getId());
        returns.setTrackingNo("D35-TRK-RTN");
        returns.setStatus(ReturnOrder.Status.COUNTED);
        returns.setCreatedBy(OP);
        returns.setUpdatedBy(OP);
        returnOrderRepository.save(returns);

        for (String[] kindDoc : new String[][]{
                {"ARRIVAL", "D35-IN-001"}, {"OUTBOUND", "D35-OUT-001"},
                {"STOCKING", "D35-STK-001"}, {"RETURNS", "D35-RTN-001"}}) {
            JsonNode list = call(get("/api/omp/global-orders").param("kind", kindDoc[0]), tid);
            assertEquals(1, list.path("data").path("total").asLong(), kindDoc[0] + ": " + list);
            JsonNode row = list.path("data").path("items").get(0);
            assertEquals(kindDoc[1], row.path("docNo").asText(), row.toString());
            assertEquals("D35CUST", row.path("customerCode").asText(), row.toString());
            assertEquals("D35WH01", row.path("warehouseCode").asText(), row.toString());
            assertFalse(row.path("status").asText().isBlank(), row.toString());
            assertFalse(row.path("createdAt").asText().isBlank(), row.toString());
        }

        // 出库行双状态 + 选仓留痕详情
        JsonNode detail = call(get("/api/omp/global-orders/OUTBOUND/" + outbound.getId()), tid);
        assertEquals("WAREHOUSE_PROCESSING", detail.path("data").path("status").asText());
        assertEquals("PICKING", detail.path("data").path("secondaryStatus").asText());
        assertEquals("UPS", detail.path("data").path("routingCarrier").asText());
        assertEquals(2, detail.path("data").path("routingZone").asInt());

        // 筛选：keyword 命中跟踪号、status 不命中为空、非法 status 明示拒绝
        JsonNode kw = call(get("/api/omp/global-orders")
                .param("kind", "ARRIVAL").param("keyword", "trk-in"), tid);
        assertEquals(1, kw.path("data").path("total").asLong(), kw.toString());
        JsonNode noHit = call(get("/api/omp/global-orders")
                .param("kind", "ARRIVAL").param("status", "COMPLETED"), tid);
        assertEquals(0, noHit.path("data").path("total").asLong(), noHit.toString());
        JsonNode badStatus = callErr(get("/api/omp/global-orders")
                .param("kind", "ARRIVAL").param("status", "NOPE"), tid);
        assertTrue(!"0".equals(badStatus.path("code").asText()), "非法状态须明示拒绝: " + badStatus);

        // 跨租户详情 404 语义（不存在）
        JsonNode other = callErr(get("/api/omp/global-orders/ARRIVAL/" + inbound.getId()), tid + 999_000);
        assertTrue(!"0".equals(other.path("code").asText()), "跨租户须不可见: " + other);
    }

    private Zone zone(long tid, Warehouse wh, String code, Zone.ZoneType type) {
        Zone z = new Zone();
        z.setTenantId(tid);
        z.setWarehouseId(wh.getId());
        z.setCode(code);
        z.setType(type);
        z.setCreatedBy(OP);
        z.setUpdatedBy(OP);
        return zoneRepository.save(z);
    }

    private Location location(long tid, Zone zone, String code, boolean enabled, boolean virtual) {
        Location l = new Location();
        l.setTenantId(tid);
        l.setZoneId(zone.getId());
        l.setCode(code);
        l.setEnabled(enabled);
        l.setSystemVirtual(virtual);
        l.setCreatedBy(OP);
        l.setUpdatedBy(OP);
        return locationRepository.save(l);
    }

    @Test
    void returnLine_locationCandidatesAndBatchProcessGood() throws Exception {
        long tid = tenant();
        Warehouse wh = warehouse(tid, "D35WH02");
        Customer cust = customer(tid, "D35CUST2");
        Zone good = zone(tid, wh, "D35-GOOD", Zone.ZoneType.POSITIVE);
        Zone bad = zone(tid, wh, "D35-BAD", Zone.ZoneType.DEFECTIVE);
        Location locA = location(tid, good, "D35-L01", true, false);
        Location locB = location(tid, good, "D35-L02", true, false);
        location(tid, good, "D35-L03-DISABLED", false, false);
        location(tid, good, "D35-L04-VIRTUAL", true, true);
        Location locBad = location(tid, bad, "D35-B01", true, false);

        ReturnOrder order = new ReturnOrder();
        order.setTenantId(tid);
        order.setDocNo("D35-RTN-002");
        order.setType(ReturnOrder.Type.BUYER);
        order.setCustomerId(cust.getId());
        order.setWarehouseId(wh.getId());
        order.setStatus(ReturnOrder.Status.COUNTED);
        order.setArrivalStatus(ReturnOrder.ArrivalStatus.ARRIVED);
        order.setCreatedBy(OP);
        order.setUpdatedBy(OP);
        order = returnOrderRepository.save(order);

        ReturnLine line1 = returnLine(tid, order, product(tid, cust, "D35-SKU-1").getId(), 3);
        ReturnLine line2 = returnLine(tid, order, product(tid, cust, "D35-SKU-2").getId(), 2);

        // 候选面：只回启用非虚拟正品区库位，带行清点量
        JsonNode cand = call(get("/api/wms/return-orders/" + order.getId()
                + "/lines/" + line1.getId() + "/location-candidates"), tid);
        assertEquals(3, cand.path("data").path("countedQty").asInt(), cand.toString());
        assertEquals(2, cand.path("data").path("candidates").size(), cand.toString());
        assertEquals("D35-L01", cand.path("data").path("candidates").get(0).path("code").asText());

        // 次品候选只回次品区
        JsonNode candBad = call(get("/api/wms/return-orders/" + order.getId()
                + "/lines/" + line1.getId() + "/location-candidates").param("part", "DEFECTIVE"), tid);
        assertEquals(1, candBad.path("data").path("candidates").size(), candBad.toString());
        assertEquals("D35-B01", candBad.path("data").path("candidates").get(0).path("code").asText());

        // 批量逐行选位含次品区库位 → 整批原子拒绝，两行均未处置
        JsonNode rejected = callErr(post("/api/wms/return-orders/" + order.getId() + "/process-good-lines")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"lines\":[{\"lineId\":" + line1.getId() + ",\"locationId\":" + locA.getId()
                        + "},{\"lineId\":" + line2.getId() + ",\"locationId\":" + locBad.getId() + "}]}"), tid);
        assertTrue(!"0".equals(rejected.path("code").asText()), "次品区库位须整批拒绝: " + rejected);
        assertFalse(returnLineRepository.findById(line1.getId()).orElseThrow().isGoodProcessed());

        // 逐行各选一位上架成功，库存分别落两库位
        JsonNode done = call(post("/api/wms/return-orders/" + order.getId() + "/process-good-lines")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"lines\":[{\"lineId\":" + line1.getId() + ",\"locationId\":" + locA.getId()
                        + "},{\"lineId\":" + line2.getId() + ",\"locationId\":" + locB.getId() + "}]}"), tid);
        assertEquals(0, done.path("code").asInt(), done.toString());
        assertTrue(returnLineRepository.findById(line1.getId()).orElseThrow().isGoodProcessed());
        assertTrue(returnLineRepository.findById(line2.getId()).orElseThrow().isGoodProcessed());
        assertEquals(2, inventoryRepository.findAll().stream()
                .filter(i -> i.getTenantId() == tid).count());
    }

    private Product product(long tid, Customer cust, String sku) {
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(cust.getId());
        p.setSku(sku);
        p.setName(sku);
        p.setStatus(Product.Status.APPROVED);
        p.setCreatedBy(OP);
        p.setUpdatedBy(OP);
        return productRepository.save(p);
    }

    private ReturnLine returnLine(long tid, ReturnOrder order, long productId, int goodQty) {
        ReturnLine line = new ReturnLine();
        line.setTenantId(tid);
        line.setReturnOrderId(order.getId());
        line.setProductId(productId);
        line.setForecastQty(goodQty);
        line.setCountedGoodQty(goodQty);
        line.setCreatedBy(OP);
        line.setUpdatedBy(OP);
        return returnLineRepository.save(line);
    }

    @Test
    void carrierCredential_neverEchoedInDirectoryResponses() throws Exception {
        long tid = tenant();
        JsonNode carrier = call(post("/api/omp/logistics/carriers")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"D35-CAR\",\"name\":\"D35 物流商\",\"kind\":\"CUSTOM\"}"), tid);
        String body = carrier.toString().toLowerCase();
        for (String forbidden : new String[]{"credential", "password", "secret", "apikey", "api_key", "token"}) {
            assertFalse(body.contains(forbidden),
                    "物流商目录响应不得含凭证字段 " + forbidden + ": " + carrier);
        }
        JsonNode list = call(get("/api/omp/logistics/carriers"), tid);
        assertFalse(list.toString().toLowerCase().contains("credential"), list.toString());
    }
}
