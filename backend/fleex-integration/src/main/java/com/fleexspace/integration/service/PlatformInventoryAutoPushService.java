package com.fleexspace.integration.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.integration.domain.IntegrationExceptionRecord;
import com.fleexspace.integration.domain.IntegrationMessage;
import com.fleexspace.integration.domain.PlatformConnection;
import com.fleexspace.integration.domain.PlatformLocationMapping;
import com.fleexspace.integration.domain.PlatformSkuMapping;
import com.fleexspace.integration.domain.PlatformSyncRun;
import com.fleexspace.integration.repo.IntegrationMessageRepository;
import com.fleexspace.integration.repo.PlatformConnectionRepository;
import com.fleexspace.integration.repo.PlatformLocationMappingRepository;
import com.fleexspace.integration.repo.PlatformSkuMappingRepository;
import com.fleexspace.inventory.service.InventoryChangedEvent;
import org.springframework.beans.factory.annotation.Value;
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
 * 库存变动自动回写（§108，承接 §92 登记「库存回写手动/调度触发」）：
 * 正品库存变动提交后，对已授权且启用店铺库存同步、且该产品/仓库已有
 * ACTIVE 映射的平台连接防抖合并入队（int_message 出站
 * PLATFORM_INVENTORY_PUSH，同一连接窗口内多变动合并为一条、到期执行时
 * 读最新量整店回写，公式/映射口径同 PlatformSyncService.pushInventory）。
 * 失败不阻断库存作业：指数退避重试、上限死信 + 接口异常队列落点
 * （异常必有落点）；调度 integration-dispatch 与运营手动 dispatch 同轮冲刷。
 */
@Service
public class PlatformInventoryAutoPushService {

    public static final String MESSAGE_TYPE = "PLATFORM_INVENTORY_PUSH";
    static final int MAX_ATTEMPTS = 8;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final PlatformConnectionRepository connectionRepository;
    private final PlatformSkuMappingRepository skuMappingRepository;
    private final PlatformLocationMappingRepository locationMappingRepository;
    private final IntegrationMessageRepository messageRepository;
    private final PlatformSyncService platformSyncService;
    private final IntegrationSupportService supportService;
    private final TransactionTemplate newTx;
    private final long debounceSeconds;

    public PlatformInventoryAutoPushService(
            PlatformConnectionRepository connectionRepository,
            PlatformSkuMappingRepository skuMappingRepository,
            PlatformLocationMappingRepository locationMappingRepository,
            IntegrationMessageRepository messageRepository,
            PlatformSyncService platformSyncService,
            IntegrationSupportService supportService,
            PlatformTransactionManager transactionManager,
            @Value("${fleex.platform.inventory-push.debounce-seconds:60}")
            long debounceSeconds) {
        this.connectionRepository = connectionRepository;
        this.skuMappingRepository = skuMappingRepository;
        this.locationMappingRepository = locationMappingRepository;
        this.messageRepository = messageRepository;
        this.platformSyncService = platformSyncService;
        this.supportService = supportService;
        this.newTx = new TransactionTemplate(transactionManager);
        this.newTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.debounceSeconds = Math.max(0, debounceSeconds);
    }

    /** 库存变动提交后触发；任何失败只落异常/重试队列，绝不回抛阻断库存作业。 */
    @EventListener
    public void onInventoryChanged(InventoryChangedEvent event) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            runEnqueue(event);
                        }
                    });
        } else {
            runEnqueue(event);
        }
    }

    private void runEnqueue(InventoryChangedEvent event) {
        try {
            // afterCommit 时旧事务资源尚绑定，须新事务执行落库才提交（同 §105）
            newTx.executeWithoutResult(s -> enqueueForChange(event));
        } catch (RuntimeException e) {
            // 落点兜底：连入队都失败时逐相关连接登记异常（独立事务），不静默
            try {
                for (PlatformConnection conn : targetConnections(event)) {
                    supportService.raiseIndependent(event.tenantId(),
                            conn.getIntegrationConnectionId(), null, event.warehouseId(),
                            IntegrationExceptionRecord.Type.CALLBACK_FAILED,
                            "库存变动自动回写触发失败（productId=" + event.productId()
                                    + "）: " + e.getMessage(), event.operator());
                }
            } catch (RuntimeException ignored) {
                // 异常登记本身失败无更多落点可绑；库存已落账不可回滚
            }
        }
    }

    /** 相关平台连接：已授权 + 启用同步 + 同客户 + 产品/仓库均有 ACTIVE 映射。 */
    private List<PlatformConnection> targetConnections(InventoryChangedEvent event) {
        return connectionRepository
                .findByTenantIdAndStatus(event.tenantId(), PlatformConnection.Status.AUTHORIZED)
                .stream()
                .filter(c -> c.isInventorySyncEnabled()
                        && event.customerId().equals(c.getCustomerId()))
                .filter(c -> skuMappingRepository
                        .findByTenantIdAndPlatformConnectionId(event.tenantId(), c.getId())
                        .stream().anyMatch(m -> m.getStatus() == PlatformSkuMapping.Status.ACTIVE
                                && event.productId().equals(m.getProductId())))
                .filter(c -> locationMappingRepository
                        .findByTenantIdAndPlatformConnectionId(event.tenantId(), c.getId())
                        .stream().anyMatch(m -> m.getStatus()
                                == PlatformLocationMapping.Status.ACTIVE
                                && event.warehouseId().equals(m.getWarehouseId())))
                .toList();
    }

    /**
     * 防抖合并入队：同连接已有 PENDING 回写消息则合并（不新增、到期时间
     * 顺延至本变动后一个防抖窗口，执行时读最新量）；无则新入队。
     *
     * @return 本次新入队条数（合并命中不计）
     */
    public int enqueueForChange(InventoryChangedEvent event) {
        int enqueued = 0;
        Instant due = Instant.now().plusSeconds(debounceSeconds);
        for (PlatformConnection conn : targetConnections(event)) {
            String dedupPrefix = MESSAGE_TYPE + ":" + conn.getId() + ":";
            var pending = messageRepository
                    .findByTenantIdAndDirectionAndStatusOrderByIdAsc(event.tenantId(),
                            IntegrationMessage.Direction.OUTBOUND,
                            IntegrationMessage.Status.PENDING)
                    .stream()
                    .filter(m -> MESSAGE_TYPE.equals(m.getMessageType())
                            && m.getDedupKey() != null
                            && m.getDedupKey().startsWith(dedupPrefix))
                    .findFirst();
            if (pending.isPresent()) {
                IntegrationMessage msg = pending.get();
                // 深挖十八轮：防抖顺延加最大等待上限（入队起 10 个防抖窗口）——
                // 持续变动此前可无限顺延，平台库存长期陈旧且无异常行
                Instant cap = msg.getCreatedAt() == null ? due
                        : msg.getCreatedAt().plusSeconds(Math.max(debounceSeconds * 10, debounceSeconds));
                Instant cappedDue = due.isAfter(cap) ? cap : due;
                if (msg.getNextRetryAt() == null || msg.getNextRetryAt().isBefore(cappedDue)) {
                    msg.setNextRetryAt(cappedDue);
                    msg.setUpdatedBy(event.operator());
                    messageRepository.save(msg);
                }
                continue;
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("platformConnectionId", conn.getId());
            payload.put("platformCode", conn.getPlatformCode());
            payload.put("shopCode", conn.getShopCode());
            payload.put("triggerWarehouseId", event.warehouseId());
            payload.put("triggerProductId", event.productId());
            String payloadJson;
            try {
                payloadJson = MAPPER.writeValueAsString(payload);
            } catch (Exception e) {
                throw new IllegalStateException("库存回写载荷序列化失败", e);
            }
            IntegrationMessage msg = new IntegrationMessage();
            msg.setTenantId(event.tenantId());
            msg.setDirection(IntegrationMessage.Direction.OUTBOUND);
            msg.setConnectionId(conn.getIntegrationConnectionId());
            msg.setMessageType(MESSAGE_TYPE);
            msg.setDedupKey(dedupPrefix + Instant.now().toEpochMilli());
            msg.setExternalRef(conn.getPlatformCode() + ":" + conn.getShopCode());
            msg.setPayloadJson(payloadJson);
            msg.setPayloadFingerprint(CredentialCipher.fingerprint(payloadJson));
            msg.setStatus(IntegrationMessage.Status.PENDING);
            msg.setNextRetryAt(due);
            msg.setOwnerAccount(event.operator());
            msg.setCreatedBy(event.operator());
            msg.setUpdatedBy(event.operator());
            messageRepository.save(msg);
            enqueued++;
        }
        return enqueued;
    }

    /** 到期回写冲刷（调度/手动 dispatch 同轮）：逐条整店回写最新量。 */
    public int dispatchDueInventoryPushes(Long tenantId, String operator) {
        List<IntegrationMessage> due = messageRepository
                .findByTenantIdAndDirectionAndStatusAndNextRetryAtLessThanEqualOrderByIdAsc(
                        tenantId, IntegrationMessage.Direction.OUTBOUND,
                        IntegrationMessage.Status.PENDING, Instant.now())
                .stream().filter(m -> MESSAGE_TYPE.equals(m.getMessageType())).toList();
        int sent = 0;
        for (IntegrationMessage msg : due) {
            if ("SENT".equals(attempt(tenantId, msg.getId(), operator))) {
                sent++;
            }
        }
        return sent;
    }

    /** 单条尝试：成功/已停用 SKIPPED 均出清；失败退避重试 + 异常落点。 */
    String attempt(Long tenantId, Long messageId, String operator) {
        IntegrationMessage msg = messageRepository.findByTenantIdAndId(tenantId, messageId)
                .orElse(null);
        if (msg == null || msg.getStatus() == IntegrationMessage.Status.SENT
                || msg.getStatus() == IntegrationMessage.Status.DEAD_LETTER
                || msg.getStatus() == IntegrationMessage.Status.ABANDONED) {
            return "SKIP";
        }
        try {
            JsonNode p = MAPPER.readTree(msg.getPayloadJson());
            PlatformSyncRun run = platformSyncService.pushInventory(tenantId,
                    p.path("platformConnectionId").asLong(), operator);
            if (run.getStatus() == PlatformSyncRun.Status.SUCCEEDED
                    || run.getStatus() == PlatformSyncRun.Status.SKIPPED) {
                msg.setStatus(IntegrationMessage.Status.SENT);
                msg.setSentAt(Instant.now());
                msg.setAttempts(msg.getAttempts() + 1);
                msg.setLastError(null);
                msg.setOutcome("INVENTORY_PUSHED_" + run.getStatus().name());
                msg.setUpdatedBy(operator);
                messageRepository.save(msg);
                return "SENT";
            }
            return retryOrDead(tenantId, msg,
                    "库存自动回写未全成功（" + run.getStatus()
                            + (run.getErrorMessage() == null ? "" : ": " + run.getErrorMessage())
                            + "）", operator);
        } catch (Exception e) {
            return retryOrDead(tenantId, msg, "库存自动回写异常: " + describe(e), operator);
        }
    }

    private String retryOrDead(Long tenantId, IntegrationMessage msg, String error,
                               String operator) {
        int attempts = msg.getAttempts() + 1;
        msg.setAttempts(attempts);
        msg.setLastError(error == null ? null
                : error.length() > 1024 ? error.substring(0, 1024) : error);
        // 每次失败落接口异常队列（绑 backing 连接），不静默（异常必有落点）
        supportService.raiseIndependent(tenantId, msg.getConnectionId(), null, null,
                IntegrationExceptionRecord.Type.CALLBACK_FAILED,
                "库存回写失败待重试（" + msg.getExternalRef() + "，第 " + attempts
                        + " 次）: " + error, operator);
        if (attempts >= MAX_ATTEMPTS) {
            msg.setStatus(IntegrationMessage.Status.DEAD_LETTER);
            msg.setUpdatedBy(operator);
            messageRepository.save(msg);
            supportService.raiseIndependent(tenantId, msg.getConnectionId(), null, null,
                    IntegrationExceptionRecord.Type.DEAD_LETTER,
                    "库存回写死信（" + msg.getExternalRef() + "）: " + error, operator);
            return "DEAD";
        }
        long backoffSeconds = Math.min(3600L, 30L << Math.min(attempts - 1, 7));
        msg.setNextRetryAt(Instant.now().plusSeconds(backoffSeconds));
        msg.setUpdatedBy(operator);
        messageRepository.save(msg);
        return "RETRY";
    }

    private static String describe(Throwable e) {
        StringBuilder sb = new StringBuilder();
        for (Throwable cur = e; cur != null; cur = cur.getCause()) {
            if (!sb.isEmpty()) {
                sb.append(" <- ");
            }
            sb.append(cur.getClass().getSimpleName()).append(": ").append(cur.getMessage());
            if (cur.getCause() == cur) {
                break;
            }
        }
        return sb.toString();
    }
}
