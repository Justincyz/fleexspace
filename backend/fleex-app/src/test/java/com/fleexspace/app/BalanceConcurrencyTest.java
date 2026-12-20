package com.fleexspace.app;

import com.fleexspace.billing.domain.BalanceFlow;
import com.fleexspace.billing.service.BalanceLedgerService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 深挖 §118：余额过账并发串行化——20 线程各扣 1，余额与流水链不得丢更新。 */
class BalanceConcurrencyTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired TenantService tenantService;
    @Autowired CustomerRepository customerRepository;
    @Autowired BalanceLedgerService ledgerService;

    @Test
    void concurrentPostsDoNotLoseUpdates() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-BALC-" + n, "余额并发租户" + n, "5PAE").getId();
        Customer c = new Customer();
        c.setTenantId(tid);
        c.setCode("BALC" + n);
        c.setName("并发客户" + n);
        c.setAdminAccount("balc" + n);
        c.setStatus(Customer.Status.ACTIVE);
        c.getBalances().put("USD", new BigDecimal("100.0000"));
        long cid = customerRepository.save(c).getId();

        int threads = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Callable<BigDecimal>> tasks = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            int k = i;
            tasks.add(() -> ledgerService.post(tid, cid, "USD", BalanceFlow.Type.FEE_CHARGE,
                    new BigDecimal("-1.0000"), "DEEP_SWEEP", (long) k, "DEEP-" + n + "-" + k,
                    "并发扣费", "test"));
        }
        List<Future<BigDecimal>> futures = pool.invokeAll(tasks);
        pool.shutdown();
        for (Future<BigDecimal> f : futures) {
            f.get();
        }
        assertEquals(0, new BigDecimal("80.0000")
                .compareTo(ledgerService.balanceOf(tid, cid, "USD")));
        assertEquals(threads, ledgerService.flowsForCustomer(tid, cid, "USD").size());
    }
}
