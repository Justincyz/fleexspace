package com.fleexspace.app;

import com.fleexspace.billing.dashboard.DashboardService;
import com.fleexspace.billing.service.BillingSettingsService;
import com.fleexspace.billing.service.CustomerCreditService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 深挖五十五轮：配置类 upsert 首创并发——计费设置/看板配置/授信行等
 * 「先查后插」无锁，新租户/新客户并发首存撞唯一约束整事务 500
 * （同处置种子 §169/单号首创 §164 形态，配置面残余）。advisory 事务锁
 * 按业务键串行化首创，输家等赢家提交后命中既有行更新。
 */
class DeepSweep55Test extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "d55-op";

    @Autowired TenantService tenantService;
    @Autowired CustomerRepository customerRepository;
    @Autowired BillingSettingsService billingSettingsService;
    @Autowired DashboardService dashboardService;
    @Autowired CustomerCreditService customerCreditService;

    private Long tenant() {
        return tenantService.createTenant("T-D55-" + SEQ.incrementAndGet(), "深挖五十五租户", "5PAE").getId();
    }

    private Customer customer(Long tenantId) {
        Customer c = new Customer();
        c.setTenantId(tenantId);
        c.setCode("D55C" + SEQ.incrementAndGet());
        c.setName("d55-customer");
        c.setStatus(Customer.Status.ACTIVE);
        c.setAdminAccount("d55admin" + SEQ.get());
        c.setCreatedBy(OP);
        c.setUpdatedBy(OP);
        return customerRepository.save(c);
    }

    private void concurrent(int n, java.util.concurrent.Callable<?> task) throws Exception {
        var pool = Executors.newFixedThreadPool(8);
        CountDownLatch gate = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            futures.add(pool.submit(() -> {
                gate.await();
                return task.call();
            }));
        }
        gate.countDown();
        for (Future<?> f : futures) {
            f.get(60, TimeUnit.SECONDS);
        }
        pool.shutdown();
    }

    @Test
    void concurrentFirstBillingSettingsSaveNeverCollides() throws Exception {
        Long tenantId = tenant();
        concurrent(8, () -> billingSettingsService.updatePreCharge(tenantId, true, Set.of(), OP));
        assertEquals(true, billingSettingsService.getSettings(tenantId).isPreChargeEnabled());
    }

    @Test
    void concurrentFirstDashboardConfigSaveNeverCollides() throws Exception {
        Long tenantId = tenant();
        concurrent(8, () -> dashboardService.saveConfig(tenantId, com.fleexspace.billing.dashboard.DashboardFieldCatalog.End.OMP, OP,
                List.of(new DashboardService.ConfigItem("inbound_order_count", true, 1, java.util.Map.of()))));
    }

    @Test
    void concurrentFirstCreditLimitSaveNeverCollides() throws Exception {
        Long tenantId = tenant();
        Customer c = customer(tenantId);
        concurrent(8, () -> customerCreditService.setCreditLimit(tenantId, c.getId(), "USD",
                new BigDecimal("100.0000"), null, OP));
        assertEquals(1, customerCreditService.listCreditLimits(tenantId, c.getId()).size());
    }
}
