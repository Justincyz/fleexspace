package com.fleexspace.billing;

import com.fleexspace.billing.domain.Bill;
import com.fleexspace.billing.repo.BillRepository;
import com.fleexspace.masterdata.domain.Customer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * D-99-01 同类入口（账单面）：OMS confirmBillForCustomer 先普通查询定界
 * 预载账单实体，随后行锁确认回陈旧实例——并发双确认不得双成功。
 * 行锁查询统一刷新托管实例后，后到者按库内最新状态复检被拦。
 */
class FixD9901BillConfirmConcurrencyTest extends AbstractWp09Test {

    @Autowired
    private BillRepository billRepository;

    @Test
    void concurrentConfirmBillForCustomer_exactlyOneSucceeds() throws Exception {
        Customer customer = customerWithBalance("100");
        Bill bill = new Bill();
        bill.setTenantId(TENANT);
        bill.setDocNo("BILL-D9901");
        bill.setCustomerId(customer.getId());
        bill.setCurrency("USD");
        bill.setPeriodStart(LocalDate.of(2026, 12, 21));
        bill.setPeriodEnd(LocalDate.of(2026, 12, 21));
        bill.setGenerateDate(LocalDate.of(2026, 12, 21));
        bill.setTotalAmount(new BigDecimal("6.5000"));
        bill.setStatus(Bill.Status.RECONCILING);
        bill.setCreatedBy(OPERATOR);
        bill.setUpdatedBy(OPERATOR);
        bill = billRepository.save(bill);
        Long billId = bill.getId();

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger success = new AtomicInteger();
        AtomicInteger failure = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        for (int i = 0; i < 2; i++) {
            pool.submit(() -> {
                ready.countDown();
                try {
                    go.await(10, TimeUnit.SECONDS);
                    billService.confirmBillForCustomer(TENANT, customer.getAdminAccount(), billId);
                    success.incrementAndGet();
                } catch (Exception e) {
                    failure.incrementAndGet();
                }
            });
        }
        ready.await(10, TimeUnit.SECONDS);
        go.countDown();
        pool.shutdown();
        pool.awaitTermination(60, TimeUnit.SECONDS);

        assertEquals(1, success.get(), "OMS 并发双确认账单恰一成功");
        assertEquals(1, failure.get(), "OMS 并发双确认账单恰一被状态复检拦下");
        assertEquals(Bill.Status.RECONCILED,
                billRepository.findByTenantIdAndId(TENANT, billId).orElseThrow().getStatus());
    }
}
