package com.fleexspace.app;

import com.fleexspace.common.error.BizException;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.domain.Announcement;
import com.fleexspace.platform.repo.AnnouncementAckRepository;
import com.fleexspace.platform.service.AnnouncementService;
import com.fleexspace.platform.service.EmployeeService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 深挖四十五轮（§149 登记销项两项）：① 公告确认并发唯一约束 500——
 * acknowledge 先查后插无锁，并发同账号确认撞 uq_platform_announcement_ack
 * 整事务 500，幂等语义被竞态打破；② 员工角色范围悬空引用——建员工
 * roleId 不校验存在/同租户，幽灵角色落库后权限装配无落点。
 * TDD 先红后绿。
 */
class DeepSweep45Test extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired TenantService tenantService;
    @Autowired CustomerService customerService;
    @Autowired AnnouncementService announcementService;
    @Autowired AnnouncementAckRepository ackRepository;
    @Autowired EmployeeService employeeService;

    @Test
    void announcementAck_concurrentIdempotentNo500() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D45-" + n, "深挖四十五租户" + n, "5PAE").getId();
        String account = "d45ann" + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "深挖四十五客户" + n, "D45 Co.", "US", account, "Ann!23456789",
                account + "@example.com", "18900000061", true,
                Set.of(), account + "@example.com", "18900000061"), "d45-op");
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, "d45-op");
        Announcement a = announcementService.create(tid, new AnnouncementService.SaveCommand(
                "深挖四十五公告" + n, "<p>x</p>", Announcement.Audience.ALL,
                Set.of(), false), "d45-op");
        announcementService.publish(tid, a.getId(), "d45-op");

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        java.util.List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                announcementService.acknowledge(tid, account, a.getId());
                return null;
            }));
        }
        start.countDown();
        for (var f : futures) {
            f.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();
        assertEquals(1, ackRepository.findByTenantIdAndAccount(tid, account).size(),
                "并发确认只落一条 ack");
    }

    @Test
    void createEmployee_ghostRoleRejected() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D45E-" + n, "深挖四十五员工租户" + n, "5PAE").getId();
        long otherTid = tenantService.createTenant("T-D45F-" + n, "深挖四十五他租户" + n, "5PAE").getId();
        var role = employeeService.createRole(otherTid, "他租户角色" + n, Set.of(), Set.of(), "d45-op");
        // 不存在的角色
        assertThrows(BizException.class, () -> employeeService.createEmployee(
                tid, "d45emp-ghost" + n, "幽灵角色员工", "Passw0rd!234", 999_999_999L));
        // 他租户的角色（悬空引用/跨租户串权）
        assertThrows(BizException.class, () -> employeeService.createEmployee(
                tid, "d45emp-cross" + n, "跨租户角色员工", "Passw0rd!234", role.getId()));
    }
}
