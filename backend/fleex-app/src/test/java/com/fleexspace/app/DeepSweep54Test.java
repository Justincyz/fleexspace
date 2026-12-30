package com.fleexspace.app;

import com.fleexspace.billing.service.GenericFeeRecordService;
import com.fleexspace.billing.service.RechargeService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 深挖五十四轮：§149「单号碰撞重试」销项——充值/账单/通用费用三处单号
 * 此前时间戳+4 位随机数，同秒并发撞 (tenant_id, doc_no) 唯一约束整事务
 * 500。改走 SequenceAllocator 序列（同入/出库单口径）后并发单号恒异。
 */
class DeepSweep54Test extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "d54-op";

    @Autowired TenantService tenantService;
    @Autowired CustomerRepository customerRepository;
    @Autowired RechargeService rechargeService;
    @Autowired GenericFeeRecordService genericFeeRecordService;

    private Customer customer(Long tenantId) {
        Customer c = new Customer();
        c.setTenantId(tenantId);
        c.setCode("D54C" + SEQ.incrementAndGet());
        c.setName("d54-customer");
        c.setStatus(Customer.Status.ACTIVE);
        c.setAdminAccount("d54admin" + SEQ.get());
        c.setCreatedBy(OP);
        c.setUpdatedBy(OP);
        return customerRepository.save(c);
    }

    @Test
    void concurrentRechargeDocNosNeverCollide() throws Exception {
        Long tenantId = tenantService.createTenant("T-D54-" + SEQ.incrementAndGet(), "深挖五十四租户", "5PAE").getId();
        Customer c = customer(tenantId);
        int n = 120;
        var pool = Executors.newFixedThreadPool(16);
        CountDownLatch gate = new CountDownLatch(1);
        List<Future<String>> futures = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            futures.add(pool.submit(() -> {
                gate.await();
                return rechargeService.submit(tenantId, c.getId(), "USD",
                        new BigDecimal("10.0000"), null, null, OP).getDocNo();
            }));
        }
        gate.countDown();
        Set<String> docNos = new HashSet<>();
        for (Future<String> f : futures) {
            docNos.add(f.get(60, TimeUnit.SECONDS));
        }
        pool.shutdown();
        assertEquals(n, docNos.size(), "并发充值单号须恒异: " + docNos);
    }

    @Test
    void concurrentGenericFeeDocNosNeverCollide() throws Exception {
        Long tenantId = tenantService.createTenant("T-D54-" + SEQ.incrementAndGet(), "深挖五十四租户", "5PAE").getId();
        Customer c = customer(tenantId);
        int n = 120;
        var pool = Executors.newFixedThreadPool(16);
        CountDownLatch gate = new CountDownLatch(1);
        List<Future<String>> futures = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            futures.add(pool.submit(() -> {
                gate.await();
                return genericFeeRecordService.create(tenantId,
                        new GenericFeeRecordService.CreateCommand(c.getId(),
                                new BigDecimal("5.0000"), "USD", "d54", null, null, null),
                        OP).getDocNo();
            }));
        }
        gate.countDown();
        Set<String> docNos = new HashSet<>();
        for (Future<String> f : futures) {
            docNos.add(f.get(60, TimeUnit.SECONDS));
        }
        pool.shutdown();
        assertEquals(n, docNos.size(), "并发通用费用单号须恒异: " + docNos);
    }
}
