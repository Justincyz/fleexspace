package com.fleexspace.app;

import com.fleexspace.api.wms.pda.PdaScanService;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.domain.PutawayOrder;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.inbound.repo.PutawayOrderRepository;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.platform.domain.WarningCondition;
import com.fleexspace.platform.domain.WarningConditionSpec;
import com.fleexspace.platform.domain.WarningMessage;
import com.fleexspace.platform.domain.WarningRule;
import com.fleexspace.platform.repo.WarningMessageRepository;
import com.fleexspace.platform.repo.WarningRuleRepository;
import com.fleexspace.platform.service.TenantService;
import com.fleexspace.platform.service.WarningPushService;
import com.fleexspace.platform.service.WarningRuleService;
import com.fleexspace.platform.service.WecomWebhookTransport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 深挖五十八轮（§176 登记接续两项）：① 预警推送 SENDING claim——§176 条件回写
 * 只防陈旧覆盖不防多实例双发（JVM 内 ruleLocks 不跨实例），两实例并发冲刷同一
 * 规则会把同一聚合发两遍；认领须落库（SENDING + push_claimed_at 租约），
 * 崩溃留下的陈旧 SENDING 须可回收重发不永久卡死。② PDA 任务分页下推——
 * nextTasks 三类全量加载内存排序（§176 登记），积压大时每扫一次拉全表；
 * 改仓储层按创建时间升序限量取数（每类 cap 条足够全局最老 cap），
 * 最老优先口径不变。TDD 先红后绿。
 */
class DeepSweep58Test extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String WEBHOOK =
            "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=D58KEY-1234567890";

    @Autowired TenantService tenantService;
    @Autowired WarningRuleService ruleService;
    @Autowired WarningMessageRepository messageRepository;
    @Autowired WarningRuleRepository ruleRepository;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired InboundOrderRepository inboundOrderRepository;
    @Autowired PutawayOrderRepository putawayOrderRepository;
    @Autowired PdaScanService pdaScanService;
    @Autowired JdbcTemplate jdbc;

    private WarningMessage pendingMessage(long tid, long ruleId, String docNo) {
        WarningMessage m = new WarningMessage();
        m.setTenantId(tid);
        m.setRuleId(ruleId);
        m.setWarningType(WarningCondition.ORDER_EXCEPTION_DROPSHIP.name());
        m.setDocNo(docNo);
        m.setDocType("OUTBOUND_ORDER");
        m.setWarehouseId(501L);
        m.setCustomerId(601L);
        m.setSummary("单据 " + docNo + " 预警");
        m.setWarnedAt(Instant.now());
        m.setStatus(WarningMessage.Status.PENDING);
        m.setPushStatus(WarningMessage.PushStatus.PENDING);
        return messageRepository.save(m);
    }

    private WarningRule webhookRule(long tid, String name) {
        return ruleService.create(tid, new WarningRuleService.SaveCommand(name,
                WarningRule.RemindType.WECOM_WEBHOOK, WEBHOOK,
                List.of(new WarningConditionSpec(WarningCondition.ORDER_EXCEPTION_DROPSHIP, null)),
                true), "test");
    }

    /** 独立实例（自有 ruleLocks，模拟多实例部署）：共享仓储与传输计数。 */
    private WarningPushService newInstance(WecomWebhookTransport transport) {
        ObjectProvider<TaskExecutor> provider = new ObjectProvider<>() {
            @Override public TaskExecutor getObject() { return new SyncTaskExecutor(); }
            @Override public TaskExecutor getObject(Object... args) { return new SyncTaskExecutor(); }
            @Override public TaskExecutor getIfAvailable() { return new SyncTaskExecutor(); }
            @Override public TaskExecutor getIfUnique() { return new SyncTaskExecutor(); }
        };
        return new WarningPushService(ruleRepository, messageRepository, transport, provider);
    }

    @Test
    void twoInstances_concurrentFlush_sendsAggregateOnce() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D58-" + n, "深挖五十八租户" + n, "5PAE").getId();
        WarningRule rule = webhookRule(tid, "双实例规则");
        WarningMessage m = pendingMessage(tid, rule.getId(), "D58-OUT-" + n);

        AtomicInteger posts = new AtomicInteger();
        WecomWebhookTransport slowTransport = (url, body) -> {
            posts.incrementAndGet();
            try {
                Thread.sleep(400);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "{\"errcode\":0,\"errmsg\":\"ok\"}";
        };
        WarningPushService instanceA = newInstance(slowTransport);
        WarningPushService instanceB = newInstance(slowTransport);

        var pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Integer> flushA = () -> instanceA.pushPendingForRule(tid, rule.getId());
            Callable<Integer> flushB = () -> instanceB.pushPendingForRule(tid, rule.getId());
            Future<Integer> fa = pool.submit(flushA);
            Future<Integer> fb = pool.submit(flushB);
            int sentTotal = fa.get() + fb.get();
            assertEquals(1, posts.get(), "两实例并发冲刷同一聚合只能发一次");
            assertEquals(1, sentTotal, "成功带出计数合计只能为一");
        } finally {
            pool.shutdownNow();
        }
        WarningMessage after = messageRepository.findByTenantIdAndId(tid, m.getId()).orElseThrow();
        assertEquals(WarningMessage.PushStatus.SENT, after.getPushStatus());
    }

    @Test
    void staleSendingClaim_reclaimedAndResent_freshClaimNotStolen() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D58S-" + n, "深挖五十八陈旧租户" + n, "5PAE").getId();
        WarningRule rule = webhookRule(tid, "陈旧认领规则");
        WarningMessage stale = pendingMessage(tid, rule.getId(), "D58S-OUT-" + n);
        WarningMessage fresh = pendingMessage(tid, rule.getId(), "D58S-FRESH-" + n);
        // 崩溃实例留下的陈旧 SENDING（认领于一小时前）与另一实例刚认领的 SENDING
        jdbc.update("update platform_warning_message set push_status = 'SENDING', "
                        + "push_claimed_at = ? where id = ?",
                Timestamp.from(Instant.now().minus(1, ChronoUnit.HOURS)), stale.getId());
        jdbc.update("update platform_warning_message set push_status = 'SENDING', "
                        + "push_claimed_at = ? where id = ?",
                Timestamp.from(Instant.now()), fresh.getId());

        AtomicInteger posts = new AtomicInteger();
        WarningPushService instance = newInstance((url, body) -> {
            posts.incrementAndGet();
            return "{\"errcode\":0,\"errmsg\":\"ok\"}";
        });
        assertEquals(1, instance.flushPending(tid), "陈旧 SENDING 应被回收带出");
        assertEquals(1, posts.get());
        assertEquals(WarningMessage.PushStatus.SENT,
                messageRepository.findByTenantIdAndId(tid, stale.getId()).orElseThrow().getPushStatus(),
                "陈旧认领回收重发后落 SENT");
        assertEquals(WarningMessage.PushStatus.SENDING,
                messageRepository.findByTenantIdAndId(tid, fresh.getId()).orElseThrow().getPushStatus(),
                "未过期认领不得被抢");
    }

    @Test
    void nextTasks_oldestPutawayFirst_underBacklog() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D58P-" + n, "深挖五十八PDA租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("D58WH-" + n);
        w.setName("D58WH-" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);

        // 最老任务是待上架单（两天前，入库单已收货），其后五张较新的待收货单
        InboundOrder received = new InboundOrder();
        received.setTenantId(tid);
        received.setDocNo("D58IN-RCV-" + n);
        received.setCustomerId(601L);
        received.setWarehouseId(w.getId());
        received.setArrivalType(InboundOrder.ArrivalType.EXPRESS_PARCEL);
        received.setStatus(InboundOrder.Status.RECEIVED);
        received = inboundOrderRepository.save(received);
        PutawayOrder putaway = new PutawayOrder();
        putaway.setTenantId(tid);
        putaway.setDocNo("D58PUT-" + n);
        putaway.setInboundOrderId(received.getId());
        putaway.setStatus(PutawayOrder.Status.PENDING);
        putaway = putawayOrderRepository.save(putaway);
        jdbc.update("update in_putaway_order set created_at = ? where id = ?",
                Timestamp.from(Instant.now().minus(2, ChronoUnit.DAYS)), putaway.getId());
        for (int i = 0; i < 5; i++) {
            InboundOrder o = new InboundOrder();
            o.setTenantId(tid);
            o.setDocNo("D58IN-" + n + "-" + i);
            o.setCustomerId(601L);
            o.setWarehouseId(w.getId());
            o.setArrivalType(InboundOrder.ArrivalType.EXPRESS_PARCEL);
            o.setStatus(InboundOrder.Status.SUBMITTED);
            o = inboundOrderRepository.save(o);
            jdbc.update("update in_inbound_order set created_at = ? where id = ?",
                    Timestamp.from(Instant.now().minus(5L - i, ChronoUnit.HOURS)), o.getId());
        }

        List<PdaScanService.TaskItem> tasks = pdaScanService.nextTasks(tid, w.getId(), 2);
        assertEquals(2, tasks.size());
        assertEquals("PUTAWAY", tasks.get(0).taskType(), "最老上架任务应先入列");
        assertEquals(putaway.getDocNo(), tasks.get(0).docNo());
        assertEquals("D58IN-" + n + "-0", tasks.get(1).docNo(), "其次为最老的待收货单");
    }
}
