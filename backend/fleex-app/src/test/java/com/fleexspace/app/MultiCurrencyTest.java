package com.fleexspace.app;

import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.masterdata.service.WarehouseService;
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * TC-WP01-013（部分）：多币种数据层——EUR 仓可直接建（无套餐门，领星的套餐挡 EUR 是商业限制不复刻）；
 * 客户余额多币种并存。本用例中「授信矩阵 EUR 列 / 报价方案选 EUR 仓计费」依赖 WP-07，另行标注阻塞。
 */
class MultiCurrencyTest extends AbstractIntegrationTest {

    @Autowired
    TenantService tenantService;
    @Autowired
    WarehouseService warehouseService;
    @Autowired
    CustomerService customerService;

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Test
    void eurWarehouseCreatable_andCustomerBalancesCoexistPerCurrency() {
        int n = SEQ.incrementAndGet();
        Tenant t = tenantService.createTenant("T-MC-" + n, "多币种租户" + n, "5PAE");
        Long tid = t.getId();

        Warehouse eur = warehouseService.createWarehouse(tid, "EURWH-" + n, "德国仓",
                "EUR", "Europe/Berlin", "Berlin", "op");
        assertThat(eur.getCurrency()).isEqualTo("EUR");
        assertThat(eur.isEnabled()).isTrue();

        String admin = "mc-admin-" + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "多币种客户", "公司", "DE", admin, "Init#9kQ2x",
                admin + "@example.com", "13800015555", true, Set.of(eur.getId()),
                "cust@example.com", "13800015555"), "op");
        customerService.updateBalance(tid, c.getId(), "USD", new BigDecimal("100"), "op");
        customerService.updateBalance(tid, c.getId(), "EUR", new BigDecimal("50"), "op");

        Customer after = customerService.getCustomer(tid, c.getId());
        assertThat(after.getBalances().keySet()).containsExactlyInAnyOrder("USD", "EUR");
        assertThat(after.getBalances().get("USD")).isEqualByComparingTo("100");
        assertThat(after.getBalances().get("EUR")).isEqualByComparingTo("50");
    }
}
