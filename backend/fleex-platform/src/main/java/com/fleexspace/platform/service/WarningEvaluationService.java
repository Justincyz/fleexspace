package com.fleexspace.platform.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.domain.WarningCondition;
import com.fleexspace.platform.domain.WarningConditionSpec;
import com.fleexspace.platform.domain.WarningMessage;
import com.fleexspace.platform.domain.WarningRule;
import com.fleexspace.platform.repo.WarningMessageRepository;
import com.fleexspace.platform.repo.WarningRuleRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
* 预警即时评估（P0009 两段式模型的命中判定）：业务事件点把「事实」交给本服务，
* 本服务按启用规则的条件集匹配、去重、落消息，并为群推送规则登记异步推送。
* 与调用方同事务：消息与业务事件原子落库；推送提交挂 afterCommit（见 WarningPushService）。
*
* <p><b>暂行口径（总控裁定，P0009 §四开放项，待领星实测证据修订）</b>：
* <ul>
* <li>去重键 = 规则 × 单据 × 条件类型：同键存在<b>未处理</b>消息时不重复生成；
* 已处理后同键再命中可重新生成（条件持续/复发须再落点）。</li>
* <li>超时起算点 = 对应作业节点的最近状态时间（扫描侧以单据 updatedAt 给出
* Fact.nodeStartedAt）；评估逐规则按各自阈值校验，未达阈值的规则不命中。</li>
* <li>落点强制：事实必须带单据号 + 仓库 + 客户，缺一不落消息并明示抛错
* （由接入方保证；无客户落点的现场异常不走预警，见 ExceptionParcel 接入注记）。
* <b>唯一例外（总控裁定 2026-12-08）</b>：波次单拣货超时（WAVE_PICKING_TIMEOUT）
* 的波次跨多客户、无单一客户落点——该条件类型允许 customerId 为空，落点以
* 波次单据 + 仓库 + WMS 波次作业面满足；其余条件类型的客户必填口径不变，
* 校验按条件类型分流、不得整体放宽。</li>
* </ul>
*/
@Service
public class WarningEvaluationService {

@jakarta.persistence.PersistenceContext
private jakarta.persistence.EntityManager entityManager;

private final WarningRuleRepository ruleRepository;
private final WarningMessageRepository messageRepository;
private final WarningPushService pushService;

public WarningEvaluationService(WarningRuleRepository ruleRepository,
WarningMessageRepository messageRepository,
WarningPushService pushService) {
this.ruleRepository = ruleRepository;
this.messageRepository = messageRepository;
this.pushService = pushService;
}

/** 单据作业时间戳组（批次X §六消息列）：接入方按单据可得者填，无来源留 null。 */
public record JobTimestamps(Instant waveAt, Instant pickedAt, Instant outboundAt, Instant onlineAt,
Instant deliveredAt, Instant receivedAt, Instant countedAt) {

public static JobTimestamps empty() {
return new JobTimestamps(null, null, null, null, null, null, null);
}

public static JobTimestamps received(Instant receivedAt) {
return new JobTimestamps(null, null, null, null, null, receivedAt, null);
}
}

/**
* 一条待评估事实：条件 + 单据落点（docNo/docType/仓库/客户）+ 作业时间戳组。
* docType 取值口径：INBOUND_ORDER / OUTBOUND_ORDER / EXCEPTION_PARCEL / TRANSSHIPMENT_ORDER 等单据类型名。
* nodeStartedAt 仅超时类事实携带（起算点暂行口径见类注释）；事件类事实为 null。
*/
public record Fact(WarningCondition condition, String docNo, String docType,
Long warehouseId, Long customerId, JobTimestamps timestamps, Instant nodeStartedAt) {

public Fact(WarningCondition condition, String docNo, String docType,
Long warehouseId, Long customerId, JobTimestamps timestamps) {
this(condition, docNo, docType, warehouseId, customerId, timestamps, null);
}
}

/**
* 评估一条事实，返回新生成的消息数。逐条匹配启用规则：规则含该条件（且阈值型
* 条件已达该规则阈值）才命中；命中且同键无未处理消息才落库。
* 群推送规则命中后登记异步推送（不阻塞调用方）。
*/
@Transactional
public int evaluate(Long tenantId, Fact fact, String operator) {
// 落点校验按条件类型分流：客户必填是通则，波次单拣货超时是唯一例外（类注释裁定）。
boolean customerRequired = fact == null
|| fact.condition() != WarningCondition.WAVE_PICKING_TIMEOUT;
// 深挖三十七轮：工单 SLA 超时落点为工单单据 + 客户，工单可不绑仓，仓库可空
// （仅此条件类型；其余条件仓库必填不变）。
boolean warehouseRequired = fact == null
|| fact.condition() != WarningCondition.WORK_TICKET_SLA_TIMEOUT;
if (fact == null || fact.condition() == null
|| fact.docNo() == null || fact.docNo().isBlank()
|| (warehouseRequired && fact.warehouseId() == null)
|| (customerRequired && fact.customerId() == null)) {
throw new BizException(ErrorCode.VALIDATION_FAILED,
"预警事实缺落点（条件/单据号必填，仓库除工单SLA超时外必填，客户除波次单拣货超时外必填），不落消息");
}
List<WarningRule> rules = ruleRepository.findByTenantIdAndEnabledTrueOrderByIdAsc(tenantId);
if (rules.isEmpty()) {
return 0;
}
Instant now = Instant.now();
int created = 0;
Set<Long> pushRuleIds = new LinkedHashSet<>();
for (WarningRule rule: rules) {
List<WarningConditionSpec> conditions = WarningConditionsCodec.decode(rule.getConditionsJson());
boolean hit = conditions.stream().anyMatch(c -> c.code() == fact.condition()
&& thresholdSatisfied(c, fact, now));
if (!hit) {
continue;
}
// 深挖五十轮（§149 预警去重销项）：去重先查后插无锁，并发同事实评估
// 双双判无重复各落一条 PENDING，去重被竞态打破、群推送重复刷屏。
// advisory 事务锁按租户+规则+单据+条件串行化复查（同公告确认手法），
// 输家等赢家提交后命中既有未处理消息跳过。
entityManager.createNativeQuery("select pg_advisory_xact_lock(hashtextextended(:k, 0))")
.setParameter("k", "warn-dedup:" + tenantId + ":" + rule.getId() + ":"
+ fact.docNo() + ":" + fact.condition().name())
.getSingleResult();
boolean duplicate = messageRepository.existsByTenantIdAndRuleIdAndDocNoAndWarningTypeAndStatus(
tenantId, rule.getId(), fact.docNo(), fact.condition().name(), WarningMessage.Status.PENDING);
if (duplicate) {
continue;
}
WarningMessage m = new WarningMessage();
m.setTenantId(tenantId);
m.setRuleId(rule.getId());
m.setWarningType(fact.condition().name());
m.setDocNo(fact.docNo());
m.setDocType(fact.docType());
m.setWarehouseId(fact.warehouseId());
m.setCustomerId(fact.customerId());
m.setSummary("单据 " + fact.docNo()
+ "（规则：" + rule.getName() + "）");
m.setWarnedAt(now);
m.setStatus(WarningMessage.Status.PENDING);
JobTimestamps ts = fact.timestamps() == null? JobTimestamps.empty(): fact.timestamps();
m.setWaveAt(ts.waveAt());
m.setPickedAt(ts.pickedAt());
m.setOutboundAt(ts.outboundAt());
m.setOnlineAt(ts.onlineAt());
m.setDeliveredAt(ts.deliveredAt());
m.setReceivedAt(ts.receivedAt());
m.setCountedAt(ts.countedAt());
boolean webhook = rule.getRemindType() == WarningRule.RemindType.WECOM_WEBHOOK;
m.setPushStatus(webhook? WarningMessage.PushStatus.PENDING: WarningMessage.PushStatus.NOT_REQUIRED);
m.setCreatedBy(operator);
m.setUpdatedBy(operator);
messageRepository.save(m);
created++;
if (webhook) {
pushRuleIds.add(rule.getId());
}
}
for (Long ruleId: pushRuleIds) {
pushService.schedulePush(tenantId, ruleId);
}
return created;
}

/** 阈值校验：事件型条件恒通过；阈值型条件须事实带起算点且已达该规则自己的阈值。 */
private boolean thresholdSatisfied(WarningConditionSpec spec, Fact fact, Instant now) {
if (!spec.code().isThresholdRequired()) {
return true;
}
if (fact.nodeStartedAt() == null || spec.thresholdHours() == null) {
return false;
}
return!fact.nodeStartedAt().plusSeconds(spec.thresholdHours() * 3600L).isAfter(now);
}
}
