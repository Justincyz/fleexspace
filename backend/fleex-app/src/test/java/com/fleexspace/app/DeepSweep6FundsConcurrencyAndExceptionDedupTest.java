package com.fleexspace.app;

import com.fleexspace.billing.domain.Bill;
import com.fleexspace.billing.domain.GenericFeeRecord;
import com.fleexspace.billing.domain.RechargeOrder;
import com.fleexspace.billing.service.BalanceLedgerService;
import com.fleexspace.billing.service.BillService;
import com.fleexspace.billing.service.GenericFeeRecordService;
import com.fleexspace.billing.service.RechargeService;
import com.fleexspace.integration.domain.IntegrationExceptionRecord;
import com.fleexspace.integration.repo.IntegrationExceptionRepository;
import com.fleexspace.integration.service.IntegrationSupportService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 深挖六轮·后端：① 资金面并发——充值双审核/账单双废弃不得重复过账
 * （状态检查后无行锁时，两事务同过 PENDING/未对账检查，客户行锁只串行化
 * 余额写、拦不住第二次过账）；② 接口异常队列同因去重——调度周期性失败
 * （库存回写等）同键同因 OPEN 已存在时不刷屏落新行，出清后可再落。
 */
class DeepSweep6FundsConcurrencyAndExceptionDedupTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired TenantService tenantService;
    @Autowired CustomerService customerService;
    @Autowired RechargeService rechargeService;
    @Autowired BillService billService;
    @Autowired GenericFeeRecordService genericFeeRecordService;
    @Autowired BalanceLedgerService ledgerService;
    @Autowired IntegrationSupportService supportService;
    @Autowired IntegrationExceptionRepository exceptionRepository;

    private Customer newCustomer(long tid, int n) {
        String account = "d6cust" + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "深挖六客户" + n, "D6 Co.", "US", account, "Init#9kQ2xYz",
                account + "@example.com", "13800006666", true, Set.of(),
                account + "@example.com", "13800006666"), "op");
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, "op");
        return c;
    }

    private int[] race(Runnable action) throws Exception {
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
                    action.run();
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
        return new int[]{success.get(), failure.get()};
    }

    @Test
    void concurrentRechargeApprove_creditsExactlyOnce() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D6R-" + n, "深挖六充值租户" + n, "5PAE").getId();
        Customer c = newCustomer(tid, n);
        RechargeOrder order = rechargeService.submit(tid, c.getId(), "USD",
                new BigDecimal("100.0000"), "SN-D6-" + n, null, "d6cust" + n, null);

        int[] r = race(() -> rechargeService.approve(tid, order.getId(), "op"));

        assertEquals(1, r[0], "并发双审核恰一成功");
        assertEquals(1, r[1], "并发双审核恰一被状态检查拦下");
        assertEquals(0, new BigDecimal("100.0000").compareTo(
                ledgerService.balanceOf(tid, c.getId(), "USD")), "余额恰入账一次");
        long credits = ledgerService.flowsForCustomer(tid, c.getId()).stream()
                .filter(f -> f.getRefDocNo() != null && f.getRefDocNo().equals(order.getDocNo()))
                .count();
        assertEquals(1, credits, "充值流水恰一条");
    }

    @Test
    void concurrentBillDiscard_reversesExactlyOnce() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D6B-" + n, "深挖六账单租户" + n, "5PAE").getId();
        Customer c = newCustomer(tid, n);
        GenericFeeRecord record = genericFeeRecordService.create(tid,
                new GenericFeeRecordService.CreateCommand(c.getId(), new BigDecimal("30.0000"),
                        "USD", "深挖六通用费用", null, null, LocalDate.now()), "op");
        Bill bill = billService.generateBill(tid, c.getId(), List.of(), List.of(record.getId()), "op");
        assertEquals(0, new BigDecimal("-30.0000").compareTo(
                ledgerService.balanceOf(tid, c.getId(), "USD")), "出账后余额 -30");

        int[] r = race(() -> billService.discardBill(tid, bill.getId(), "op"));

        assertEquals(1, r[0], "并发双废弃恰一成功");
        assertEquals(1, r[1], "并发双废弃恰一被状态检查拦下");
        assertEquals(0, BigDecimal.ZERO.compareTo(
                ledgerService.balanceOf(tid, c.getId(), "USD")), "冲回恰一次，余额归零");
    }

    @Test
    void exceptionRaise_sameKeySameReason_openDedup_resolvedCanRaiseAgain() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D6E-" + n, "深挖六异常租户" + n, "5PAE").getId();
        String reason = "库存回写失败（SKU-D6@LOC-1）: 平台超时";
        IntegrationExceptionRecord first = supportService.raise(tid, 9001L, null, 7001L,
                IntegrationExceptionRecord.Type.CALLBACK_FAILED, reason, "scheduler");
        IntegrationExceptionRecord second = supportService.raise(tid, 9001L, null, 7001L,
                IntegrationExceptionRecord.Type.CALLBACK_FAILED, reason, "scheduler");
        assertEquals(first.getId(), second.getId(), "同键同因 OPEN 已存在时复用不刷屏");

        IntegrationExceptionRecord other = supportService.raise(tid, 9001L, null, 7001L,
                IntegrationExceptionRecord.Type.CALLBACK_FAILED,
                "库存回写失败（SKU-D6@LOC-1）: 平台限流", "scheduler");
        assertEquals(2, exceptionRepository
                .findByTenantIdAndStatusOrderByIdDesc(tid, IntegrationExceptionRecord.Status.OPEN)
                .size(), "异因仍独立落行");

        supportService.resolve(tid, first.getId(), "平台恢复", "op");
        IntegrationExceptionRecord third = supportService.raise(tid, 9001L, null, 7001L,
                IntegrationExceptionRecord.Type.CALLBACK_FAILED, reason, "scheduler");
        assertEquals(2, exceptionRepository
                .findByTenantIdAndStatusOrderByIdDesc(tid, IntegrationExceptionRecord.Status.OPEN)
                .size(), "出清后同因再发可再落 OPEN");
        org.junit.jupiter.api.Assertions.assertNotEquals(first.getId(), third.getId());
        org.junit.jupiter.api.Assertions.assertNotEquals(other.getId(), third.getId());
    }
}
