package com.fleexspace.integration.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.integration.canonical.IntegrationCanonical;
import com.fleexspace.integration.canonical.PlatformCanonical;
import com.fleexspace.integration.domain.IntegrationExceptionRecord;
import com.fleexspace.integration.domain.IntegrationMessage;
import com.fleexspace.integration.domain.OrderPoolEntry;
import com.fleexspace.integration.domain.PlatformConnection;
import com.fleexspace.integration.domain.PlatformSyncRun;
import com.fleexspace.integration.repo.IntegrationMessageRepository;
import com.fleexspace.integration.repo.OrderPoolEntryRepository;
import com.fleexspace.integration.repo.OrderPoolLineRepository;
import com.fleexspace.integration.repo.PlatformConnectionRepository;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.domain.OutboundParcel;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.repo.OutboundParcelRepository;
import com.fleexspace.outbound.service.OutboundCompletedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 出库完成自动发货确认回传（§105，承接 §92 登记「出库完成自动发货确认未接线」）：
 * 出库完成事件 AFTER_COMMIT 触发——平台来源单（CHANNEL_STORE）逐包裹以
 * tracking 回传平台发货确认；ERP 来源单不走本通道（维持 ORDER_SHIPPED /
 * FEE_DETAIL_REPORTED 回调口径，不重复回传）；OMS 手工单无池单直接跳过。
 *
 * <p>失败不阻断出库完成（事件在提交后消费、异常全捕获）：先入重试队列
 * （int_message 出站 PLATFORM_SHIPMENT_CONFIRM，dedup 防重复确认）再即时尝试，
 * 失败指数退避、达上限死信 + 接口异常队列落点（异常必有落点）。
 * platformFulfillmentRef 未持久化（§92 登记），回传传 null，适配器按
 * platformOrderId 路由；引用持久化随真实联通另包。</p>
 */
@Service
public class PlatformAutoConfirmService {

    public static final String MESSAGE_TYPE = "PLATFORM_SHIPMENT_CONFIRM";
    static final int MAX_ATTEMPTS = 8;

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(PlatformAutoConfirmService.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 原始错误完整描述：异常类 + 消息 + cause 链（D-68-01，根因不截断）。 */
    static String describe(Throwable e) {
        StringBuilder sb = new StringBuilder();
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (sb.length() > 0) {
                sb.append(" <- caused by ");
            }
            sb.append(t.getClass().getSimpleName()).append(": ").append(t.getMessage());
            if (t.getCause() == t) {
                break;
            }
        }
        return sb.toString();
    }

    private final OrderPoolEntryRepository poolRepository;
    private final OrderPoolLineRepository poolLineRepository;
    private final PlatformConnectionRepository platformConnectionRepository;
    private final IntegrationMessageRepository messageRepository;
    private final OutboundOrderRepository outboundOrderRepository;
    private final OutboundParcelRepository parcelRepository;
    private final PlatformSyncService platformSyncService;
    private final IntegrationSupportService supportService;
    private final TransactionTemplate newTx;

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    public PlatformAutoConfirmService(OrderPoolEntryRepository poolRepository,
                                      OrderPoolLineRepository poolLineRepository,
                                      PlatformConnectionRepository platformConnectionRepository,
                                      IntegrationMessageRepository messageRepository,
                                      OutboundOrderRepository outboundOrderRepository,
                                      OutboundParcelRepository parcelRepository,
                                      PlatformSyncService platformSyncService,
                                      IntegrationSupportService supportService,
                                      PlatformTransactionManager transactionManager) {
        this.newTx = new TransactionTemplate(transactionManager);
        this.newTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.poolRepository = poolRepository;
        this.poolLineRepository = poolLineRepository;
        this.platformConnectionRepository = platformConnectionRepository;
        this.messageRepository = messageRepository;
        this.outboundOrderRepository = outboundOrderRepository;
        this.parcelRepository = parcelRepository;
        this.platformSyncService = platformSyncService;
        this.supportService = supportService;
    }

    /**
     * 出库完成提交后触发；任何失败只落异常/重试队列，绝不回抛阻断出库。
     * 手工注册 afterCommit（不依赖 @TransactionalEventListener 投递语义）。
     */
    @EventListener
    public void onOutboundCompleted(OutboundCompletedEvent event) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            runAutoConfirm(event);
                        }
                    });
        } else {
            runAutoConfirm(event);
        }
    }

    private void runAutoConfirm(OutboundCompletedEvent event) {
        try {
            // 深挖二十五轮：入队在 autoConfirm 内独立短事务提交，平台调用在
            // 事务外（此前整段 REQUIRES_NEW 长事务包住全部包裹的平台 HTTP，
            // 连接行锁跨调用持有、平台成功而提交失败则确认丢失无落点）
            autoConfirm(event.tenantId(), event.outboundOrderId(), event.operator());
        } catch (RuntimeException e) {
            // 落点兜底（D-68-01）：连入队都失败时登记异常（独立事务），绑池单
            // connectionId/poolEntryId/warehouseId（int_exception.connection_id
            // 非空，传 null 登记必失败成孤儿）；原始错误完整落队列不截断根因。
            String detail = describe(e);
            try {
                OrderPoolEntry pool = poolRepository.findByTenantIdAndOutboundOrderId(
                        event.tenantId(), event.outboundOrderId()).orElse(null);
                if (pool != null) {
                    supportService.raiseIndependent(event.tenantId(), pool.getConnectionId(),
                            pool.getId(), pool.getWarehouseId(),
                            IntegrationExceptionRecord.Type.CALLBACK_FAILED,
                            "出库完成自动发货确认触发失败（池单 " + pool.getDocNo()
                                    + " outboundOrderId=" + event.outboundOrderId()
                                    + "）: " + detail,
                            event.operator());
                } else {
                    // 无池单（非平台来源）无连接可绑，异常表无法登记；日志留痕不静默
                    log.error("出库完成自动发货确认触发失败且无池单可绑落点"
                            + " tenantId={} outboundOrderId={} error={}",
                            event.tenantId(), event.outboundOrderId(), detail);
                }
            } catch (RuntimeException raiseFailure) {
                log.error("自动发货确认异常登记本身失败 tenantId={} outboundOrderId={}"
                        + " triggerError={} raiseError={}", event.tenantId(),
                        event.outboundOrderId(), detail, describe(raiseFailure));
            }
        }
    }

    /**
     * 平台单自动确认：逐已出库包裹入队 + 即时尝试。
     *
     * @return 本次新入队（待确认）包裹数；非平台单/无池单返回 0
     */
    public int autoConfirm(Long tenantId, Long outboundOrderId, String operator) {
        OrderPoolEntry pool = poolRepository
                .findByTenantIdAndOutboundOrderId(tenantId, outboundOrderId).orElse(null);
        if (pool == null
                || pool.getSourceType() != IntegrationCanonical.SourceType.CHANNEL_STORE) {
            return 0;
        }
        PlatformConnection conn = platformConnectionRepository
                .findByTenantIdAndIntegrationConnectionId(tenantId, pool.getConnectionId())
                .orElse(null);
        OutboundOrder order = outboundOrderRepository
                .findByTenantIdAndId(tenantId, outboundOrderId).orElse(null);
        if (conn == null || order == null) {
            supportService.raiseIndependent(tenantId, pool.getConnectionId(), pool.getId(),
                    pool.getWarehouseId(), IntegrationExceptionRecord.Type.CALLBACK_FAILED,
                    "平台单出库完成但平台连接/出库单缺失，无法自动发货确认（池单 "
                            + pool.getDocNo() + "）",
                    operator);
            return 0;
        }
        List<OutboundParcel> parcels = parcelRepository
                .findByTenantIdAndOutboundOrderIdOrderByParcelNo(tenantId, outboundOrderId)
                .stream().filter(p -> p.getStatus() == OutboundParcel.Status.SHIPPED).toList();
        List<PlatformCanonical.PlatformOrderLine> lines = poolLineRepository
                .findByTenantIdAndPoolEntryIdOrderByIdAsc(tenantId, pool.getId()).stream()
                .map(l -> new PlatformCanonical.PlatformOrderLine(null, l.getExternalSku(),
                        l.getQty(), null, null))
                .toList();
        if (parcels.isEmpty()) {
            // 深挖十八轮：无已出库包裹此前静默返回 0，永不回传且无落点
            supportService.raiseIndependent(tenantId, pool.getConnectionId(), pool.getId(),
                    pool.getWarehouseId(), IntegrationExceptionRecord.Type.CALLBACK_FAILED,
                    "平台单出库完成但无已出库包裹，无法回传发货确认（池单 " + pool.getDocNo()
                            + "）；出清：核查包裹状态后手动触发确认",
                    operator);
            return 0;
        }
        int enqueued = 0;
        java.util.List<Long> toAttempt = new java.util.ArrayList<>();
        for (OutboundParcel parcel : parcels) {
            if (parcel.getTrackingNo() == null || parcel.getTrackingNo().isBlank()) {
                supportService.raiseIndependent(tenantId, pool.getConnectionId(), pool.getId(),
                        pool.getWarehouseId(), IntegrationExceptionRecord.Type.CALLBACK_FAILED,
                        "平台单包裹无 tracking 号，无法回传发货确认（池单 " + pool.getDocNo()
                                + " 包裹 " + parcel.getParcelNo()
                                + "）；出清：补录 tracking 后手动触发确认",
                        operator);
                continue;
            }
            // 深挖二十五轮：逐包裹独立短事务入队并提交，提交后才认领尝试；
            // dedup 唯一约束冲突（并发同单触发）平滑认领已有行，不连坐同批
            Long[] enqueuedId = new Long[1];
            boolean[] isNew = new boolean[1];
            try {
                newTx.executeWithoutResult(st -> {
                    IntegrationMessage msg = enqueue(tenantId, pool, conn, order, parcel,
                            lines, operator);
                    if (msg != null) {
                        enqueuedId[0] = msg.getId();
                        isNew[0] = true;
                    }
                });
            } catch (org.springframework.dao.DataIntegrityViolationException dup) {
                String dedupKey = dedupKey(pool, conn, order, parcel, lines);
                messageRepository.findByTenantIdAndDedupKey(tenantId, dedupKey)
                        .filter(m -> (m.getStatus() == IntegrationMessage.Status.PENDING
                                || m.getStatus() == IntegrationMessage.Status.SENDING)
                                && (m.getNextRetryAt() == null
                                        || !m.getNextRetryAt().isAfter(Instant.now())))
                        .ifPresent(m -> enqueuedId[0] = m.getId());
            }
            if (enqueuedId[0] != null) {
                if (isNew[0]) {
                    enqueued++;
                }
                toAttempt.add(enqueuedId[0]);
            }
        }
        for (Long messageId : toAttempt) {
            attempt(tenantId, messageId, operator);
        }
        return enqueued;
    }

    /** 重试队列冲刷（调度 integration-dispatch 同轮）：到期 PLATFORM_SHIPMENT_CONFIRM 逐条尝试。 */
    public int dispatchDueConfirmations(Long tenantId, String operator) {
        // 深挖二十五轮：按类型过滤 + 每轮上限 200 + 逐条隔离（单条失败不陪跑）
        List<IntegrationMessage> due = new java.util.ArrayList<>(messageRepository
                .findByTenantIdAndDirectionAndStatusAndMessageTypeAndNextRetryAtLessThanEqualOrderByIdAsc(
                        tenantId, IntegrationMessage.Direction.OUTBOUND,
                        IntegrationMessage.Status.PENDING, MESSAGE_TYPE, Instant.now(),
                        org.springframework.data.domain.PageRequest.of(0, 200)));
        // 深挖三十二轮：SENDING 租约过期接管（持有者崩溃未回写）
        due.addAll(messageRepository
                .findByTenantIdAndDirectionAndStatusAndMessageTypeAndNextRetryAtLessThanEqualOrderByIdAsc(
                        tenantId, IntegrationMessage.Direction.OUTBOUND,
                        IntegrationMessage.Status.SENDING, MESSAGE_TYPE, Instant.now(),
                        org.springframework.data.domain.PageRequest.of(0, 200)));
        int sent = 0;
        for (IntegrationMessage msg : due) {
            try {
                if ("SENT".equals(attempt(tenantId, msg.getId(), operator))) {
                    sent++;
                }
            } catch (RuntimeException e) {
                log.error("到期发货确认冲刷单条失败 tenantId={} messageId={} error={}",
                        tenantId, msg.getId(), describe(e));
            }
        }
        return sent;
    }

    /** 与 enqueue 同构的 dedup 键（冲突后重读已有行定位用）。 */
    private String dedupKey(OrderPoolEntry pool, PlatformConnection conn, OutboundOrder order,
                            OutboundParcel parcel,
                            List<PlatformCanonical.PlatformOrderLine> lines) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("platformConnectionId", conn.getId());
        payload.put("platformOrderId", pool.getExternalOrderNo());
        payload.put("platformFulfillmentRef", pool.getPlatformFulfillmentRef());
        payload.put("carrierName", order.getChannelCode());
        payload.put("trackingNo", parcel.getTrackingNo().trim());
        payload.put("lines", lines.stream()
                .map(l -> Map.of("externalSku", l.externalSku(), "qty", l.qty())).toList());
        try {
            return pool.getDocNo() + ":" + MESSAGE_TYPE + ":"
                    + CredentialCipher.fingerprint(MAPPER.writeValueAsString(payload))
                            .substring(0, 16);
        } catch (Exception e) {
            throw new IllegalStateException("发货确认载荷序列化失败", e);
        }
    }

    private IntegrationMessage enqueue(Long tenantId, OrderPoolEntry pool,
                                       PlatformConnection conn, OutboundOrder order,
                                       OutboundParcel parcel,
                                       List<PlatformCanonical.PlatformOrderLine> lines,
                                       String operator) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("platformConnectionId", conn.getId());
        payload.put("platformOrderId", pool.getExternalOrderNo());
        payload.put("platformFulfillmentRef", pool.getPlatformFulfillmentRef());
        payload.put("carrierName", order.getChannelCode());
        payload.put("trackingNo", parcel.getTrackingNo().trim());
        payload.put("lines", lines.stream()
                .map(l -> Map.of("externalSku", l.externalSku(), "qty", l.qty())).toList());
        String payloadJson;
        try {
            payloadJson = MAPPER.writeValueAsString(payload);
        } catch (Exception e) {
            throw new IllegalStateException("发货确认载荷序列化失败", e);
        }
        String dedupKey = pool.getDocNo() + ":" + MESSAGE_TYPE + ":"
                + CredentialCipher.fingerprint(payloadJson).substring(0, 16);
        // 深挖三十二轮：同 outbox 入队 advisory 事务锁串行化先查后插，
        // 并发同键后到者复查命中回 null，不走撞约束异常路径（外层
        // REQUIRES_NEW+冲突重读保留为兜底）。dedupKey() 与此处同构。
        entityManager.createNativeQuery(
                        "select pg_advisory_xact_lock(hashtextextended(:k, 0))")
                .setParameter("k", "outbox:" + tenantId + ":" + dedupKey)
                .getSingleResult();
        if (messageRepository.findByTenantIdAndDedupKey(tenantId, dedupKey).isPresent()) {
            return null;
        }
        IntegrationMessage msg = new IntegrationMessage();
        msg.setTenantId(tenantId);
        msg.setDirection(IntegrationMessage.Direction.OUTBOUND);
        msg.setConnectionId(pool.getConnectionId());
        msg.setMessageType(MESSAGE_TYPE);
        msg.setDedupKey(dedupKey);
        msg.setPoolEntryId(pool.getId());
        msg.setExternalRef(pool.getExternalOrderNo());
        msg.setPayloadJson(payloadJson);
        msg.setPayloadFingerprint(CredentialCipher.fingerprint(payloadJson));
        msg.setStatus(IntegrationMessage.Status.PENDING);
        msg.setNextRetryAt(Instant.now());
        msg.setOwnerAccount(operator);
        msg.setCreatedBy(operator);
        msg.setUpdatedBy(operator);
        return messageRepository.save(msg);
    }

    /** 租约时长：适配器单次 HTTP 超时 30s、令牌刷新再加 30s，5 分钟充足且与调度周期对齐。 */
    static final long LEASE_SECONDS = 300;

    /**
     * 单条尝试（深挖二十五轮 lease-CAS 整包 B）：先原子认领（next_retry_at
     * 前推为租约）再事务外调平台，最后带围栏短事务回写。保证至多一个并发
     * 尝试 + at-least-once 投递（平台无幂等键，exactly-once 不成立，登记）。
     * 成功 SENT；失败退避重试，达上限死信 + 异常落点。
     */
    String attempt(Long tenantId, Long messageId, String operator) {
        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        Instant leaseUntil = now.plusSeconds(LEASE_SECONDS);
        int claimed = messageRepository.claimLease(messageId, tenantId,
                IntegrationMessage.Direction.OUTBOUND, MESSAGE_TYPE,
                IntegrationMessage.Status.PENDING, IntegrationMessage.Status.SENDING,
                now, leaseUntil, operator);
        if (claimed == 0) {
            return "SKIP";
        }
        IntegrationMessage msg = messageRepository.findByTenantIdAndId(tenantId, messageId)
                .orElse(null);
        if (msg == null) {
            return "SKIP";
        }
        int snapshotAttempts = msg.getAttempts();
        String failure;
        try {
            JsonNode p = MAPPER.readTree(msg.getPayloadJson());
            List<PlatformCanonical.PlatformOrderLine> lines = new java.util.ArrayList<>();
            for (JsonNode l : p.path("lines")) {
                lines.add(new PlatformCanonical.PlatformOrderLine(
                        null, l.path("externalSku").asText(), l.path("qty").asInt(), null, null));
            }
            PlatformSyncRun run = platformSyncService.confirmShipment(tenantId,
                    p.path("platformConnectionId").asLong(),
                    new PlatformCanonical.ShipmentConfirmation(
                            p.path("platformOrderId").asText(),
                            p.path("platformFulfillmentRef").asText(null),
                            p.path("carrierName").asText(null),
                            p.path("trackingNo").asText(), true, lines),
                    operator);
            if (run.getStatus() == PlatformSyncRun.Status.SUCCEEDED) {
                int updated = messageRepository.completeSentFenced(messageId, tenantId,
                        IntegrationMessage.Status.SENDING, IntegrationMessage.Status.SENT,
                        snapshotAttempts, leaseUntil, Instant.now(), operator);
                if (updated == 0) {
                    log.warn("发货确认成功但围栏回写落空（租约被接管/状态被改）"
                            + " tenantId={} messageId={}", tenantId, messageId);
                    return "LEASE_LOST";
                }
                return "SENT";
            }
            failure = run.getErrorMessage() == null ? "平台发货确认失败" : run.getErrorMessage();
        } catch (Exception e) {
            failure = "平台发货确认异常: " + describe(e);
        }
        return retryOrDead(tenantId, msg, snapshotAttempts, leaseUntil, failure, operator);
    }

    private String retryOrDead(Long tenantId, IntegrationMessage msg, int snapshotAttempts,
                               Instant leaseUntil, String error, String operator) {
        int attempts = snapshotAttempts + 1;
        String lastError = error == null ? null
                : error.length() > 1024 ? error.substring(0, 1024) : error;
        if (attempts >= MAX_ATTEMPTS) {
            int updated = messageRepository.markDeadFenced(msg.getId(), tenantId,
                    IntegrationMessage.Status.SENDING, IntegrationMessage.Status.DEAD_LETTER,
                    snapshotAttempts, leaseUntil, lastError, Instant.now(), operator);
            if (updated == 0) {
                return "LEASE_LOST";
            }
            supportService.raiseIndependent(tenantId, msg.getConnectionId(),
                    msg.getPoolEntryId(), null,
                    IntegrationExceptionRecord.Type.DEAD_LETTER,
                    "平台发货确认回传死信（" + msg.getExternalRef() + "）: " + error
                            + "；出清：修正平台授权/映射后手动触发确认，或确认放弃",
                    msg.getOwnerAccount() == null ? operator : msg.getOwnerAccount());
            return "DEAD";
        }
        long backoffSeconds = Math.min(30L << Math.min(attempts, 6), 3600L);
        int updated = messageRepository.rescheduleRetryFenced(msg.getId(), tenantId,
                IntegrationMessage.Status.SENDING, IntegrationMessage.Status.PENDING,
                snapshotAttempts, leaseUntil,
                Instant.now().plusSeconds(backoffSeconds), lastError, Instant.now(), operator);
        return updated == 0 ? "LEASE_LOST" : "RETRY";
    }
}
