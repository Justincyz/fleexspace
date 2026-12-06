package com.fleexspace.app;

import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.inventory.service.OmsScopedStockService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.masterdata.service.ProductService;
import com.fleexspace.masterdata.service.WarehouseService;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.domain.OmsRole;
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.service.OmsAccountService;
import com.fleexspace.platform.service.OmsRoleService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * TC-WP01-004 ★：子账号仓库权限收窄只动数据口径（批次 S 实测口径）——
 * 在库总数随仓库范围收窄；可用 SKU（产品主数据口径）与账号资产（客户口径）不随之变化；角色菜单不动。
 * TC-WP01-007 补充（F5）：客户级联系方式变更不串改子账号个人资料，反之亦然。
 */
class OmsScopeNarrowingTest extends AbstractIntegrationTest {

    @Autowired
    TenantService tenantService;
    @Autowired
    WarehouseService warehouseService;
    @Autowired
    CustomerService customerService;
    @Autowired
    ProductService productService;
    @Autowired
    InventoryService inventoryService;
    @Autowired
    OmsScopedStockService scopedStockService;
    @Autowired
    OmsAccountService accountService;
    @Autowired
    OmsRoleService roleService;

    private static final AtomicInteger SEQ = new AtomicInteger();

    private ProductService.CreateProductCommand productCmd(String sku) {
        return new ProductService.CreateProductCommand(sku, "BAR-" + sku, "产品" + sku,
                new BigDecimal("10"), new BigDecimal("8"), new BigDecimal("5"),
                new BigDecimal("0.5"), new BigDecimal("10"), "CN", "普通货");
    }

    @Test
    void warehouseScopeNarrowing_onlyNarrowsStockData() {
        int n = SEQ.incrementAndGet();
        Tenant t = tenantService.createTenant("T-SN-" + n, "收窄租户" + n, "5PAE");
        Long tid = t.getId();
        Warehouse wa = warehouseService.createWarehouse(tid, "SNA-" + n, "甲仓", "USD", "UTC", null, "op");
        Warehouse wb = warehouseService.createWarehouse(tid, "SNB-" + n, "乙仓", "USD", "UTC", null, "op");
        Zone zoneA = warehouseService.createZone(tid, wa.getId(), "ZQA", Zone.ZoneType.POSITIVE, "op");
        Location locA = warehouseService.createLocation(tid, zoneA.getId(), "KWA", false, "op");

        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "收窄客户", "公司", "US", "sn-admin-" + n, "Init#9kQ2x",
                "sn-admin-" + n + "@example.com", "13800004444", true,
                Set.of(wa.getId(), wb.getId()), "cust@example.com", "13800004444"), "op");
        Product stocked = productService.createProduct(tid, c.getId(), productCmd("SN-STOCKED-" + n), "op");
        productService.createProduct(tid, c.getId(), productCmd("SN-NOSTOCK-" + n), "op");
        inventoryService.putaway(tid, new InventoryService.PutawayCommand(
                c.getId(), wa.getId(), stocked.getId(), locA.getId(),
                LocalDate.now(), null, Inventory.Quality.POSITIVE, 11, "INBOUND", "IN-SN-" + n), "op");

        OmsRole role = roleService.createRole(tid, c.getId(), "收窄角色" + n, Set.of("menu-x"), "op");
        String sub = "sn-sub-" + n;
        accountService.createSubAccount(tid, c.getId(), sub, "Sub#1234x",
                role.getId(), sub + "@example.com", null, true, Set.of());
        customerService.updateBalance(tid, c.getId(), "USD", new BigDecimal("12.6000"), "op");
        customerService.updateBalance(tid, c.getId(), "EUR", new BigDecimal("3.5000"), "op");

        OmsAccount before = accountService.getAccount(tid, sub);
        assertThat(scopedStockService.stockTotalForAccount(tid, before)).isEqualTo(11);
        assertThat(scopedStockService.approvedSkuCount(tid, c.getId())).isEqualTo(2);

        // 收窄到只有乙仓（无库存）
        accountService.updateWarehouseScope(tid, sub, false, Set.of(wb.getId()), "op");
        OmsAccount narrowed = accountService.getAccount(tid, sub);
        assertThat(scopedStockService.stockTotalForAccount(tid, narrowed)).isEqualTo(0);
        // 可用 SKU 是产品主数据口径，不随仓库范围变
        assertThat(scopedStockService.approvedSkuCount(tid, c.getId())).isEqualTo(2);
        // 账号资产是客户口径，不随子账号范围变
        Customer after = customerService.getCustomer(tid, c.getId());
        assertThat(after.getBalances().keySet()).containsExactlyInAnyOrder("USD", "EUR");
        assertThat(after.getBalances().get("USD")).isEqualByComparingTo("12.6000");
        assertThat(after.getBalances().get("EUR")).isEqualByComparingTo("3.5000");
        // 角色菜单不动
        assertThat(roleService.getRole(tid, role.getId()).getMenuPermissions()).containsExactly("menu-x");
    }

    @Test
    void customerContactChange_doesNotLeakIntoSubAccountProfile() {
        int n = SEQ.incrementAndGet();
        Tenant t = tenantService.createTenant("T-SN2-" + n, "隔离租户" + n, "5PAE");
        Long tid = t.getId();
        String admin = "sn2-admin-" + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "隔离客户", "公司", "US", admin, "Init#9kQ2x",
                admin + "@example.com", "13800005555", true, Set.of(),
                "cust-orig@example.com", "13800005555"), "op");
        OmsRole role = roleService.createRole(tid, c.getId(), "隔离角色" + n, Set.of(), "op");
        String sub = "sn2-sub-" + n;
        accountService.createSubAccount(tid, c.getId(), sub, "Sub#1234x",
                role.getId(), "sub-own@example.com", "13700006666", true, Set.of());

        // 改客户级资料 → 子账号个人中心仍显示本人信息（F5 / 规格 §4.2）
        customerService.updateContact(tid, c.getId(), "cust-new@example.com", "13900007777", "op");
        assertThat(accountService.getProfile(tid, sub).email()).isEqualTo("sub-own@example.com");
        assertThat(accountService.getProfile(tid, sub).phone()).isEqualTo("13700006666");

        // 子账号改本人资料 → 管理员资料不动
        accountService.updateOwnContact(tid, sub, "sub-new@example.com", null);
        assertThat(accountService.getProfile(tid, admin).email()).isEqualTo(admin + "@example.com");
        assertThat(accountService.getProfile(tid, sub).email()).isEqualTo("sub-new@example.com");
    }
}
