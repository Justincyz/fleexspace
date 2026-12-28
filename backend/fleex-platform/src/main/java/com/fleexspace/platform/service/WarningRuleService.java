package com.fleexspace.platform.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.common.security.OutboundUrlGuard;
import com.fleexspace.platform.domain.WarningCondition;
import com.fleexspace.platform.domain.WarningConditionSpec;
import com.fleexspace.platform.domain.WarningMessage;
import com.fleexspace.platform.domain.WarningRule;
import com.fleexspace.platform.repo.WarningMessageRepository;
import com.fleexspace.platform.repo.WarningRuleRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
* 预警规则管理（P0009 §一.2）：CRUD + 启停 + 测试推送。
*
* <p>保存校验口径（全部明示回 VALIDATION_FAILED，不静默归一）：
* 名称必填；条件集非空且代码不重复；阈值型条件必须配＞0 的小时阈值、事件型条件
* 不得带阈值；WECOM_WEBHOOK 必须有 webhook 地址（无地址的群推送规则永不命中推送、
* 属哑配置，不许落库）；SYSTEM_NOTICE 的提醒对象恒清空。
*
* <p>更新时提醒对象的密钥口径：明文永不回显，故更新入参以「是否提供」区分——
* 未提供（null）= 保留原值；提供空串 = 清空（WEBHOOK 渠道随即因必填校验被拦）；
* 提供非空 = 换新值。切换到 SYSTEM_NOTICE 时对象自动清空；从 SYSTEM_NOTICE 切到
* WECOM_WEBHOOK 必须同时提供地址。
*/
@Service
public class WarningRuleService {

private final WarningRuleRepository ruleRepository;
private final WarningMessageRepository messageRepository;
private final WarningPushService pushService;
private final AuditService auditService;

public WarningRuleService(WarningRuleRepository ruleRepository,
WarningMessageRepository messageRepository,
WarningPushService pushService,
AuditService auditService) {
this.ruleRepository = ruleRepository;
this.messageRepository = messageRepository;
this.pushService = pushService;
this.auditService = auditService;
}

/** 深挖八轮审计完整性：预警规则为配置变更（classify 已预留 WARNING_RULE 分类），统一留痕；detail 不落 webhook 目标原文。 */
private WarningRule saveWithAudit(Long tenantId, WarningRule rule, String operator, String action) {
WarningRule saved = ruleRepository.save(rule);
auditService.record(tenantId, "EMPLOYEE", operator, action,
"WarningRule", String.valueOf(saved.getId()),
"name=" + saved.getName() + " remindType=" + saved.getRemindType()
+ " remindTargetPresent=" + (saved.getRemindTarget() != null && !saved.getRemindTarget().isBlank())
+ " enabled=" + saved.isEnabled());
return saved;
}

/** 规则保存入参：remindTarget == null 表示未提供（更新时保留原值；新建时视为未填）。 */
public record SaveCommand(String name, WarningRule.RemindType remindType, String remindTarget,
List<WarningConditionSpec> conditions, Boolean enabled) {
}

/** 测试推送结果：渠道 + 成败 + errcode 原文（WEBHOOK 时）/ 入队消息 id（SYSTEM_NOTICE 时）。 */
public record TestPushOutcome(String remindType, boolean success, Integer errcode, String message,
Long warningMessageId) {
}

@Transactional
public WarningRule create(Long tenantId, SaveCommand cmd, String operator) {
Validated validated = validate(cmd.name(), cmd.remindType(), cmd.remindTarget(), cmd.conditions());
WarningRule rule = new WarningRule();
rule.setTenantId(tenantId);
rule.setName(validated.name());
rule.setRemindType(validated.remindType());
rule.setRemindTarget(validated.remindTarget());
rule.setConditionsJson(WarningConditionsCodec.encode(validated.conditions()));
rule.setEnabled(cmd.enabled() == null || cmd.enabled());
rule.setCreatedBy(operator);
rule.setUpdatedBy(operator);
return saveWithAudit(tenantId, rule, operator, "WARNING_RULE_CREATED");
}

@Transactional
public WarningRule update(Long tenantId, Long ruleId, SaveCommand cmd, String operator) {
WarningRule rule = get(tenantId, ruleId);
String target = cmd.remindTarget();
if (target == null) {
// 未提供 = 保留原值；但切到系统提示时对象必须清空（validate 内处理需现值，故先按渠道归一）
target = cmd.remindType() == WarningRule.RemindType.SYSTEM_NOTICE? null: rule.getRemindTarget();
}
Validated validated = validate(cmd.name(), cmd.remindType(), target, cmd.conditions());
rule.setName(validated.name());
rule.setRemindType(validated.remindType());
rule.setRemindTarget(validated.remindTarget());
rule.setConditionsJson(WarningConditionsCodec.encode(validated.conditions()));
if (cmd.enabled()!= null) {
rule.setEnabled(cmd.enabled());
}
rule.setUpdatedBy(operator);
return saveWithAudit(tenantId, rule, operator, "WARNING_RULE_UPDATED");
}

@Transactional
public WarningRule setEnabled(Long tenantId, Long ruleId, boolean enabled, String operator) {
WarningRule rule = get(tenantId, ruleId);
rule.setEnabled(enabled);
rule.setUpdatedBy(operator);
return saveWithAudit(tenantId, rule, operator, "WARNING_RULE_ENABLED_CHANGED");
}

/**
* 删除规则：规则是运营配置，允许删除；已产生的消息为历史记录（摘要内含规则名），
* 按 ruleId 保留可筛，不随规则删除而消失（落点不灭）。
*/
@Transactional
public void delete(Long tenantId, Long ruleId, String operator) {
WarningRule rule = get(tenantId, ruleId);
auditService.record(tenantId, "EMPLOYEE", operator, "WARNING_RULE_DELETED",
"WarningRule", String.valueOf(rule.getId()),
"name=" + rule.getName() + " remindType=" + rule.getRemindType());
ruleRepository.delete(rule);
}

@Transactional(readOnly = true)
public WarningRule get(Long tenantId, Long ruleId) {
return ruleRepository.findByTenantIdAndId(tenantId, ruleId)
.orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "预警规则不存在: " + ruleId));
}

@Transactional(readOnly = true)
public List<WarningRule> list(Long tenantId) {
return ruleRepository.findByTenantIdOrderByIdAsc(tenantId);
}

/** 规则条件集解码（视图/评估共用）。 */
public List<WarningConditionSpec> conditionsOf(WarningRule rule) {
return WarningConditionsCodec.decode(rule.getConditionsJson());
}

/**
* 测试推送（D0011：试发一条验 errcode；webhook 未填时不可用，与领星实测一致）：
* WEBHOOK 渠道同步试发、结果原文返回，不入队；SYSTEM_NOTICE 渠道生成一条
* docType=TEST 的测试消息入队呈现（无单据/仓库落点，属配置验证痕迹，非业务预警）。
*/
@Transactional
public TestPushOutcome testPush(Long tenantId, Long ruleId, String operator) {
WarningRule rule = get(tenantId, ruleId);
if (rule.getRemindType() == WarningRule.RemindType.SYSTEM_NOTICE) {
WarningMessage m = new WarningMessage();
m.setTenantId(tenantId);
m.setRuleId(rule.getId());
m.setWarningType("TEST");
m.setDocNo("TEST");
m.setDocType("TEST");
m.setSummary("规则「" + rule.getName() + "」系统提示测试消息");
m.setWarnedAt(Instant.now());
m.setStatus(WarningMessage.Status.PENDING);
m.setPushStatus(WarningMessage.PushStatus.NOT_REQUIRED);
m.setCreatedBy(operator);
m.setUpdatedBy(operator);
m = messageRepository.save(m);
return new TestPushOutcome(rule.getRemindType().name(), true, null,
"测试消息已入预警队列", m.getId());
}
if (rule.getRemindTarget() == null || rule.getRemindTarget().isBlank()) {
throw new BizException(ErrorCode.VALIDATION_FAILED, "webhook 地址未填，测试不可用");
}
WarningPushService.WebhookSendResult result = pushService.sendTest(rule);
return new TestPushOutcome(rule.getRemindType().name(), result.success(), result.errcode(),
result.success()? "测试推送成功": "测试推送失败: " + result.errmsg(), null);
}

private record Validated(String name, WarningRule.RemindType remindType, String remindTarget,
List<WarningConditionSpec> conditions) {
}

private Validated validate(String name, WarningRule.RemindType remindType, String remindTarget,
List<WarningConditionSpec> conditions) {
if (name == null || name.isBlank()) {
throw new BizException(ErrorCode.VALIDATION_FAILED, "规则名称不能为空");
}
if (remindType == null) {
throw new BizException(ErrorCode.VALIDATION_FAILED, "提醒方式不能为空");
}
if (conditions == null || conditions.isEmpty()) {
throw new BizException(ErrorCode.VALIDATION_FAILED, "推送条件不能为空");
}
Set<WarningCondition> seen = new HashSet<>();
for (WarningConditionSpec spec: conditions) {
if (spec == null || spec.code() == null) {
throw new BizException(ErrorCode.VALIDATION_FAILED, "推送条件代码不能为空");
}
if (!seen.add(spec.code())) {
throw new BizException(ErrorCode.VALIDATION_FAILED, "推送条件重复: " + spec.code().name());
}
if (spec.code().isThresholdRequired()) {
if (spec.thresholdHours() == null || spec.thresholdHours() <= 0) {
throw new BizException(ErrorCode.VALIDATION_FAILED,
"条件「" + spec.code().label() + "」须填写大于 0 的超时小时阈值");
}
} else if (spec.thresholdHours()!= null) {
throw new BizException(ErrorCode.VALIDATION_FAILED,
"事件型条件「" + spec.code().label() + "」不得填写超时阈值");
}
}
String target = remindTarget == null? null: remindTarget.trim();
if (remindType == WarningRule.RemindType.SYSTEM_NOTICE) {
target = null;
} else {
if (target == null || target.isBlank()) {
throw new BizException(ErrorCode.VALIDATION_FAILED, "外部群聊推送须填写 webhook 地址");
}
if (!target.startsWith("https://")) {
throw new BizException(ErrorCode.VALIDATION_FAILED, "webhook 地址格式不合法（须为 https 地址）");
}
// 深挖四十三轮（§149 登记 webhook SSRF）：https 前缀不防内网目标，保存期拒私网字面目标
OutboundUrlGuard.assertConfigurable(target, "webhook 地址");
}
return new Validated(name.trim(), remindType, target, conditions);
}
}
