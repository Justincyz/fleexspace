package com.fleexspace.app;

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
import com.fleexspace.platform.domain.OmsRole;
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.permission.PermissionCatalog;
import com.fleexspace.platform.service.OmsAccountService;
import com.fleexspace.platform.service.OmsRoleService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 报表 F4 口径补全·REST 级（TC-WP10-005 ★，规格 §12，契约 OMS v1.0.18 / OMP v1.0.20）：
 * 库存分析 / 库龄分析此前只有菜单无后端落点，本类钉两端端点的线格式与口径——
 * ① 明细行按质量分行（次品单独列行）；② 合计 = 明细逐列之和；③ OMS 客户范围由账号定界
 * （他客户不可见）、子账号无统计菜单直链 403（逐页守卫）；④ OMP 同口径跨客户回读一致。
 * 全分类流水列与负值异常标记的服务层断言见 fleex-inventory InventoryReportF4Test。
 */
@AutoConfigureMockMvc
class ReportF4EndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "f4-op";

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TenantService tenantService;
    @Autowired
    CustomerService customerService;
    @Autowired
    OmsAccountService accountService;
    @Autowired
    OmsRoleService roleService;
    @Autowired
    PermissionCatalog permissionCatalog;
    @Autowired
    WarehouseRepository warehouseRepository;
    @Autowired
    ZoneRepository zoneRepository;
    @Autowired
    LocationRepository locationRepository;
    @Autowired
    ProductRepository productRepository;
    @Autowired
    InventoryService inventoryService;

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

    private Location newLocation(long tid, Warehouse wh, String code, Zone.ZoneType type) {
        Zone z = new Zone();
        z.setTenantId(tid);
        z.setWarehouseId(wh.getId());
        z.setCode(code + "-Z");
        z.setType(type);
        z.setEnabled(true);
        zoneRepository.save(z);
        Location l = new Location();
        l.setTenantId(tid);
        l.setZoneId(z.getId());
        l.setCode(code);
        l.setEnabled(true);
        return locationRepository.save(l);
    }

    private Customer newCustomer(long tid, String admin, String name) {
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                name, name + " Co.", "US", admin, "F4!23456789",
                admin + "@example.com", "18900000042", true,
                Set.of(), admin + "@example.com", "18900000042"), OP);
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, OP);
        return c;
    }

    private Product newProduct(long tid, long customerId, String sku) {
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(customerId);
        p.setSku(sku);
        p.setName(sku);
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        p.setWeightKg(new BigDecimal("0.5"));
        p.setLengthCm(new BigDecimal("10"));
        p.setWidthCm(new BigDecimal("10"));
        p.setHeightCm(new BigDecimal("10"));
        p.setDeclaredPrice(new BigDecimal("10"));
        return productRepository.save(p);
    }

    @Test
    void reportFaces_qualityRowsTotalsScopeAndGuards() throws Exception {
        int n = SEQ.incrementAndGet();
        Tenant t = tenantService.createTenant("T-F4-" + n, "报表租户" + n, "5PAE");
        long tid = t.getId();
        String adminA = "f4-admin-a-" + n;
        String adminB = "f4-admin-b-" + n;
        Customer custA = newCustomer(tid, adminA, "报表客户A");
        Customer custB = newCustomer(tid, adminB, "报表客户B");
        Warehouse wh = newWarehouse(tid, "F4WH" + n);
        Location posLoc = newLocation(tid, wh, "F4-KW01-" + n, Zone.ZoneType.POSITIVE);
        Location defLoc = newLocation(tid, wh, "F4-KW02-" + n, Zone.ZoneType.DEFECTIVE);
        Product product = newProduct(tid, custA.getId(), "F4-SKU-" + n);

        // 造景：正品入库 20 → 移库转次品 4 → 出库 6（期末正品 10）；次品退件 5 + 移库入 4（期末 9）
        Inventory good = inventoryService.putaway(tid, new InventoryService.PutawayCommand(
                custA.getId(), wh.getId(), product.getId(), posLoc.getId(),
                LocalDate.now().minusDays(40), null, Inventory.Quality.POSITIVE, 20,
                "INBOUND_ORDER", "IB-F4E-1"), OP);
        inventoryService.putaway(tid, new InventoryService.PutawayCommand(
                custA.getId(), wh.getId(), product.getId(), defLoc.getId(),
                LocalDate.now().minusDays(10), null, Inventory.Quality.DEFECTIVE, 5,
                "RETURN", "RI-F4E-1"), OP);
        var transfer = inventoryService.createTransfer(tid, good.getId(), defLoc.getId(), 4, "TR-F4E-1", OP);
        inventoryService.completeTransfer(tid, transfer.getId(), OP);
        inventoryService.lockForOrder(tid, new InventoryService.LockCommand(
                "OB-F4E-1", "OUTBOUND_ORDER", custA.getId(), wh.getId(), product.getId(), 6), OP);
        inventoryService.deductForOutbound(tid, "OB-F4E-1", OP);

        String from = DateTimeFormatter.ISO_INSTANT.format(Instant.now().minus(1, ChronoUnit.HOURS));
        String to = DateTimeFormatter.ISO_INSTANT.format(Instant.now().plus(1, ChronoUnit.HOURS));

        // ① OMS 库存分析：质量分行 + 合计 = 明细之和 + 无异常
        mockMvc.perform(get("/api/oms/report/inventory-analysis")
                        .header("X-Tenant-Id", tid)
                        .param("account", adminA).param("from", from).param("to", to))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rows", hasSize(2)))
                .andExpect(jsonPath("$.data.rows[0].quality").value("POSITIVE"))
                .andExpect(jsonPath("$.data.rows[0].inboundQty").value(20))
                .andExpect(jsonPath("$.data.rows[0].transferQty").value(-4))
                .andExpect(jsonPath("$.data.rows[0].outboundQty").value(-6))
                .andExpect(jsonPath("$.data.rows[0].closingQty").value(10))
                .andExpect(jsonPath("$.data.rows[0].anomaly").value(false))
                .andExpect(jsonPath("$.data.rows[1].quality").value("DEFECTIVE"))
                .andExpect(jsonPath("$.data.rows[1].returnQty").value(5))
                .andExpect(jsonPath("$.data.rows[1].transferQty").value(4))
                .andExpect(jsonPath("$.data.rows[1].closingQty").value(9))
                .andExpect(jsonPath("$.data.totals.closingQty").value(19))
                .andExpect(jsonPath("$.data.anomalies", hasSize(0)));

        // ② OMS 库龄分析：质量分行 + 合计件数 19（正品 41 天档 10 件 / 次品两档 3+4…本景次品 5 件 11 天档 + 4 件 41 天档）
        mockMvc.perform(get("/api/oms/report/age-analysis")
                        .header("X-Tenant-Id", tid)
                        .param("account", adminA).param("asOf", LocalDate.now().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rows", hasSize(2)))
                .andExpect(jsonPath("$.data.rows[0].quality").value("POSITIVE"))
                .andExpect(jsonPath("$.data.rows[0].bucket31To60").value(10))
                .andExpect(jsonPath("$.data.rows[1].quality").value("DEFECTIVE"))
                .andExpect(jsonPath("$.data.rows[1].bucket0To30").value(5))
                .andExpect(jsonPath("$.data.rows[1].bucket31To60").value(4))
                .andExpect(jsonPath("$.data.totals.totalQty").value(19));

        // ③ 客户定界：客户 B 管理员看不到 A 的任何行
        mockMvc.perform(get("/api/oms/report/inventory-analysis")
                        .header("X-Tenant-Id", tid)
                        .param("account", adminB).param("from", from).param("to", to))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rows", hasSize(0)))
                .andExpect(jsonPath("$.data.totals.closingQty").value(0));
        mockMvc.perform(get("/api/oms/report/age-analysis")
                        .header("X-Tenant-Id", tid)
                        .param("account", adminB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rows", hasSize(0)));

        // ④ 子账号逐页守卫：无统计菜单 → 两面皆 403；只有库存流水分析 → 库存分析放行、库龄分析仍 403
        OmsRole noStatsRole = roleService.createRole(tid, custA.getId(), "无统计角色" + n,
                Set.of("oms:unrelated"), OP);
        String subNo = "f4-sub-no-" + n;
        accountService.createSubAccount(tid, custA.getId(), subNo, "Sub#1234x",
                noStatsRole.getId(), subNo + "@example.com", null, true, Set.of());
        mockMvc.perform(get("/api/oms/report/inventory-analysis")
                        .header("X-Tenant-Id", tid)
                        .param("account", subNo).param("from", from).param("to", to))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/oms/report/age-analysis")
                        .header("X-Tenant-Id", tid)
                        .param("account", subNo))
                .andExpect(status().isForbidden());

        String invNodeCode = permissionCatalog.findByPath(
                PermissionCatalog.Tree.OMS, "统计分析", "库存流水分析").code();
        OmsRole invRole = roleService.createRole(tid, custA.getId(), "仅库存分析角色" + n,
                Set.of(invNodeCode), OP);
        String subInv = "f4-sub-inv-" + n;
        accountService.createSubAccount(tid, custA.getId(), subInv, "Sub#1234x",
                invRole.getId(), subInv + "@example.com", null, true, Set.of());
        mockMvc.perform(get("/api/oms/report/inventory-analysis")
                        .header("X-Tenant-Id", tid)
                        .param("account", subInv).param("from", from).param("to", to))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totals.closingQty").value(19));
        mockMvc.perform(get("/api/oms/report/age-analysis")
                        .header("X-Tenant-Id", tid)
                        .param("account", subInv))
                .andExpect(status().isForbidden());

        // ⑤ OMP 同口径：按客户筛选与全范围回读的合计一致（19）
        mockMvc.perform(get("/api/omp/report/inventory-analysis")
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(custA.getId()))
                        .param("from", from).param("to", to))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rows", hasSize(2)))
                .andExpect(jsonPath("$.data.totals.closingQty").value(19));
        mockMvc.perform(get("/api/omp/report/age-analysis")
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(custA.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totals.totalQty").value(19));

        // ⑥ 窗口非法（to 早于 from）→ 400 明示
        mockMvc.perform(get("/api/omp/report/inventory-analysis")
                        .header("X-Tenant-Id", tid)
                        .param("from", to).param("to", from))
                .andExpect(status().isBadRequest());
    }
}
