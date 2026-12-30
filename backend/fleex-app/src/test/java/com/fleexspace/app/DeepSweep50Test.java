package com.fleexspace.app;

import com.fleexspace.billing.service.BalanceWarningService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.platform.domain.WarningCondition;
import com.fleexspace.platform.domain.WarningConditionSpec;
import com.fleexspace.platform.domain.WarningRule;
import com.fleexspace.platform.repo.WarningMessageRepository;
import com.fleexspace.platform.service.TenantService;
import com.fleexspace.platform.service.WarningEvaluationService;
import com.fleexspace.platform.service.WarningEventService;
import com.fleexspace.platform.service.WarningRuleService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 深挖五十轮（§149「预警去重」销项两面）：① 预警消息去重先查后插无锁，
 * 并发同事实评估双落 PENDING 消息（去重被竞态打破、群推送重复刷屏）；
 * ② 余额预警去重同形——并发评估同客户同币种双落未处理预警事件。
 * TDD 先红后绿。
 */
class DeepSweep50Test extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired TenantService tenantService;
    @Autowired WarningRuleService ruleService;
    @Autowired WarningEvaluationService evaluationService;
    @Autowired WarningMessageRepository messageRepository;
    @Autowired CustomerRepository customerRepository;
    @Autowired BalanceWarningService balanceWarningService;
    @Autowired WarningEventService warningEventService;

    @Test
    void concurrentEvaluateSameFactCreatesOnePendingMessage() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D50-" + n, "深挖五十租户" + n, "5PAE").getId();
        ruleService.create(tid, new WarningRuleService.SaveCommand("去重规则" + n,
                WarningRule.RemindType.SYSTEM_NOTICE, null,
                List.of(new WarningConditionSpec(WarningCondition.INBOUND_DISCREPANCY, null)), true), "test");
        WarningEvaluationService.Fact fact = new WarningEvaluationService.Fact(
                WarningCondition.INBOUND_DISCREPANCY, "D50-IN-" + n, "INBOUND_ORDER", 501L, 601L,
                WarningEvaluationService.JobTimestamps.empty());
        List<Callable<Integer>> tasks = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            tasks.add(() -> evaluationService.evaluate(tid, fact, "test"));
        }
        int created = runConcurrent(tasks).stream().mapToInt(Integer::intValue).sum();
        assertEquals(1, created, "并发同事实只生成一条预警消息");
        assertEquals(1, messageRepository.findAll().stream()
                .filter(m -> m.getTenantId() == tid).count());
    }

    @Test
    void concurrentBalanceEvaluateCreatesOneOpenWarning() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D50B-" + n, "深挖五十租户B" + n, "5PAE").getId();
        Customer c = new Customer();
        c.setTenantId(tid);
        c.setCode("5PAE9" + String.format("%02d", n));
        c.setName("余额预警客户" + n);
        c.setAdminAccount("d50admin" + n);
        c.setStatus(Customer.Status.ACTIVE);
        c.setBalances(new HashMap<>(Map.of("USD", new BigDecimal("10"))));
        c.setWarningBalance(new BigDecimal("100"));
        c = customerRepository.save(c);
        long customerId = c.getId();
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            tasks.add(() -> balanceWarningService.evaluate(tid, customerId));
        }
        runConcurrent(tasks);
        long open = warningEventService.listByCustomer(tid, customerId).stream()
                .filter(e -> !e.isHandled() && BalanceWarningService.WARNING_TYPE.equals(e.getWarningType()))
                .count();
        assertEquals(1, open, "并发评估同客户同币种只落一条未处理余额预警");
    }

    private <T> List<T> runConcurrent(List<Callable<T>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch start = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>();
        for (Callable<T> task : tasks) {
            futures.add(pool.submit(() -> {
                start.await();
                return task.call();
            }));
        }
        start.countDown();
        List<T> results = new ArrayList<>();
        for (Future<T> f : futures) {
            results.add(f.get());
        }
        pool.shutdown();
        return results;
    }
}
