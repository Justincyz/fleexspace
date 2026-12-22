package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.billing.freight.service.FreightTemplateService;
import com.fleexspace.billing.freight.service.FuelRateTableService;
import com.fleexspace.billing.freight.service.ZoneSchemeService;
import com.fleexspace.inbound.domain.InboundLine;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.repo.InboundLineRepository;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.LocationRepository;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.domain.PlatformRole;
import com.fleexspace.platform.service.EmployeeService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 契约缺口三面（frontend/README §103 登记，契约 OMP v1.0.53 / OMS v1.0.38）：
 * ① 平台角色详情回读权限集 + 权限更新面（此前列表仅 id+name、已建角色不可改权）；
 * ② 分区方案 / 运费模板 / 燃油费率表列表面（此前仅按 id 回读行/详情）；
 * ③ OMS 逐产品全量库存行（仓 × 产品：可用/锁定/总/在途/次品/主库位，
 * 此前只有汇总 + 可下单产品）。造景走服务/仓储层，断言只走 REST。
 */
@AutoConfigureMockMvc
class ContractGaps103EndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired EmployeeService employeeService;
    @Autowired ZoneSchemeService zoneSchemeService;
    @Autowired FreightTemplateService templateService;
    @Autowired FuelRateTableService fuelRateTableService;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired CustomerService customerService;
    @Autowired ProductRepository productRepository;
    @Autowired LocationRepository locationRepository;
    @Autowired InventoryRepository inventoryRepository;
    @Autowired InboundOrderRepository inboundOrderRepository;
    @Autowired InboundLineRepository inboundLineRepository;

    private long newTenant(String tag) {
        int n = SEQ.incrementAndGet();
        return tenantService.createTenant("T-CG103-" + tag + "-" + n, "契约缺口租户" + n, "5PAE").getId();
    }

    @Test
    void platformRole_detailReadbackAndPermissionUpdate() throws Exception {
        long tid = newTenant("role");
        PlatformRole role = employeeService.createRole(tid, "CG103运营", Set.of("OMP-1"), Set.of());
        PlatformRole other = employeeService.createRole(tid, "CG103仓管", Set.of(), Set.of());

        // 详情回读权限集（勾选树回读面），列表候选口径不变（id+name）
        String detail = mockMvc.perform(get("/api/omp/roles/" + role.getId())
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(role.getId()))
                .andExpect(jsonPath("$.data.name").value("CG103运营"))
                .andReturn().getResponse().getContentAsString();
        JsonNode omp = MAPPER.readTree(detail).path("data").path("ompPermissions");
        assertTrue(omp.isArray() && omp.size() > 1, "父节点勾选应级联展开回读: " + omp);

        // 更新权限：null 维不改、非 null 维全量替换并级联展开
        mockMvc.perform(post("/api/omp/roles/" + role.getId())
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ompPermissions\":[\"OMP-2\"],\"wmsPermissions\":[\"WMS-1\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("CG103运营"));
        String after = mockMvc.perform(get("/api/omp/roles/" + role.getId())
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode data = MAPPER.readTree(after).path("data");
        assertTrue(data.path("ompPermissions").toString().contains("OMP-2"), after);
        assertTrue(!data.path("ompPermissions").toString().contains("\"OMP-1\""), after);
        assertTrue(data.path("wmsPermissions").toString().contains("WMS-1"), after);

        // 改名重名拦截（排除自身）；他租户 id 404 不泄露
        mockMvc.perform(post("/api/omp/roles/" + role.getId())
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"CG103仓管\"}"))
                .andExpect(status().isConflict());
        mockMvc.perform(post("/api/omp/roles/" + other.getId())
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"CG103仓管\"}"))
                .andExpect(status().isOk());
        long tid2 = newTenant("role2");
        mockMvc.perform(get("/api/omp/roles/" + role.getId()).header("X-Tenant-Id", tid2))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/omp/roles/" + role.getId())
                        .header("X-Tenant-Id", tid2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ompPermissions\":[]}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void freightSetup_lists_zoneSchemesTemplatesFuelTables_tenantScoped() throws Exception {
        long tid = newTenant("freight");
        var scheme = zoneSchemeService.saveScheme(tid, null, "CG103美西分区", "US",
                List.of(new ZoneSchemeService.RowInput("Z2", "90000", "96199")), "op").scheme();
        zoneSchemeService.saveScheme(tid, null, "CG103美东分区", "US",
                List.of(new ZoneSchemeService.RowInput("Z8", "10000", "14999")), "op");
        var template = templateService.save(tid, null, new FreightTemplateService.TemplateInput(
                "CG103模板", null, null, 5000, false, scheme.getId(), null, null), "op");
        var fuel = fuelRateTableService.createTable(tid, "FEDEX_OFFICIAL", "CG103燃油表", "op");
        fuelRateTableService.appendRow(tid, fuel.getId(), LocalDate.of(2026, 12, 1), null,
                new BigDecimal("12.5"), "op");

        mockMvc.perform(get("/api/omp/freight/zone-schemes").header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].id").value(scheme.getId()))
                .andExpect(jsonPath("$.data[0].name").value("CG103美西分区"))
                .andExpect(jsonPath("$.data[0].country").value("US"))
                .andExpect(jsonPath("$.data[1].name").value("CG103美东分区"));
        mockMvc.perform(get("/api/omp/freight/templates").header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(template.getId()))
                .andExpect(jsonPath("$.data[0].name").value("CG103模板"))
                .andExpect(jsonPath("$.data[0].zoneSchemeId").value(scheme.getId()));
        mockMvc.perform(get("/api/omp/freight/fuel-rate-tables").header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(fuel.getId()))
                .andExpect(jsonPath("$.data[0].sourceCode").value("FEDEX_OFFICIAL"))
                .andExpect(jsonPath("$.data[0].name").value("CG103燃油表"));

        long tid2 = newTenant("freight2");
        mockMvc.perform(get("/api/omp/freight/zone-schemes").header("X-Tenant-Id", tid2))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
        mockMvc.perform(get("/api/omp/freight/templates").header("X-Tenant-Id", tid2))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
        mockMvc.perform(get("/api/omp/freight/fuel-rate-tables").header("X-Tenant-Id", tid2))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void omsProductStockRows_fullGrain_accountScoped() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-CG103-stock-" + n, "库存行租户" + n, "5PAE").getId();
        Warehouse w1 = saveWarehouse(tid, "CG103W1-" + n);
        Warehouse w2 = saveWarehouse(tid, "CG103W2-" + n);
        String admin = "cg103cust" + n;
        Customer customer = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "库存行客户" + n, "CG103 Co.", "US", admin, "Cg103!234567",
                admin + "@example.com", "18900000103", true,
                Set.of(w1.getId()), admin + "@example.com", "18900000103"), "op");
        customerService.changeStatus(tid, customer.getId(), Customer.Status.ACTIVE, "op");
        Product p1 = saveProduct(tid, customer.getId(), "CG103-SKU1", "产品一");
        Product p2 = saveProduct(tid, customer.getId(), "CG103-SKU2", "产品二");
        Location locA = saveLocation(tid, "CG103-A01");
        Location locB = saveLocation(tid, "CG103-B01");
        // W1×P1：正品两库位（主库位 = 存量最大 A01）+ 次品行
        saveLedger(tid, customer.getId(), w1.getId(), p1.getId(), locA.getId(),
                Inventory.Quality.POSITIVE, 10, 7, 3);
        saveLedger(tid, customer.getId(), w1.getId(), p1.getId(), locB.getId(),
                Inventory.Quality.POSITIVE, 2, 2, 0);
        saveLedger(tid, customer.getId(), w1.getId(), p1.getId(), locB.getId(),
                Inventory.Quality.DEFECTIVE, 3, 3, 0);
        // W2 不在客户可用仓内：不得出面
        saveLedger(tid, customer.getId(), w2.getId(), p1.getId(), locA.getId(),
                Inventory.Quality.POSITIVE, 99, 99, 0);
        // P2 只有在途（预报 5 未收货）：全量行须出面、在库为 0
        InboundOrder order = new InboundOrder();
        order.setTenantId(tid);
        order.setDocNo("CG103-IN-" + n);
        order.setCustomerId(customer.getId());
        order.setWarehouseId(w1.getId());
        order.setArrivalType(InboundOrder.ArrivalType.EXPRESS_PARCEL);
        order.setStatus(InboundOrder.Status.SUBMITTED);
        order = inboundOrderRepository.save(order);
        InboundLine line = new InboundLine();
        line.setTenantId(tid);
        line.setInboundOrderId(order.getId());
        line.setProductId(p2.getId());
        line.setForecastQty(5);
        inboundLineRepository.save(line);
        // P1 在途：预报 10/实收 6/上架 2 = 4+4 = 8
        InboundOrder order2 = new InboundOrder();
        order2.setTenantId(tid);
        order2.setDocNo("CG103-IN2-" + n);
        order2.setCustomerId(customer.getId());
        order2.setWarehouseId(w1.getId());
        order2.setArrivalType(InboundOrder.ArrivalType.EXPRESS_PARCEL);
        order2.setStatus(InboundOrder.Status.RECEIVING);
        order2 = inboundOrderRepository.save(order2);
        InboundLine line2 = new InboundLine();
        line2.setTenantId(tid);
        line2.setInboundOrderId(order2.getId());
        line2.setProductId(p1.getId());
        line2.setForecastQty(10);
        line2.setReceivedQty(6);
        line2.setPutawayQty(2);
        inboundLineRepository.save(line2);

        String body = mockMvc.perform(get("/api/oms/report/stock/products")
                        .header("X-Tenant-Id", tid).param("account", admin))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode rows = MAPPER.readTree(body).path("data");
        assertEquals(2, rows.size(), body);
        JsonNode r1 = rows.get(0);
        assertEquals("CG103-SKU1", r1.path("sku").asText(), body);
        assertEquals(w1.getId(), r1.path("warehouseId").asLong(), body);
        assertEquals(9, r1.path("availableQty").asInt(), body);
        assertEquals(3, r1.path("lockedQty").asInt(), body);
        assertEquals(12, r1.path("totalQty").asInt(), body);
        assertEquals(3, r1.path("defectiveQty").asInt(), body);
        assertEquals(8, r1.path("inTransitQty").asInt(), body);
        assertEquals("CG103-A01", r1.path("locationCode").asText(), body);
        JsonNode r2 = rows.get(1);
        assertEquals("CG103-SKU2", r2.path("sku").asText(), body);
        assertEquals(0, r2.path("totalQty").asInt(), body);
        assertEquals(5, r2.path("inTransitQty").asInt(), body);
        assertTrue(r2.path("locationCode").isNull(), body);

        // 指定范围外仓库：收窄为空、不泄露
        mockMvc.perform(get("/api/oms/report/stock/products")
                        .header("X-Tenant-Id", tid).param("account", admin)
                        .param("warehouseId", String.valueOf(w2.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
        // 指定范围内仓库：同全量
        mockMvc.perform(get("/api/oms/report/stock/products")
                        .header("X-Tenant-Id", tid).param("account", admin)
                        .param("warehouseId", String.valueOf(w1.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2));
    }

    private Warehouse saveWarehouse(long tid, String code) {
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode(code);
        w.setName(code);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        return warehouseRepository.save(w);
    }

    private Product saveProduct(long tid, long customerId, String sku, String name) {
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(customerId);
        p.setSku(sku);
        p.setName(name);
        p.setStatus(Product.Status.APPROVED);
        return productRepository.save(p);
    }

    private Location saveLocation(long tid, String code) {
        Location loc = new Location();
        loc.setTenantId(tid);
        loc.setZoneId(1L);
        loc.setCode(code);
        return locationRepository.save(loc);
    }

    private void saveLedger(long tid, long customerId, long warehouseId, long productId,
                            long locationId, Inventory.Quality quality,
                            int total, int available, int locked) {
        Inventory row = new Inventory();
        row.setTenantId(tid);
        row.setCustomerId(customerId);
        row.setWarehouseId(warehouseId);
        row.setProductId(productId);
        row.setLocationId(locationId);
        row.setBatchNo(LocalDate.now());
        row.setQuality(quality);
        row.setQtyTotal(total);
        row.setQtyAvailable(available);
        row.setQtyLocked(locked);
        inventoryRepository.save(row);
    }
}
