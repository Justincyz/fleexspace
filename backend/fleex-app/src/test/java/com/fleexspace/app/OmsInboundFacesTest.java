package com.fleexspace.app;

import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.repo.InboundLineRepository;
import com.fleexspace.inbound.service.InboundService;
import com.fleexspace.inbound.service.PutawayService;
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
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * OMS 入库三缺口补面·REST 级（契约 OMS v1.0.14）：
 * ① GET /api/oms/inbound-orders 客户维度列表——范围由账号归属客户决定（不接受自报
 * customerId 扩权，出库列表先例），status/仓库/关键字（单号或跟踪号）/创建时间窗筛选 + 分页；
 * ② GET /api/oms/inbound-orders/{id} 行级详情——单头 + 行三量 + 箱明细 + 差异，
 * 他客户单据按不存在处理（404 NOT_FOUND，InboundQueryService 仓库维度先例）；
 * ③ POST /api/oms/inbound-orders/discrepancies/{id}/confirm 差异客户确认——
 * 服务层 confirmDiscrepancy 接出 REST 面，客户范围守卫同详情口径。
 * 造景走服务层，断言只走 REST。
 */
@AutoConfigureMockMvc
class OmsInboundFacesTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "oif-op";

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
    PutawayService putawayService;
    @Autowired
    InboundLineRepository lineRepository;
    @Autowired
    com.fleexspace.inbound.repo.InboundDiscrepancyRepository discrepancyRepository;

    private record Fx(long tenantId, Warehouse w1, Warehouse w2, long locP1,
                      Customer custA, Customer custB, String accountA, String accountB,
                      Product prodA1, Product prodA2, Product prodB1) {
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

    private Customer newCustomer(long tid, int n, String tag, Set<Long> usableWarehouseIds) {
        String account = "oif" + tag + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "入库面客户" + tag + n, tag + " Co.", "US", account, "Oif!23456789",
                account + "@example.com", "18900000031", true,
                usableWarehouseIds, account + "@example.com", "18900000031"), OP);
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, OP);
        return c;
    }

    private Product newProduct(long tid, long customerId, String sku) {
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(customerId);
        p.setSku(sku);
        p.setBarcode("BC-" + sku);
        p.setName("产品" + sku);
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        return productRepository.save(p);
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-OIF-" + n, "入库面租户" + n, "5PAE").getId();
        Warehouse w1 = newWarehouse(tid, "OIFWH1-" + n);
        Warehouse w2 = newWarehouse(tid, "OIFWH2-" + n);
        Zone zp = new Zone();
        zp.setTenantId(tid);
        zp.setWarehouseId(w1.getId());
        zp.setCode("OIFZP" + n);
        zp.setType(Zone.ZoneType.POSITIVE);
        zp.setEnabled(true);
        zoneRepository.save(zp);
        Location loc = new Location();
        loc.setTenantId(tid);
        loc.setZoneId(zp.getId());
        loc.setCode("OIFKW01");
        loc.setEnabled(true);
        loc.setSystemVirtual(false);
        locationRepository.save(loc);
        Customer custA = newCustomer(tid, n, "A", Set.of(w1.getId(), w2.getId()));
        Customer custB = newCustomer(tid, n, "B", Set.of(w2.getId()));
        return new Fx(tid, w1, w2, loc.getId(), custA, custB, "oifA" + n, "oifB" + n,
                newProduct(tid, custA.getId(), "OIF-A1-" + n),
                newProduct(tid, custA.getId(), "OIF-A2-" + n),
                newProduct(tid, custB.getId(), "OIF-B1-" + n));
    }

    private InboundOrder newOrder(Fx fx, Customer customer, Warehouse warehouse, Product product,
                                  int forecastQty, String trackingNo) {
        return inboundService.createOrder(fx.tenantId(), new InboundService.CreateInboundCommand(
                customer.getId(), warehouse.getId(), InboundOrder.ArrivalType.CARTON, trackingNo, null,
                List.of(new InboundService.LineSpec(product.getId(), forecastQty))), OP);
    }

    /** 少收造景：预报 5 实收 3（箱收）→ finish 后 SHORTAGE 差异 PENDING_CONFIRM。 */
    private InboundOrder shortReceivedOrder(Fx fx) {
        InboundOrder order = inboundService.createOrder(fx.tenantId(), new InboundService.CreateInboundCommand(
                fx.custA().getId(), fx.w1().getId(), InboundOrder.ArrivalType.CARTON, "OIF-TRK-SHORT", null,
                List.of(new InboundService.LineSpec(fx.prodA1().getId(), 5),
                        new InboundService.LineSpec(fx.prodA2().getId(), 4))), OP);
        inboundService.submit(fx.tenantId(), order.getId(), OP);
        inboundService.approve(fx.tenantId(), order.getId(), OP);
        inboundService.receiveBox(fx.tenantId(), order.getId(), "OIF-BOX-1", fx.prodA1().getId(), 3, false, OP);
        long line2 = lineRepository.findByTenantIdAndInboundOrderId(fx.tenantId(), order.getId()).stream()
                .filter(l -> l.getProductId().equals(fx.prodA2().getId())).findFirst().orElseThrow().getId();
        inboundService.receive(fx.tenantId(), new InboundService.ReceiveCommand(
                order.getId(), List.of(new InboundService.ReceiveLine(line2, 4)), false), OP);
        inboundService.finishReceiving(fx.tenantId(), order.getId(), OP);
        return order;
    }

    // ---------------------------------------------------------- ① 客户维度列表

    @Test
    void omsInboundList_customerScopeFiltersPaginationAndWindow() throws Exception {
        Fx fx = scenario();
        InboundOrder o1 = newOrder(fx, fx.custA(), fx.w1(), fx.prodA1(), 3, "OIF-TRK-1");
        InboundOrder o2 = newOrder(fx, fx.custA(), fx.w1(), fx.prodA1(), 3, "OIF-TRK-2");
        inboundService.cancel(fx.tenantId(), o2.getId(), OP); // → CANCELLING
        InboundOrder o3 = newOrder(fx, fx.custA(), fx.w2(), fx.prodA2(), 3, "OIF-TRK-3");
        newOrder(fx, fx.custB(), fx.w2(), fx.prodB1(), 3, "OIF-TRK-4");

        // 客户范围：A 只见自己的 3 单，id 降序，他客户单不出现
        mockMvc.perform(get("/api/oms/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.items", hasSize(3)))
                .andExpect(jsonPath("$.data.items[0].id").value(o3.getId()))
                .andExpect(jsonPath("$.data.items[2].id").value(o1.getId()))
                .andExpect(jsonPath("$.data.items[0].customerId").value(fx.custA().getId()));
        // B 只见自己的 1 单
        mockMvc.perform(get("/api/oms/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountB()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1));

        // status 筛选
        mockMvc.perform(get("/api/oms/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("status", "CANCELLING"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(o2.getId()));
        // 仓库筛选
        mockMvc.perform(get("/api/oms/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA())
                        .param("warehouseId", String.valueOf(fx.w2().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(o3.getId()));

        // 关键字：单号子串 / 跟踪号子串 / 大小写不敏感
        mockMvc.perform(get("/api/oms/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("keyword", o1.getDocNo()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(o1.getId()));
        mockMvc.perform(get("/api/oms/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("keyword", "TRK-2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(o2.getId()));
        mockMvc.perform(get("/api/oms/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("keyword", "trk-3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(o3.getId()));
        // 关键字命中他客户单号也不得越权
        mockMvc.perform(get("/api/oms/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("keyword", "TRK-4"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));

        // 创建时间窗：[from, to] 双闭（仓内流水列表先例）
        String from = Instant.now().minus(1, ChronoUnit.HOURS).toString();
        String to = Instant.now().plus(1, ChronoUnit.HOURS).toString();
        mockMvc.perform(get("/api/oms/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("createdFrom", from).param("createdTo", to))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3));
        mockMvc.perform(get("/api/oms/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("createdFrom", to))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
        mockMvc.perform(get("/api/oms/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("createdTo", from))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
        // from 晚于 to → 400 明示，不静默
        mockMvc.perform(get("/api/oms/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("createdFrom", to).param("createdTo", from))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        // 分页：size=2 两页翻完
        mockMvc.perform(get("/api/oms/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("page", "0").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.items", hasSize(2)));
        mockMvc.perform(get("/api/oms/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("page", "1").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(1)));
        // 分页参数非法 → 400 明示
        mockMvc.perform(get("/api/oms/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("size", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mockMvc.perform(get("/api/oms/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("page", "-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        // 账号不存在 → 404 ACCOUNT_NOT_FOUND
        mockMvc.perform(get("/api/oms/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", "oif-nobody"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
    }

    // ---------------------------------------------------------- ② 行级详情

    @Test
    void omsInboundDetail_linesBoxesDiscrepanciesAndScopeGuard() throws Exception {
        Fx fx = scenario();
        InboundOrder order = shortReceivedOrder(fx);

        mockMvc.perform(get("/api/oms/inbound-orders/" + order.getId()).header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.order.id").value(order.getId()))
                .andExpect(jsonPath("$.data.order.docNo").value(order.getDocNo()))
                .andExpect(jsonPath("$.data.order.status").value("RECEIVED"))
                .andExpect(jsonPath("$.data.order.hasAbnormal").value(true))
                .andExpect(jsonPath("$.data.lines", hasSize(2)))
                .andExpect(jsonPath("$.data.lines[?(@.productId == " + fx.prodA1().getId() + ")].forecastQty")
                        .value(contains(5)))
                .andExpect(jsonPath("$.data.lines[?(@.productId == " + fx.prodA1().getId() + ")].receivedQty")
                        .value(contains(3)))
                .andExpect(jsonPath("$.data.lines[?(@.productId == " + fx.prodA1().getId() + ")].putawayQty")
                        .value(contains(0)))
                .andExpect(jsonPath("$.data.lines[?(@.productId == " + fx.prodA2().getId() + ")].forecastQty")
                        .value(contains(4)))
                .andExpect(jsonPath("$.data.lines[?(@.productId == " + fx.prodA2().getId() + ")].receivedQty")
                        .value(contains(4)))
                .andExpect(jsonPath("$.data.boxes", hasSize(1)))
                .andExpect(jsonPath("$.data.boxes[0].boxMarkNo").value("OIF-BOX-1"))
                .andExpect(jsonPath("$.data.boxes[0].qty").value(3))
                .andExpect(jsonPath("$.data.discrepancies", hasSize(1)))
                .andExpect(jsonPath("$.data.discrepancies[0].type").value("SHORTAGE"))
                .andExpect(jsonPath("$.data.discrepancies[0].diffQty").value(2))
                .andExpect(jsonPath("$.data.discrepancies[0].status").value("PENDING_CONFIRM"));

        // 上架进度回读：上架实收 3 件后行 putawayQty 跟随
        var putaways = putawayService.listPutawayOrders(fx.tenantId(), order.getId());
        var paLine = putawayService.listLines(fx.tenantId(), putaways.get(0).getId()).stream()
                .filter(l -> l.getProductId().equals(fx.prodA1().getId())).findFirst().orElseThrow();
        putawayService.completeLine(fx.tenantId(), putaways.get(0).getId(), paLine.getId(),
                fx.locP1(), 3, OP);
        mockMvc.perform(get("/api/oms/inbound-orders/" + order.getId()).header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.lines[?(@.productId == " + fx.prodA1().getId() + ")].putawayQty")
                        .value(contains(3)));

        // 他客户读本单 → 404 NOT_FOUND（不泄露存在性）
        mockMvc.perform(get("/api/oms/inbound-orders/" + order.getId()).header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountB()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        // 不存在的单 → 404 NOT_FOUND
        mockMvc.perform(get("/api/oms/inbound-orders/99999999").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        // 账号不存在 → 404 ACCOUNT_NOT_FOUND
        mockMvc.perform(get("/api/oms/inbound-orders/" + order.getId()).header("X-Tenant-Id", fx.tenantId())
                        .param("account", "oif-nobody"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
    }

    // ---------------------------------------------------------- ③ 差异客户确认

    @Test
    void omsDiscrepancyConfirm_flowAndScopeGuard() throws Exception {
        Fx fx = scenario();
        InboundOrder order = shortReceivedOrder(fx);
        long discrepancyId = discrepancyIdOf(fx, order);

        // 他客户确认 → 404 NOT_FOUND（不泄露存在性）
        mockMvc.perform(post("/api/oms/inbound-orders/discrepancies/" + discrepancyId + "/confirm")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.accountB()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        // 本客户确认 → CONFIRMED
        mockMvc.perform(post("/api/oms/inbound-orders/discrepancies/" + discrepancyId + "/confirm")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.accountA()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(discrepancyId))
                .andExpect(jsonPath("$.data.status").value("CONFIRMED"));
        // 重复确认 → 409 非法状态原文（服务层既有口径，不新造）
        mockMvc.perform(post("/api/oms/inbound-orders/discrepancies/" + discrepancyId + "/confirm")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.accountA()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ILLEGAL_STATE_TRANSITION"))
                .andExpect(jsonPath("$.message").value("差异记录已处理，不可重复确认"));
        // 不存在的差异 → 404 NOT_FOUND
        mockMvc.perform(post("/api/oms/inbound-orders/discrepancies/99999999/confirm")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.accountA()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    private long discrepancyIdOf(Fx fx, InboundOrder order) {
        return discrepancyRepository.findByTenantIdAndInboundOrderId(fx.tenantId(), order.getId())
                .get(0).getId();
    }
}
