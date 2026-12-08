package com.fleexspace.app;

import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.domain.StocktakeOrder;
import com.fleexspace.inventory.repo.InventoryRepository;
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
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 库存调整 REST 端点小包·REST 级（契约 WMS v1.0.13）：
 * ① POST /api/wms/inventory/adjustments 库存调整提交（TC-WP03-008：即时生效、流水留痕；
 *    服务层守卫原文透出——调整量不可为 0 / 无流水幽灵行拒绝 / 负调整不得击穿可用量；
 *    跨租户 404；docNo 省略服务端生成）；
 * ② GET /api/wms/inventory/adjustments 调整记录列表（type=ADJUST 子集，按 docNo 回查）；
 * ③ GET /api/wms/inventory/stocktakes/{id} 盘点单详情（单头 + 盘点行留痕）；
 * ④ D0002 守卫经既有 submit 端点透出（盘亏超可用量被拒，原文断言）。
 * 造景走服务层（与 DirectoryEndpointsTest 同口径），断言只走 REST。
 */
@AutoConfigureMockMvc
class InventoryAdjustEndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "adj-op";
    private static final ZoneId TZ = ZoneId.of("America/Los_Angeles");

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
    InventoryService inventoryService;
    @Autowired
    InventoryRepository inventoryRepository;

    private record Fx(long tenantId, Warehouse wh, long locationId, Customer customer, Product product) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-ADJ-" + n, "调整租户" + n, "5PAE").getId();

        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("ADJWH-" + n);
        w.setName("ADJWH-" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);

        Zone z = new Zone();
        z.setTenantId(tid);
        z.setWarehouseId(w.getId());
        z.setCode("ADJZ-" + n);
        z.setType(Zone.ZoneType.POSITIVE);
        z.setEnabled(true);
        z = zoneRepository.save(z);

        Location loc = new Location();
        loc.setTenantId(tid);
        loc.setZoneId(z.getId());
        loc.setCode("ADJKW01");
        loc.setEnabled(true);
        loc.setSystemVirtual(false);
        loc = locationRepository.save(loc);

        String account = "adjcust" + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "调整客户" + n, "ADJ Co." + n, "US", account, "Adj!23456789",
                account + "@example.com", "18900000031", true,
                Set.of(w.getId()), account + "@example.com", "18900000031"), OP);
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, OP);

        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(c.getId());
        p.setSku("ADJ-SKU-" + n);
        p.setBarcode("BC-ADJ-" + n);
        p.setName("调整产品" + n);
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        p = productRepository.save(p);

        return new Fx(tid, w, loc.getId(), c, p);
    }

    private Inventory putaway(Fx fx, int qty, String docNo) {
        return inventoryService.putaway(fx.tenantId(), new InventoryService.PutawayCommand(
                fx.customer().getId(), fx.wh().getId(), fx.product().getId(), fx.locationId(),
                LocalDate.now(TZ), null, Inventory.Quality.POSITIVE, qty, "TEST", docNo), OP);
    }

    // ---------------------------------------------------------- ① 调整提交正向 + ② 记录回查

    @Test
    void adjust_positiveAndNegative_immediateWithTrace_andQueryByDocNo() throws Exception {
        Fx fx = scenario();
        Inventory row = putaway(fx, 5, "PA-ADJ-1");

        mockMvc.perform(post("/api/wms/inventory/adjustments").header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inventoryId\":%d,\"delta\":1,\"docNo\":\"ADJ-T-1\"}".formatted(row.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.qtyTotal").value(6))
                .andExpect(jsonPath("$.data.qtyAvailable").value(6));

        mockMvc.perform(post("/api/wms/inventory/adjustments").header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inventoryId\":%d,\"delta\":-2,\"docNo\":\"ADJ-T-2\"}".formatted(row.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.qtyTotal").value(4))
                .andExpect(jsonPath("$.data.qtyAvailable").value(4));

        // 调整记录列表：两条 ADJUST 流水，id 降序（最新在前）
        mockMvc.perform(get("/api/wms/inventory/adjustments").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.wh().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.items[0].docNo").value("ADJ-T-2"))
                .andExpect(jsonPath("$.data.items[0].type").value("ADJUST"))
                .andExpect(jsonPath("$.data.items[0].deltaTotal").value(-2))
                .andExpect(jsonPath("$.data.items[1].docNo").value("ADJ-T-1"))
                .andExpect(jsonPath("$.data.items[1].deltaTotal").value(1));

        // 按 docNo 回查单条
        mockMvc.perform(get("/api/wms/inventory/adjustments").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.wh().getId()))
                        .param("docNo", "ADJ-T-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].inventoryId").value(row.getId()));
    }

    @Test
    void adjust_docNoOmitted_serverGenerates() throws Exception {
        Fx fx = scenario();
        Inventory row = putaway(fx, 3, "PA-ADJ-2");

        mockMvc.perform(post("/api/wms/inventory/adjustments").header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inventoryId\":%d,\"delta\":1}".formatted(row.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.qtyTotal").value(4));

        mockMvc.perform(get("/api/wms/inventory/adjustments").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.wh().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].docNo", startsWith("ADJ-" + row.getId() + "-")));
    }

    // ---------------------------------------------------------- ① 守卫与越权

    @Test
    void adjust_guards_serviceMessagesPassThrough() throws Exception {
        Fx fx = scenario();
        Inventory row = putaway(fx, 5, "PA-ADJ-3");

        // 调整量为 0
        mockMvc.perform(post("/api/wms/inventory/adjustments").header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inventoryId\":%d,\"delta\":0,\"docNo\":\"ADJ-G-0\"}".formatted(row.getId())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message", containsString("调整量不可为 0")));

        // 负调整击穿可用量
        mockMvc.perform(post("/api/wms/inventory/adjustments").header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inventoryId\":%d,\"delta\":-99,\"docNo\":\"ADJ-G-1\"}".formatted(row.getId())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message", containsString("调整后可用库存为负")));

        // 无流水的幽灵行（直接落库、从未产生流水）拒绝调整
        Inventory ghost = new Inventory();
        ghost.setTenantId(fx.tenantId());
        ghost.setCustomerId(fx.customer().getId());
        ghost.setWarehouseId(fx.wh().getId());
        ghost.setProductId(fx.product().getId());
        ghost.setLocationId(fx.locationId());
        ghost.setBatchNo(LocalDate.now(TZ).plusDays(7)); // 批次错开，避免与上架行撞账本唯一键
        ghost.setQuality(Inventory.Quality.POSITIVE);
        ghost = inventoryRepository.save(ghost);
        mockMvc.perform(post("/api/wms/inventory/adjustments").header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inventoryId\":%d,\"delta\":1,\"docNo\":\"ADJ-G-2\"}".formatted(ghost.getId())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message", containsString("仅可调整产生过流水的库存")));

        // inventoryId 缺失 → @Valid 收口 400（非 500）
        mockMvc.perform(post("/api/wms/inventory/adjustments").header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"delta\":1,\"docNo\":\"ADJ-G-3\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message", containsString("inventoryId")));
    }

    @Test
    void adjust_crossTenant_notFound() throws Exception {
        Fx fx = scenario();
        Inventory row = putaway(fx, 5, "PA-ADJ-4");
        long otherTid = tenantService.createTenant("T-ADJ-OTHER", "他人租户", "5PAE").getId();

        mockMvc.perform(post("/api/wms/inventory/adjustments").header("X-Tenant-Id", otherTid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inventoryId\":%d,\"delta\":1,\"docNo\":\"ADJ-X-1\"}".formatted(row.getId())))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"))
                .andExpect(jsonPath("$.message", containsString("库存行不存在")));

        // 跨租户查调整记录：空列不泄露
        mockMvc.perform(get("/api/wms/inventory/adjustments").header("X-Tenant-Id", otherTid)
                        .param("warehouseId", String.valueOf(fx.wh().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
    }

    // ---------------------------------------------------------- ③ 盘点详情 + ④ D0002 透出

    @Test
    void stocktakeDetail_linesTrace_beforeAndAfterSubmit() throws Exception {
        Fx fx = scenario();
        Inventory row = putaway(fx, 5, "PA-ADJ-5");
        StocktakeOrder order = inventoryService.startStocktake(fx.tenantId(),
                fx.customer().getId(), fx.wh().getId(), StocktakeOrder.ScopeType.PRODUCT,
                fx.product().getId(), null, OP);

        mockMvc.perform(get("/api/wms/inventory/stocktakes/" + order.getId())
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.order.id").value(order.getId()))
                .andExpect(jsonPath("$.data.order.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.data.lines", hasSize(1)))
                .andExpect(jsonPath("$.data.lines[0].inventoryId").value(row.getId()))
                .andExpect(jsonPath("$.data.lines[0].bookQty").value(5))
                .andExpect(jsonPath("$.data.lines[0].countedQty").value(nullValue()))
                .andExpect(jsonPath("$.data.lines[0].diffQty").value(nullValue()));

        inventoryService.submitStocktake(fx.tenantId(), order.getId(),
                java.util.Map.of(row.getId(), 4), OP);

        mockMvc.perform(get("/api/wms/inventory/stocktakes/" + order.getId())
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.order.status").value("COMPLETED"))
                .andExpect(jsonPath("$.data.lines[0].countedQty").value(4))
                .andExpect(jsonPath("$.data.lines[0].diffQty").value(-1));

        // 不存在 / 跨租户均 404，文案与服务层一致
        mockMvc.perform(get("/api/wms/inventory/stocktakes/999999999")
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message", containsString("盘点单不存在")));
        long otherTid = tenantService.createTenant("T-ADJ-OTHER2", "他人租户2", "5PAE").getId();
        mockMvc.perform(get("/api/wms/inventory/stocktakes/" + order.getId())
                        .header("X-Tenant-Id", otherTid))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message", containsString("盘点单不存在")));
    }

    @Test
    void stocktakeSubmit_d0002Guard_passesThroughRest() throws Exception {
        Fx fx = scenario();
        Inventory row = putaway(fx, 5, "PA-ADJ-6");
        // 锁定 4 件 → 可用 1；盘点实盘 3（盘亏 2）超过可用量 → D0002 拒绝
        inventoryService.lockForOrder(fx.tenantId(), new InventoryService.LockCommand(
                "OBS-ADJ-6", "OUTBOUND", fx.customer().getId(), fx.wh().getId(), fx.product().getId(), 4), OP);
        StocktakeOrder order = inventoryService.startStocktake(fx.tenantId(),
                fx.customer().getId(), fx.wh().getId(), StocktakeOrder.ScopeType.PRODUCT,
                fx.product().getId(), null, OP);

        mockMvc.perform(post("/api/wms/inventory/stocktakes/" + order.getId() + "/submit")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"%d\":3}".formatted(row.getId())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message",
                        containsString("盘亏超过可用库存（部分被锁定占用），请先处理锁定单据")));
    }
}
