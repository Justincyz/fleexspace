package com.fleexspace.app;

import com.fleexspace.common.error.BizException;
import com.fleexspace.platform.domain.WarningCondition;
import com.fleexspace.platform.domain.WarningConditionSpec;
import com.fleexspace.platform.domain.WarningMessage;
import com.fleexspace.platform.domain.WarningRule;
import com.fleexspace.platform.repo.WarningMessageRepository;
import com.fleexspace.platform.service.TenantService;
import com.fleexspace.platform.service.WarningEvaluationService;
import com.fleexspace.platform.service.WarningMessageService;
import com.fleexspace.platform.service.WarningPushService;
import com.fleexspace.platform.service.WarningRuleService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
* 预警评估与推送（服务级）：规则匹配 / 去重（未处理不重复、已处理可再生成）/ 停用不命中 /
* 阈值逐规则判定 / 落点强制；推送聚合（多条合一）/ 限流（同规则 60 秒）/ errcode 失败落痕。
* webhook 传输以桩替换，推送断言走 WarningPushService 同步入口（不依赖异步线程时序）。
*/
@Import(WarningWebhookStub.Config.class)
class WarningEvaluationTest extends AbstractIntegrationTest {

private static final AtomicInteger SEQ = new AtomicInteger();
private static final String WEBHOOK = "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=EVALKEY-9876543210";

@Autowired
TenantService tenantService;
@Autowired
WarningRuleService ruleService;
@Autowired
WarningEvaluationService evaluationService;
@Autowired
WarningMessageService messageService;
@Autowired
WarningPushService pushService;
@Autowired
WarningMessageRepository messageRepository;
@Autowired
com.fleexspace.platform.repo.WarningRuleRepository ruleRepository;
@Autowired
WarningWebhookStub.StubTransport stub;

@BeforeEach
void resetStub() {
stub.reset();
}

private long newTenant() {
int n = SEQ.incrementAndGet();
return tenantService.createTenant("T-WE-" + n, "预警评估租户" + n, "5PAE").getId();
}

private WarningRule noticeRule(long tid, WarningCondition condition) {
return ruleService.create(tid, new WarningRuleService.SaveCommand("提示规则-" + condition,
WarningRule.RemindType.SYSTEM_NOTICE, null,
List.of(new WarningConditionSpec(condition, null)), true), "test");
}

private WarningEvaluationService.Fact fact(WarningCondition condition, String docNo) {
return new WarningEvaluationService.Fact(condition, docNo, "INBOUND_ORDER", 501L, 601L,
WarningEvaluationService.JobTimestamps.empty());
}

private List<WarningMessage> messages(long tid) {
return messageService.list(tid, new WarningMessageService.MessageFilter(
null, null, null, null, null, null, null, null, null));
}

// ---------------------------------------------------------- 评估

@Test
void evaluate_matchCreatesBoundMessage_dedupeWhilePending_regenerateAfterHandled() {
long tid = newTenant();
noticeRule(tid, WarningCondition.INBOUND_DISCREPANCY);
assertEquals(1, evaluationService.evaluate(tid, fact(WarningCondition.INBOUND_DISCREPANCY, "EV-IN-1"), "test"));
WarningMessage m = messages(tid).get(0);
assertEquals("EV-IN-1", m.getDocNo());
assertEquals(501L, m.getWarehouseId());
assertEquals(601L, m.getCustomerId());
assertNotNull(m.getRuleId());
assertEquals(WarningMessage.Status.PENDING, m.getStatus());
assertEquals(WarningMessage.PushStatus.NOT_REQUIRED, m.getPushStatus());
// 未处理不重复生成
assertEquals(0, evaluationService.evaluate(tid, fact(WarningCondition.INBOUND_DISCREPANCY, "EV-IN-1"), "test"));
assertEquals(1, messages(tid).size());
// 已处理后同键再命中 → 重新生成（复发须再落点）
messageService.markHandled(tid, m.getId(), 9L, "handler-a");
assertEquals(1, evaluationService.evaluate(tid, fact(WarningCondition.INBOUND_DISCREPANCY, "EV-IN-1"), "test"));
assertEquals(2, messages(tid).size());
}

@Test
void evaluate_noRuleOrDisabledOrUnmatchedCreatesNothing() {
long tid = newTenant();
// 无规则
assertEquals(0, evaluationService.evaluate(tid, fact(WarningCondition.INBOUND_DAMAGE, "EV-IN-2"), "test"));
// 规则条件不匹配
noticeRule(tid, WarningCondition.INBOUND_DISCREPANCY);
assertEquals(0, evaluationService.evaluate(tid, fact(WarningCondition.INBOUND_DAMAGE, "EV-IN-2"), "test"));
// 规则停用后不命中
WarningRule rule = noticeRule(tid, WarningCondition.INBOUND_DAMAGE);
ruleService.setEnabled(tid, rule.getId(), false, "test");
assertEquals(0, evaluationService.evaluate(tid, fact(WarningCondition.INBOUND_DAMAGE, "EV-IN-2"), "test"));
assertEquals(0, messages(tid).size());
}

@Test
void evaluate_missingLandingPointIsRejected() {
long tid = newTenant();
noticeRule(tid, WarningCondition.INBOUND_DISCREPANCY);
WarningEvaluationService.Fact noCustomer = new WarningEvaluationService.Fact(
WarningCondition.INBOUND_DISCREPANCY, "EV-IN-3", "INBOUND_ORDER", 501L, null,
WarningEvaluationService.JobTimestamps.empty());
BizException ex = assertThrows(BizException.class,
() -> evaluationService.evaluate(tid, noCustomer, "test"));
assertTrue(ex.getMessage().contains("缺落点"));
}

@Test
void evaluate_wavePickingTimeout_nullCustomerLandsOnWaveDocAndWarehouse() {
// 总控裁定 2026-12-08：波次跨客户、无单一客户落点——该条件类型客户可空，
// 落点 = 波次单据 + 仓库。阈值已达（起算 25h ＞ 规则 24h）才命中。
long tid = newTenant();
ruleService.create(tid, new WarningRuleService.SaveCommand("波次拣货规则",
WarningRule.RemindType.SYSTEM_NOTICE, null,
List.of(new WarningConditionSpec(WarningCondition.WAVE_PICKING_TIMEOUT, 24)), true), "test");
Instant started = Instant.now().minus(25, ChronoUnit.HOURS);
WarningEvaluationService.Fact f = new WarningEvaluationService.Fact(
WarningCondition.WAVE_PICKING_TIMEOUT, "WAV00000001", "WAVE_ORDER", 501L, null,
new WarningEvaluationService.JobTimestamps(started, null, null, null, null, null, null),
started);
assertEquals(1, evaluationService.evaluate(tid, f, "test"));
WarningMessage m = messages(tid).get(0);
assertEquals("WAVE_PICKING_TIMEOUT", m.getWarningType());
assertEquals("WAV00000001", m.getDocNo());
assertEquals("WAVE_ORDER", m.getDocType());
assertEquals(501L, m.getWarehouseId());
assertNull(m.getCustomerId());
assertEquals(WarningMessage.Status.PENDING, m.getStatus());
}

@Test
void evaluate_nonWaveThresholdCondition_missingCustomerStillRejected() {
// 分流不得整体放宽：非波次的阈值型条件缺客户仍明示拒绝、不落消息。
long tid = newTenant();
ruleService.create(tid, new WarningRuleService.SaveCommand("上架超时规则",
WarningRule.RemindType.SYSTEM_NOTICE, null,
List.of(new WarningConditionSpec(WarningCondition.INBOUND_PUTAWAY_TIMEOUT, 24)), true), "test");
Instant started = Instant.now().minus(25, ChronoUnit.HOURS);
WarningEvaluationService.Fact f = new WarningEvaluationService.Fact(
WarningCondition.INBOUND_PUTAWAY_TIMEOUT, "EV-IN-5", "INBOUND_ORDER", 501L, null,
WarningEvaluationService.JobTimestamps.received(started), started);
BizException ex = assertThrows(BizException.class,
() -> evaluationService.evaluate(tid, f, "test"));
assertTrue(ex.getMessage().contains("缺落点"));
assertEquals(0, messages(tid).size());
}

@Test
void evaluate_thresholdFact_respectsEachRulesOwnThreshold() {
long tid = newTenant();
// 两条规则同条件不同阈值：24h 与 72h
ruleService.create(tid, new WarningRuleService.SaveCommand("24h规则",
WarningRule.RemindType.SYSTEM_NOTICE, null,
List.of(new WarningConditionSpec(WarningCondition.INBOUND_PUTAWAY_TIMEOUT, 24)), true), "test");
ruleService.create(tid, new WarningRuleService.SaveCommand("72h规则",
WarningRule.RemindType.SYSTEM_NOTICE, null,
List.of(new WarningConditionSpec(WarningCondition.INBOUND_PUTAWAY_TIMEOUT, 72)), true), "test");
Instant started = Instant.now().minus(25, ChronoUnit.HOURS);
WarningEvaluationService.Fact f = new WarningEvaluationService.Fact(
WarningCondition.INBOUND_PUTAWAY_TIMEOUT, "EV-IN-4", "INBOUND_ORDER", 501L, 601L,
WarningEvaluationService.JobTimestamps.received(started), started);
// 25 小时：只命中 24h 规则
assertEquals(1, evaluationService.evaluate(tid, f, "test"));
assertEquals(1, messages(tid).size());
}

// ---------------------------------------------------------- 推送

private WarningRule webhookRule(long tid) {
return ruleService.create(tid, new WarningRuleService.SaveCommand("群推送规则",
WarningRule.RemindType.WECOM_WEBHOOK, WEBHOOK,
List.of(new WarningConditionSpec(WarningCondition.ORDER_EXCEPTION_DROPSHIP, null)), true), "test");
}

private WarningMessage pendingPushMessage(long tid, Long ruleId, String docNo) {
WarningMessage m = new WarningMessage();
m.setTenantId(tid);
m.setRuleId(ruleId);
m.setWarningType(WarningCondition.ORDER_EXCEPTION_DROPSHIP.name());
m.setDocNo(docNo);
m.setDocType("OUTBOUND_ORDER");
m.setWarehouseId(501L);
m.setCustomerId(601L);
m.setSummary("单据 " + docNo + "（规则：群推送规则）");
m.setWarnedAt(Instant.now());
m.setStatus(WarningMessage.Status.PENDING);
m.setPushStatus(WarningMessage.PushStatus.PENDING);
return messageRepository.save(m);
}

@Test
void push_aggregatesPendingIntoOneCall_andRateLimitsWithinMinute() {
long tid = newTenant();
WarningRule rule = webhookRule(tid);
WarningMessage m1 = pendingPushMessage(tid, rule.getId(), "EV-OUT-1");
WarningMessage m2 = pendingPushMessage(tid, rule.getId(), "EV-OUT-2");
// 聚合：两条待推送合为一次调用
assertEquals(2, pushService.pushPendingForRule(tid, rule.getId()));
assertEquals(1, stub.calls.get());
assertTrue(stub.bodies.get(0).contains("EV-OUT-1"));
assertTrue(stub.bodies.get(0).contains("EV-OUT-2"));
assertEquals(WarningMessage.PushStatus.SENT,
messageRepository.findByTenantIdAndId(tid, m1.getId()).orElseThrow().getPushStatus());
assertEquals(WarningMessage.PushStatus.SENT,
messageRepository.findByTenantIdAndId(tid, m2.getId()).orElseThrow().getPushStatus());
// 限流：60 秒内新消息留 PENDING、本次不发
WarningMessage m3 = pendingPushMessage(tid, rule.getId(), "EV-OUT-3");
assertEquals(0, pushService.pushPendingForRule(tid, rule.getId()));
assertEquals(1, stub.calls.get());
assertEquals(WarningMessage.PushStatus.PENDING,
messageRepository.findByTenantIdAndId(tid, m3.getId()).orElseThrow().getPushStatus());
}

@Test
void push_errcodeFailure_marksFailedWithOriginalReason() {
long tid = newTenant();
WarningRule rule = webhookRule(tid);
WarningMessage m1 = pendingPushMessage(tid, rule.getId(), "EV-OUT-9");
stub.responseBody = "{\"errcode\":93000,\"errmsg\":\"invalid webhook url\"}";
assertEquals(0, pushService.pushPendingForRule(tid, rule.getId()));
WarningMessage after = messageRepository.findByTenantIdAndId(tid, m1.getId()).orElseThrow();
assertEquals(WarningMessage.PushStatus.FAILED, after.getPushStatus());
assertTrue(after.getPushError().contains("93000"));
assertTrue(after.getPushError().contains("invalid webhook url"));
// 传输层失败同样落 FAILED + 原因（不含地址）
WarningMessage m2 = pendingPushMessage(tid, rule.getId(), "EV-OUT-10");
stub.toThrow = new com.fleexspace.platform.service.WebhookTransportException("webhook 推送传输失败: timeout");
assertEquals(0, pushService.pushPendingForRule(tid, rule.getId()));
WarningMessage after2 = messageRepository.findByTenantIdAndId(tid, m2.getId()).orElseThrow();
assertEquals(WarningMessage.PushStatus.FAILED, after2.getPushStatus());
assertTrue(after2.getPushError().contains("timeout"));
}

@Test
void evaluate_webhookRule_marksMessagePendingPush() {
long tid = newTenant();
WarningRule rule = webhookRule(tid);
// 预置 lastPushAt 为当下：异步推送被限流门控，消息稳定停在 PENDING（断言不依赖线程时序）
WarningRule entity = ruleRepository.findByTenantIdAndId(tid, rule.getId()).orElseThrow();
entity.setLastPushAt(Instant.now());
ruleRepository.save(entity);
assertEquals(1, evaluationService.evaluate(tid, new WarningEvaluationService.Fact(
WarningCondition.ORDER_EXCEPTION_DROPSHIP, "EV-OUT-11", "OUTBOUND_ORDER", 501L, 601L,
WarningEvaluationService.JobTimestamps.empty()), "test"));
WarningMessage m = messages(tid).get(0);
assertEquals(WarningMessage.PushStatus.PENDING, m.getPushStatus());
}
}
