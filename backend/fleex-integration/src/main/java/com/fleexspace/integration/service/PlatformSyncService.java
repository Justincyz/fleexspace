package com.fleexspace.integration.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.integration.canonical.PlatformCanonical;
import com.fleexspace.integration.domain.IntegrationConnection;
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
import com.fleexspace.integration.repo.PlatformSyncRunRepository;
import com.fleexspace.inventory.service.InventoryQueryService;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.platform.service.AuditService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * 平台同步运行面（D0017 B2）：订单拉取（水位对账）/ webhook 摄入 /
 * 库存回写（绝对量 + 比例/固定/临界公式）/ 发货确认。
 * 订单一律进对接一期订单池（未知 SKU 挂起、业务身份键=
 * 平台:店铺:平台单号防双通道重复）；平台仓单硬排除不进池；
 * 每次运行落 int_platform_sync_run，失败绑异常队列不静默。
 */
@Service
public class PlatformSyncService {

    public record WebhookReceipt(String outcome, String topic, String poolDocNo,
                                 String poolStatus, boolean duplicate) {
    }

    private final PlatformConnectionRepository connectionRepository;
    private final PlatformSkuMappingRepository skuMappingRepository;
    private final PlatformLocationMappingRepository locationMappingRepository;
    private final PlatformSyncRunRepository runRepository;
    private final IntegrationMessageRepository messageRepository;
    private final PlatformConnectionService connectionService;
    private final IntegrationConnectionService backingService;
    private final IntegrationSupportService supportService;
    private final OrderPoolService poolService;
    private final PlatformAdapterRegistry registry;
    private final InventoryQueryService inventoryQueryService;
    private final WarehouseRepository warehouseRepository;
    private final AuditService auditService;
    private final org.springframework.transaction.support.TransactionTemplate newTx;

    public PlatformSyncService(PlatformConnectionRepository connectionRepository,
                               PlatformSkuMappingRepository skuMappingRepository,
                               PlatformLocationMappingRepository locationMappingRepository,
                               PlatformSyncRunRepository runRepository,
                               IntegrationMessageRepository messageRepository,
                               PlatformConnectionService connectionService,
                               IntegrationConnectionService backingService,
                               IntegrationSupportService supportService,
                               OrderPoolService poolService,
                               PlatformAdapterRegistry registry,
                               InventoryQueryService inventoryQueryService,
                               WarehouseRepository warehouseRepository,
                               AuditService auditService,
                               org.springframework.transaction.PlatformTransactionManager txManager) {
        this.newTx = new org.springframework.transaction.support.TransactionTemplate(txManager);
        this.newTx.setPropagationBehavior(
                org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.connectionRepository = connectionRepository;
        this.skuMappingRepository = skuMappingRepository;
        this.locationMappingRepository = locationMappingRepository;
        this.runRepository = runRepository;
        this.messageRepository = messageRepository;
        this.connectionService = connectionService;
        this.backingService = backingService;
        this.supportService = supportService;
        this.poolService = poolService;
        this.registry = registry;
        this.inventoryQueryService = inventoryQueryService;
        this.warehouseRepository = warehouseRepository;
        this.auditService = auditService;
    }

    // ------------------------------------------------------------ 订单拉取

    /** 水位拉取一轮：分页走完才推进水位；任一单失败整轮 PARTIAL 且水位不推进（重拉幂等）。 */
    public PlatformSyncRun pullOrders(Long tenantId, Long connectionId, String operator) {
        PlatformConnection conn = connectionService.get(tenantId, connectionId);
        PlatformSyncRun run = startRun(conn, PlatformSyncRun.RunType.ORDER_PULL, operator);
        run.setWatermarkFrom(conn.getOrderWatermark());
        try {
            String token = connectionService.accessToken(conn);
            var adapter = registry.require(conn.getPlatformCode());
            String cursor = null;
            Instant maxWatermark = conn.getOrderWatermark();
            int guard = 0;
            do {
                PlatformCanonical.OrderPullPage page = adapter.pullOrders(
                        PlatformConnectionService.shopRef(conn), token,
                        conn.getOrderWatermark(), cursor);
                for (PlatformCanonical.PlatformOrderRecord record : page.orders()) {
                    run.setFetched(run.getFetched() + 1);
                    // 深挖二十一轮逐单隔离：此前任一单摄入抛错整轮 FAILED、
                    // 其后订单永久饥饿。现单单失败计数+异常落点后继续，
                    // 本轮 PARTIAL 水位不推进（下轮重拉幂等）；水位越过
                    // 毒单+死信重放待总控裁定，不擅自推进丢单。
                    try {
                        ingest(conn, record, null, run, operator);
                    } catch (RuntimeException e) {
                        run.setRejected(run.getRejected() + 1);
                        supportService.raiseIndependent(tenantId,
                                conn.getIntegrationConnectionId(), null, null,
                                IntegrationExceptionRecord.Type.VALIDATION_FAILED,
                                "平台订单摄入失败（" + conn.getPlatformCode() + "/"
                                        + conn.getShopCode() + " 单 "
                                        + record.platformOrderId() + "）: "
                                        + e.getMessage(),
                                operator);
                    }
                    if (record.platformUpdatedAt() != null
                            && (maxWatermark == null
                                    || record.platformUpdatedAt().isAfter(maxWatermark))) {
                        maxWatermark = record.platformUpdatedAt();
                    }
                }
                if (page.watermark() != null
                        && (maxWatermark == null || page.watermark().isAfter(maxWatermark))) {
                    maxWatermark = page.watermark();
                }
                cursor = page.nextCursor();
            } while (cursor != null && ++guard < 100);
            // 深挖十二轮实锤：分页守卫耗尽时游标仍非空 = 分页未走完。此前静默
            // 截断并推进水位，截断页之后订单被水位越过、正常拉取永久漏单。
            // 口径同类注释「分页走完才推进水位；失败绑异常队列不静默」：
            // PARTIAL + 水位不推进（下轮重拉幂等）+ 异常队列落点。
            boolean truncated = cursor != null;
            if (truncated) {
                supportService.raise(tenantId, conn.getIntegrationConnectionId(), null, null,
                        IntegrationExceptionRecord.Type.CALLBACK_FAILED,
                        "平台订单拉取分页未走完（已拉 " + guard + " 页游标仍未结束，疑平台分页异常），"
                                + "本轮水位未推进，下轮将重拉对账（" + conn.getPlatformCode()
                                + "/" + conn.getShopCode() + "）",
                        operator);
            }
            boolean partial = truncated || run.getRejected() > 0;
            if (!partial && maxWatermark != null) {
                // 深挖二十三轮：水位单字段单调更新，不全实体 merge 覆盖期间
                // 的令牌刷新/设置变更（lost update）
                connectionRepository.advanceWatermark(conn.getId(), maxWatermark, operator);
                conn.setOrderWatermark(maxWatermark);
                run.setWatermarkTo(maxWatermark);
            }
            return finishRun(run, partial ? PlatformSyncRun.Status.PARTIAL
                    : PlatformSyncRun.Status.SUCCEEDED,
                    truncated ? "分页未走完（守卫 " + guard + " 页），水位未推进" : null, operator);
        } catch (RuntimeException e) {
            // 深挖十二轮：整轮失败此前只落同步运行记录、不绑异常队列（与类注释
            // 「失败绑异常队列不静默」相悖，调度轮次失败无人可见）。同因去重在 raise 内。
            supportService.raise(tenantId, conn.getIntegrationConnectionId(), null, null,
                    IntegrationExceptionRecord.Type.CALLBACK_FAILED,
                    "平台订单拉取失败（" + conn.getPlatformCode() + "/" + conn.getShopCode()
                            + "）: " + e.getMessage(),
                    operator);
            return finishRun(run, PlatformSyncRun.Status.FAILED, e.getMessage(), operator);
        }
    }

    // ------------------------------------------------------------ webhook

    /**
     * webhook 摄入：边缘验签 → inbox 幂等（事件 id）→ 订单主题进池 /
     * 解绑主题清令牌。验签失败 401 且登记异常，不进业务队列。
     */
    @Transactional
    public WebhookReceipt receiveWebhook(String platformCode, String shopCode, String topic,
                                         String eventId, String signature, String rawBody) {
        PlatformConnection conn = connectionRepository
                .findByPlatformCodeAndShopCode(platformCode, shopCode == null ? "" : shopCode.toLowerCase())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "平台连接不存在: " + platformCode + "/" + shopCode));
        var adapter = registry.require(platformCode);
        String body = rawBody == null ? "" : rawBody;
        // custom app 连接以客户 app secret 验签（随店不同）；OAuth 走全局口径
        String connSecret = connectionService.webhookSecret(conn);
        boolean verified = connSecret != null
                ? adapter.verifyWebhookWithSecret(connSecret, conn.getShopCode(), topic,
                        signature, body)
                : adapter.verifyWebhook(conn.getShopCode(), topic, signature, body);
        if (!verified) {
            // D-64-01：登记走独立事务，401 抛出回滚本事务时异常落点不丢
            supportService.raiseIndependent(conn.getTenantId(), conn.getIntegrationConnectionId(),
                    null, null,
                    IntegrationExceptionRecord.Type.VALIDATION_FAILED,
                    "平台 webhook 验签失败（" + platformCode + "/" + topic + "），已拒绝摄入",
                    "platform-webhook");
            throw new BizException(ErrorCode.AUTH_FAILED, "webhook 签名校验失败");
        }
        // 深挖十八轮：webhook 此前不查连接状态——解绑/未授权/暂停连接的订单
        // webhook 仍进池甚至自动放行。非 AUTHORIZED 只放行解绑主题，其余
        // 明示忽略 + 异常队列落点（停新同步口径与拉单/ERP 入站一致）。
        if (conn.getStatus() != PlatformConnection.Status.AUTHORIZED
                && !adapter.isDeauthorizationEvent(topic)) {
            supportService.raiseIndependent(conn.getTenantId(), conn.getIntegrationConnectionId(),
                    null, null,
                    IntegrationExceptionRecord.Type.VALIDATION_FAILED,
                    "平台 webhook 连接非已授权状态（" + platformCode + "/" + conn.getShopCode()
                            + " 状态=" + conn.getStatus() + " 主题=" + topic + "），已忽略摄入",
                    "platform-webhook");
            return new WebhookReceipt("IGNORED_UNAUTHORIZED", topic, null, null, false);
        }
        String dedupKey = "WH:" + conn.getId() + ":" + (eventId == null || eventId.isBlank()
                ? CredentialCipher.fingerprint(body).substring(0, 32) : eventId.trim());
        if (messageRepository.findByTenantIdAndDedupKey(conn.getTenantId(), dedupKey).isPresent()) {
            return new WebhookReceipt("DUPLICATE", topic, null, null, true);
        }
        IntegrationMessage inbox = new IntegrationMessage();
        inbox.setTenantId(conn.getTenantId());
        inbox.setDirection(IntegrationMessage.Direction.INBOUND);
        inbox.setConnectionId(conn.getIntegrationConnectionId());
        inbox.setMessageType("PLATFORM_WEBHOOK:" + topic);
        inbox.setDedupKey(dedupKey);
        inbox.setExternalRef(eventId);
        inbox.setStatus(IntegrationMessage.Status.RECEIVED);
        inbox.setPayloadJson(body.length() > 8000 ? body.substring(0, 8000) : body);
        inbox.setPayloadFingerprint(CredentialCipher.fingerprint(body));
        inbox.setCreatedBy("platform-webhook");
        inbox.setUpdatedBy("platform-webhook");
        inbox = messageRepository.save(inbox);

        WebhookReceipt receipt;
        try {
        if (adapter.isDeauthorizationEvent(topic)) {
            connectionService.disconnect(conn.getTenantId(), conn.getId(), "platform-webhook",
                    "平台解绑/卸载事件: " + topic);
            receipt = new WebhookReceipt("DEAUTHORIZED", topic, null, null, false);
        } else {
            PlatformCanonical.PlatformOrderRecord record = adapter.parseWebhookOrder(topic, body);
            if (record == null) {
                receipt = new WebhookReceipt("IGNORED_TOPIC", topic, null, null, false);
            } else {
                PlatformSyncRun run = startRun(conn, PlatformSyncRun.RunType.WEBHOOK,
                        "platform-webhook");
                run.setFetched(1);
                OrderPoolService.PushReceipt pushed = ingest(conn, record, body, run,
                        "platform-webhook");
                finishRun(run, run.getRejected() > 0 ? PlatformSyncRun.Status.PARTIAL
                        : PlatformSyncRun.Status.SUCCEEDED, null, "platform-webhook");
                receipt = new WebhookReceipt(pushed == null ? "EXCLUDED" : pushed.outcome(), topic,
                        pushed == null ? null : pushed.poolDocNo(),
                        pushed == null ? null : pushed.status(), pushed != null && pushed.duplicate());
            }
        }
        } catch (RuntimeException e) {
            // 深挖十二轮：验签后解析/摄入失败此前随事务回滚 inbox 且无任何落点
            // （平台重试前本地不可见、无责任人）。独立事务登记异常后原样抛出：
            // inbox 回滚使平台重试可重新摄入（业务身份键防重复进池），
            // 异常同因去重防重试刷屏。
            supportService.raiseIndependent(conn.getTenantId(), conn.getIntegrationConnectionId(),
                    null, null,
                    IntegrationExceptionRecord.Type.VALIDATION_FAILED,
                    "平台 webhook 摄入失败（" + platformCode + "/" + topic + "）: " + e.getMessage(),
                    "platform-webhook");
            throw e;
        }
        inbox.setStatus(IntegrationMessage.Status.PROCESSED);
        inbox.setOutcome(receipt.outcome());
        inbox.setUpdatedBy("platform-webhook");
        messageRepository.save(inbox);
        return receipt;
    }

    // ------------------------------------------------------------ 库存回写

    /**
     * 库存回写一轮：映射 × 位置逐项算目标量（比例向下取整/固定值/
     * 临界兜底，规格 §11.1.6.1）→ 适配器绝对量设置。
     * 未启用同步明示 SKIPPED，不假报已同步。
     */
    public PlatformSyncRun pushInventory(Long tenantId, Long connectionId, String operator) {
        PlatformConnection conn = connectionService.get(tenantId, connectionId);
        PlatformSyncRun run = startRun(conn, PlatformSyncRun.RunType.INVENTORY_PUSH, operator);
        if (!conn.isInventorySyncEnabled()) {
            return finishRun(run, PlatformSyncRun.Status.SKIPPED,
                    "店铺库存同步开关未启用（规格 §11.1.3 店铺级开关）", operator);
        }
        // 深挖五十一轮（§149 库存推送假成功销项）：无 SKU/位置映射时
        // 整轮零回写，此前报 SUCCEEDED 并刷新 lastInventorySyncAt
        // （且先取令牌，无令牌时整轮失败落点 connection_id 空变 500）。
        // 现映射核查前置，明示 SKIPPED 不刷同步时间，同未启用口径。
        List<PlatformLocationMapping> locations = locationMappingRepository
                .findByTenantIdAndPlatformConnectionId(tenantId, connectionId).stream()
                .filter(m -> m.getStatus() == PlatformLocationMapping.Status.ACTIVE).toList();
        List<PlatformSkuMapping> skus = skuMappingRepository
                .findByTenantIdAndPlatformConnectionId(tenantId, connectionId).stream()
                .filter(m -> m.getStatus() == PlatformSkuMapping.Status.ACTIVE
                        && m.getProductId() != null).toList();
        if (locations.isEmpty() || skus.isEmpty()) {
            return finishRun(run, PlatformSyncRun.Status.SKIPPED,
                    "库存回写缺映射（位置映射 " + locations.size() + " 条、SKU 映射 "
                            + skus.size() + " 条），未同步不假报成功", operator);
        }
        try {
            String token = connectionService.accessToken(conn);
            var adapter = registry.require(conn.getPlatformCode());
            for (PlatformLocationMapping location : locations) {
                for (PlatformSkuMapping sku : skus) {
                    run.setFetched(run.getFetched() + 1);
                    int available = Math.max(0, inventoryQueryService.stockOf(tenantId,
                            conn.getCustomerId(), location.getWarehouseId(), sku.getProductId())
                            .positiveAvailable());
                    Integer target = targetQty(conn, available);
                    if (target == null) {
                        run.setExcluded(run.getExcluded() + 1);
                        continue;
                    }
                    try {
                        adapter.setStock(PlatformConnectionService.shopRef(conn), token,
                                new PlatformCanonical.InventoryLevelCommand(sku.getPlatformSku(),
                                        sku.getPlatformInventoryItemId(),
                                        location.getPlatformLocationId(), target));
                        run.setAccepted(run.getAccepted() + 1);
                    } catch (RuntimeException e) {
                        run.setRejected(run.getRejected() + 1);
                        supportService.raise(tenantId, conn.getIntegrationConnectionId(), null,
                                location.getWarehouseId(),
                                IntegrationExceptionRecord.Type.CALLBACK_FAILED,
                                "库存回写失败（" + sku.getPlatformSku() + "@"
                                        + location.getPlatformLocationId() + "）: " + e.getMessage(),
                                operator);
                    }
                }
            }
            Instant syncAt = Instant.now();
            connectionRepository.touchInventorySync(conn.getId(), syncAt, operator);
            conn.setLastInventorySyncAt(syncAt);
            return finishRun(run, run.getRejected() > 0 ? PlatformSyncRun.Status.PARTIAL
                    : PlatformSyncRun.Status.SUCCEEDED,
                    run.getRejected() > 0
                            ? run.getRejected() + " 项库存回写失败，逐项根因见接口异常队列"
                            : null, operator);
        } catch (RuntimeException e) {
            // 深挖十二轮：整轮失败（取令牌/适配器缺失等）同拉单口径绑异常队列，
            // 不只落同步运行记录静默（逐项 setStock 失败原本已逐项落点）。
            supportService.raise(tenantId, conn.getIntegrationConnectionId(), null, null,
                    IntegrationExceptionRecord.Type.CALLBACK_FAILED,
                    "平台库存回写整轮失败（" + conn.getPlatformCode() + "/" + conn.getShopCode()
                            + "）: " + e.getMessage(),
                    operator);
            return finishRun(run, PlatformSyncRun.Status.FAILED, e.getMessage(), operator);
        }
    }

    /** 目标量公式（规格 §11.1.6.1）；null = 临界兜底「不同步」。 */
    static Integer targetQty(PlatformConnection conn, int positiveAvailable) {
        if (conn.getInventoryMode() == PlatformConnection.InventoryMode.FIXED) {
            return Math.max(0, conn.getFixedQty());
        }
        int scaled = (int) Math.floor(positiveAvailable * conn.getSyncRatioPercent() / 100.0);
        if (scaled <= conn.getThresholdQty()) {
            return switch (conn.getThresholdAction()) {
                case SKIP -> null;
                case SYNC_SYSTEM -> positiveAvailable;
                case SYNC_FIXED -> Math.max(0, conn.getFixedQty());
            };
        }
        return scaled;
    }

    // ------------------------------------------------------------ 发货确认

    /** 发货确认 + tracking 回传（骨架手动触发面；出库完成自动触发登记接续）。 */
    public PlatformSyncRun confirmShipment(Long tenantId, Long connectionId,
                                           PlatformCanonical.ShipmentConfirmation confirmation,
                                           String operator) {
        PlatformConnection conn = connectionService.get(tenantId, connectionId);
        // 深挖二十五轮：sync run 起止与审计走独立短事务，适配器调用在事务外
        // （afterCommit 同步尚绑定时 REQUIRED save/audit 会误 join 无事务同步
        // 静默丢失；长事务包 HTTP 亦为 lease-CAS 整包 B 要消除的形态）
        PlatformSyncRun run = newTx.execute(st -> {
            PlatformSyncRun r = startRun(conn, PlatformSyncRun.RunType.FULFILLMENT_CONFIRM,
                    operator);
            r.setFetched(1);
            return runRepository.save(r);
        });
        try {
            String token = connectionService.accessToken(conn);
            registry.require(conn.getPlatformCode()).confirmShipment(
                    PlatformConnectionService.shopRef(conn), token, confirmation);
            return newTx.execute(st -> {
                run.setAccepted(1);
                auditService.record(tenantId, "EMPLOYEE", operator,
                        "PLATFORM_SHIPMENT_CONFIRMED",
                        "PlatformConnection", String.valueOf(conn.getId()),
                        "platformOrder=" + confirmation.platformOrderId()
                                + " tracking=" + confirmation.trackingNo());
                return finishRun(run, PlatformSyncRun.Status.SUCCEEDED, null, operator);
            });
        } catch (RuntimeException e) {
            // 深挖二十五轮：raiseIndependent 独立事务——自动确认改事务外
            // 调用后 afterCommit 同步尚绑定，REQUIRED raise 会误 join 无
            // 事务同步致落点丢失；独立登记亦防调用方回滚吞落点（D-64-01）
            supportService.raiseIndependent(tenantId, conn.getIntegrationConnectionId(), null, null,
                    IntegrationExceptionRecord.Type.CALLBACK_FAILED,
                    "发货确认回传失败（" + confirmation.platformOrderId() + "）: " + e.getMessage(),
                    operator);
            return newTx.execute(st -> {
                run.setRejected(1);
                return finishRun(run, PlatformSyncRun.Status.FAILED, e.getMessage(), operator);
            });
        }
    }

    @Transactional(readOnly = true)
    public List<PlatformSyncRun> runs(Long tenantId, Long connectionId) {
        connectionService.get(tenantId, connectionId); // 不存在连接明示 404，不静默回空清单（矩阵四批 B 组实测）
        return runRepository.findByTenantIdAndPlatformConnectionIdOrderByIdDesc(tenantId,
                connectionId);
    }

    /** 调度面：逐租户授权连接拉单 + 库存回写（总开关默认关，部署开启）。 */
    public int syncTenant(Long tenantId, String operator) {
        int count = 0;
        for (PlatformConnection conn : connectionRepository.findByTenantIdAndStatus(tenantId,
                PlatformConnection.Status.AUTHORIZED)) {
            // 深挖十二轮逐连接隔离：pull/push 内部已吞业务异常，但取连接/建运行
            // 记录等前置失败会抛出——此前一店前置失败拖死本租户其余店铺整轮同步。
            try {
                pullOrders(tenantId, conn.getId(), operator);
                if (conn.isInventorySyncEnabled()) {
                    pushInventory(tenantId, conn.getId(), operator);
                }
                count++;
            } catch (RuntimeException e) {
                supportService.raise(tenantId, conn.getIntegrationConnectionId(), null, null,
                        IntegrationExceptionRecord.Type.CALLBACK_FAILED,
                        "平台同步调度失败（" + conn.getPlatformCode() + "/" + conn.getShopCode()
                                + "）: " + e.getMessage(),
                        operator);
            }
        }
        return count;
    }

    // ------------------------------------------------------------ 摄入共用

    private OrderPoolService.PushReceipt ingest(PlatformConnection conn,
                                                PlatformCanonical.PlatformOrderRecord record,
                                                String rawBody, PlatformSyncRun run,
                                                String operator) {
        if (record.cancelled()) {
            // 深挖二十一轮取消传播：此前取消单被硬排除门挡在门外或判重
            // 吞掉，存量池单永不更新。无存量只计数排除；有存量走既有
            // 取消状态机（未放行取消/草稿连带）；已放行回 CANCEL_REJECTED
            // 绑异常队列人工截单出清（自动截单口径待总控裁定）。
            IntegrationConnection backing = backingService.get(conn.getTenantId(),
                    conn.getIntegrationConnectionId());
            OrderPoolService.PushReceipt receipt;
            try {
                receipt = poolService.cancel(backing, record.platformOrderId(), operator);
            } catch (BizException e) {
                if (e.errorCode() == ErrorCode.NOT_FOUND) {
                    run.setExcluded(run.getExcluded() + 1);
                    return null;
                }
                throw e;
            }
            if ("CANCEL_REJECTED".equals(receipt.outcome())) {
                run.setRejected(run.getRejected() + 1);
                supportService.raiseIndependent(conn.getTenantId(),
                        conn.getIntegrationConnectionId(), null, null,
                        IntegrationExceptionRecord.Type.RELEASE_BLOCKED,
                        "平台已取消但订单已提交仓库（" + conn.getPlatformCode() + "/"
                                + conn.getShopCode() + " 单 " + record.platformOrderId()
                                + " 池单 " + receipt.poolDocNo()
                                + "），须人工走截单出清",
                        operator);
            } else {
                run.setAccepted(run.getAccepted() + 1);
            }
            return receipt;
        }
        if (!record.fulfillable()) {
            // 平台仓单/他人位置硬排除（规格 §11.1.4.3）：计数留痕，不进池
            run.setExcluded(run.getExcluded() + 1);
            return null;
        }
        IntegrationConnection backing = backingService.get(conn.getTenantId(),
                conn.getIntegrationConnectionId());
        String warehouseCode = resolveWarehouseCode(conn, record.platformLocationId());
        List<OrderPoolService.PushLine> lines = record.lines().stream()
                .map(l -> new OrderPoolService.PushLine(l.externalSku(), l.qty(), l.declaredName(),
                        null, null, null, null, l.declaredUnitPrice()))
                .toList();
        var cmd = new OrderPoolService.PushOrderCommand(
                record.platformOrderId(),
                conn.getPlatformCode() + ":" + conn.getShopCode() + ":" + record.platformOrderId(),
                record.platformOrderNo(), conn.getShopCode(),
                warehouseCode, conn.getDefaultChannelCode(),
                record.recipientName(), record.recipientCountry(), record.recipientState(),
                record.recipientCity(), record.recipientAddress(), record.recipientZip(),
                record.declaredAmount(), record.declaredCurrency(), lines,
                record.platformFulfillmentRef(),
                // 规则引擎匹配事实（TC-WP10-012）：适配器 extAttrs 标准键透传
                record.extAttrs());
        String payload = rawBody != null ? rawBody
                : "platformOrderId=" + record.platformOrderId()
                        + " rawStatus=" + record.rawStatus();
        OrderPoolService.PushReceipt receipt = poolService.push(backing, cmd, payload);
        switch (receipt.outcome()) {
            case "ACCEPTED" -> run.setAccepted(run.getAccepted() + 1);
            case "ACCEPTED_HELD" -> run.setHeld(run.getHeld() + 1);
            case "DUPLICATE", "DUPLICATE_CONFLICT" -> run.setDuplicates(run.getDuplicates() + 1);
            default -> run.setRejected(run.getRejected() + 1);
        }
        return receipt;
    }

    private String resolveWarehouseCode(PlatformConnection conn, String platformLocationId) {
        if (platformLocationId == null || platformLocationId.isBlank()) {
            return null;
        }
        return locationMappingRepository
                .findByTenantIdAndPlatformConnectionIdAndPlatformLocationId(conn.getTenantId(),
                        conn.getId(), platformLocationId)
                .filter(m -> m.getStatus() == PlatformLocationMapping.Status.ACTIVE)
                .flatMap(m -> warehouseRepository.findByTenantIdAndId(conn.getTenantId(),
                        m.getWarehouseId()))
                .map(w -> w.getCode())
                .orElse(platformLocationId);
    }

    private PlatformSyncRun startRun(PlatformConnection conn, PlatformSyncRun.RunType type,
                                     String operator) {
        PlatformSyncRun run = new PlatformSyncRun();
        run.setTenantId(conn.getTenantId());
        run.setPlatformConnectionId(conn.getId());
        run.setRunType(type);
        run.setCreatedBy(operator);
        run.setUpdatedBy(operator);
        return runRepository.save(run);
    }

    private PlatformSyncRun finishRun(PlatformSyncRun run, PlatformSyncRun.Status status,
                                      String error, String operator) {
        run.setStatus(status);
        run.setErrorMessage(error == null ? null
                : error.length() > 1000 ? error.substring(0, 1000) : error);
        run.setFinishedAt(Instant.now());
        run.setUpdatedBy(operator);
        return runRepository.save(run);
    }
}
