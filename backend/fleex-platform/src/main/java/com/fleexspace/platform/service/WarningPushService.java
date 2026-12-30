package com.fleexspace.platform.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.platform.domain.WarningMessage;
import com.fleexspace.platform.domain.WarningRule;
import com.fleexspace.platform.repo.WarningMessageRepository;
import com.fleexspace.platform.repo.WarningRuleRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
* 企业微信群机器人推送发送器（D0011 第 2 条协议口径）：
*
* <ul>
* <li><b>异步不阻塞业务</b>：评估命中只登记待推送消息，实际发送提交到受管线程池
* （fleexTaskExecutor，与任务中心 AsyncTaskExecutor 同一装配口径；模块独立上下文
* 无该 Bean 时回落同步执行器，行为等价）。调用方事务未提交时，提交动作挂
* afterCommit——推送线程读不到未提交消息是本类要防的第一坑。</li>
* <li><b>聚合</b>：同规则全部待推送消息合并为一条 Markdown 推送（摘要逐条一行），
* 不逐条预警逐条发。</li>
* <li><b>限流</b>：单机器人 20 条/分钟为硬顶——本类口径更严：同规则两次推送至少
* 间隔 60 秒（lastPushAt 门控），窗口内的待推送消息留 PENDING，由调度冲刷
* （ScheduledJobs warning-scan）或下一次命中触发时合并带出。</li>
* <li><b>成败只看 errcode</b>：HTTP 恒 200，结果解析响应体 errcode（0 成功；
* 93000 = key 失效/机器人被移除，配置问题、不可重试；45009 = 超限）。
* 失败原文（errcode + errmsg，不含地址与 key）落消息 pushError，消息置 FAILED
* 不自动重推（FAILED 是可查的终态落点，重推须人工核因后另行触发）。</li>
* <li><b>长度</b>：Markdown 内容上限 4096 字节（UTF-8），超长按字节截断并加省略号。</li>
* </ul>
*/
@Service
public class WarningPushService {

private static final Logger log = LoggerFactory.getLogger(WarningPushService.class);
private static final ObjectMapper MAPPER = new ObjectMapper();
/** Markdown 内容官方上限（字节，UTF-8）。 */
static final int MARKDOWN_MAX_BYTES = 4096;
/** 同规则两次推送最小间隔（秒）：20 条/分钟硬顶下的聚合口径，见类注释。 */
static final long MIN_PUSH_INTERVAL_SECONDS = 60;
/**
* 深挖五十八轮（§176 登记接续）：SENDING 认领租约（秒）——发送实例崩溃后
* 认领过期可被其他实例回收重发；正常 HTTP 发送远短于此，不误抢。
*/
static final long CLAIM_LEASE_SECONDS = 300;

private final WarningRuleRepository ruleRepository;
private final WarningMessageRepository messageRepository;
private final WecomWebhookTransport transport;
private final TaskExecutor taskExecutor;
private final Map<Long, Object> ruleLocks = new ConcurrentHashMap<>();

public WarningPushService(WarningRuleRepository ruleRepository,
WarningMessageRepository messageRepository,
WecomWebhookTransport transport,
@Qualifier("fleexTaskExecutor") ObjectProvider<TaskExecutor> executorProvider) {
this.ruleRepository = ruleRepository;
this.messageRepository = messageRepository;
this.transport = transport;
this.taskExecutor = executorProvider.getIfAvailable(SyncTaskExecutor::new);
}

/** webhook 发送判定结果：errcode 原文回传（测试推送端点与消息留痕同源）。 */
public record WebhookSendResult(boolean success, Integer errcode, String errmsg) {
}

/**
* 登记一次推送调度：事务内调用则挂 afterCommit 提交（防推送线程读不到未提交消息），
* 无事务上下文则立即提交。提交失败只记日志——消息留 PENDING 待冲刷，不反噬业务。
*/
public void schedulePush(Long tenantId, Long ruleId) {
Runnable submit = () -> {
try {
CompletableFuture.runAsync(() -> {
try {
pushPendingForRule(tenantId, ruleId);
} catch (RuntimeException e) {
log.error("预警推送执行失败（租户 {} 规则 {}），消息留待冲刷", tenantId, ruleId, e);
}
}, taskExecutor);
} catch (RuntimeException e) {
log.error("预警推送提交失败（租户 {} 规则 {}），消息留待冲刷", tenantId, ruleId, e);
}
};
if (TransactionSynchronizationManager.isSynchronizationActive()) {
TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
@Override
public void afterCommit() {
submit.run();
}
});
} else {
submit.run();
}
}

/**
* 把某规则下全部待推送消息聚合为一条推送并发送，逐条落推送状态。返回成功带出的消息数。
* 限流窗口内（距上次推送不足 60 秒）不发、留 PENDING，返回 0。
*/
public int pushPendingForRule(Long tenantId, Long ruleId) {
Object lock = ruleLocks.computeIfAbsent(ruleId, k -> new Object());
synchronized (lock) {
WarningRule rule = ruleRepository.findByTenantIdAndId(tenantId, ruleId).orElse(null);
if (rule == null ||!rule.isEnabled()
|| rule.getRemindType()!= WarningRule.RemindType.WECOM_WEBHOOK
|| rule.getRemindTarget() == null || rule.getRemindTarget().isBlank()) {
return 0;
}
Instant now = Instant.now();
if (rule.getLastPushAt()!= null
&& now.isBefore(rule.getLastPushAt().plusSeconds(MIN_PUSH_INTERVAL_SECONDS))) {
return 0;
}
Instant staleBefore = now.minusSeconds(CLAIM_LEASE_SECONDS);
List<WarningMessage> pending = messageRepository
.findClaimableForPush(tenantId, ruleId, staleBefore);
if (pending.isEmpty()) {
return 0;
}
// 深挖四十七轮（§149 预警聚合截断标 SENT 销项）：聚合超 4096 字节时只带出
// 装得下的前缀，被截消息留 PENDING 下轮冲刷——此前全文截断后全部标 SENT，
// 被截掉的消息未实际送达却假成功。
List<WarningMessage> candidates = fittingPrefix(rule, pending);
// 深挖五十八轮（§176 登记接续）：发送前逐条落库认领（PENDING/陈旧 SENDING
// → SENDING + 认领时刻）——JVM 内 ruleLocks 不跨实例，此前两实例并发冲刷
// 同一聚合双发；现只有认领赢家发送，输家认领落空整批不发。
// 认领时刻截到微秒与 DB timestamp(6) 同精度，围栏等值比较才命中。
Instant claimedAt = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
List<WarningMessage> batch = new java.util.ArrayList<>();
for (WarningMessage m : candidates) {
if (messageRepository.claimForPush(tenantId, m.getId(), claimedAt, staleBefore) == 1) {
batch.add(m);
}
}
if (batch.isEmpty()) {
return 0;
}
String content = truncateUtf8(buildAggregatedContent(rule, batch), MARKDOWN_MAX_BYTES);
WebhookSendResult result = sendMarkdown(rule.getRemindTarget(), content);
// 深挖五十六轮（§149 预警推送陈旧回写销项）+ 深挖五十八轮围栏：回写一律
// 条件单字段更新且仅当仍为本实例认领的 SENDING——HTTP 窗口内运营标记
// 已处理、规则改名/停用不被陈旧快照覆盖，认领被回收的行不重复覆盖。
if (result.success()) {
int sent = 0;
for (WarningMessage m: batch) {
sent += messageRepository.updatePushOutcome(tenantId, m.getId(),
WarningMessage.PushStatus.SENT, null, now, claimedAt);
}
ruleRepository.updateLastPushAt(tenantId, ruleId, now);
return sent;
}
String error = truncate("errcode=" + result.errcode() + ": " + result.errmsg(), 512);
for (WarningMessage m: batch) {
messageRepository.updatePushOutcome(tenantId, m.getId(),
WarningMessage.PushStatus.FAILED, error, now, claimedAt);
}
log.warn("预警推送失败（租户 {} 规则 {}）：{}", tenantId, ruleId, error);
return 0;
}
}

/** 冲刷租户下全部有待推送消息的规则（调度兜底；逐规则走限流门控）。返回成功带出总数。 */
public int flushPending(Long tenantId) {
int total = 0;
// 深挖五十八轮：候选含陈旧 SENDING，崩溃认领经冲刷回收不永久卡死。
Instant staleBefore = Instant.now().minusSeconds(CLAIM_LEASE_SECONDS);
for (Long ruleId: messageRepository.findRuleIdsWithClaimablePush(tenantId, staleBefore)) {
total += pushPendingForRule(tenantId, ruleId);
}
return total;
}

/** 测试推送（规则配置面「测试」按钮）：试发一条并以 errcode 判定连通，不入队、不动 lastPushAt。 */
public WebhookSendResult sendTest(WarningRule rule) {
String content = "预警规则「" + rule.getName() + "」连通性测试消息";
return sendMarkdown(rule.getRemindTarget(), truncateUtf8(content, MARKDOWN_MAX_BYTES));
}

/** 发送一条 Markdown 并解析 errcode；传输层失败折为 errcode=null 的失败结果（errmsg 为传输原因）。 */
WebhookSendResult sendMarkdown(String webhookUrl, String content) {
String body;
try {
body = MAPPER.writeValueAsString(Map.of(
"msgtype", "markdown",
"markdown", Map.of("content", content)));
} catch (JsonProcessingException e) {
return new WebhookSendResult(false, null, "推送内容序列化失败: " + e.getOriginalMessage());
}
String responseBody;
try {
responseBody = transport.post(webhookUrl, body);
} catch (WebhookTransportException e) {
return new WebhookSendResult(false, null, e.getMessage());
}
return parseErrcode(responseBody);
}

/** 解析响应体 errcode/errmsg（HTTP 恒 200，成败只看此处）；响应不可解析按失败处理、原文留痕。 */
static WebhookSendResult parseErrcode(String responseBody) {
if (responseBody == null || responseBody.isBlank()) {
return new WebhookSendResult(false, null, "webhook 响应为空");
}
try {
JsonNode node = MAPPER.readTree(responseBody);
if (!node.hasNonNull("errcode")) {
return new WebhookSendResult(false, null, "webhook 响应缺少 errcode: " + truncate(responseBody, 200));
}
int errcode = node.get("errcode").asInt();
String errmsg = node.hasNonNull("errmsg")? node.get("errmsg").asText(): "";
return new WebhookSendResult(errcode == 0, errcode, errmsg);
} catch (JsonProcessingException e) {
return new WebhookSendResult(false, null, "webhook 响应不可解析: " + truncate(responseBody, 200));
}
}

/** 聚合内容装得下的最长前缀（至少一条，单条超长靠截断兜底送达摘要头）。 */
private List<WarningMessage> fittingPrefix(WarningRule rule, List<WarningMessage> pending) {
List<WarningMessage> batch = new java.util.ArrayList<>();
for (WarningMessage m : pending) {
batch.add(m);
if (buildAggregatedContent(rule, batch).getBytes(StandardCharsets.UTF_8).length
> MARKDOWN_MAX_BYTES && batch.size() > 1) {
batch.remove(batch.size() - 1);
break;
}
}
return batch;
}

private String buildAggregatedContent(WarningRule rule, List<WarningMessage> messages) {
StringBuilder sb = new StringBuilder();
sb.append("规则「").append(rule.getName()).append("」共 ")
.append(messages.size()).append(" 条：");
for (WarningMessage m: messages) {
sb.append("\n- ").append(m.getSummary());
}
return sb.toString();
}

/** 按 UTF-8 字节上限截断（不切坏多字节字符），截断时尾加省略号。 */
static String truncateUtf8(String text, int maxBytes) {
if (text.getBytes(StandardCharsets.UTF_8).length <= maxBytes) {
return text;
}
String ellipsis = "…";
int budget = maxBytes - ellipsis.getBytes(StandardCharsets.UTF_8).length;
StringBuilder sb = new StringBuilder();
int used = 0;
for (int i = 0; i < text.length();) {
int cp = text.codePointAt(i);
int len = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8).length;
if (used + len > budget) {
break;
}
sb.appendCodePoint(cp);
used += len;
i += Character.charCount(cp);
}
return sb.append(ellipsis).toString();
}

private static String truncate(String text, int maxLength) {
if (text == null) {
return null;
}
return text.length() <= maxLength? text: text.substring(0, maxLength);
}
}
