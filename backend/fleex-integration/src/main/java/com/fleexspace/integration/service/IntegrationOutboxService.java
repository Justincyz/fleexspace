package com.fleexspace.integration.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.common.security.OutboundUrlGuard;
import com.fleexspace.integration.canonical.IntegrationCanonical;
import com.fleexspace.integration.domain.IntegrationConnection;
import com.fleexspace.integration.domain.IntegrationExceptionRecord;
import com.fleexspace.integration.domain.IntegrationMessage;
import com.fleexspace.integration.domain.ForecastPoolEntry;
import com.fleexspace.integration.domain.OrderPoolEntry;
import com.fleexspace.integration.repo.IntegrationConnectionRepository;
import com.fleexspace.integration.repo.IntegrationMessageRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * outbox 回传（架构设计 §2.3/§3.9）：状态/跟踪号回传双通道之一（webhook 推送；
 * 另一通道为状态回查拉取）。分类重试 + 指数退避 + 死信绑责任人；
 * 对方端点未配置停 WAITING_ENDPOINT，不伪造已对接。重放经幂等键保护。
 */
@Service
public class IntegrationOutboxService {

    /** 最大发送尝试次数（次数与时限双上限，超限进死信）。 */
    static final int MAX_ATTEMPTS = 8;

    /**
     * 出站背压（盘点 A1，架构设计 §2.10 per-connection 公平调度）：
     * 单轮冲刷每连接最多发送条数，超出部分留待下轮，单连接积压不饿死其他连接。
     */
    static final int MAX_DISPATCH_PER_CONNECTION_PER_RUN = 50;

    /** 回调传输接缝：生产为 HTTP 实现，测试以替身验证（不伪造已对接真实对方）。 */
    public interface CallbackTransport {
        /** 返回对方 HTTP 状态码；网络异常抛 RuntimeException。 */
        int send(String url, Map<String, String> headers, String body);
    }

    @Service
    public static class HttpCallbackTransport implements CallbackTransport {
        private final HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5)).build();

        @Override
        public int send(String url, Map<String, String> headers, String body) {
            // 深挖四十三轮：发送期 DNS 复检防 rebinding（存量连接亦覆盖）
            OutboundUrlGuard.assertResolvablePublic(url, "callbackUrl");
            try {
                HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofSeconds(10))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body));
                headers.forEach(builder::header);
                return client.send(builder.build(), HttpResponse.BodyHandlers.discarding())
                        .statusCode();
            } catch (Exception e) {
                throw new IllegalStateException("回调发送失败: " + e.getMessage(), e);
            }
        }
    }

    private final IntegrationMessageRepository messageRepository;
    private final IntegrationConnectionRepository connectionRepository;
    private final IntegrationConnectionService connectionService;
    private final IntegrationSupportService supportService;
    private final CallbackTransport transport;

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    /**
     * 深挖三十二轮入队 dedup 原子性：同 (tenant, dedupKey) advisory
     * 事务锁串行化「先查后插」——并发同键后到者等赢家事务提交后
     * 复查命中回幂等结果，不再撞 uq_int_message_dedup 使调用方整
     * 事务回滚（§151 登记）。不用 REQUIRES_NEW 入队：那会使 outbox
     * 行先于调用方业务事务提交、调用方回滚后留幽灵事件；advisory
     * xact 锁保调用方原子性不变（同认领单/容量服务手法）。须事务内。
     */
    private void lockDedupKey(Long tenantId, String dedupKey) {
        entityManager.createNativeQuery(
                        "select pg_advisory_xact_lock(hashtextextended(:k, 0))")
                .setParameter("k", "outbox:" + tenantId + ":" + dedupKey)
                .getSingleResult();
    }

    public IntegrationOutboxService(IntegrationMessageRepository messageRepository,
                                    IntegrationConnectionRepository connectionRepository,
                                    IntegrationConnectionService connectionService,
                                    IntegrationSupportService supportService,
                                    CallbackTransport transport) {
        this.messageRepository = messageRepository;
        this.connectionRepository = connectionRepository;
        this.connectionService = connectionService;
        this.supportService = supportService;
        this.transport = transport;
    }

    /**
     * 入队回传事件。dedupKey = 池单号:事件:载荷指纹，同事件同内容只入队一次
     * （回调+轮询双通道同到只消费一次的出站投影）。
     */
    @Transactional
    public IntegrationMessage enqueue(Long tenantId, OrderPoolEntry pool,
                                      IntegrationCanonical.IntegrationEventType eventType,
                                      String payloadJson, String operator) {
        return enqueueReturningNew(tenantId, pool, eventType, payloadJson, operator).message();
    }

    /** 入队结果：created=false 表示同事件同内容已入队（幂等命中，未重复入队）。 */
    public record EnqueueResult(IntegrationMessage message, boolean created) {
    }

    @Transactional
    public EnqueueResult enqueueReturningNew(Long tenantId, OrderPoolEntry pool,
                                             IntegrationCanonical.IntegrationEventType eventType,
                                             String payloadJson, String operator) {
        String dedupKey = pool.getDocNo() + ":" + eventType.name() + ":"
                + CredentialCipher.fingerprint(stablePayload(payloadJson)).substring(0, 16);
        lockDedupKey(tenantId, dedupKey);
        var existing = messageRepository.findByTenantIdAndDedupKey(tenantId, dedupKey);
        if (existing.isPresent()) {
            return new EnqueueResult(existing.get(), false);
        }
        IntegrationConnection conn = connectionRepository
                .findByTenantIdAndId(tenantId, pool.getConnectionId()).orElse(null);
        IntegrationMessage msg = new IntegrationMessage();
        msg.setTenantId(tenantId);
        msg.setDirection(IntegrationMessage.Direction.OUTBOUND);
        msg.setConnectionId(pool.getConnectionId());
        msg.setMessageType(eventType.name());
        msg.setDedupKey(dedupKey);
        msg.setPoolEntryId(pool.getId());
        msg.setExternalRef(pool.getExternalOrderNo());
        msg.setPayloadJson(payloadJson);
        msg.setPayloadFingerprint(CredentialCipher.fingerprint(stablePayload(payloadJson)));
        msg.setStatus(conn == null || conn.getCallbackUrl() == null
                ? IntegrationMessage.Status.WAITING_ENDPOINT
                : IntegrationMessage.Status.PENDING);
        msg.setNextRetryAt(Instant.now());
        msg.setOwnerAccount(conn == null ? operator : conn.getApprovedBy());
        msg.setCreatedBy(operator);
        msg.setUpdatedBy(operator);
        IntegrationMessage created = messageRepository.save(msg);
        return new EnqueueResult(created, true);
    }

    /** 预报池回传事件入队（盘点 A2）：dedup/等待端点口径与订单池同源，落点绑预报池条目。 */
    @Transactional
    public IntegrationMessage enqueueForForecast(Long tenantId, ForecastPoolEntry pool,
                                                 IntegrationCanonical.IntegrationEventType eventType,
                                                 String payloadJson, String operator) {
        return enqueueForForecastReturningNew(tenantId, pool, eventType, payloadJson,
                operator).message();
    }

    /** 预报池入队结果区分新入队/幂等命中（§108 预报费用回传计数用）。 */
    @Transactional
    public EnqueueResult enqueueForForecastReturningNew(Long tenantId, ForecastPoolEntry pool,
                                                 IntegrationCanonical.IntegrationEventType eventType,
                                                 String payloadJson, String operator) {
        String dedupKey = pool.getDocNo() + ":" + eventType.name() + ":"
                + CredentialCipher.fingerprint(stablePayload(payloadJson)).substring(0, 16);
        lockDedupKey(tenantId, dedupKey);
        var existing = messageRepository.findByTenantIdAndDedupKey(tenantId, dedupKey);
        if (existing.isPresent()) {
            return new EnqueueResult(existing.get(), false);
        }
        IntegrationConnection conn = connectionRepository
                .findByTenantIdAndId(tenantId, pool.getConnectionId()).orElse(null);
        IntegrationMessage msg = new IntegrationMessage();
        msg.setTenantId(tenantId);
        msg.setDirection(IntegrationMessage.Direction.OUTBOUND);
        msg.setConnectionId(pool.getConnectionId());
        msg.setMessageType(eventType.name());
        msg.setDedupKey(dedupKey);
        msg.setForecastPoolEntryId(pool.getId());
        msg.setExternalRef(pool.getExternalForecastNo());
        msg.setPayloadJson(payloadJson);
        msg.setPayloadFingerprint(CredentialCipher.fingerprint(stablePayload(payloadJson)));
        msg.setStatus(conn == null || conn.getCallbackUrl() == null
                ? IntegrationMessage.Status.WAITING_ENDPOINT
                : IntegrationMessage.Status.PENDING);
        msg.setNextRetryAt(Instant.now());
        msg.setOwnerAccount(conn == null ? operator : conn.getApprovedBy());
        msg.setCreatedBy(operator);
        msg.setUpdatedBy(operator);
        return new EnqueueResult(messageRepository.save(msg), true);
    }

    public record DispatchResult(int sent, int retried, int deadLettered, int waiting) {
    }

    /** 冲刷到期回传（调度或运营手动触发）：逐条独立成败，不整批回滚。 */
    public DispatchResult dispatchDue(Long tenantId, String operator) {
        Instant now = Instant.now();
        List<IntegrationMessage> due = new java.util.ArrayList<>(messageRepository
                .findByTenantIdAndDirectionAndStatusAndNextRetryAtLessThanEqualOrderByIdAsc(
                        tenantId, IntegrationMessage.Direction.OUTBOUND,
                        IntegrationMessage.Status.PENDING, now));
        // 端点后配置的 WAITING_ENDPOINT 一并复活
        due.addAll(messageRepository.findByTenantIdAndDirectionAndStatusOrderByIdAsc(
                tenantId, IntegrationMessage.Direction.OUTBOUND,
                IntegrationMessage.Status.WAITING_ENDPOINT));
        // 深挖三十二轮：SENDING 租约过期（持有者崩溃未回写）一并接管冲刷
        due.addAll(messageRepository
                .findByTenantIdAndDirectionAndStatusAndNextRetryAtLessThanEqualOrderByIdAsc(
                        tenantId, IntegrationMessage.Direction.OUTBOUND,
                        IntegrationMessage.Status.SENDING, now));
        int sent = 0, retried = 0, dead = 0, waiting = 0;
        Map<Long, Integer> dispatchedPerConnection = new java.util.HashMap<>();
        for (IntegrationMessage msg : due) {
            if (PlatformAutoConfirmService.MESSAGE_TYPE.equals(msg.getMessageType())
                    || PlatformInventoryAutoPushService.MESSAGE_TYPE.equals(msg.getMessageType())) {
                continue; // §105/§108 平台发货确认/库存回写走各自重试队列，非 webhook 回调
            }
            int used = dispatchedPerConnection.getOrDefault(msg.getConnectionId(), 0);
            if (used >= MAX_DISPATCH_PER_CONNECTION_PER_RUN) {
                continue;
            }
            dispatchedPerConnection.put(msg.getConnectionId(), used + 1);
            String outcome = dispatchOne(tenantId, msg.getId(), operator);
            switch (outcome) {
                case "SENT" -> sent++;
                case "RETRY" -> retried++;
                case "DEAD" -> dead++;
                default -> waiting++;
            }
        }
        return new DispatchResult(sent, retried, dead, waiting);
    }

    /** 租约时长同 §148：回调 HTTP 超时 10s，5 分钟充足且与调度周期对齐。 */
    static final long LEASE_SECONDS = 300;

    /**
     * 单条冲刷（深挖三十一轮 lease-CAS 整包，同 §148 口径）：先原子
     * 认领（next_retry_at 前推为租约 + LEASE_CLAIMED 标记）再事务外
     * 发送，最后带围栏短事务回写。保证至多一个并发发送 + at-least-once
     * 投递（对方无幂等键时 exactly-once 不成立，X-Event-Type/载荷
     * dedup 键供对方去重）。此前整段 @Transactional 包住 HTTP 发送且
     * 无认领：调度+手动并发双冲刷同条双发、attempts 丢更新。
     */
    public String dispatchOne(Long tenantId, Long messageId, String operator) {
        IntegrationMessage probe = messageRepository.findByTenantIdAndId(tenantId, messageId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "接口消息不存在: " + messageId));
        if (probe.getStatus() == IntegrationMessage.Status.SENT
                || probe.getStatus() == IntegrationMessage.Status.DEAD_LETTER
                || probe.getStatus() == IntegrationMessage.Status.ABANDONED
                || PlatformAutoConfirmService.MESSAGE_TYPE.equals(probe.getMessageType())
                || PlatformInventoryAutoPushService.MESSAGE_TYPE.equals(probe.getMessageType())) {
            return "SKIP";
        }
        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        Instant leaseUntil = now.plusSeconds(LEASE_SECONDS);
        int claimed = messageRepository.claimLeaseForDispatch(messageId, tenantId,
                IntegrationMessage.Direction.OUTBOUND,
                IntegrationMessage.Status.PENDING,
                IntegrationMessage.Status.WAITING_ENDPOINT,
                IntegrationMessage.Status.SENDING, now, leaseUntil, operator);
        if (claimed == 0) {
            return "SKIP";
        }
        IntegrationMessage msg = messageRepository.findByTenantIdAndId(tenantId, messageId)
                .orElse(null);
        if (msg == null) {
            return "SKIP";
        }
        int snapshotAttempts = msg.getAttempts();
        IntegrationConnection conn = connectionRepository
                .findByTenantIdAndId(tenantId, msg.getConnectionId()).orElse(null);
        if (conn == null || conn.getCallbackUrl() == null) {
            int updated = messageRepository.markWaitingFenced(messageId, tenantId,
                    IntegrationMessage.Status.SENDING,
                    IntegrationMessage.Status.WAITING_ENDPOINT,
                    snapshotAttempts, leaseUntil,
                    "对方回调端点未配置，等待配置后自动续发（状态回查拉取通道可用）",
                    Instant.now(), operator);
            return updated == 0 ? "LEASE_LOST" : "WAITING";
        }
        String timestamp = String.valueOf(Instant.now().getEpochSecond());
        String secret = connectionService.callbackSecret(conn);
        Map<String, String> headers = Map.of(
                "X-App-Key", conn.getAppKey() == null ? "" : conn.getAppKey(),
                "X-Timestamp", timestamp,
                "X-Signature", secret == null ? ""
                        : CredentialCipher.sign(secret, timestamp, msg.getPayloadJson()),
                "X-Event-Type", msg.getMessageType());
        int statusCode;
        try {
            statusCode = transport.send(conn.getCallbackUrl(), headers, msg.getPayloadJson());
        } catch (RuntimeException e) {
            return retryOrDead(tenantId, msg, snapshotAttempts, leaseUntil,
                    "网络异常: " + e.getMessage(), operator);
        }
        if (statusCode >= 200 && statusCode < 300) {
            int updated = messageRepository.completeSentFencedOutcome(messageId, tenantId,
                    IntegrationMessage.Status.SENDING, IntegrationMessage.Status.SENT,
                    snapshotAttempts, leaseUntil, null, Instant.now(), operator);
            return updated == 0 ? "LEASE_LOST" : "SENT";
        }
        if (statusCode == 429 || statusCode >= 500) {
            return retryOrDead(tenantId, msg, snapshotAttempts, leaseUntil,
                    "对方返回 " + statusCode + "（可重试类）", operator);
        }
        // 其余 4xx：不可重试类，直接死信 + 异常队列
        return deadLetter(tenantId, msg, snapshotAttempts, leaseUntil,
                "对方返回 " + statusCode + "（不可重试类）", operator);
    }

    private String retryOrDead(Long tenantId, IntegrationMessage msg, int snapshotAttempts,
                               Instant leaseUntil, String error, String operator) {
        int attempts = snapshotAttempts + 1;
        if (attempts >= MAX_ATTEMPTS) {
            return deadLetter(tenantId, msg, snapshotAttempts, leaseUntil,
                    error + "；重试达上限 " + MAX_ATTEMPTS + " 次", operator);
        }
        long backoffSeconds = Math.min(30L << Math.min(attempts, 6), 3600L);
        int updated = messageRepository.rescheduleRetryFenced(msg.getId(), tenantId,
                IntegrationMessage.Status.SENDING, IntegrationMessage.Status.PENDING,
                snapshotAttempts, leaseUntil,
                Instant.now().plusSeconds(backoffSeconds), error, Instant.now(), operator);
        return updated == 0 ? "LEASE_LOST" : "RETRY";
    }

    private String deadLetter(Long tenantId, IntegrationMessage msg, int snapshotAttempts,
                              Instant leaseUntil, String error, String operator) {
        // 4xx 直死信此前不烧 attempts、达上限死信烧一次——围栏更新恒
        // attempts+1，口径统一为真尝试计数（深挖三十一轮登记变更）
        int updated = messageRepository.markDeadFenced(msg.getId(), tenantId,
                IntegrationMessage.Status.SENDING, IntegrationMessage.Status.DEAD_LETTER,
                snapshotAttempts, leaseUntil, error, Instant.now(), operator);
        if (updated == 0) {
            return "LEASE_LOST";
        }
        String owner = msg.getOwnerAccount() == null ? operator : msg.getOwnerAccount();
        String reason = "回传死信 " + msg.getMessageType() + "（" + msg.getExternalRef()
                + "）: " + error + "；出清：修正端点/配对后重放，或确认放弃";
        if (msg.getForecastPoolEntryId() != null) {
            supportService.raiseForForecastIndependent(tenantId, msg.getConnectionId(),
                    msg.getForecastPoolEntryId(), null,
                    IntegrationExceptionRecord.Type.DEAD_LETTER, reason, owner);
        } else {
            supportService.raiseIndependent(tenantId, msg.getConnectionId(),
                    msg.getPoolEntryId(), null,
                    IntegrationExceptionRecord.Type.DEAD_LETTER, reason, owner);
        }
        return "DEAD";
    }

    /** 死信重放（幂等键保护，人工点重发不产生重复单据；动作留痕）。 */
    @Transactional
    public IntegrationMessage replay(Long tenantId, Long messageId, String operator) {
        // 深挖三十一轮：行锁读与认领/回写串行化，清认领标记
        IntegrationMessage msg = messageRepository.findByTenantIdAndIdLocked(tenantId, messageId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "接口消息不存在: " + messageId));
        if (msg.getDirection() != IntegrationMessage.Direction.OUTBOUND
                || msg.getStatus() == IntegrationMessage.Status.SENT) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "仅未发送成功的出站消息可重放，当前状态: " + msg.getStatus());
        }
        msg.setStatus(IntegrationMessage.Status.PENDING);
        msg.setAttempts(0);
        msg.setOutcome(null);
        msg.setClaimedBy(null);
        msg.setClaimedAt(null);
        msg.setLeaseUntil(null);
        msg.setNextRetryAt(Instant.now());
        msg.setUpdatedBy(operator);
        return messageRepository.save(msg);
    }

    /** 确认放弃（死信出清动作之一，留痕不删行）。 */
    @Transactional
    public IntegrationMessage abandon(Long tenantId, Long messageId, String operator) {
        IntegrationMessage msg = messageRepository.findByTenantIdAndIdLocked(tenantId, messageId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "接口消息不存在: " + messageId));
        if (msg.getStatus() == IntegrationMessage.Status.SENT) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "已发送消息不可放弃");
        }
        msg.setStatus(IntegrationMessage.Status.ABANDONED);
        msg.setOutcome(null);
        msg.setClaimedBy(null);
        msg.setClaimedAt(null);
        msg.setLeaseUntil(null);
        msg.setUpdatedBy(operator);
        return messageRepository.save(msg);
    }

    @Transactional(readOnly = true)
    public List<IntegrationMessage> list(Long tenantId) {
        return messageRepository.findByTenantIdOrderByIdDesc(tenantId);
    }

    /**
     * 深挖二十七轮：池事件载荷含 occurredAt=now，指纹每次不同使 dedup 恒失效
     * （REJECTED 每轮重评新入队刷屏/WAITING 无界累积）。指纹计算剔除
     * occurredAt，载荷原文不变。
     */
    static String stablePayload(String payloadJson) {
        if (payloadJson == null) {
            return null;
        }
        return payloadJson.replaceAll(",?\\s*\"occurredAt\"\\s*:\\s*\"[^\"]*\"", "");
    }
}
