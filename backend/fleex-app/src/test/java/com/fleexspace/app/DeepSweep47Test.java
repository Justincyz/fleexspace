package com.fleexspace.app;

import com.fleexspace.inbound.domain.DefectiveDisposal;
import com.fleexspace.inbound.repo.DefectiveDisposalRepository;
import com.fleexspace.inbound.service.DefectiveDisposalService;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.repo.LocationRepository;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.repo.ZoneRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.domain.WarningCondition;
import com.fleexspace.platform.domain.WarningConditionSpec;
import com.fleexspace.platform.domain.WarningMessage;
import com.fleexspace.platform.domain.WarningRule;
import com.fleexspace.platform.repo.WarningMessageRepository;
import com.fleexspace.platform.service.TenantService;
import com.fleexspace.platform.service.WarningPushService;
import com.fleexspace.platform.service.WarningRuleService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖四十七轮（§149 登记销项两项）：① 次品弃置双申请——requestDisposal
 * 先查后插无锁，并发同行申请可双落 PENDING_APPROVAL（审批执行两次出仓/双费用单风险）；
 * ② 预警聚合截断标 SENT——聚合内容超 4096 字节截断后，被截掉的消息未实际送达
 * 却全标 SENT（假成功）。TDD 先红后绿。
 */
@Import(WarningWebhookStub.Config.class)
class DeepSweep47Test extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "d47-op";
    private static final String WEBHOOK = "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=D47KEY-1234567890";

    @Autowired TenantService tenantService;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired ZoneRepository zoneRepository;
    @Autowired LocationRepository locationRepository;
    @Autowired CustomerService customerService;
    @Autowired ProductRepository productRepository;
    @Autowired InventoryService inventoryService;
    @Autowired DefectiveDisposalService disposalService;
    @Autowired DefectiveDisposalRepository disposalRepository;
    @Autowired WarningRuleService ruleService;
    @Autowired WarningPushService pushService;
    @Autowired WarningMessageRepository messageRepository;
    @Autowired WarningWebhookStub.StubTransport stub;

    @BeforeEach
    void resetStub() {
        stub.reset();
    }

    @Test
    void concurrentDisposalRequests_sameRow_onlyOnePending() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D47-" + n, "深挖四十七租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("D47WH-" + n);
        w.setName("D47WH-" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);
        Zone dz = new Zone();
        dz.setTenantId(tid);
        dz.setWarehouseId(w.getId());
        dz.setCode("D47ZC-" + n);
        dz.setType(Zone.ZoneType.DEFECTIVE);
        dz.setEnabled(true);
        dz = zoneRepository.save(dz);
        Location dl = new Location();
        dl.setTenantId(tid);
        dl.setZoneId(dz.getId());
        dl.setCode("D47KW01");
        dl.setEnabled(true);
        dl.setSystemVirtual(false);
        dl = locationRepository.save(dl);
        String account = "d47cust" + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "弃置客户" + n, "D47 Co." + n, "US", account, "D47!23456789",
                account + "@example.com", "18900000047", true,
                Set.of(w.getId()), account + "@example.com", "18900000047"), OP);
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, OP);
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(c.getId());
        p.setSku("D47-SKU-" + n);
        p.setBarcode("BC-D47-" + n);
        p.setName("弃置产品" + n);
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        p = productRepository.save(p);
        Inventory row = inventoryService.putaway(tid, new InventoryService.PutawayCommand(
                c.getId(), w.getId(), p.getId(), dl.getId(),
                LocalDate.now(ZoneId.of("America/Los_Angeles")), null,
                Inventory.Quality.DEFECTIVE, 10, "TEST", "PA-D47-" + n), OP);

        var pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Long>> tasks = java.util.stream.IntStream.range(0, 8)
                    .<Callable<Long>>mapToObj(i -> () -> disposalService.requestDisposal(
                            tid, row.getId(), 5, "弃置场", null, true, OP).getId())
                    .toList();
            List<Future<Long>> futures = pool.invokeAll(tasks);
            Set<Long> ids = new java.util.HashSet<>();
            for (Future<Long> f : futures) {
                ids.add(f.get());
            }
            assertEquals(1, ids.size(), "并发同行弃置申请应回同一既有申请");
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, disposalRepository.findByTenantIdAndInventoryIdAndStatus(
                tid, row.getId(), DefectiveDisposal.Status.PENDING_APPROVAL).size());
    }

    @Test
    void warningAggregationOverflow_overflowStaysPendingNotSent() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D47W-" + n, "深挖四十七预警租户" + n, "5PAE").getId();
        WarningRule rule = ruleService.create(tid, new WarningRuleService.SaveCommand("群推送规则",
                WarningRule.RemindType.WECOM_WEBHOOK, WEBHOOK,
                List.of(new WarningConditionSpec(WarningCondition.ORDER_EXCEPTION_DROPSHIP, null)), true), "test");
        // 30 条 × 约 300 字节摘要，聚合远超 4096 字节上限
        for (int i = 0; i < 30; i++) {
            WarningMessage m = new WarningMessage();
            m.setTenantId(tid);
            m.setRuleId(rule.getId());
            m.setWarningType(WarningCondition.ORDER_EXCEPTION_DROPSHIP.name());
            m.setDocNo("D47-OUT-" + i);
            m.setDocType("OUTBOUND_ORDER");
            m.setWarehouseId(501L);
            m.setCustomerId(601L);
            m.setSummary("单据 D47-OUT-" + i + " " + "详".repeat(90));
            m.setWarnedAt(Instant.now().plusSeconds(i));
            m.setStatus(WarningMessage.Status.PENDING);
            m.setPushStatus(WarningMessage.PushStatus.PENDING);
            messageRepository.save(m);
        }
        int sent = pushService.pushPendingForRule(tid, rule.getId());
        assertTrue(sent > 0 && sent < 30, "单次推送只应带出装得下的消息，实际 " + sent);
        long sentRows = messageRepository.findByTenantIdAndRuleIdAndPushStatusOrderByWarnedAtAsc(
                tid, rule.getId(), WarningMessage.PushStatus.SENT).size();
        long pendingRows = messageRepository.findByTenantIdAndRuleIdAndPushStatusOrderByWarnedAtAsc(
                tid, rule.getId(), WarningMessage.PushStatus.PENDING).size();
        assertEquals(sent, sentRows);
        assertEquals(30 - sent, pendingRows, "被截断未送达的消息应留 PENDING 待下轮冲刷，不得标 SENT");
        assertTrue(stub.bodies.get(0).getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 4096 + 200);
    }
}
