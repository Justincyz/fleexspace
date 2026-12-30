package com.fleexspace.app;

import com.fleexspace.inbound.service.DispositionStateService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.service.OmsAccountService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖四十九轮（§149 登记销项两项）：① 处置状态懒种子并发——ensureSeeded
 * 先查后插无锁，新租户并发首访撞 uq_in_disposition_state_code 整事务 500；
 * ② OMS 账号变更无行锁——停用与重置密码并发各读旧行整行回写，丢更新可
 * 复活已停用账号或回滚新密码哈希。TDD 先红后绿。
 */
class DeepSweep49Test extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired TenantService tenantService;
    @Autowired DispositionStateService dispositionStateService;
    @Autowired CustomerRepository customerRepository;
    @Autowired OmsAccountService omsAccountService;

    @Test
    void concurrentFirstVisitSeedsDispositionStatesOnce() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D49-" + n, "深挖四十九租户" + n, "5PAE").getId();
        List<Callable<Integer>> tasks = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            tasks.add(() -> dispositionStateService.list(tid).size());
        }
        for (int size : runConcurrent(tasks)) {
            assertEquals(7, size, "两面内置态共 7");
        }
        assertEquals(7, dispositionStateService.list(tid).size());
    }

    @Test
    void concurrentDisableAndResetPasswordNoLostUpdate() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D49B-" + n, "深挖四十九租户B" + n, "5PAE").getId();
        Customer c = new Customer();
        c.setTenantId(tid);
        c.setCode("5PAE8" + String.format("%02d", n));
        c.setName("账号客户" + n);
        c.setAdminAccount("d49admin" + n);
        c.setStatus(Customer.Status.ACTIVE);
        c = customerRepository.save(c);
        String account = "d49admin" + n;
        omsAccountService.createAdminAccount(tid, c.getId(), account, "InitPass123", null, null);

        List<Callable<Object>> tasks = List.of(
                () -> omsAccountService.setEnabled(tid, account, false, "d49-op"),
                () -> {
                    omsAccountService.resetPassword(tid, account, "ResetPass456", "d49-op");
                    return null;
                });
        runConcurrent(tasks);
        OmsAccount after = omsAccountService.getAccount(tid, account);
        assertFalse(after.isEnabled(), "停用不得被并发重置丢更新复活");
        assertTrue(after.isMustChangePassword(), "重置强制改密标记不得被并发停用回滚");
    }

    private <T> List<T> runConcurrent(List<Callable<T>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch ready = new CountDownLatch(tasks.size());
        CountDownLatch go = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>();
        for (Callable<T> task : tasks) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                go.await();
                return task.call();
            }));
        }
        ready.await();
        go.countDown();
        List<T> results = new ArrayList<>();
        try {
            for (Future<T> f : futures) {
                results.add(f.get());
            }
        } finally {
            pool.shutdownNow();
        }
        return results;
    }
}
