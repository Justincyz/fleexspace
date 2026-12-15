package com.fleexspace.app;

import com.fleexspace.inbound.domain.ClaimOrder;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.service.ClaimService;
import com.fleexspace.inbound.service.InboundService;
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
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A25 前置·REST 级（盘点 A25/B11，QA 第 65 轮未覆盖登记）：
 * ① OMP 认领单读面 GET /api/omp/claims（租户维度列表：status/仓库/客户/关键字
 * 筛选 + 分页）与 GET /api/omp/claims/{id} 详情（不存在/跨租户 404）——此前 OMP
 * 无认领读面，TC-WP10-001 残腿黑盒不可达；
 * ② 入库预报预计到达日期 expectedArrivalDate 服务端落库：OMS 建单入参写入，
 * OMP/OMS/WMS 三端列表/详情同源回读，省略 = null 不伪造。
 * 造景走服务层，断言只走 REST。
 */
@AutoConfigureMockMvc
class A25ClaimReadEtaTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "a25-op";

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TenantService tenantService;
    @Autowired
    WarehouseRepository warehouseRepository;
    @Autowired
    ZoneRepository zoneRepository;
    @Autowired
    LocationRepository locationRepository;
    @Autowired
    CustomerService customerService;
    @Autowired
    ProductRepository productRepository;
    @Autowired
    InboundService inboundService;
    @Autowired
    ClaimService claimService;

    private record Fx(long tenantId, Warehouse w1, Warehouse w2, long locId,
                      Customer custA, Customer custB, String accountA, Product prodA) {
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
        long tid = tenantService.createTenant("T-A25-" + n, "A25租户" + n, "5PAE").getId();
        Warehouse w1 = newWarehouse(tid, "A25WH1-" + n);
        Warehouse w2 = newWarehouse(tid, "A25WH2-" + n);
        Zone zp = new Zone();
        zp.setTenantId(tid);
        zp.setWarehouseId(w1.getId());
        zp.setCode("A25ZP" + n);
        zp.setType(Zone.ZoneType.POSITIVE);
        zp.setEnabled(true);
        zoneRepository.save(zp);
        Location loc = new Location();
        loc.setTenantId(tid);
        loc.setZoneId(zp.getId());
        loc.setCode("A25KW01");
        loc.setEnabled(true);
        loc.setSystemVirtual(false);
        locationRepository.save(loc);
        Customer custA = newCustomer(tid, n, "A", Set.of(w1.getId(), w2.getId()));
        Customer custB = newCustomer(tid, n, "B", Set.of(w2.getId()));
        Product prod = new Product();
        prod.setTenantId(tid);
        prod.setCustomerId(custA.getId());
        prod.setSku("A25-A1-" + n);
        prod.setBarcode("BC-A25-" + n);
        prod.setName("产品A25");
        prod.setStatus(Product.Status.APPROVED);
        prod.setNewPending(false);
        productRepository.save(prod);
        return new Fx(tid, w1, w2, loc.getId(), custA, custB, "a25A" + n, prod);
    }

    private Customer newCustomer(long tid, int n, String tag, Set<Long> usableWarehouseIds) {
        String account = "a25" + tag + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "A25客户" + tag + n, tag + " Co.", "US", account, "A25!23456789",
                account + "@example.com", "18900000032", true,
                usableWarehouseIds, account + "@example.com", "18900000032"), OP);
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, OP);
        return c;
    }

    private ClaimOrder newClaim(Fx fx, Warehouse warehouse, String trackingNo, Long customerId) {
        return claimService.createClaim(fx.tenantId(), new ClaimService.CreateClaimCommand(
                warehouse.getId(), trackingNo, ClaimOrder.OperationType.DIRECT_CREATE,
                customerId, fx.locId(), null, List.of(), null), OP);
    }

    // ---------------------------------------------------------- ① OMP 认领读面

    @Test
    void ompClaimList_filtersPaginationAndDetail() throws Exception {
        Fx fx = scenario();
        ClaimOrder c1 = newClaim(fx, fx.w1(), "A25-TRK-1", null);
        ClaimOrder c2 = newClaim(fx, fx.w1(), "A25-TRK-2", fx.custA().getId());
        claimService.claim(fx.tenantId(), c2.getId(), fx.custA().getId(), OP);
        ClaimOrder c3 = newClaim(fx, fx.w2(), "A25-TRK-3", fx.custB().getId());

        // 租户维度全量：3 单 id 降序，分页形状 {items,total,page,size}
        mockMvc.perform(get("/api/omp/claims").header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.items", hasSize(3)))
                .andExpect(jsonPath("$.data.items[0].id").value(c3.getId()))
                .andExpect(jsonPath("$.data.items[2].id").value(c1.getId()))
                .andExpect(jsonPath("$.data.items[2].status").value("PENDING_CLAIM"))
                .andExpect(jsonPath("$.data.items[2].expiryDate").exists());
        // status 筛选
        mockMvc.perform(get("/api/omp/claims").header("X-Tenant-Id", fx.tenantId())
                        .param("status", "CLAIMED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(c2.getId()));
        // 仓库筛选
        mockMvc.perform(get("/api/omp/claims").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w2().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(c3.getId()));
        // 客户筛选
        mockMvc.perform(get("/api/omp/claims").header("X-Tenant-Id", fx.tenantId())
                        .param("customerId", String.valueOf(fx.custA().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(c2.getId()));
        // 关键字：跟踪号子串大小写不敏感
        mockMvc.perform(get("/api/omp/claims").header("X-Tenant-Id", fx.tenantId())
                        .param("keyword", "a25-trk-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(c1.getId()));
        // 分页：size=2 两页不重不漏，越界页空 items total 不变
        mockMvc.perform(get("/api/omp/claims").header("X-Tenant-Id", fx.tenantId())
                        .param("page", "1").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].id").value(c1.getId()));
        mockMvc.perform(get("/api/omp/claims").header("X-Tenant-Id", fx.tenantId())
                        .param("page", "9").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.items", hasSize(0)));
        // 分页参数非法 400 明示不钳制
        mockMvc.perform(get("/api/omp/claims").header("X-Tenant-Id", fx.tenantId())
                        .param("size", "201"))
                .andExpect(status().isBadRequest());

        // 详情：单头全字段（含落点/失效日）
        mockMvc.perform(get("/api/omp/claims/" + c1.getId()).header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(c1.getId()))
                .andExpect(jsonPath("$.data.docNo").value(c1.getDocNo()))
                .andExpect(jsonPath("$.data.trackingNo").value("A25-TRK-1"))
                .andExpect(jsonPath("$.data.stagingLocationId").value(fx.locId()));
        // 不存在 404
        mockMvc.perform(get("/api/omp/claims/999999999").header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isNotFound());
    }

    // ---------------------------------------------------------- ② 预计到达落库三端读

    @Test
    void expectedArrivalDate_omsCreatePersistedAndReadOnThreeEnds() throws Exception {
        Fx fx = scenario();
        String body = """
                {"customerId":%d,"warehouseId":%d,"arrivalType":"CARTON","trackingNo":"A25-ETA-1",
                 "expectedArrivalDate":"2026-12-28",
                 "lines":[{"productId":%d,"forecastQty":3}]}
                """.formatted(fx.custA().getId(), fx.w1().getId(), fx.prodA().getId());
        String created = mockMvc.perform(post("/api/oms/inbound-orders")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.expectedArrivalDate").value("2026-12-28"))
                .andReturn().getResponse().getContentAsString();
        long orderId = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(created).path("data").path("id").asLong();

        // OMS 列表 + 详情同源
        mockMvc.perform(get("/api/oms/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].expectedArrivalDate").value("2026-12-28"));
        mockMvc.perform(get("/api/oms/inbound-orders/" + orderId)
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.accountA()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.order.expectedArrivalDate").value("2026-12-28"));
        // OMP 列表同源
        mockMvc.perform(get("/api/omp/inbound-orders").header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].expectedArrivalDate").value("2026-12-28"));
        // WMS 列表 + 详情同源
        mockMvc.perform(get("/api/wms/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w1().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].expectedArrivalDate").value("2026-12-28"));
        mockMvc.perform(get("/api/wms/inbound-orders/" + orderId)
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w1().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.order.expectedArrivalDate").value("2026-12-28"));

        // 省略 = null 不伪造（服务层建单同口径）
        InboundOrder noEta = inboundService.createOrder(fx.tenantId(),
                new InboundService.CreateInboundCommand(fx.custA().getId(), fx.w1().getId(),
                        InboundOrder.ArrivalType.CARTON, "A25-ETA-2", null,
                        List.of(new InboundService.LineSpec(fx.prodA().getId(), 1))), OP);
        mockMvc.perform(get("/api/oms/inbound-orders/" + noEta.getId())
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.accountA()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.order.expectedArrivalDate").value(
                        org.hamcrest.Matchers.nullValue()));
    }
}
