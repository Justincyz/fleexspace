package com.fleexspace.app;

import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.CustomerApiKey;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.masterdata.service.ProductService;
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * TC-WP02-002：建客户自动产物显式决定（规格 §4.1）——恰好生成 1 对 API Key（OMS API 信息页数据源），
 * 系统垃圾产品 ceshi 按规格明确不建。
 * TC-WP01-012：客户软删除——业务列表消失、历史可查、客户代码永久占用不复用
 * （领星「删后可复用 vs 列表仍可查」自相矛盾口径不复刻，复刻定软删除 + 代码保留）。
 */
class CustomerLifecycleTest extends AbstractIntegrationTest {

    @Autowired
    TenantService tenantService;
    @Autowired
    CustomerService customerService;
    @Autowired
    ProductService productService;

    private static final AtomicInteger SEQ = new AtomicInteger();

    private CustomerService.CreateCustomerCommand cmd(String admin) {
        return new CustomerService.CreateCustomerCommand(
                "客户" + admin, "公司", "US", admin, "Init#9kQ2x",
                admin + "@example.com", "13800012222", true, Set.of(),
                "cust@example.com", "13800012222");
    }

    @Test
    void createCustomer_generatesExactlyOneApiKeyPair_andNoJunkProduct() {
        int n = SEQ.incrementAndGet();
        Tenant t = tenantService.createTenant("T-CL-" + n, "生命周期租户" + n, "5PAE");
        Customer c = customerService.createCustomer(t.getId(), cmd("cl-admin-" + n), "op");

        List<CustomerApiKey> keys = customerService.listApiKeys(t.getId(), c.getId());
        assertThat(keys).hasSize(1);
        CustomerApiKey key = keys.get(0);
        assertThat(key.getAppKey()).startsWith("AK").hasSize(26);
        assertThat(key.getAppSecret()).isNotBlank().hasSizeGreaterThanOrEqualTo(32);
        assertThat(key.getRemark()).isEqualTo("系统自动生成");
        assertThat(key.getCreatedBy()).isEqualTo("op");

        // 不生成 ceshi 等系统产品：新客户产品列表为空
        assertThat(productService.listByCustomer(t.getId(), c.getId())).isEmpty();
    }

    @Test
    void softDelete_hidesFromBusinessLists_butCodeStaysReservedForever() {
        int n = SEQ.incrementAndGet();
        Tenant t = tenantService.createTenant("T-CL2-" + n, "删除租户" + n, "5PAE");
        Long tid = t.getId();
        Customer c1 = customerService.createCustomer(tid, cmd("cl2-admin-a-" + n), "op");
        Customer c2 = customerService.createCustomer(tid, cmd("cl2-admin-b-" + n), "op");
        String deletedCode = c1.getCode();

        customerService.softDeleteCustomer(tid, c1.getId(), "op");

        // 业务列表（OMP 客户列表 / WMS 客户口径）均不可见
        assertThat(customerService.listCustomers(tid)).extracting(Customer::getId)
                .containsExactly(c2.getId());
        assertThat(customerService.listForWms(tid, true)).extracting(Customer::getId)
                .doesNotContain(c1.getId());
        // 历史可查：按 ID 仍能取到且带删除标记
        assertThat(customerService.getCustomer(tid, c1.getId()).isDeleted()).isTrue();
        // 代码永久占用：isCodeTaken 含已删行，后续新客户不会拿到同一代码
        assertThat(customerService.isCodeTaken(tid, deletedCode)).isTrue();
        Customer c3 = customerService.createCustomer(tid, cmd("cl2-admin-c-" + n), "op");
        assertThat(c3.getCode()).isNotEqualTo(deletedCode);
        assertThat(c3.getCode()).isNotEqualTo(c2.getCode());
    }
}
