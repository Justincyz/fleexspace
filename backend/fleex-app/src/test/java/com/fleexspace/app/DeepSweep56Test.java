package com.fleexspace.app;

import com.fleexspace.api.wms.pda.PdaScanService;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.outbound.domain.WaveOrder;
import com.fleexspace.outbound.repo.WaveOrderRepository;
import com.fleexspace.platform.domain.WarningCondition;
import com.fleexspace.platform.domain.WarningConditionSpec;
import com.fleexspace.platform.domain.WarningMessage;
import com.fleexspace.platform.domain.WarningRule;
import com.fleexspace.platform.repo.WarningMessageRepository;
import com.fleexspace.platform.repo.WarningRuleRepository;
import com.fleexspace.platform.service.TenantService;
import com.fleexspace.platform.service.WarningMessageService;
import com.fleexspace.platform.service.WarningPushService;
import com.fleexspace.platform.service.WarningRuleService;
import com.fleexspace.platform.service.WecomWebhookTransport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 深挖五十六轮（§149 登记销项两项）：① 预警推送陈旧回写——pushPendingForRule
 * 发送前读入规则/消息快照、HTTP 发送后整实体 save 回写，发送窗口内运营标记
 * 已处理、规则改名/停用会被陈旧快照覆盖复活；② PDA 任务饿死——nextTasks
 * 按收货→上架→拣货类型拼接后截断，收货积压达 cap 时拣货任务永不入列。
 * 延时规则直通/到期复检经核查已由 §150/§151/§152 销项，不重做。TDD 先红后绿。
 */
@Import(DeepSweep56Test.HookTransportConfig.class)
class DeepSweep56Test extends AbstractIntegrationTest {

    /** 发送中途钩子传输桩：模拟 HTTP 窗口内的并发运营动作。 */
    static class HookTransport implements WecomWebhookTransport {
        volatile Runnable hook;
        volatile String responseBody = "{\"errcode\":0,\"errmsg\":\"ok\"}";

        @Override
        public String post(String webhookUrl, String jsonBody) {
            Runnable h = hook;
            if (h != null) {
                h.run();
            }
            return responseBody;
        }
    }

    @TestConfiguration
    static class HookTransportConfig {
        @Bean
        @Primary
        HookTransport hookTransport() {
            return new HookTransport();
        }
    }

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String WEBHOOK =
            "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=D56KEY-1234567890";

    @Autowired TenantService tenantService;
    @Autowired WarningRuleService ruleService;
    @Autowired WarningPushService pushService;
    @Autowired WarningMessageService messageService;
    @Autowired WarningMessageRepository messageRepository;
    @Autowired WarningRuleRepository ruleRepository;
    @Autowired HookTransport transport;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired InboundOrderRepository inboundOrderRepository;
    @Autowired WaveOrderRepository waveOrderRepository;
    @Autowired PdaScanService pdaScanService;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void resetTransport() {
        transport.hook = null;
        transport.responseBody = "{\"errcode\":0,\"errmsg\":\"ok\"}";
    }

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

    @Test
    void pushSuccess_staleSnapshotDoesNotOverwriteHandledOrRuleEdit() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D56-" + n, "深挖五十六租户" + n, "5PAE").getId();
        WarningRule rule = webhookRule(tid, "原规则名");
        WarningMessage m = pendingMessage(tid, rule.getId(), "D56-OUT-" + n);
        // HTTP 发送窗口内：运营标记已处理 + 规则改名并停用
        transport.hook = () -> {
            messageService.markHandled(tid, m.getId(), 9001L, "运营甲");
            WarningRule fresh = ruleRepository.findByTenantIdAndId(tid, rule.getId()).orElseThrow();
            fresh.setName("改名后规则");
            fresh.setEnabled(false);
            ruleRepository.save(fresh);
        };

        assertEquals(1, pushService.pushPendingForRule(tid, rule.getId()));

        WarningMessage after = messageRepository.findByTenantIdAndId(tid, m.getId()).orElseThrow();
        assertEquals(WarningMessage.PushStatus.SENT, after.getPushStatus());
        assertEquals(WarningMessage.Status.HANDLED, after.getStatus(),
                "发送窗口内的已处理标记不得被陈旧快照覆盖回 PENDING");
        assertEquals("运营甲", after.getHandlerName());
        assertNotNull(after.getHandledAt());
        WarningRule ruleAfter = ruleRepository.findByTenantIdAndId(tid, rule.getId()).orElseThrow();
        assertEquals("改名后规则", ruleAfter.getName(), "规则改名不得被陈旧快照覆盖");
        assertEquals(false, ruleAfter.isEnabled(), "规则停用不得被陈旧快照复活");
        assertNotNull(ruleAfter.getLastPushAt(), "lastPushAt 仍须落痕");
    }

    @Test
    void pushFailure_staleSnapshotDoesNotOverwriteHandled() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D56F-" + n, "深挖五十六失败租户" + n, "5PAE").getId();
        WarningRule rule = webhookRule(tid, "失败规则");
        WarningMessage m = pendingMessage(tid, rule.getId(), "D56F-OUT-" + n);
        transport.responseBody = "{\"errcode\":93000,\"errmsg\":\"invalid webhook url\"}";
        transport.hook = () -> messageService.markHandled(tid, m.getId(), 9002L, "运营乙");

        assertEquals(0, pushService.pushPendingForRule(tid, rule.getId()));

        WarningMessage after = messageRepository.findByTenantIdAndId(tid, m.getId()).orElseThrow();
        assertEquals(WarningMessage.PushStatus.FAILED, after.getPushStatus());
        assertEquals(WarningMessage.Status.HANDLED, after.getStatus(),
                "失败回写同样不得覆盖已处理标记");
        assertEquals("运营乙", after.getHandlerName());
    }

    @Test
    void nextTasks_oldestFirst_pickingNotStarvedByReceivingBacklog() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D56P-" + n, "深挖五十六PDA租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("D56WH-" + n);
        w.setName("D56WH-" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);

        // 最老的任务是待拣波次（两天前），其后三张较新的待收货单
        WaveOrder wave = new WaveOrder();
        wave.setTenantId(tid);
        wave.setDocNo("D56WAV-" + n);
        wave.setWarehouseId(w.getId());
        wave.setType(WaveOrder.Type.MANUAL);
        wave.setStatus(WaveOrder.Status.OPEN);
        wave = waveOrderRepository.save(wave);
        jdbc.update("update out_wave_order set created_at = ? where id = ?",
                Timestamp.from(Instant.now().minus(2, ChronoUnit.DAYS)), wave.getId());
        for (int i = 0; i < 3; i++) {
            InboundOrder o = new InboundOrder();
            o.setTenantId(tid);
            o.setDocNo("D56IN-" + n + "-" + i);
            o.setCustomerId(601L);
            o.setWarehouseId(w.getId());
            o.setArrivalType(InboundOrder.ArrivalType.EXPRESS_PARCEL);
            o.setStatus(InboundOrder.Status.SUBMITTED);
            o = inboundOrderRepository.save(o);
            jdbc.update("update in_inbound_order set created_at = ? where id = ?",
                    Timestamp.from(Instant.now().minus(3L - i, ChronoUnit.HOURS)), o.getId());
        }

        List<PdaScanService.TaskItem> tasks = pdaScanService.nextTasks(tid, w.getId(), 2);
        assertEquals(2, tasks.size());
        assertEquals("PICKING", tasks.get(0).taskType(),
                "最老任务应先入列，收货积压不得饿死拣货");
        assertEquals(wave.getDocNo(), tasks.get(0).docNo());
        assertEquals("D56IN-" + n + "-0", tasks.get(1).docNo(), "其次为最老的待收货单");
    }
}
