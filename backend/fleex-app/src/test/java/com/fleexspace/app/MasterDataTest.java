package com.fleexspace.app;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.masterdata.service.ProductService;
import com.fleexspace.masterdata.service.WarehouseService;
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** WP-02 主数据：仓库★字段、库区/库位唯一性、客户代码与状态机、WMS 隐藏停用、产品审核口径。 */
class MasterDataTest extends AbstractIntegrationTest {

    @Autowired
    TenantService tenantService;
    @Autowired
    WarehouseService warehouseService;
    @Autowired
    CustomerService customerService;
    @Autowired
    ProductService productService;

    private static final AtomicInteger SEQ = new AtomicInteger();

    private Tenant newTenant() {
        int n = SEQ.incrementAndGet();
        return tenantService.createTenant("T-MD-" + n, "主数据租户" + n, "5PAE");
    }

    private CustomerService.CreateCustomerCommand customerCmd(String adminAccount, boolean exempt) {
        return new CustomerService.CreateCustomerCommand(
                "测试客户", "Test Co", "US", adminAccount, "InitPass1!",
                "admin@example.com", "13800000000", exempt, Set.of(), "cust@example.com", "13900000000");
    }

    // ---------- 仓库 ----------

    @Test
    void warehouseCreate_duplicateCodeRejected_sameCodeOtherTenantAllowed() {
        Tenant t1 = newTenant();
        Tenant t2 = newTenant();
        warehouseService.createWarehouse(t1.getId(), "WH-A", "甲仓", "USD", "America/Los_Angeles", "LA", "op");
        assertThatThrownBy(() -> warehouseService.createWarehouse(t1.getId(), "WH-A", "重复仓", "USD", "UTC", null, "op"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.DUPLICATE_CODE);
        Warehouse other = warehouseService.createWarehouse(t2.getId(), "WH-A", "乙仓", "EUR", "Europe/Berlin", null, "op");
        assertThat(other.getId()).isNotNull();
    }

    @Test
    void warehouseCodeAndCurrencyImmutable() {
        Tenant t = newTenant();
        Warehouse w = warehouseService.createWarehouse(t.getId(), "WH-B", "乙仓", "USD", "UTC", null, "op");
        // 改 code → 拒绝
        assertThatThrownBy(() -> warehouseService.updateWarehouse(t.getId(), w.getId(),
                "WH-B2", null, null, null, null, null, "op"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.IMMUTABLE_FIELD);
        // 改 currency → 拒绝
        assertThatThrownBy(() -> warehouseService.updateWarehouse(t.getId(), w.getId(),
                null, null, "EUR", null, null, null, "op"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.IMMUTABLE_FIELD);
        // 改 name/timezone → 允许；同值 code/currency 携带 → 允许
        Warehouse updated = warehouseService.updateWarehouse(t.getId(), w.getId(),
                "WH-B", "乙仓改名", "USD", "America/New_York", null, null, "op");
        assertThat(updated.getName()).isEqualTo("乙仓改名");
        assertThat(updated.getTimezone()).isEqualTo("America/New_York");
    }

    @Test
    void zoneAndLocationUniquenessScopedToParent() {
        Tenant t = newTenant();
        Warehouse w1 = warehouseService.createWarehouse(t.getId(), "WH-C1", "仓1", "USD", "UTC", null, "op");
        Warehouse w2 = warehouseService.createWarehouse(t.getId(), "WH-C2", "仓2", "USD", "UTC", null, "op");
        Zone z1 = warehouseService.createZone(t.getId(), w1.getId(), "Z01", Zone.ZoneType.POSITIVE, "op");
        // 同仓同 code → 拒绝；不同仓同 code → 允许
        assertThatThrownBy(() -> warehouseService.createZone(t.getId(), w1.getId(), "Z01", Zone.ZoneType.DEFECTIVE, "op"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.DUPLICATE_CODE);
        warehouseService.createZone(t.getId(), w2.getId(), "Z01", Zone.ZoneType.POSITIVE, "op");
        // 库位：同区同 code 拒绝
        warehouseService.createLocation(t.getId(), z1.getId(), "KW01", false, "op");
        assertThatThrownBy(() -> warehouseService.createLocation(t.getId(), z1.getId(), "KW01", false, "op"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.DUPLICATE_CODE);
        // 系统虚拟库位可建（异常落点基础）
        Location virtual = warehouseService.createLocation(t.getId(), z1.getId(), "Virtual_Location", true, "op");
        assertThat(virtual.isSystemVirtual()).isTrue();
    }

    // ---------- 客户 ----------

    @Test
    void customerCreate_generatesSequentialCode_andStartsPendingActivation() {
        Tenant t = newTenant();
        Customer c1 = customerService.createCustomer(t.getId(), customerCmd("cust-admin-1", false), "op");
        Customer c2 = customerService.createCustomer(t.getId(), customerCmd("cust-admin-2", false), "op");
        assertThat(c1.getCode()).isEqualTo("5PAE001");
        assertThat(c2.getCode()).isEqualTo("5PAE002");
        assertThat(c1.getStatus()).isEqualTo(Customer.Status.PENDING_ACTIVATION);
    }

    @Test
    void customerCreate_duplicateAdminAccountRejected() {
        Tenant t = newTenant();
        customerService.createCustomer(t.getId(), customerCmd("dup-admin", false), "op");
        assertThatThrownBy(() -> customerService.createCustomer(t.getId(), customerCmd("dup-admin", false), "op"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.DUPLICATE_CODE);
    }

    @Test
    void customerStatusMachine_legalAndIllegalTransitions() {
        Tenant t = newTenant();
        Customer c = customerService.createCustomer(t.getId(), customerCmd("sm-admin", false), "op");
        // 待激活 → 停用：非法
        assertThatThrownBy(() -> customerService.changeStatus(t.getId(), c.getId(), Customer.Status.DISABLED, "op"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.ILLEGAL_STATE_TRANSITION);
        // 待激活 → 可用：合法
        customerService.changeStatus(t.getId(), c.getId(), Customer.Status.ACTIVE, "op");
        // 可用 → 待激活：非法
        assertThatThrownBy(() -> customerService.changeStatus(t.getId(), c.getId(), Customer.Status.PENDING_ACTIVATION, "op"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.ILLEGAL_STATE_TRANSITION);
        // 可用 → 停用 → 可用：合法
        customerService.changeStatus(t.getId(), c.getId(), Customer.Status.DISABLED, "op");
        Customer back = customerService.changeStatus(t.getId(), c.getId(), Customer.Status.ACTIVE, "op");
        assertThat(back.getStatus()).isEqualTo(Customer.Status.ACTIVE);
    }

    @Test
    void wmsCustomerList_hidesDisabledByDefault() {
        Tenant t = newTenant();
        Customer c = customerService.createCustomer(t.getId(), customerCmd("wms-admin", false), "op");
        customerService.changeStatus(t.getId(), c.getId(), Customer.Status.ACTIVE, "op");
        customerService.changeStatus(t.getId(), c.getId(), Customer.Status.DISABLED, "op");
        assertThat(customerService.listForWms(t.getId(), false))
                .noneMatch(x -> x.getId().equals(c.getId()));
        assertThat(customerService.listForWms(t.getId(), true))
                .anyMatch(x -> x.getId().equals(c.getId()));
    }

    // ---------- 产品 ----------

    private ProductService.CreateProductCommand productCmd(String sku) {
        return new ProductService.CreateProductCommand(sku, "BAR-" + sku, "产品" + sku,
                new BigDecimal("10.00"), new BigDecimal("8.00"), new BigDecimal("5.00"),
                new BigDecimal("0.500"), new BigDecimal("10.00"), "CN", "普货");
    }

    @Test
    void productReviewStatus_followsCustomerExemptFlag() {
        Tenant t = newTenant();
        Customer exempt = customerService.createCustomer(t.getId(), customerCmd("exempt-admin", true), "op");
        Customer normal = customerService.createCustomer(t.getId(), customerCmd("normal-admin", false), "op");
        Product p1 = productService.createProduct(t.getId(), exempt.getId(), productCmd("SKU-EXEMPT"), "op");
        assertThat(p1.getStatus()).isEqualTo(Product.Status.APPROVED);
        Product p2 = productService.createProduct(t.getId(), normal.getId(), productCmd("SKU-NORMAL"), "op");
        assertThat(p2.getStatus()).isEqualTo(Product.Status.PENDING_REVIEW);
        // 审核通过后不可重复审核
        productService.approveProduct(t.getId(), p2.getId(), "op");
        assertThatThrownBy(() -> productService.approveProduct(t.getId(), p2.getId(), "op"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.ILLEGAL_STATE_TRANSITION);
    }

    @Test
    void productSkuUniqueWithinCustomer_only() {
        Tenant t = newTenant();
        Customer c1 = customerService.createCustomer(t.getId(), customerCmd("sku-admin-1", false), "op");
        Customer c2 = customerService.createCustomer(t.getId(), customerCmd("sku-admin-2", false), "op");
        productService.createProduct(t.getId(), c1.getId(), productCmd("SKU-SAME"), "op");
        assertThatThrownBy(() -> productService.createProduct(t.getId(), c1.getId(), productCmd("SKU-SAME"), "op"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.DUPLICATE_CODE);
        // 另一客户同 SKU → 允许
        Product other = productService.createProduct(t.getId(), c2.getId(), productCmd("SKU-SAME"), "op");
        assertThat(other.getId()).isNotNull();
    }
}
