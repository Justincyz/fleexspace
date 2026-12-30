package com.fleexspace.app;

import com.fleexspace.api.wms.pda.PdaScanService;
import com.fleexspace.common.error.BizException;
import com.fleexspace.integration.domain.IntegrationConnection;
import com.fleexspace.integration.domain.IntegrationExceptionRecord;
import com.fleexspace.integration.domain.OrderPoolEntry;
import com.fleexspace.integration.repo.IntegrationExceptionRepository;
import com.fleexspace.integration.repo.OrderPoolEntryRepository;
import com.fleexspace.integration.service.IntegrationConnectionService;
import com.fleexspace.integration.service.OrderPoolService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.PdaDevice;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.repo.PdaDeviceRepository;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.service.PdaDeviceService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖五十三轮：§149 登记两项整包——① 放行建单步失败无落点（订单池
 * 建单步失败此前只回原状态无 RELEASE_HELD/异常队列，提交步与预报池
 * 均有落点独订单池建单步缺）；② PDA 幂等并发竞态（同
 * clientActionId 并发提交先查后插无锁，双执行 + 日志撞唯一约束 500）。
 */
class DeepSweep53Test extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "d53-op";

    @Autowired TenantService tenantService;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired CustomerRepository customerRepository;
    @Autowired ProductRepository productRepository;
    @Autowired IntegrationConnectionService connectionService;
    @Autowired OrderPoolService orderPoolService;
    @Autowired OrderPoolEntryRepository poolRepository;
    @Autowired IntegrationExceptionRepository exceptionRepository;
    @Autowired PdaDeviceService pdaDeviceService;
    @Autowired PdaDeviceRepository pdaDeviceRepository;
    @Autowired PdaScanService pdaScanService;
    @Autowired JdbcTemplate jdbcTemplate;

    @Test
    void releaseCreateStepFailure_heldWithExceptionLanding() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D53-" + n, "深挖五十三租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("D53WH" + n);
        w.setName("仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);
        Customer c = new Customer();
        c.setTenantId(tid);
        c.setCode("5PAE9" + String.format("%02d", n));
        c.setName("客户" + n);
        c.setAdminAccount("d53cust" + n);
        c.setStatus(Customer.Status.ACTIVE);
        c.getBalances().put("USD", new BigDecimal("1000.0000"));
        c = customerRepository.save(c);
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(c.getId());
        p.setSku("D53-SKU-" + n);
        p.setName("产品" + n);
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        p.setLengthCm(new BigDecimal("10"));
        p.setWidthCm(new BigDecimal("10"));
        p.setHeightCm(new BigDecimal("10"));
        p.setWeightKg(new BigDecimal("0.500"));
        p = productRepository.save(p);
        IntegrationConnection conn = connectionService.create(tid,
                new IntegrationConnectionService.CreateConnectionCommand(c.getId(),
                        "D53-ERP-" + n, null, List.of(w.getId()), false, null, null), OP);
        conn = connectionService.approve(tid, conn.getId(), OP).connection();

        var receipt = orderPoolService.push(conn, new OrderPoolService.PushOrderCommand(
                "D53-ORD-" + n, "D53:" + n, null, null, w.getCode(), "D53CH" + n,
                "收件人", "US", "CA", "LA", "1 Main St", "90001",
                new BigDecimal("10"), "USD",
                List.of(new OrderPoolService.PushLine(p.getSku(), 1, null, null, null, null,
                        new BigDecimal("0.5"), null))), "payload-d53-" + n);
        assertEquals("PENDING_RELEASE", receipt.status());
        OrderPoolEntry pool = poolRepository
                .findByTenantIdAndConnectionIdAndExternalOrderNo(tid, conn.getId(),
                        "D53-ORD-" + n).orElseThrow();

        // 推单后仓库停用：放行建单步被停用仓守卫拒绝
        w.setEnabled(false);
        warehouseRepository.save(w);

        assertThrows(BizException.class, () -> orderPoolService.release(tid, pool.getId(), OP));

        OrderPoolEntry fresh = poolRepository.findByTenantIdAndId(tid, pool.getId()).orElseThrow();
        assertEquals(OrderPoolEntry.Status.RELEASE_HELD, fresh.getStatus(),
                "建单步失败须落 RELEASE_HELD 明示，不回原状态无落点");
        assertNotNull(fresh.getHoldReason());
        var open = exceptionRepository.findByTenantIdAndPoolEntryIdAndStatus(
                tid, pool.getId(), IntegrationExceptionRecord.Status.OPEN);
        assertTrue(open.stream().anyMatch(e ->
                        e.getType() == IntegrationExceptionRecord.Type.RELEASE_BLOCKED),
                "建单步失败须落 RELEASE_BLOCKED 异常队列: " + open);
    }

    @Test
    void pdaConcurrentSameClientActionId_exactlyOnce() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D53P-" + n, "深挖五十三PDA租户" + n, "5PAE")
                .getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("D53PWH" + n);
        w.setName("仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);
        String bindToken = pdaDeviceService.issueBindToken(tid, w.getId(), OP);
        var reg = pdaDeviceService.register(tid, bindToken, "D53-SN-" + n, "UROVO", "DT50",
                "1.0.0", OP);
        PdaDevice device = pdaDeviceRepository.findById(reg.deviceId()).orElseThrow();

        String clientActionId = "d53-act-" + n;
        var cmd = new PdaScanService.ActionCommand(clientActionId, "REVIEW_SCAN", "NOPE-SKU",
                999999999L, null, null, null);
        int threads = 8;
        var exec = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<PdaScanService.Receipt>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(exec.submit(() -> {
                start.await();
                return pdaScanService.submit(tid, device, OP, cmd);
            }));
        }
        start.countDown();
        List<PdaScanService.Receipt> receipts = new ArrayList<>();
        for (Future<PdaScanService.Receipt> f : futures) {
            receipts.add(f.get(60, TimeUnit.SECONDS));
        }
        exec.shutdownNow();

        assertTrue(receipts.stream().allMatch(
                r -> r.result() == PdaScanService.Result.REJECTED), "并发同键全回原回执");
        assertEquals(1, receipts.stream().filter(r -> !r.duplicate()).count(),
                "并发同 clientActionId 只执行一次，其余 duplicate");
        Integer logs = jdbcTemplate.queryForObject(
                "select count(*) from wms_pda_scan_action where tenant_id = ? and client_action_id = ?",
                Integer.class, tid, clientActionId);
        assertEquals(1, logs, "动作日志只落一条");
    }
}
