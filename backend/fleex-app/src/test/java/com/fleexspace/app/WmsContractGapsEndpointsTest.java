package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.inbound.domain.ClaimOrder;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.domain.PutawayOrder;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.inbound.repo.PutawayOrderRepository;
import com.fleexspace.inbound.service.ClaimService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.repo.LocationRepository;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.repo.ZoneRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.outbound.domain.WaveOrder;
import com.fleexspace.outbound.repo.WaveOrderRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * WMS 契约缺口补面（frontend/README §107/§108 登记，契约 WMS v1.0.28）：
 * ① 波次列表 GET /api/wms/waves（此前台账由出库单行派生，空波次不可见）；
 * ② 认领单列表 GET /api/wms/claims（此前到仓页只显本次创建回读）；
 * ③ 按仓上架单列表 GET /api/wms/putaway-orders（此前由入库单逐单派生）；
 * ④ 产品目录尺寸重量（此前目录不含三列、页面明示「目录未返回」）。
 * 造景走服务/仓储层，断言只走 REST。
 */
@AutoConfigureMockMvc
class WmsContractGapsEndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String OP = "wmsgaps-op";

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired ZoneRepository zoneRepository;
    @Autowired LocationRepository locationRepository;
    @Autowired CustomerService customerService;
    @Autowired ProductRepository productRepository;
    @Autowired ClaimService claimService;
    @Autowired WaveOrderRepository waveOrderRepository;
    @Autowired InboundOrderRepository inboundOrderRepository;
    @Autowired PutawayOrderRepository putawayOrderRepository;

    private record Fx(long tenantId, Warehouse w1, Warehouse w2, long locId, Customer cust) {
    }

    private static JsonNode dataOf(ResultActions actions) throws Exception {
        String content = actions.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(content).path("data");
    }

    private Warehouse newWarehouse(long tid, String code) {
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode(code);
        w.setName(code);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        return warehouseRepository.save(w);
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-WG-" + n, "WMS缺口租户" + n, "5PAE").getId();
        Warehouse w1 = newWarehouse(tid, "WGWH1-" + n);
        Warehouse w2 = newWarehouse(tid, "WGWH2-" + n);
        Zone zp = new Zone();
        zp.setTenantId(tid);
        zp.setWarehouseId(w1.getId());
        zp.setCode("WGZP" + n);
        zp.setType(Zone.ZoneType.POSITIVE);
        zp.setEnabled(true);
        zoneRepository.save(zp);
        Location loc = new Location();
        loc.setTenantId(tid);
        loc.setZoneId(zp.getId());
        loc.setCode("WGKW01");
        loc.setEnabled(true);
        loc.setSystemVirtual(false);
        locationRepository.save(loc);
        String account = "wg" + n;
        Customer cust = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "WG客户" + n, "WG Co.", "US", account, "WG!23456789",
                account + "@example.com", "18900000033", true,
                Set.of(w1.getId(), w2.getId()), account + "@example.com", "18900000033"), OP);
        customerService.changeStatus(tid, cust.getId(), Customer.Status.ACTIVE, OP);
        return new Fx(tid, w1, w2, loc.getId(), cust);
    }

    @Test
    void waves_listByWarehouse_includesEmptyWave_statusFilter() throws Exception {
        Fx fx = scenario();
        WaveOrder empty = new WaveOrder();
        empty.setTenantId(fx.tenantId());
        empty.setDocNo("WG-WAVE-EMPTY");
        empty.setWarehouseId(fx.w1().getId());
        empty.setType(WaveOrder.Type.MANUAL);
        empty.setStatus(WaveOrder.Status.OPEN);
        waveOrderRepository.save(empty);
        WaveOrder done = new WaveOrder();
        done.setTenantId(fx.tenantId());
        done.setDocNo("WG-WAVE-DONE");
        done.setWarehouseId(fx.w1().getId());
        done.setType(WaveOrder.Type.RULE);
        done.setRuleName("WG规则");
        done.setStatus(WaveOrder.Status.COMPLETED);
        waveOrderRepository.save(done);
        WaveOrder otherWh = new WaveOrder();
        otherWh.setTenantId(fx.tenantId());
        otherWh.setDocNo("WG-WAVE-W2");
        otherWh.setWarehouseId(fx.w2().getId());
        otherWh.setType(WaveOrder.Type.MANUAL);
        otherWh.setStatus(WaveOrder.Status.OPEN);
        waveOrderRepository.save(otherWh);

        JsonNode all = dataOf(mockMvc.perform(get("/api/wms/waves")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w1().getId())))
                .andExpect(status().isOk()));
        assertEquals(2, all.size(), "本仓两波（含空波次），他仓不入列");
        assertEquals("WG-WAVE-DONE", all.get(0).path("wave").path("docNo").asText(), "id 降序");
        assertEquals(0, all.get(1).path("orderCount").asInt(), "空波次订单数 0 如实呈现");

        JsonNode open = dataOf(mockMvc.perform(get("/api/wms/waves")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w1().getId()))
                        .param("status", "OPEN"))
                .andExpect(status().isOk()));
        assertEquals(1, open.size());
        assertEquals("WG-WAVE-EMPTY", open.get(0).path("wave").path("docNo").asText());
    }

    @Test
    void claims_listByWarehouse_statusAndKeywordFilter_paged() throws Exception {
        Fx fx = scenario();
        claimService.createClaim(fx.tenantId(), new ClaimService.CreateClaimCommand(
                fx.w1().getId(), "WG-TRACK-1", ClaimOrder.OperationType.DIRECT_CREATE,
                null, fx.locId(), null, List.of(), null), OP);
        claimService.createClaim(fx.tenantId(), new ClaimService.CreateClaimCommand(
                fx.w2().getId(), "WG-TRACK-2", ClaimOrder.OperationType.DIRECT_CREATE,
                null, fx.locId(), null, List.of(), null), OP);

        JsonNode page = dataOf(mockMvc.perform(get("/api/wms/claims")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w1().getId())))
                .andExpect(status().isOk()));
        assertEquals(1, page.path("total").asLong(), "只回本仓认领单");
        assertEquals("WG-TRACK-1", page.path("items").get(0).path("trackingNo").asText());

        JsonNode kw = dataOf(mockMvc.perform(get("/api/wms/claims")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w1().getId()))
                        .param("keyword", "track-1"))
                .andExpect(status().isOk()));
        assertEquals(1, kw.path("total").asLong(), "关键字大小写不敏感命中跟踪号");

        JsonNode none = dataOf(mockMvc.perform(get("/api/wms/claims")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w1().getId()))
                        .param("status", "EXPIRED"))
                .andExpect(status().isOk()));
        assertEquals(0, none.path("total").asLong());
    }

    @Test
    void putawayOrders_listByWarehouse_statusFilter_withInboundRef() throws Exception {
        Fx fx = scenario();
        InboundOrder inbound = new InboundOrder();
        inbound.setTenantId(fx.tenantId());
        inbound.setDocNo("WG-IB-1");
        inbound.setCustomerId(fx.cust().getId());
        inbound.setWarehouseId(fx.w1().getId());
        inbound.setArrivalType(InboundOrder.ArrivalType.CARTON);
        inboundOrderRepository.save(inbound);
        PutawayOrder pending = new PutawayOrder();
        pending.setTenantId(fx.tenantId());
        pending.setDocNo("WG-PA-1");
        pending.setInboundOrderId(inbound.getId());
        pending.setStatus(PutawayOrder.Status.PENDING);
        putawayOrderRepository.save(pending);
        PutawayOrder completed = new PutawayOrder();
        completed.setTenantId(fx.tenantId());
        completed.setDocNo("WG-PA-2");
        completed.setInboundOrderId(inbound.getId());
        completed.setStatus(PutawayOrder.Status.COMPLETED);
        putawayOrderRepository.save(completed);

        JsonNode all = dataOf(mockMvc.perform(get("/api/wms/putaway-orders")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w1().getId())))
                .andExpect(status().isOk()));
        assertEquals(2, all.size());
        assertEquals("WG-PA-2", all.get(0).path("putawayOrder").path("docNo").asText(), "id 降序");
        assertEquals("WG-IB-1", all.get(0).path("inboundDocNo").asText());
        assertEquals(fx.cust().getId().longValue(), all.get(0).path("customerId").asLong());

        JsonNode pend = dataOf(mockMvc.perform(get("/api/wms/putaway-orders")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w1().getId()))
                        .param("status", "PENDING"))
                .andExpect(status().isOk()));
        assertEquals(1, pend.size());
        assertEquals("WG-PA-1", pend.get(0).path("putawayOrder").path("docNo").asText());

        JsonNode otherWh = dataOf(mockMvc.perform(get("/api/wms/putaway-orders")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w2().getId())))
                .andExpect(status().isOk()));
        assertEquals(0, otherWh.size(), "他仓上架单不入列");
    }

    @Test
    void productDirectory_includesDimensionsAndWeight_nullWhenUnmaintained() throws Exception {
        Fx fx = scenario();
        Product sized = new Product();
        sized.setTenantId(fx.tenantId());
        sized.setCustomerId(fx.cust().getId());
        sized.setSku("WG-SIZED");
        sized.setName("有尺寸产品");
        sized.setStatus(Product.Status.APPROVED);
        sized.setNewPending(false);
        sized.setLengthCm(new BigDecimal("10.5"));
        sized.setWidthCm(new BigDecimal("8"));
        sized.setHeightCm(new BigDecimal("6.25"));
        sized.setWeightKg(new BigDecimal("1.234"));
        productRepository.save(sized);
        Product unsized = new Product();
        unsized.setTenantId(fx.tenantId());
        unsized.setCustomerId(fx.cust().getId());
        unsized.setSku("WG-UNSIZED");
        unsized.setName("未维护产品");
        unsized.setStatus(Product.Status.APPROVED);
        unsized.setNewPending(true);
        productRepository.save(unsized);

        JsonNode dir = dataOf(mockMvc.perform(get("/api/wms/products")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w1().getId())))
                .andExpect(status().isOk()));
        JsonNode sizedRow = null;
        JsonNode unsizedRow = null;
        for (JsonNode row : dir) {
            if ("WG-SIZED".equals(row.path("sku").asText())) sizedRow = row;
            if ("WG-UNSIZED".equals(row.path("sku").asText())) unsizedRow = row;
        }
        assertTrue(sizedRow != null && unsizedRow != null, "两产品均在目录");
        assertEquals(0, new BigDecimal("10.5").compareTo(sizedRow.path("lengthCm").decimalValue()));
        assertEquals(0, new BigDecimal("8").compareTo(sizedRow.path("widthCm").decimalValue()));
        assertEquals(0, new BigDecimal("6.25").compareTo(sizedRow.path("heightCm").decimalValue()));
        assertEquals(0, new BigDecimal("1.234").compareTo(sizedRow.path("weightKg").decimalValue()));
        assertTrue(unsizedRow.path("lengthCm").isNull(), "未维护尺寸回 null 不造数");
        assertTrue(unsizedRow.path("weightKg").isNull(), "未维护重量回 null 不造数");
    }
}
