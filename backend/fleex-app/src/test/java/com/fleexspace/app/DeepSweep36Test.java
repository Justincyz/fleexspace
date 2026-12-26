package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.inbound.domain.ReturnLine;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.repo.ReturnLineRepository;
import com.fleexspace.inbound.repo.ReturnOrderRepository;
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
import com.fleexspace.inbound.domain.DispositionState;
import com.fleexspace.inbound.service.DispositionStateService;
import com.fleexspace.platform.service.OmsAccountService;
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
 * 深挖三十六轮（§155 接续）：工单实体面立项（OMS 建单/OMP 监管分派/WMS 仓内
 * 处理/回复线程/状态机/全局订单工单页签接通）+ 次品逐行批量处置原子面与
 * 单行次品上架库位可选守卫（§155 候选面核验延伸）。TDD 先红后绿。
 */
@AutoConfigureMockMvc
class DeepSweep36Test extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "d36-op";
    private final ObjectMapper json = new ObjectMapper();

    @Autowired MockMvc mockMvc;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired CustomerRepository customerRepository;
    @Autowired ZoneRepository zoneRepository;
    @Autowired LocationRepository locationRepository;
    @Autowired ReturnOrderRepository returnOrderRepository;
    @Autowired ReturnLineRepository returnLineRepository;
    @Autowired ProductRepository productRepository;
    @Autowired OmsAccountService omsAccountService;
    @Autowired DispositionStateService dispositionStateService;

    private long tenant() {
        return 990_360_000L + SEQ.incrementAndGet();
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
    void ticketLifecycle_threeEndsAndStateMachine() throws Exception {
        long tid = tenant();
        Warehouse wh = warehouse(tid, "D36WH01");
        Customer cust = customer(tid, "D36CUST1");
        Customer other = customer(tid, "D36CUST2");
        omsAccountService.createAdminAccount(tid, cust.getId(), "d36cust", "D36!23456789", null, null);
        omsAccountService.createAdminAccount(tid, other.getId(), "d36other", "D36!23456789", null, null);

        // OMS 建单：账号定归属客户，不接受自报 customerId
        JsonNode created = call(post("/api/oms/tickets").param("account", "d36cust")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"category\":\"FEE\",\"title\":\"次品处理收费确认\",\"description\":\"请确认收费\","
                        + "\"warehouseId\":" + wh.getId() + ",\"relatedDocNo\":\"RTN-001\",\"priority\":\"HIGH\"}"), tid);
        JsonNode ticket = created.path("data");
        long ticketId = ticket.path("id").asLong();
        assertTrue(ticket.path("docNo").asText().startsWith("WO"), ticket.toString());
        assertEquals("OPEN", ticket.path("status").asText());
        assertEquals(cust.getId().longValue(), ticket.path("customerId").asLong());

        // 他人客户详情 404 不泄存在性
        JsonNode foreign = callErr(get("/api/oms/tickets/" + ticketId).param("account", "d36other"), tid);
        assertEquals("NOT_FOUND", foreign.path("code").asText(), foreign.toString());

        // OMP 列表筛选 + 分派 + 回复（OPEN→IN_PROGRESS）
        JsonNode ompList = call(get("/api/omp/tickets").param("status", "OPEN")
                .param("customerId", String.valueOf(cust.getId())), tid);
        assertEquals(1, ompList.path("data").path("total").asLong(), ompList.toString());
        JsonNode assigned = call(post("/api/omp/tickets/" + ticketId + "/assign")
                .contentType(MediaType.APPLICATION_JSON).content("{\"assignee\":\"d36-handler\"}"), tid);
        assertEquals("d36-handler", assigned.path("data").path("assignee").asText());
        JsonNode replied = call(post("/api/omp/tickets/" + ticketId + "/replies")
                .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"已收到，核查中\"}"), tid);
        assertEquals("IN_PROGRESS", replied.path("data").path("status").asText(), replied.toString());

        // WMS 仓内列表只见本仓工单 + 回复
        JsonNode wmsList = call(get("/api/wms/tickets").param("warehouseId", String.valueOf(wh.getId())), tid);
        assertEquals(1, wmsList.path("data").path("total").asLong(), wmsList.toString());
        call(post("/api/wms/tickets/" + ticketId + "/replies")
                .param("warehouseId", String.valueOf(wh.getId()))
                .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"仓内已核实\"}"), tid);

        // OMP 置待客户 → OMS 回复自动回处理中 → OMP 解决（须结论）→ OMS 关闭
        call(post("/api/omp/tickets/" + ticketId + "/status")
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"WAITING_CUSTOMER\"}"), tid);
        JsonNode custReply = call(post("/api/oms/tickets/" + ticketId + "/replies")
                .param("account", "d36cust").contentType(MediaType.APPLICATION_JSON)
                .content("{\"content\":\"补充说明\"}"), tid);
        assertEquals("IN_PROGRESS", custReply.path("data").path("status").asText(), custReply.toString());
        JsonNode noNote = callErr(post("/api/omp/tickets/" + ticketId + "/status")
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"RESOLVED\"}"), tid);
        assertTrue(!"0".equals(noNote.path("code").asText()), "解决须结论: " + noNote);
        call(post("/api/omp/tickets/" + ticketId + "/status")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"RESOLVED\",\"resolution\":\"charge 5 USD\"}"), tid);
        JsonNode closed = call(post("/api/oms/tickets/" + ticketId + "/close")
                .param("account", "d36cust"), tid);
        assertEquals("CLOSED", closed.path("data").path("status").asText());

        // 终态不可再回复/流转；详情回复线程三端留痕齐
        JsonNode lateReply = callErr(post("/api/oms/tickets/" + ticketId + "/replies")
                .param("account", "d36cust").contentType(MediaType.APPLICATION_JSON)
                .content("{\"content\":\"再问\"}"), tid);
        assertTrue(!"0".equals(lateReply.path("code").asText()), lateReply.toString());
        JsonNode detail = call(get("/api/omp/tickets/" + ticketId), tid);
        assertEquals(3, detail.path("data").path("replies").size(), detail.toString());
        assertEquals("charge 5 USD", detail.path("data").path("ticket").path("resolution").asText());
    }

    @Test
    void ticketValidationAndGlobalOrdersKind() throws Exception {
        long tid = tenant();
        Warehouse wh = warehouse(tid, "D36WH02");
        Customer cust = customer(tid, "D36CUST3");
        omsAccountService.createAdminAccount(tid, cust.getId(), "d36cust3", "D36!23456789", null, null);

        JsonNode blank = callErr(post("/api/oms/tickets").param("account", "d36cust3")
                .contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"  \"}"), tid);
        assertTrue(!"0".equals(blank.path("code").asText()), blank.toString());
        JsonNode ghostWh = callErr(post("/api/oms/tickets").param("account", "d36cust3")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"x\",\"warehouseId\":99999999}"), tid);
        assertTrue(!"0".equals(ghostWh.path("code").asText()), ghostWh.toString());

        // OMP 代建（运营发起，须指定真实客户）
        JsonNode created = call(post("/api/omp/tickets")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"customerId\":" + cust.getId() + ",\"warehouseId\":" + wh.getId()
                        + ",\"category\":\"INVENTORY\",\"title\":\"库存核对\"}"), tid);
        long ticketId = created.path("data").path("id").asLong();
        assertEquals("OMP", created.path("data").path("source").asText());

        // 全局订单工单页签接通
        JsonNode global = call(get("/api/omp/global-orders").param("kind", "TICKET"), tid);
        assertEquals(1, global.path("data").path("total").asLong(), global.toString());
        assertEquals("TICKET", global.path("data").path("items").get(0).path("kind").asText());
        JsonNode globalDetail = call(get("/api/omp/global-orders/TICKET/" + ticketId), tid);
        assertEquals(ticketId, globalDetail.path("data").path("id").asLong());
    }

    @Test
    void defectiveLines_batchAtomicAndSelectableGuard() throws Exception {
        long tid = tenant();
        Warehouse wh = warehouse(tid, "D36WH03");
        Customer cust = customer(tid, "D36CUST4");
        Zone good = zone(tid, wh, "D36-GOOD", Zone.ZoneType.POSITIVE);
        Zone bad = zone(tid, wh, "D36-BAD", Zone.ZoneType.DEFECTIVE);
        Location locGood = location(tid, good, "D36-L01");
        Location locBad1 = location(tid, bad, "D36-B01");
        Location locBad2 = location(tid, bad, "D36-B02");

        ReturnOrder order = new ReturnOrder();
        order.setTenantId(tid);
        order.setDocNo("D36-RTN-001");
        order.setType(ReturnOrder.Type.BUYER);
        order.setCustomerId(cust.getId());
        order.setWarehouseId(wh.getId());
        order.setStatus(ReturnOrder.Status.COUNTED);
        order.setArrivalStatus(ReturnOrder.ArrivalStatus.ARRIVED);
        order.setCreatedBy(OP);
        order.setUpdatedBy(OP);
        order = returnOrderRepository.save(order);
        dispositionStateService.create(tid, "D36_GRADE_B", "B级品入库",
                DispositionState.ActionType.PUTAWAY_DEFECTIVE, DispositionState.TargetPart.DEFECTIVE,
                null, false, 10, OP);
        ReturnLine line1 = returnLine(tid, order, product(tid, cust, "D36-SKU-1").getId(), 2);
        ReturnLine line2 = returnLine(tid, order, product(tid, cust, "D36-SKU-2").getId(), 1);

        // 单行次品上架入正品区 → 库位可选守卫明示拒绝（此前无守卫）
        JsonNode wrongZone = callErr(post("/api/wms/return-orders/" + order.getId() + "/process-defective")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"lineId\":" + line1.getId() + ",\"dispositionCode\":\"D36_GRADE_B\","
                        + "\"locationId\":" + locGood.getId() + "}"), tid);
        assertTrue(!"0".equals(wrongZone.path("code").asText()), wrongZone.toString());
        assertFalse(returnLineRepository.findById(line1.getId()).orElseThrow().isDefectiveProcessed());

        // 批量含一行正品区库位 → 整批原子拒绝
        JsonNode rejected = callErr(post("/api/wms/return-orders/" + order.getId() + "/process-defective-lines")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"lines\":[{\"lineId\":" + line1.getId()
                        + ",\"dispositionCode\":\"D36_GRADE_B\",\"locationId\":" + locBad1.getId()
                        + "},{\"lineId\":" + line2.getId()
                        + ",\"dispositionCode\":\"D36_GRADE_B\",\"locationId\":" + locGood.getId() + "}]}"), tid);
        assertTrue(!"0".equals(rejected.path("code").asText()), rejected.toString());
        assertFalse(returnLineRepository.findById(line1.getId()).orElseThrow().isDefectiveProcessed());

        // 逐行各选次品区库位批量处置成功
        JsonNode done = call(post("/api/wms/return-orders/" + order.getId() + "/process-defective-lines")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"lines\":[{\"lineId\":" + line1.getId()
                        + ",\"dispositionCode\":\"D36_GRADE_B\",\"locationId\":" + locBad1.getId()
                        + "},{\"lineId\":" + line2.getId()
                        + ",\"dispositionCode\":\"D36_GRADE_B\",\"locationId\":" + locBad2.getId() + "}]}"), tid);
        assertEquals(0, done.path("code").asInt(), done.toString());
        assertTrue(returnLineRepository.findById(line1.getId()).orElseThrow().isDefectiveProcessed());
        assertTrue(returnLineRepository.findById(line2.getId()).orElseThrow().isDefectiveProcessed());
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

    private Location location(long tid, Zone zone, String code) {
        Location l = new Location();
        l.setTenantId(tid);
        l.setZoneId(zone.getId());
        l.setCode(code);
        l.setEnabled(true);
        l.setSystemVirtual(false);
        l.setCreatedBy(OP);
        l.setUpdatedBy(OP);
        return locationRepository.save(l);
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

    private ReturnLine returnLine(long tid, ReturnOrder order, long productId, int defectiveQty) {
        ReturnLine line = new ReturnLine();
        line.setTenantId(tid);
        line.setReturnOrderId(order.getId());
        line.setProductId(productId);
        line.setForecastQty(defectiveQty);
        line.setCountedGoodQty(0);
        line.setCountedDefectiveQty(defectiveQty);
        line.setCreatedBy(OP);
        line.setUpdatedBy(OP);
        return returnLineRepository.save(line);
    }
}
