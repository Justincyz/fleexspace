package com.fleexspace.app;

import com.fleexspace.billing.domain.RechargeOrder;
import com.fleexspace.billing.service.RechargeService;
import com.fleexspace.billing.service.RechargeVoucherService;
import com.fleexspace.common.error.BizException;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 深挖二十一轮·凭证两段式定版（backend/README §146）：存量 4 份时双并发
 * 上传恰一成一拒、总数不超上限 5（此前计数校验在落盘+扫描之前、无行锁，
 * 双并发同过计数落 6 份）。TDD 先红后绿。
 */
class DeepSweep21VoucherConcurrencyTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final byte[] PDF = ("%PDF-1.7\n%voucher-deep21\n" + "x".repeat(200_000))
            .getBytes(StandardCharsets.UTF_8);

    @Autowired TenantService tenantService;
    @Autowired CustomerService customerService;
    @Autowired RechargeService rechargeService;
    @Autowired RechargeVoucherService voucherService;

    @Test
    void concurrentUploadAtLimit_exactlyOneSucceeds_totalCappedAtFive() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D21-" + n, "深挖二十一租户" + n, "5PAE").getId();
        String account = "d21a" + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "深挖二十一客户" + n, "D21 Co.", "US", account, "Init#9kQ2xYz",
                account + "@example.com", "13800005555", true, Set.of(),
                account + "@example.com", "13800005555"), "op");
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, "op");
        RechargeOrder order = rechargeService.submit(tid, c.getId(), "USD",
                new BigDecimal("100.0000"), "SN-D21-" + n, null, account, null);

        for (int i = 0; i < 4; i++) {
            voucherService.uploadForOms(tid, account, order.getId(), "slip-" + i + ".pdf",
                    new ByteArrayInputStream(PDF));
        }
        assertEquals(4, voucherService.listForOms(tid, account, order.getId()).size());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<String> fa = pool.submit(() -> {
                start.await();
                try {
                    voucherService.uploadForOms(tid, account, order.getId(), "slip-a.pdf",
                            new ByteArrayInputStream(PDF));
                    return "OK";
                } catch (BizException e) {
                    return e.errorCode().name();
                }
            });
            Future<String> fb = pool.submit(() -> {
                start.await();
                try {
                    voucherService.uploadForOms(tid, account, order.getId(), "slip-b.pdf",
                            new ByteArrayInputStream(PDF));
                    return "OK";
                } catch (BizException e) {
                    return e.errorCode().name();
                }
            });
            start.countDown();
            int ok = 0;
            for (Future<String> f : java.util.List.of(fa, fb)) {
                if ("OK".equals(f.get(60, TimeUnit.SECONDS))) {
                    ok++;
                }
            }
            assertEquals(1, ok, "存量 4 份双并发上传恰一成");
        } finally {
            pool.shutdownNow();
        }
        assertEquals(5, voucherService.listForOms(tid, account, order.getId()).size(),
                "凭证总数不得超上限 5");
    }
}
