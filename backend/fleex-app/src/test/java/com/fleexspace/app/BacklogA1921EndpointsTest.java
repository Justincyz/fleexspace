package com.fleexspace.app;

import com.fleexspace.billing.domain.GenericFeeRecord;
import com.fleexspace.billing.service.GenericFeeRecordService;
import com.fleexspace.inbound.service.BoxInventoryService;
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
import com.fleexspace.platform.domain.PlatformRole;
import com.fleexspace.platform.service.EmployeeService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A 类包七后端最小读面·REST 级（盘点 A19+A20+A21，契约 OMP v1.0.35 / OMS v1.0.30）：
 * ① GET /api/omp/inventory/boxes 箱库存只回尚有箱数行；② GET /api/omp/inventory/returns
 * 退货库存只回次品行且与汇总 defective* 同源；③ GET /api/omp/roles 角色候选 id+name；
 * ④ GET /api/oms/billing/generic-fee-records 账号定界、已作废不出客户面、跨客户隔离。
 * 造景走服务层，断言只走 REST。
 */
@AutoConfigureMockMvc
class BacklogA1921EndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "a1921-op";

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired ZoneRepository zoneRepository;
    @Autowired LocationRepository locationRepository;
    @Autowired CustomerService customerService;
    @Autowired ProductRepository productRepository;
    @Autowired BoxInventoryService boxInventoryService;
    @Autowired InventoryService inventoryService;
    @Autowired EmployeeService employeeService;
    @Autowired GenericFeeRecordService genericFeeRecordService;

    private record Fx(long tid, long warehouseId, long positiveLocId, long defectiveLocId,
                      Customer customer, String adminAccount, Product sku) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-A1921-" + n, "A1921租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("A1921WH" + n);
        w.setName("A1921仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);
        long posLoc = location(tid, w.getId(), "A1921ZP" + n, Zone.ZoneType.POSITIVE, "A1921KW01");
        long defLoc = location(tid, w.getId(), "A1921ZD" + n, Zone.ZoneType.DEFECTIVE, "A1921KW02");
        String account = "a1921cust" + n;
        Customer customer = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "A1921客户" + n, "A1921 Co.", "US", account, "A1921!234567",
                account + "@example.com", "18900000061", true,
                Set.of(w.getId()), account + "@example.com", "18900000061"), OP);
        customerService.changeStatus(tid, customer.getId(), Customer.Status.ACTIVE, OP);
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(customer.getId());
        p.setSku("A1921-SKU-" + n);
        p.setName("A1921产品" + n);
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        p = productRepository.save(p);
        return new Fx(tid, w.getId(), posLoc, defLoc, customer, account, p);
    }

    private long location(long tid, long warehouseId, String zoneCode, Zone.ZoneType type, String locCode) {
        Zone zone = new Zone();
        zone.setTenantId(tid);
        zone.setWarehouseId(warehouseId);
        zone.setCode(zoneCode);
        zone.setType(type);
        zone.setEnabled(true);
        zone = zoneRepository.save(zone);
        Location loc = new Location();
        loc.setTenantId(tid);
        loc.setZoneId(zone.getId());
        loc.setCode(locCode);
        loc.setEnabled(true);
        return locationRepository.save(loc).getId();
    }

    @Test
    void ompBoxesAndReturns_readFaces() throws Exception {
        Fx fx = scenario();
        boxInventoryService.putawayBox(fx.tid(), new BoxInventoryService.PutawayBoxCommand(
                fx.customer().getId(), fx.warehouseId(), fx.sku().getId(), fx.positiveLocId(),
                "A1921BOX-01", 2, 6, "A1921-IN"), OP);
        inventoryService.putaway(fx.tid(), new InventoryService.PutawayCommand(
                fx.customer().getId(), fx.warehouseId(), fx.sku().getId(), fx.positiveLocId(),
                LocalDate.now(), null, Inventory.Quality.POSITIVE, 10, "A1921", "A1921-POS"), OP);
        inventoryService.putaway(fx.tid(), new InventoryService.PutawayCommand(
                fx.customer().getId(), fx.warehouseId(), fx.sku().getId(), fx.defectiveLocId(),
                LocalDate.now(), null, Inventory.Quality.DEFECTIVE, 3, "A1921", "A1921-DEF"), OP);

        String cust = String.valueOf(fx.customer().getId());
        String wh = String.valueOf(fx.warehouseId());
        String prod = String.valueOf(fx.sku().getId());
        mockMvc.perform(get("/api/omp/inventory/boxes").header("X-Tenant-Id", fx.tid())
                        .param("customerId", cust).param("warehouseId", wh).param("productId", prod))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].boxBarcode").value("A1921BOX-01"))
                .andExpect(jsonPath("$.data[0].qtyBoxes").value(2))
                .andExpect(jsonPath("$.data[0].qtyPerBox").value(6));
        mockMvc.perform(get("/api/omp/inventory/returns").header("X-Tenant-Id", fx.tid())
                        .param("customerId", cust).param("warehouseId", wh).param("productId", prod))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].quality").value("DEFECTIVE"))
                .andExpect(jsonPath("$.data[0].qtyTotal").value(3))
                .andExpect(jsonPath("$.data[0].locationId").value(fx.defectiveLocId()));
        // 与产品库存汇总 defective* 同源
        mockMvc.perform(get("/api/omp/inventory/stock").header("X-Tenant-Id", fx.tid())
                        .param("customerId", cust).param("warehouseId", wh).param("productId", prod))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.defectiveTotal").value(3))
                .andExpect(jsonPath("$.data.positiveTotal").value(10));
    }

    @Test
    void ompRoles_candidateList_idAndNameOnly() throws Exception {
        Fx fx = scenario();
        PlatformRole role = employeeService.createRole(fx.tid(), "A1921运营角色", Set.of("OMP-1"), Set.of());
        mockMvc.perform(get("/api/omp/roles").header("X-Tenant-Id", fx.tid()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(role.getId()))
                .andExpect(jsonPath("$.data[0].name").value("A1921运营角色"))
                .andExpect(jsonPath("$.data[0].ompPermissions").doesNotExist());
    }

    @Test
    void omsGenericFeeRecords_accountScoped_voidedHidden() throws Exception {
        Fx fx = scenario();
        GenericFeeRecord kept = genericFeeRecordService.create(fx.tid(),
                new GenericFeeRecordService.CreateCommand(fx.customer().getId(),
                        new BigDecimal("12.5000"), "USD", "头程费", null, null, LocalDate.now()), OP);
        GenericFeeRecord voided = genericFeeRecordService.create(fx.tid(),
                new GenericFeeRecordService.CreateCommand(fx.customer().getId(),
                        new BigDecimal("1.0000"), "USD", "记错", null, null, LocalDate.now()), OP);
        genericFeeRecordService.voidRecord(fx.tid(), voided.getId(), "记错", OP);

        mockMvc.perform(get("/api/oms/billing/generic-fee-records").header("X-Tenant-Id", fx.tid())
                        .param("account", fx.adminAccount()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].docNo").value(kept.getDocNo()))
                .andExpect(jsonPath("$.data[0].status").value("UNBILLED"));
        mockMvc.perform(get("/api/oms/billing/generic-fee-records").header("X-Tenant-Id", fx.tid())
                        .param("account", "no-such-account"))
                .andExpect(status().isNotFound());
    }
}
