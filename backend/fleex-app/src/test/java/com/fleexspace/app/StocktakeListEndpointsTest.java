package com.fleexspace.app;

import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.domain.StocktakeOrder;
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
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 盘点单列表端点补面·REST 级（契约 WMS v1.0.18）：
 * GET /api/wms/inventory/stocktakes——盘点此前只有发起/详情/提交/取消四端点，
 * 前端盘点链接线包（frontend/README §33）登记 real 模式无列表面。
 * 口径：仓库必填维度（沿 WMS 仓库隔离口径：locationStock / transactions 同形），
 * status / scopeType / customerId / createdAt 时间窗可选筛选，id 降序服务端分页，
 * 回单头集（行明细仍走详情端点）。造景走服务层（与 InventoryAdjustEndpointsTest 同口径），断言只走 REST。
 */
@AutoConfigureMockMvc
class StocktakeListEndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "stk-op";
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

    private record Fx(long tenantId, Warehouse whA, long locA1, long locA2, Warehouse whB, long locB,
                      Customer cust1, Customer cust2, Product prod1, Product prod2, Product prod3) {
    }

    private Warehouse warehouse(long tid, String code) {
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode(code);
        w.setName(code);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        return warehouseRepository.save(w);
    }

    private long location(long tid, long warehouseId, String zoneCode, String locCode) {
        Zone z = new Zone();
        z.setTenantId(tid);
        z.setWarehouseId(warehouseId);
        z.setCode(zoneCode);
        z.setType(Zone.ZoneType.POSITIVE);
        z.setEnabled(true);
        z = zoneRepository.save(z);
        Location loc = new Location();
        loc.setTenantId(tid);
        loc.setZoneId(z.getId());
        loc.setCode(locCode);
        loc.setEnabled(true);
        loc.setSystemVirtual(false);
        return locationRepository.save(loc).getId();
    }

    private Customer customer(long tid, int n, String tag, Set<Long> warehouseIds) {
        String account = "stk" + tag + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "盘点客户" + tag + n, "STK Co." + tag + n, "US", account, "Stk!23456789",
                account + "@example.com", "18900000041", true,
                warehouseIds, account + "@example.com", "18900000041"), OP);
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, OP);
        return c;
    }

    private Product product(long tid, long customerId, String sku) {
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(customerId);
        p.setSku(sku);
        p.setBarcode("BC-" + sku);
        p.setName("盘点产品" + sku);
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        return productRepository.save(p);
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-STK-" + n, "盘点租户" + n, "5PAE").getId();
        Warehouse whA = warehouse(tid, "STKWH-A" + n);
        long locA1 = location(tid, whA.getId(), "STKZA1-" + n, "STKA01");
        long locA2 = location(tid, whA.getId(), "STKZA2-" + n, "STKA02");
        Warehouse whB = warehouse(tid, "STKWH-B" + n);
        long locB = location(tid, whB.getId(), "STKZB-" + n, "STKB01");
        Customer c1 = customer(tid, n, "a", Set.of(whA.getId(), whB.getId()));
        Customer c2 = customer(tid, n, "b", Set.of(whA.getId()));
        Product p1 = product(tid, c1.getId(), "STK-SKU1-" + n);
        Product p2 = product(tid, c1.getId(), "STK-SKU2-" + n);
        Product p3 = product(tid, c2.getId(), "STK-SKU3-" + n);
        return new Fx(tid, whA, locA1, locA2, whB, locB, c1, c2, p1, p2, p3);
    }

    private Inventory putaway(Fx fx, Customer customer, Warehouse wh, Product product, long locationId,
                              int qty, String docNo) {
        return inventoryService.putaway(fx.tenantId(), new InventoryService.PutawayCommand(
                customer.getId(), wh.getId(), product.getId(), locationId,
                LocalDate.now(TZ), null, Inventory.Quality.POSITIVE, qty, "TEST", docNo), OP);
    }

    /** 三单造景：o1 已完成（按产品）/ o2 已取消（按库位）/ o3 进行中（他客户、按产品），同在 A 仓。 */
    private record Orders(StocktakeOrder o1, StocktakeOrder o2, StocktakeOrder o3) {
    }

    private Orders threeOrders(Fx fx) {
        Inventory row1 = putaway(fx, fx.cust1(), fx.whA(), fx.prod1(), fx.locA1(), 5, "PA-STK-1");
        StocktakeOrder o1 = inventoryService.startStocktake(fx.tenantId(), fx.cust1().getId(), fx.whA().getId(),
                StocktakeOrder.ScopeType.PRODUCT, fx.prod1().getId(), null, OP);
        inventoryService.submitStocktake(fx.tenantId(), o1.getId(), Map.of(row1.getId(), 5), OP);

        putaway(fx, fx.cust1(), fx.whA(), fx.prod2(), fx.locA2(), 3, "PA-STK-2");
        StocktakeOrder o2 = inventoryService.startStocktake(fx.tenantId(), fx.cust1().getId(), fx.whA().getId(),
                StocktakeOrder.ScopeType.LOCATION, null, fx.locA2(), OP);
        inventoryService.cancelStocktake(fx.tenantId(), o2.getId(), OP);

        putaway(fx, fx.cust2(), fx.whA(), fx.prod3(), fx.locA1(), 7, "PA-STK-3");
        StocktakeOrder o3 = inventoryService.startStocktake(fx.tenantId(), fx.cust2().getId(), fx.whA().getId(),
                StocktakeOrder.ScopeType.PRODUCT, fx.prod3().getId(), null, OP);
        return new Orders(o1, o2, o3);
    }

    // ---------------------------------------------------------- 全量回读 + 分页

    @Test
    void list_allInWarehouse_idDesc_pagination() throws Exception {
        Fx fx = scenario();
        Orders o = threeOrders(fx);

        mockMvc.perform(get("/api/wms/inventory/stocktakes").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.whA().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.page").value(0))
                .andExpect(jsonPath("$.data.size").value(50))
                .andExpect(jsonPath("$.data.items", hasSize(3)))
                // id 降序：最新建的 o3 在前
                .andExpect(jsonPath("$.data.items[0].id").value(o.o3().getId()))
                .andExpect(jsonPath("$.data.items[1].id").value(o.o2().getId()))
                .andExpect(jsonPath("$.data.items[2].id").value(o.o1().getId()))
                // 单头字段齐备、行明细不塞进列表
                .andExpect(jsonPath("$.data.items[0].status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.data.items[0].scopeType").value("PRODUCT"))
                .andExpect(jsonPath("$.data.items[0].customerId").value(fx.cust2().getId()))
                .andExpect(jsonPath("$.data.items[0].warehouseId").value(fx.whA().getId()))
                .andExpect(jsonPath("$.data.items[0].productId").value(fx.prod3().getId()))
                .andExpect(jsonPath("$.data.items[0].lines").doesNotExist());

        // 分页：size=2 两页合集恰为三单
        mockMvc.perform(get("/api/wms/inventory/stocktakes").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.whA().getId()))
                        .param("page", "0").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.items", hasSize(2)))
                .andExpect(jsonPath("$.data.items[0].id").value(o.o3().getId()));
        mockMvc.perform(get("/api/wms/inventory/stocktakes").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.whA().getId()))
                        .param("page", "1").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].id").value(o.o1().getId()));
    }

    // ---------------------------------------------------------- 筛选面

    @Test
    void list_filters_statusScopeCustomer() throws Exception {
        Fx fx = scenario();
        Orders o = threeOrders(fx);
        String wh = String.valueOf(fx.whA().getId());

        mockMvc.perform(get("/api/wms/inventory/stocktakes").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", wh).param("status", "COMPLETED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(o.o1().getId()));
        mockMvc.perform(get("/api/wms/inventory/stocktakes").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", wh).param("status", "IN_PROGRESS"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(o.o3().getId()));
        mockMvc.perform(get("/api/wms/inventory/stocktakes").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", wh).param("scopeType", "LOCATION"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(o.o2().getId()))
                .andExpect(jsonPath("$.data.items[0].locationId").value(fx.locA2()));
        mockMvc.perform(get("/api/wms/inventory/stocktakes").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", wh).param("customerId", String.valueOf(fx.cust1().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2));
        mockMvc.perform(get("/api/wms/inventory/stocktakes").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", wh).param("customerId", String.valueOf(fx.cust2().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(o.o3().getId()));
        // 组合筛选：客户 1 + 已取消 → o2
        mockMvc.perform(get("/api/wms/inventory/stocktakes").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", wh)
                        .param("customerId", String.valueOf(fx.cust1().getId()))
                        .param("status", "CANCELLED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(o.o2().getId()));
    }

    @Test
    void list_createdWindow() throws Exception {
        Fx fx = scenario();
        threeOrders(fx);
        String wh = String.valueOf(fx.whA().getId());
        Instant now = Instant.now();

        mockMvc.perform(get("/api/wms/inventory/stocktakes").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", wh)
                        .param("from", now.minusSeconds(3600).toString())
                        .param("to", now.plusSeconds(3600).toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3));
        // 起点在未来 → 空
        mockMvc.perform(get("/api/wms/inventory/stocktakes").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", wh)
                        .param("from", now.plusSeconds(3600).toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
        // 终点在过去 → 空
        mockMvc.perform(get("/api/wms/inventory/stocktakes").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", wh)
                        .param("to", now.minusSeconds(3600).toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
    }

    // ---------------------------------------------------------- 仓库隔离 / 空集 / 分页守卫

    @Test
    void list_warehouseIsolation_andCrossTenantEmpty() throws Exception {
        Fx fx = scenario();
        threeOrders(fx);
        // B 仓另起一单（客户 1 的产品 1 在 B 仓上架后按产品盘点）
        putaway(fx, fx.cust1(), fx.whB(), fx.prod1(), fx.locB(), 2, "PA-STK-B1");
        StocktakeOrder oB = inventoryService.startStocktake(fx.tenantId(), fx.cust1().getId(), fx.whB().getId(),
                StocktakeOrder.ScopeType.PRODUCT, fx.prod1().getId(), null, OP);

        // A 仓列表不含 B 仓单
        mockMvc.perform(get("/api/wms/inventory/stocktakes").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.whA().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3));
        // B 仓列表只有 oB
        mockMvc.perform(get("/api/wms/inventory/stocktakes").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.whB().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(oB.getId()));
        // 跨租户：空列不泄露
        long otherTid = tenantService.createTenant("T-STK-OTHER", "他人租户", "5PAE").getId();
        mockMvc.perform(get("/api/wms/inventory/stocktakes").header("X-Tenant-Id", otherTid)
                        .param("warehouseId", String.valueOf(fx.whA().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0))
                .andExpect(jsonPath("$.data.items", hasSize(0)));
    }

    @Test
    void list_emptyWarehouse_andPageGuards() throws Exception {
        Fx fx = scenario();
        String wh = String.valueOf(fx.whA().getId());

        // 无任何盘点单的仓：空集
        mockMvc.perform(get("/api/wms/inventory/stocktakes").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", wh))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0))
                .andExpect(jsonPath("$.data.items", hasSize(0)));

        // 分页非法 → 400 明示（与流水/库位列表同口径）
        mockMvc.perform(get("/api/wms/inventory/stocktakes").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", wh).param("size", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message", containsString("分页参数非法")));
        mockMvc.perform(get("/api/wms/inventory/stocktakes").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", wh).param("page", "-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message", containsString("分页参数非法")));
        // warehouseId 缺失 → 400（必填维度）
        mockMvc.perform(get("/api/wms/inventory/stocktakes").header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isBadRequest());
    }
}
