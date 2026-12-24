package com.fleexspace.app;

import com.fleexspace.inbound.domain.BoxInventory;
import com.fleexspace.inbound.domain.ClaimOrder;
import com.fleexspace.inbound.repo.ClaimOrderRepository;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.repo.InboundLineRepository;
import com.fleexspace.inbound.service.BoxInventoryService;
import com.fleexspace.inbound.service.ClaimService;
import com.fleexspace.inbound.service.InboundService;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.service.InventoryService;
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

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * WP-04 缺口端点补齐·REST 级（QA 第 23 轮 §五缺口①~⑤）：
 * ① GET/POST /api/wms/inbound-settings[/over-receipt] 超收开关读写（契约 WMS v1.0.10）——
 *    默认关、开启后超收仍须二次确认、开启 + 确认可超收、跨租户隔离；
 * ② POST /api/omp/inbound-orders/{id}/complete-cancel 取消终态（契约 OMP v1.0.7）；
 * ③ POST /api/omp/ops/claim-expiry/run 认领到期手动触发（契约 OMP v1.0.7）；
 * ④ GET /api/wms/inventory/boxes + POST /api/wms/inventory/boxes/{id}/convert 箱库存查询/转换；
 * ⑤ GET /api/wms/transshipment/box-frame 选箱引导三态（BOX_FRAME / LOOSE_PRODUCT_GUIDANCE / NONE）。
 * 造景走服务层（与 ContractGapEndpointsTest 同口径），断言只走 REST。
 */
@AutoConfigureMockMvc
class Wp04GapEndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "gap04-op";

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
    InboundLineRepository inboundLineRepository;
    @Autowired
    ClaimService claimService;
    @Autowired
    ClaimOrderRepository claimOrderRepository;
    @Autowired
    BoxInventoryService boxInventoryService;
    @Autowired
    InventoryService inventoryService;

    private record Fx(long tenantId, long warehouseId, long locationId, Customer customer, Product sku) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-G04-" + n, "WP04缺口租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("G04WH" + n);
        w.setName("WP04缺口仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);
        Zone zone = new Zone();
        zone.setTenantId(tid);
        zone.setWarehouseId(w.getId());
        zone.setCode("G04ZP" + n);
        zone.setType(Zone.ZoneType.POSITIVE);
        zone.setEnabled(true);
        zone = zoneRepository.save(zone);
        Location loc = new Location();
        loc.setTenantId(tid);
        loc.setZoneId(zone.getId());
        loc.setCode("G04KW01");
        loc.setEnabled(true);
        loc = locationRepository.save(loc);
        String account = "g04cust" + n;
        Customer customer = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "WP04缺口客户" + n, "Gap04 Co.", "US", account, "Gap04!234567",
                account + "@example.com", "18900000017", true,
                Set.of(w.getId()), account + "@example.com", "18900000017"), OP);
        customerService.changeStatus(tid, customer.getId(), Customer.Status.ACTIVE, OP);
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(customer.getId());
        p.setSku("G04-SKU-" + n);
        p.setName("WP04缺口产品" + n);
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        p = productRepository.save(p);
        return new Fx(tid, w.getId(), loc.getId(), customer, p);
    }

    private Product newProduct(Fx fx, String sku) {
        Product p = new Product();
        p.setTenantId(fx.tenantId());
        p.setCustomerId(fx.customer().getId());
        p.setSku(sku);
        p.setName(sku);
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        return productRepository.save(p);
    }

    private InboundOrder receivableOrder(Fx fx, int forecastQty) {
        InboundOrder order = inboundService.createOrder(fx.tenantId(), new InboundService.CreateInboundCommand(
                fx.customer().getId(), fx.warehouseId(), InboundOrder.ArrivalType.CARTON, "G04-IN", null,
                List.of(new InboundService.LineSpec(fx.sku().getId(), forecastQty))), OP);
        inboundService.submit(fx.tenantId(), order.getId(), OP);
        inboundService.approve(fx.tenantId(), order.getId(), OP);
        return order;
    }

    // ---------------------------------------------------------- ① 超收开关

    @Test
    void overReceiptSwitch_readWrite_gatesOverReceipt_andTenantIsolated() throws Exception {
        Fx fx = scenario();

        // 默认关（无设置行）
        mockMvc.perform(get("/api/wms/inbound-settings").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.warehouseId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.warehouseId").value(fx.warehouseId()))
                .andExpect(jsonPath("$.data.allowOverReceipt").value(false));

        // 开启
        mockMvc.perform(post("/api/wms/inbound-settings/over-receipt").header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"warehouseId\":%d,\"allowOverReceipt\":true}".formatted(fx.warehouseId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.allowOverReceipt").value(true));
        mockMvc.perform(get("/api/wms/inbound-settings").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.warehouseId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.allowOverReceipt").value(true));

        // 开启腿全链：预报 5、实收 7——未二次确认仍被第二闸拦下
        InboundOrder order = receivableOrder(fx, 5);
        long lineId = inboundLineRepository.findByTenantIdAndInboundOrderId(fx.tenantId(), order.getId())
                .get(0).getId();
        String receiveBody = """
                {"orderId":%d,"lines":[{"lineId":%d,"qty":7}],"confirmOverReceipt":%s}
                """;
        mockMvc.perform(post("/api/wms/inbound-orders/receive").header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(receiveBody.formatted(order.getId(), lineId, false)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("OVER_RECEIPT_CONFIRMATION_REQUIRED"));
        // 二次确认后超收放行
        mockMvc.perform(post("/api/wms/inbound-orders/receive").header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(receiveBody.formatted(order.getId(), lineId, true)))
                .andExpect(status().isOk());

        // warehouseId 缺失 → 400 明示（@Valid 口径）
        mockMvc.perform(post("/api/wms/inbound-settings/over-receipt").header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"allowOverReceipt\":true}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        // 跨租户隔离：另一租户读同一 warehouseId 仍为默认关
        long otherTid = tenantService.createTenant("T-G04-X", "隔离租户", "5PAE").getId();
        mockMvc.perform(get("/api/wms/inbound-settings").header("X-Tenant-Id", otherTid)
                        .param("warehouseId", String.valueOf(fx.warehouseId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.allowOverReceipt").value(false));

        // 关闭后恢复默认闸口径
        mockMvc.perform(post("/api/wms/inbound-settings/over-receipt").header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"warehouseId\":%d,\"allowOverReceipt\":false}".formatted(fx.warehouseId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.allowOverReceipt").value(false));
    }

    // ---------------------------------------------------------- ② completeCancel 终态

    @Test
    void completeCancel_movesCancellingToCancelled_andRejectsOtherwise() throws Exception {
        Fx fx = scenario();
        InboundOrder order = inboundService.createOrder(fx.tenantId(), new InboundService.CreateInboundCommand(
                fx.customer().getId(), fx.warehouseId(), InboundOrder.ArrivalType.CARTON, "G04-CXL", null,
                List.of(new InboundService.LineSpec(fx.sku().getId(), 3))), OP);

        // 未进 CANCELLING 直接完成取消 → 409
        mockMvc.perform(post("/api/omp/inbound-orders/" + order.getId() + "/complete-cancel")
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ILLEGAL_STATE_TRANSITION"));

        // 第一段取消 → CANCELLING；第二段完成 → CANCELLED 终态
        mockMvc.perform(post("/api/omp/inbound-orders/" + order.getId() + "/cancel")
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CANCELLING"));
        mockMvc.perform(post("/api/omp/inbound-orders/" + order.getId() + "/complete-cancel")
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CANCELLED"));

        // 终态再完成 → 409
        mockMvc.perform(post("/api/omp/inbound-orders/" + order.getId() + "/complete-cancel")
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ILLEGAL_STATE_TRANSITION"));

        // 不存在的单据 → 404
        mockMvc.perform(post("/api/omp/inbound-orders/999999999/complete-cancel")
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    // ---------------------------------------------------------- ③ 认领到期手动触发

    @Test
    void claimExpiryManualTrigger_expiresOnlyOverduePendingClaims() throws Exception {
        Fx fx = scenario();
        LocalDate today = LocalDate.now(ZoneId.of("America/Los_Angeles"));
        // 深挖十六轮：失效日入参校验后缩比造景改走仓储直改日期
        ClaimOrder overdue = claimService.createClaim(fx.tenantId(), new ClaimService.CreateClaimCommand(
                fx.warehouseId(), "G04-TRK-OLD", null, null, null, null, null, null), OP);
        overdue.setExpiryDate(today.minusDays(1));
        claimOrderRepository.save(overdue);
        ClaimOrder fresh = claimService.createClaim(fx.tenantId(), new ClaimService.CreateClaimCommand(
                fx.warehouseId(), "G04-TRK-NEW", null, null, null, null, null, today.plusDays(1)), OP);

        mockMvc.perform(post("/api/omp/ops/claim-expiry/run").header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.expiredCount").value(1));

        mockMvc.perform(get("/api/wms/claims/" + overdue.getId()).header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("EXPIRED"));
        mockMvc.perform(get("/api/wms/claims/" + fresh.getId()).header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PENDING_CLAIM"));

        // 幂等：再触发无新增到期
        mockMvc.perform(post("/api/omp/ops/claim-expiry/run").header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.expiredCount").value(0));
    }

    // ---------------------------------------------------------- ④ 箱库存查询/转换

    @Test
    void boxInventory_queryAndConvertToProducts() throws Exception {
        Fx fx = scenario();
        BoxInventory box = boxInventoryService.putawayBox(fx.tenantId(), new BoxInventoryService.PutawayBoxCommand(
                fx.customer().getId(), fx.warehouseId(), fx.sku().getId(), fx.locationId(),
                "G04-BOX-1", 3, 6, "G04-PAS"), OP);

        mockMvc.perform(get("/api/wms/inventory/boxes").header("X-Tenant-Id", fx.tenantId())
                        .param("customerId", String.valueOf(fx.customer().getId()))
                        .param("warehouseId", String.valueOf(fx.warehouseId()))
                        .param("productId", String.valueOf(fx.sku().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].id").value(box.getId()))
                .andExpect(jsonPath("$.data[0].qtyBoxes").value(3))
                .andExpect(jsonPath("$.data[0].qtyPerBox").value(6))
                .andExpect(jsonPath("$.data[0].boxBarcode").value("G04-BOX-1"));

        // 超量转换 → 400 明示范围
        mockMvc.perform(post("/api/wms/inventory/boxes/" + box.getId() + "/convert")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"boxes\":4}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        // 0 箱 → 400
        mockMvc.perform(post("/api/wms/inventory/boxes/" + box.getId() + "/convert")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"boxes\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        // 转 2 箱：箱库存剩 1 箱，产品库存入 12 件
        mockMvc.perform(post("/api/wms/inventory/boxes/" + box.getId() + "/convert")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"boxes\":2}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.qtyBoxes").value(1));
        mockMvc.perform(get("/api/wms/inventory/stock").header("X-Tenant-Id", fx.tenantId())
                        .param("customerId", String.valueOf(fx.customer().getId()))
                        .param("warehouseId", String.valueOf(fx.warehouseId()))
                        .param("productId", String.valueOf(fx.sku().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(12));

        // 不存在的箱库存行 → 404
        mockMvc.perform(post("/api/wms/inventory/boxes/999999999/convert")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"boxes\":1}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    // ---------------------------------------------------------- ⑤ 选箱引导三态

    @Test
    void boxFrameSelection_boxFrame_looseGuidance_none() throws Exception {
        Fx fx = scenario();

        // 有箱库存 → BOX_FRAME
        BoxInventory box = boxInventoryService.putawayBox(fx.tenantId(), new BoxInventoryService.PutawayBoxCommand(
                fx.customer().getId(), fx.warehouseId(), fx.sku().getId(), fx.locationId(),
                "G04-BOX-F", 2, 6, "G04-PAS"), OP);
        mockMvc.perform(get("/api/wms/transshipment/box-frame").header("X-Tenant-Id", fx.tenantId())
                        .param("customerId", String.valueOf(fx.customer().getId()))
                        .param("warehouseId", String.valueOf(fx.warehouseId()))
                        .param("productId", String.valueOf(fx.sku().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.kind").value("BOX_FRAME"))
                .andExpect(jsonPath("$.data.boxInventoryIds", contains(box.getId().intValue())))
                .andExpect(jsonPath("$.data.productLocationIds", empty()));

        // 只有散件库存 → LOOSE_PRODUCT_GUIDANCE
        Product loose = newProduct(fx, "G04-SKU-LOOSE");
        inventoryService.putaway(fx.tenantId(), new InventoryService.PutawayCommand(
                fx.customer().getId(), fx.warehouseId(), loose.getId(), fx.locationId(),
                LocalDate.now(ZoneId.of("America/Los_Angeles")), null, Inventory.Quality.POSITIVE,
                9, "TEST", "G04-LOOSE"), OP);
        mockMvc.perform(get("/api/wms/transshipment/box-frame").header("X-Tenant-Id", fx.tenantId())
                        .param("customerId", String.valueOf(fx.customer().getId()))
                        .param("warehouseId", String.valueOf(fx.warehouseId()))
                        .param("productId", String.valueOf(loose.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.kind").value("LOOSE_PRODUCT_GUIDANCE"))
                .andExpect(jsonPath("$.data.boxInventoryIds", empty()))
                .andExpect(jsonPath("$.data.productLocationIds", contains((int) fx.locationId())));

        // 两者皆无 → NONE（不留空框无路）
        Product none = newProduct(fx, "G04-SKU-NONE");
        mockMvc.perform(get("/api/wms/transshipment/box-frame").header("X-Tenant-Id", fx.tenantId())
                        .param("customerId", String.valueOf(fx.customer().getId()))
                        .param("warehouseId", String.valueOf(fx.warehouseId()))
                        .param("productId", String.valueOf(none.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.kind").value("NONE"))
                .andExpect(jsonPath("$.data.boxInventoryIds", empty()))
                .andExpect(jsonPath("$.data.productLocationIds", empty()));
    }
}
