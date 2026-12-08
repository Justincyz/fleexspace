package com.fleexspace.app;

import com.fleexspace.inbound.domain.InboundOrder;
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
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 目录/列表端点补齐包·REST 级（契约 OMP v1.0.9 / WMS v1.0.12）：
 * ① GET /api/omp/inbound-orders 入库单列表（status/客户/仓库筛选 + 分页，运维处置页 CANCELLING 清单口径）；
 * ② GET /api/wms/inventory/location-stock 库位库存列表（账本行粒度，质量/锁定分列）；
 * ③ GET /api/wms/inventory/transactions 库存流水列表（产品/单据/类型/时间窗筛选 + 分页）；
 * ④ GET /api/omp/products 产品目录（租户维度）+ GET /api/wms/products 产品目录（按仓可见客户）；
 * ⑤ GET /api/wms/locations 库位目录（库区扁平化、含系统虚拟库位）。
 * 造景走服务层（与 Wp04GapEndpointsTest 同口径），断言只走 REST；每项含跨租户/范围隔离断言。
 */
@AutoConfigureMockMvc
class DirectoryEndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "dir-op";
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
    InboundService inboundService;
    @Autowired
    InventoryService inventoryService;

    private record Fx(long tenantId, Warehouse w1, Warehouse w2,
                      long locP1, long locP2, long locD1, long locVirtual, long locW2,
                      Customer custA, Customer custB, Product prodA1, Product prodA2, Product prodB1) {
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

    private Zone newZone(long tid, long warehouseId, String code, Zone.ZoneType type) {
        Zone z = new Zone();
        z.setTenantId(tid);
        z.setWarehouseId(warehouseId);
        z.setCode(code);
        z.setType(type);
        z.setEnabled(true);
        return zoneRepository.save(z);
    }

    private Location newLocation(long tid, long zoneId, String code, boolean systemVirtual) {
        Location l = new Location();
        l.setTenantId(tid);
        l.setZoneId(zoneId);
        l.setCode(code);
        l.setEnabled(true);
        l.setSystemVirtual(systemVirtual);
        return locationRepository.save(l);
    }

    private Customer newCustomer(long tid, int n, String tag, Set<Long> usableWarehouseIds) {
        String account = "dir" + tag + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "目录客户" + tag + n, tag + " Co.", "US", account, "Dir!23456789",
                account + "@example.com", "18900000021", true,
                usableWarehouseIds, account + "@example.com", "18900000021"), OP);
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
        long tid = tenantService.createTenant("T-DIR-" + n, "目录租户" + n, "5PAE").getId();
        Warehouse w1 = newWarehouse(tid, "DIRWH1-" + n);
        Warehouse w2 = newWarehouse(tid, "DIRWH2-" + n);
        Zone zp = newZone(tid, w1.getId(), "DIRZP" + n, Zone.ZoneType.POSITIVE);
        Zone zd = newZone(tid, w1.getId(), "DIRZD" + n, Zone.ZoneType.DEFECTIVE);
        Zone zp2 = newZone(tid, w2.getId(), "DIRZP2-" + n, Zone.ZoneType.POSITIVE);
        long locP1 = newLocation(tid, zp.getId(), "DIRKW01", false).getId();
        long locP2 = newLocation(tid, zp.getId(), "DIRKW02", false).getId();
        long locD1 = newLocation(tid, zd.getId(), "DIRKW91", false).getId();
        long locVirtual = newLocation(tid, zp.getId(), "Virtual_Location", true).getId();
        long locW2 = newLocation(tid, zp2.getId(), "DIRKW01", false).getId();
        Customer custA = newCustomer(tid, n, "A", Set.of(w1.getId()));
        Customer custB = newCustomer(tid, n, "B", Set.of(w2.getId()));
        Product prodA1 = newProduct(tid, custA.getId(), "DIR-A1-" + n);
        Product prodA2 = newProduct(tid, custA.getId(), "DIR-A2-" + n);
        Product prodB1 = newProduct(tid, custB.getId(), "DIR-B1-" + n);
        return new Fx(tid, w1, w2, locP1, locP2, locD1, locVirtual, locW2, custA, custB, prodA1, prodA2, prodB1);
    }

    private InboundOrder newOrder(Fx fx, Customer customer, Warehouse warehouse, Product product, String trk) {
        return inboundService.createOrder(fx.tenantId(), new InboundService.CreateInboundCommand(
                customer.getId(), warehouse.getId(), InboundOrder.ArrivalType.CARTON, trk, null,
                List.of(new InboundService.LineSpec(product.getId(), 3))), OP);
    }

    private void putaway(Fx fx, Product product, long locationId, Inventory.Quality quality, int qty,
                         String docNo) {
        inventoryService.putaway(fx.tenantId(), new InventoryService.PutawayCommand(
                fx.custA().getId(), fx.w1().getId(), product.getId(), locationId,
                LocalDate.now(TZ), null, quality, qty, "TEST", docNo), OP);
    }

    // ---------------------------------------------------------- ① OMP 入库单列表

    @Test
    void ompInboundList_filtersPagination_andTenantIsolation() throws Exception {
        Fx fx = scenario();
        InboundOrder o1 = newOrder(fx, fx.custA(), fx.w1(), fx.prodA1(), "DIR-TRK-1");
        InboundOrder o2 = newOrder(fx, fx.custA(), fx.w1(), fx.prodA1(), "DIR-TRK-2");
        inboundService.cancel(fx.tenantId(), o2.getId(), OP); // → CANCELLING
        newOrder(fx, fx.custB(), fx.w2(), fx.prodB1(), "DIR-TRK-3");
        newOrder(fx, fx.custA(), fx.w1(), fx.prodA2(), "DIR-TRK-4");

        // 无筛选：全租户 4 单，id 降序（最新在前）
        mockMvc.perform(get("/api/omp/inbound-orders").header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(4))
                .andExpect(jsonPath("$.data.items", hasSize(4)))
                .andExpect(jsonPath("$.data.items[3].id").value(o1.getId()));

        // status 筛选：运维处置页的 CANCELLING 清单口径
        mockMvc.perform(get("/api/omp/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("status", "CANCELLING"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(o2.getId()))
                .andExpect(jsonPath("$.data.items[0].status").value("CANCELLING"));

        // 客户 / 仓库 / 组合筛选
        mockMvc.perform(get("/api/omp/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("customerId", String.valueOf(fx.custA().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3));
        mockMvc.perform(get("/api/omp/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w2().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1));
        mockMvc.perform(get("/api/omp/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("customerId", String.valueOf(fx.custA().getId()))
                        .param("status", "DRAFT"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2));

        // 分页：size=2 两页翻完，第三页空但 total 不变
        mockMvc.perform(get("/api/omp/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("page", "0").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(4))
                .andExpect(jsonPath("$.data.items", hasSize(2)));
        mockMvc.perform(get("/api/omp/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("page", "1").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(2)));
        mockMvc.perform(get("/api/omp/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("page", "2").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(4))
                .andExpect(jsonPath("$.data.items", hasSize(0)));

        // 分页参数非法 → 400 明示（不静默钳制）
        mockMvc.perform(get("/api/omp/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("size", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mockMvc.perform(get("/api/omp/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("page", "-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        // status 非法枚举 → 400 信封（D-21-01 类型不匹配收口口径）
        mockMvc.perform(get("/api/omp/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("status", "BOGUS"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        // 跨租户隔离：另一租户列表为空
        long otherTid = tenantService.createTenant("T-DIR-X1", "隔离租户", "5PAE").getId();
        mockMvc.perform(get("/api/omp/inbound-orders").header("X-Tenant-Id", otherTid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
    }

    // ---------------------------------------------------------- ② WMS 库位库存列表

    @Test
    void wmsLocationStock_rowsFilters_andTenantIsolation() throws Exception {
        Fx fx = scenario();
        putaway(fx, fx.prodA1(), fx.locP1(), Inventory.Quality.POSITIVE, 10, "DIR-PUT-1");
        inventoryService.lockForOrder(fx.tenantId(), new InventoryService.LockCommand(
                "DIR-LOCK-1", "TEST", fx.custA().getId(), fx.w1().getId(), fx.prodA1().getId(), 4), OP);
        putaway(fx, fx.prodA1(), fx.locD1(), Inventory.Quality.DEFECTIVE, 3, "DIR-PUT-2");
        putaway(fx, fx.prodA2(), fx.locP2(), Inventory.Quality.POSITIVE, 5, "DIR-PUT-3");

        // 全仓 3 行账本
        mockMvc.perform(get("/api/wms/inventory/location-stock").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w1().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.items", hasSize(3)));

        // 按库位筛：正品行质量/总量/可用/锁定分列（锁定 4 件由出库锁定落账）
        mockMvc.perform(get("/api/wms/inventory/location-stock").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w1().getId()))
                        .param("locationId", String.valueOf(fx.locP1())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].quality").value("POSITIVE"))
                .andExpect(jsonPath("$.data.items[0].qtyTotal").value(10))
                .andExpect(jsonPath("$.data.items[0].qtyAvailable").value(6))
                .andExpect(jsonPath("$.data.items[0].qtyLocked").value(4));

        // 次品行独立成行
        mockMvc.perform(get("/api/wms/inventory/location-stock").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w1().getId()))
                        .param("locationId", String.valueOf(fx.locD1())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].quality").value("DEFECTIVE"))
                .andExpect(jsonPath("$.data.items[0].qtyTotal").value(3));

        // 产品 / 客户筛选
        mockMvc.perform(get("/api/wms/inventory/location-stock").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w1().getId()))
                        .param("productId", String.valueOf(fx.prodA2().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1));
        mockMvc.perform(get("/api/wms/inventory/location-stock").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w1().getId()))
                        .param("customerId", String.valueOf(fx.custB().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));

        // warehouseId 缺失 → 400 信封明示（O-21-01 口径，非原生错误体）
        mockMvc.perform(get("/api/wms/inventory/location-stock").header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        // size 越界 → 400
        mockMvc.perform(get("/api/wms/inventory/location-stock").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w1().getId()))
                        .param("size", "201"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        // 跨租户隔离：拿他租户的 warehouseId 查本租户 → 空
        long otherTid = tenantService.createTenant("T-DIR-X2", "隔离租户", "5PAE").getId();
        mockMvc.perform(get("/api/wms/inventory/location-stock").header("X-Tenant-Id", otherTid)
                        .param("warehouseId", String.valueOf(fx.w1().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
    }

    // ---------------------------------------------------------- ③ WMS 库存流水列表

    @Test
    void wmsTransactions_filtersTimeWindow_andTenantIsolation() throws Exception {
        Fx fx = scenario();
        putaway(fx, fx.prodA1(), fx.locP1(), Inventory.Quality.POSITIVE, 10, "DIR-PUT-1");
        inventoryService.lockForOrder(fx.tenantId(), new InventoryService.LockCommand(
                "DIR-LOCK-1", "TEST", fx.custA().getId(), fx.w1().getId(), fx.prodA1().getId(), 4), OP);
        putaway(fx, fx.prodA2(), fx.locP2(), Inventory.Quality.POSITIVE, 5, "DIR-PUT-3");

        // 全仓流水 3 条（2 上架 + 1 锁定），id 降序
        mockMvc.perform(get("/api/wms/inventory/transactions").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w1().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.items", hasSize(3)));

        // 单据筛选
        mockMvc.perform(get("/api/wms/inventory/transactions").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w1().getId()))
                        .param("docNo", "DIR-PUT-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].type").value("PUTAWAY_IN"))
                .andExpect(jsonPath("$.data.items[0].deltaTotal").value(10));

        // 类型筛选：锁定流水独立可见（批次 B 修正口径：锁定/释放同样落流水）
        mockMvc.perform(get("/api/wms/inventory/transactions").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w1().getId()))
                        .param("type", "LOCK"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].deltaLocked").value(4))
                .andExpect(jsonPath("$.data.items[0].deltaAvailable").value(-4));

        // 产品筛选
        mockMvc.perform(get("/api/wms/inventory/transactions").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w1().getId()))
                        .param("productId", String.valueOf(fx.prodA2().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1));

        // 时间窗：未来窗为空，覆盖当下的窗全量命中
        mockMvc.perform(get("/api/wms/inventory/transactions").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w1().getId()))
                        .param("from", "2999-01-01T00:00:00Z"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
        mockMvc.perform(get("/api/wms/inventory/transactions").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w1().getId()))
                        .param("from", "2000-01-01T00:00:00Z")
                        .param("to", "2999-01-01T00:00:00Z"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3));

        // 分页
        mockMvc.perform(get("/api/wms/inventory/transactions").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w1().getId()))
                        .param("page", "0").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.items", hasSize(2)));

        // 跨租户隔离
        long otherTid = tenantService.createTenant("T-DIR-X3", "隔离租户", "5PAE").getId();
        mockMvc.perform(get("/api/wms/inventory/transactions").header("X-Tenant-Id", otherTid)
                        .param("warehouseId", String.valueOf(fx.w1().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
    }

    // ---------------------------------------------------------- ④ 产品目录（OMP + WMS）

    @Test
    void productDirectories_ompTenantWide_wmsWarehouseScoped() throws Exception {
        Fx fx = scenario();

        // OMP 租户维度：两客户 3 个产品全量
        mockMvc.perform(get("/api/omp/products").header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(3)))
                .andExpect(jsonPath("$.data[*].sku",
                        containsInAnyOrder(fx.prodA1().getSku(), fx.prodA2().getSku(), fx.prodB1().getSku())));
        // OMP 按客户筛选 + 字段形态（id/客户归属/SKU/条码/名称/状态）
        mockMvc.perform(get("/api/omp/products").header("X-Tenant-Id", fx.tenantId())
                        .param("customerId", String.valueOf(fx.custB().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].id").value(fx.prodB1().getId()))
                .andExpect(jsonPath("$.data[0].customerId").value(fx.custB().getId()))
                .andExpect(jsonPath("$.data[0].sku").value(fx.prodB1().getSku()))
                .andExpect(jsonPath("$.data[0].barcode").value("BC-" + fx.prodB1().getSku()))
                .andExpect(jsonPath("$.data[0].status").value("APPROVED"));
        // OMP 客户不存在 → 404
        mockMvc.perform(get("/api/omp/products").header("X-Tenant-Id", fx.tenantId())
                        .param("customerId", "999999999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        // OMP 跨租户隔离
        long otherTid = tenantService.createTenant("T-DIR-X4", "隔离租户", "5PAE").getId();
        mockMvc.perform(get("/api/omp/products").header("X-Tenant-Id", otherTid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(0)));

        // WMS 按仓可见：W1 只见客户 A 的产品，W2 只见客户 B 的产品
        mockMvc.perform(get("/api/wms/products").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w1().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(2)))
                .andExpect(jsonPath("$.data[*].sku",
                        containsInAnyOrder(fx.prodA1().getSku(), fx.prodA2().getSku())));
        mockMvc.perform(get("/api/wms/products").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w2().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].sku").value(fx.prodB1().getSku()));
        // WMS 范围外客户筛选 → 空列（不泄露其在其他仓的存在性）
        mockMvc.perform(get("/api/wms/products").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w1().getId()))
                        .param("customerId", String.valueOf(fx.custB().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(0)));
        // WMS 跨租户仓库 → 404；warehouseId 缺失 → 400 信封
        mockMvc.perform(get("/api/wms/products").header("X-Tenant-Id", otherTid)
                        .param("warehouseId", String.valueOf(fx.w1().getId())))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        mockMvc.perform(get("/api/wms/products").header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    // ---------------------------------------------------------- ⑤ WMS 库位目录

    @Test
    void wmsLocationDirectory_flattensZones_includesVirtual_andTenantIsolation() throws Exception {
        Fx fx = scenario();

        // W1 全量 4 个库位（含系统虚拟库位），扁平带库区代码/类型/所属仓
        mockMvc.perform(get("/api/wms/locations").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w1().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(4)))
                .andExpect(jsonPath("$.data[*].code",
                        containsInAnyOrder("DIRKW01", "DIRKW02", "DIRKW91", "Virtual_Location")));
        mockMvc.perform(get("/api/wms/locations").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w1().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.code == 'DIRKW91')].zoneType").value("DEFECTIVE"))
                .andExpect(jsonPath("$.data[?(@.code == 'DIRKW01')].zoneType").value("POSITIVE"))
                .andExpect(jsonPath("$.data[?(@.code == 'DIRKW01')].warehouseId").value(fx.w1().getId().intValue()))
                .andExpect(jsonPath("$.data[?(@.code == 'Virtual_Location')].systemVirtual").value(true))
                .andExpect(jsonPath("$.data[?(@.code == 'DIRKW01')].systemVirtual").value(false));

        // W2 只有自己的 1 个库位
        mockMvc.perform(get("/api/wms/locations").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.w2().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].id").value(fx.locW2()));

        // 跨租户仓库 → 404；warehouseId 缺失 → 400 信封
        long otherTid = tenantService.createTenant("T-DIR-X5", "隔离租户", "5PAE").getId();
        mockMvc.perform(get("/api/wms/locations").header("X-Tenant-Id", otherTid)
                        .param("warehouseId", String.valueOf(fx.w1().getId())))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        mockMvc.perform(get("/api/wms/locations").header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
}
