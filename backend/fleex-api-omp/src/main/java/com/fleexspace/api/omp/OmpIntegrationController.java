package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.OmpActorResolver;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.integration.canonical.IntegrationCanonical;
import com.fleexspace.integration.domain.IntegrationConnection;
import com.fleexspace.integration.domain.IntegrationExceptionRecord;
import com.fleexspace.integration.domain.IntegrationMessage;
import com.fleexspace.integration.domain.IntegrationPairing;
import com.fleexspace.integration.domain.ForecastPoolEntry;
import com.fleexspace.integration.domain.ForecastPoolLine;
import com.fleexspace.integration.domain.OrderPoolEntry;
import com.fleexspace.integration.domain.OrderPoolLine;
import com.fleexspace.integration.service.IntegrationConnectionService;
import com.fleexspace.integration.service.IntegrationOutboxService;
import com.fleexspace.integration.service.IntegrationSupportService;
import com.fleexspace.integration.service.ForecastPoolService;
import com.fleexspace.integration.service.OrderPoolService;
import com.fleexspace.integration.service.PlatformAutoConfirmService;
import com.fleexspace.integration.service.PlatformInventoryAutoPushService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

/**
 * OMP：工具模块 · 接口推送记录（OMP-11.7）下的对接管理面（对接一期，
 * 架构设计 2026-12-13 §4.1 运维面）：连接管理（运营审核开通定案③）、
 * 配对中心、订单池/预报池放行、接口异常队列、inbox/outbox 记录与死信重放。
 * 权限挂点 OMP-11.7（既有菜单枚举位）；凭证 secret 永不回显，
 * 仅开通/轮换响应出现一次。契约 OMP v1.0.27 新增，运营拒绝 v1.0.28 补齐，
 * 预报池管理面 v1.0.32 新增（盘点 A2）。
 */
@RestController
@RequestMapping("/api/omp/integration")
public class OmpIntegrationController {

    private final IntegrationConnectionService connectionService;
    private final IntegrationSupportService supportService;
    private final OrderPoolService poolService;
    private final ForecastPoolService forecastPoolService;
    private final IntegrationOutboxService outboxService;
    private final PlatformAutoConfirmService autoConfirmService;
    private final PlatformInventoryAutoPushService inventoryAutoPushService;
    private final OmpActorResolver actorResolver;

    public OmpIntegrationController(IntegrationConnectionService connectionService,
                                    IntegrationSupportService supportService,
                                    OrderPoolService poolService,
                                    ForecastPoolService forecastPoolService,
                                    IntegrationOutboxService outboxService,
                                    PlatformAutoConfirmService autoConfirmService,
                                    PlatformInventoryAutoPushService inventoryAutoPushService,
                                    OmpActorResolver actorResolver) {
        this.connectionService = connectionService;
        this.supportService = supportService;
        this.poolService = poolService;
        this.forecastPoolService = forecastPoolService;
        this.outboxService = outboxService;
        this.autoConfirmService = autoConfirmService;
        this.inventoryAutoPushService = inventoryAutoPushService;
        this.actorResolver = actorResolver;
    }

    private OmpActorResolver.Actor actor(Long tenantId, String authorization) {
        OmpActorResolver.Actor actor = actorResolver.resolve(tenantId, authorization);
        actor.require(actor.covers("OMP-11.7"), "无接口推送记录/对接管理权限");
        return actor;
    }

    // ------------------------------------------------------------ 连接

    public record ConnectionView(Long id, Long customerId, String sourceSystemCode,
                                 String adapterId, String role, String authType,
                                 String environment, String status, String settlementMode,
                                 String appKey, String callbackUrl, boolean directRelease,
                                 List<Long> warehouseIds, String capabilityJson,
                                 String approvedBy, Instant approvedAt, String remark,
                                 Instant createdAt, Instant updatedAt) {
    }

    private ConnectionView view(Long tenantId, IntegrationConnection conn) {
        return new ConnectionView(conn.getId(), conn.getCustomerId(), conn.getSourceSystemCode(),
                conn.getAdapterId(), conn.getRole().name(), conn.getAuthType().name(),
                conn.getEnvironment().name(), conn.getStatus().name(),
                conn.getSettlementMode().name(), conn.getAppKey(), conn.getCallbackUrl(),
                conn.isDirectRelease(), connectionService.warehouseScope(tenantId, conn.getId()),
                conn.getCapabilityJson(), conn.getApprovedBy(), conn.getApprovedAt(),
                conn.getRemark(), conn.getCreatedAt(), conn.getUpdatedAt());
    }

    public record CreateConnectionRequest(
            @NotNull(message = "客户不能为空") Long customerId,
            @NotNull(message = "来源系统编码不能为空") String sourceSystemCode,
            IntegrationCanonical.Environment environment,
            List<Long> warehouseIds, boolean directRelease, String callbackUrl, String remark) {
    }

    public record CredentialView(ConnectionView connection, String appKey, String secret,
                                 String callbackSecret) {
    }

    public record UpdateConnectionRequest(Boolean directRelease, String callbackUrl,
                                          List<Long> warehouseIds) {
    }

    @PostMapping("/connections")
    public ApiResponse<ConnectionView> createConnection(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody CreateConnectionRequest req) {
        OmpActorResolver.Actor actor = actor(tenantId, authorization);
        IntegrationConnection conn = connectionService.create(tenantId,
                new IntegrationConnectionService.CreateConnectionCommand(req.customerId(),
                        req.sourceSystemCode(), req.environment(), req.warehouseIds(),
                        req.directRelease(), req.callbackUrl(), req.remark()),
                actor.account());
        return ApiResponse.ok(view(tenantId, conn));
    }

    @GetMapping("/connections")
    public ApiResponse<List<ConnectionView>> listConnections(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        actor(tenantId, authorization);
        return ApiResponse.ok(connectionService.list(tenantId).stream()
                .map(c -> view(tenantId, c)).toList());
    }

    /** 运营审核开通：secret 明文仅本响应出现一次。 */
    @PostMapping("/connections/{id}/approve")
    public ApiResponse<CredentialView> approveConnection(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id) {
        OmpActorResolver.Actor actor = actor(tenantId, authorization);
        var issued = connectionService.approve(tenantId, id, actor.account());
        return ApiResponse.ok(new CredentialView(view(tenantId, issued.connection()),
                issued.appKey(), issued.secret(), issued.callbackSecret()));
    }

    @PostMapping("/connections/{id}/rotate-secret")
    public ApiResponse<CredentialView> rotateSecret(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id) {
        OmpActorResolver.Actor actor = actor(tenantId, authorization);
        var issued = connectionService.rotateSecret(tenantId, id, actor.account());
        return ApiResponse.ok(new CredentialView(view(tenantId, issued.connection()),
                issued.appKey(), issued.secret(), issued.callbackSecret()));
    }

    @PostMapping("/connections/{id}/suspend")
    public ApiResponse<ConnectionView> suspendConnection(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id) {
        OmpActorResolver.Actor actor = actor(tenantId, authorization);
        return ApiResponse.ok(view(tenantId, connectionService.changeStatus(tenantId, id,
                IntegrationConnection.Status.SUSPENDED, actor.account())));
    }

    @PostMapping("/connections/{id}/activate")
    public ApiResponse<ConnectionView> activateConnection(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id) {
        OmpActorResolver.Actor actor = actor(tenantId, authorization);
        return ApiResponse.ok(view(tenantId, connectionService.changeStatus(tenantId, id,
                IntegrationConnection.Status.ACTIVE, actor.account())));
    }

    @PostMapping("/connections/{id}/disable")
    public ApiResponse<ConnectionView> disableConnection(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id) {
        OmpActorResolver.Actor actor = actor(tenantId, authorization);
        return ApiResponse.ok(view(tenantId, connectionService.changeStatus(tenantId, id,
                IntegrationConnection.Status.DISABLED, actor.account())));
    }

    @PutMapping("/connections/{id}")
    public ApiResponse<ConnectionView> updateConnection(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id,
            @Valid @RequestBody UpdateConnectionRequest req) {
        OmpActorResolver.Actor actor = actor(tenantId, authorization);
        return ApiResponse.ok(view(tenantId, connectionService.updateSettings(tenantId, id,
                req.directRelease(), req.callbackUrl(), req.warehouseIds(), actor.account())));
    }

    // ------------------------------------------------------------ 配对

    public record PairingView(Long id, Long connectionId, String pairingType, String externalCode,
                              Long internalRefId, String internalCode, String mappingType,
                              String status) {
        static PairingView of(IntegrationPairing p) {
            return new PairingView(p.getId(), p.getConnectionId(), p.getPairingType().name(),
                    p.getExternalCode(), p.getInternalRefId(), p.getInternalCode(),
                    p.getMappingType().name(), p.getStatus().name());
        }
    }

    public record UpsertPairingRequest(
            @NotNull(message = "配对类型不能为空") IntegrationPairing.PairingType pairingType,
            @NotNull(message = "外部编码不能为空") String externalCode,
            Long internalRefId, String internalCode) {
    }

    @PutMapping("/connections/{id}/pairings")
    public ApiResponse<PairingView> upsertPairing(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id,
            @Valid @RequestBody UpsertPairingRequest req) {
        OmpActorResolver.Actor actor = actor(tenantId, authorization);
        connectionService.get(tenantId, id);
        return ApiResponse.ok(PairingView.of(supportService.upsertPairing(tenantId, id,
                req.pairingType(), req.externalCode(), req.internalRefId(), req.internalCode(),
                actor.account())));
    }

    @GetMapping("/connections/{id}/pairings")
    public ApiResponse<List<PairingView>> listPairings(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id) {
        actor(tenantId, authorization);
        return ApiResponse.ok(supportService.listPairings(tenantId, id).stream()
                .map(PairingView::of).toList());
    }

    // ------------------------------------------------------------ 订单池

    public record PoolEntryView(Long id, String docNo, Long connectionId, Long customerId,
                                Long warehouseId, String externalOrderNo,
                                String businessIdentityKey, String platformOrderNo,
                                String storeCode, String status, String sourceType,
                                String executionType, String settlementMode,
                                String channelCode, String outboundDocNo, String holdReason,
                                Instant releasedAt, Instant shippedAt,
                                Instant createdAt, Instant updatedAt) {
        static PoolEntryView of(OrderPoolEntry e) {
            return new PoolEntryView(e.getId(), e.getDocNo(), e.getConnectionId(), e.getCustomerId(),
                    e.getWarehouseId(), e.getExternalOrderNo(), e.getBusinessIdentityKey(),
                    e.getPlatformOrderNo(), e.getStoreCode(), e.getStatus().name(),
                    e.getSourceType().name(), e.getExecutionType().name(),
                    e.getSettlementMode().name(), e.getChannelCode(), e.getOutboundDocNo(),
                    e.getHoldReason(), e.getReleasedAt(), e.getShippedAt(),
                    e.getCreatedAt(), e.getUpdatedAt());
        }
    }

    public record PoolLineView(Long id, String externalSku, Long productId, String systemSku,
                               int qty, String skuStatus) {
        static PoolLineView of(OrderPoolLine l) {
            return new PoolLineView(l.getId(), l.getExternalSku(), l.getProductId(),
                    l.getSystemSku(), l.getQty(), l.getSkuStatus().name());
        }
    }

    public record PoolDetailView(PoolEntryView entry, List<PoolLineView> lines) {
    }

    @GetMapping("/order-pool")
    public ApiResponse<List<PoolEntryView>> listPool(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam(required = false) OrderPoolEntry.Status status) {
        actor(tenantId, authorization);
        return ApiResponse.ok(poolService.list(tenantId, status).stream()
                .map(PoolEntryView::of).toList());
    }

    @GetMapping("/order-pool/{id}")
    public ApiResponse<PoolDetailView> poolDetail(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id) {
        actor(tenantId, authorization);
        OrderPoolService.PoolView view = poolService.getView(tenantId, id);
        return ApiResponse.ok(new PoolDetailView(PoolEntryView.of(view.entry()),
                view.lines().stream().map(PoolLineView::of).toList()));
    }

    @PostMapping("/order-pool/{id}/release")
    public ApiResponse<PoolEntryView> releasePool(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id) {
        OmpActorResolver.Actor actor = actor(tenantId, authorization);
        return ApiResponse.ok(PoolEntryView.of(poolService.release(tenantId, id, actor.account())));
    }

    public record RejectPoolRequest(
            @NotBlank(message = "拒绝原因不能为空")
            @Size(max = 512, message = "拒绝原因不能超过 512 字") String reason) {
    }

    /** 运营拒绝：待放行/挂起待审/放行受阻可拒绝（原因必填），终态不可逆。 */
    @PostMapping("/order-pool/{id}/reject")
    public ApiResponse<PoolEntryView> rejectPool(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id,
            @Valid @RequestBody RejectPoolRequest req) {
        OmpActorResolver.Actor actor = actor(tenantId, authorization);
        return ApiResponse.ok(PoolEntryView.of(
                poolService.reject(tenantId, id, req.reason(), actor.account())));
    }


    // ------------------------------------------------------------ 预报池（盘点 A2）

    public record ForecastPoolEntryView(Long id, String docNo, String forecastType,
                                        Long connectionId, Long customerId, Long warehouseId,
                                        String externalForecastNo, String businessIdentityKey,
                                        String status, String sourceType, String executionType,
                                        String settlementMode, String trackingNo,
                                        String arrivalType, String loadingType,
                                        java.time.LocalDate expectedArrivalDate, String returnType,
                                        String removalOrderNo, boolean fba, String documentDocNo,
                                        String holdReason, Instant releasedAt,
                                        Instant createdAt, Instant updatedAt) {
        static ForecastPoolEntryView of(ForecastPoolEntry e) {
            return new ForecastPoolEntryView(e.getId(), e.getDocNo(), e.getForecastType().name(),
                    e.getConnectionId(), e.getCustomerId(), e.getWarehouseId(),
                    e.getExternalForecastNo(), e.getBusinessIdentityKey(), e.getStatus().name(),
                    e.getSourceType().name(), e.getExecutionType().name(),
                    e.getSettlementMode().name(), e.getTrackingNo(), e.getArrivalType(),
                    e.getLoadingType(), e.getExpectedArrivalDate(), e.getReturnType(),
                    e.getRemovalOrderNo(), e.isFba(),
                    e.getDocumentDocNo(), e.getHoldReason(), e.getReleasedAt(),
                    e.getCreatedAt(), e.getUpdatedAt());
        }
    }

    public record ForecastPoolLineView(Long id, String externalSku, Long productId,
                                       String systemSku, int qty, String skuStatus) {
        static ForecastPoolLineView of(ForecastPoolLine l) {
            return new ForecastPoolLineView(l.getId(), l.getExternalSku(), l.getProductId(),
                    l.getSystemSku(), l.getQty(), l.getSkuStatus().name());
        }
    }

    public record ForecastPoolDetailView(ForecastPoolEntryView entry,
                                         List<ForecastPoolLineView> lines) {
    }

    @GetMapping("/forecast-pool")
    public ApiResponse<List<ForecastPoolEntryView>> listForecastPool(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam(required = false) ForecastPoolEntry.Status status,
            @RequestParam(required = false) ForecastPoolEntry.ForecastType forecastType) {
        actor(tenantId, authorization);
        return ApiResponse.ok(forecastPoolService.list(tenantId, status, forecastType).stream()
                .map(ForecastPoolEntryView::of).toList());
    }

    @GetMapping("/forecast-pool/{id}")
    public ApiResponse<ForecastPoolDetailView> forecastPoolDetail(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id) {
        actor(tenantId, authorization);
        ForecastPoolService.ForecastPoolView view = forecastPoolService.getView(tenantId, id);
        return ApiResponse.ok(new ForecastPoolDetailView(ForecastPoolEntryView.of(view.entry()),
                view.lines().stream().map(ForecastPoolLineView::of).toList()));
    }

    @PostMapping("/forecast-pool/{id}/release")
    public ApiResponse<ForecastPoolEntryView> releaseForecastPool(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id) {
        OmpActorResolver.Actor actor = actor(tenantId, authorization);
        return ApiResponse.ok(ForecastPoolEntryView.of(
                forecastPoolService.release(tenantId, id, actor.account())));
    }

    /** 运营拒绝预报：待放行/挂起待审/放行受阻可拒绝（原因必填），终态不可逆。 */
    @PostMapping("/forecast-pool/{id}/reject")
    public ApiResponse<ForecastPoolEntryView> rejectForecastPool(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id,
            @Valid @RequestBody RejectPoolRequest req) {
        OmpActorResolver.Actor actor = actor(tenantId, authorization);
        return ApiResponse.ok(ForecastPoolEntryView.of(
                forecastPoolService.reject(tenantId, id, req.reason(), actor.account())));
    }

    // ------------------------------------------------------------ 异常/消息

    public record ExceptionView(Long id, Long connectionId, Long poolEntryId,
                                Long forecastPoolEntryId, Long warehouseId,
                                String type, String reason, String status, String ownerAccount,
                                String resolvedBy, Instant resolvedAt, String resolution,
                                Instant createdAt) {
        static ExceptionView of(IntegrationExceptionRecord e) {
            return new ExceptionView(e.getId(), e.getConnectionId(), e.getPoolEntryId(),
                    e.getForecastPoolEntryId(), e.getWarehouseId(), e.getType().name(),
                    e.getReason(), e.getStatus().name(),
                    e.getOwnerAccount(), e.getResolvedBy(), e.getResolvedAt(), e.getResolution(),
                    e.getCreatedAt());
        }
    }

    public record ResolveExceptionRequest(String resolution) {
    }

    @GetMapping("/exceptions")
    public ApiResponse<List<ExceptionView>> listExceptions(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam(required = false) IntegrationExceptionRecord.Status status) {
        actor(tenantId, authorization);
        return ApiResponse.ok(supportService.listExceptions(tenantId, status).stream()
                .map(ExceptionView::of).toList());
    }

    @PostMapping("/exceptions/{id}/resolve")
    public ApiResponse<ExceptionView> resolveException(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id,
            @Valid @RequestBody(required = false) ResolveExceptionRequest req) {
        OmpActorResolver.Actor actor = actor(tenantId, authorization);
        return ApiResponse.ok(ExceptionView.of(supportService.resolve(tenantId, id,
                req == null ? null : req.resolution(), actor.account())));
    }

    public record MessageView(Long id, String direction, Long connectionId, String messageType,
                              Long poolEntryId, Long forecastPoolEntryId, String externalRef,
                              String status,
                              String outcome, int attempts, Instant nextRetryAt,
                              String lastError, String ownerAccount, Instant sentAt,
                              Instant createdAt) {
        static MessageView of(IntegrationMessage m) {
            return new MessageView(m.getId(), m.getDirection().name(), m.getConnectionId(),
                    m.getMessageType(), m.getPoolEntryId(), m.getForecastPoolEntryId(),
                    m.getExternalRef(),
                    m.getStatus().name(), m.getOutcome(), m.getAttempts(), m.getNextRetryAt(),
                    m.getLastError(), m.getOwnerAccount(), m.getSentAt(), m.getCreatedAt());
        }
    }

    @GetMapping("/messages")
    public ApiResponse<List<MessageView>> listMessages(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        actor(tenantId, authorization);
        return ApiResponse.ok(outboxService.list(tenantId).stream().map(MessageView::of).toList());
    }

    @PostMapping("/messages/{id}/replay")
    public ApiResponse<MessageView> replayMessage(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id) {
        OmpActorResolver.Actor actor = actor(tenantId, authorization);
        return ApiResponse.ok(MessageView.of(outboxService.replay(tenantId, id, actor.account())));
    }

    @PostMapping("/messages/{id}/abandon")
    public ApiResponse<MessageView> abandonMessage(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id) {
        OmpActorResolver.Actor actor = actor(tenantId, authorization);
        return ApiResponse.ok(MessageView.of(outboxService.abandon(tenantId, id, actor.account())));
    }

    /**
     * 手动冲刷回传 + 出库状态同步 + 到期平台发货确认（调度未开启时的
     * 运营触发面，D-69-01：确认重试不得只依赖默认 OFF 的调度主开关）。
     * sent 含本轮送达的平台发货确认与库存自动回写数（§108 预报费用同步同轮入队）。
     */
    @PostMapping("/dispatch")
    public ApiResponse<IntegrationOutboxService.DispatchResult> dispatch(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        OmpActorResolver.Actor actor = actor(tenantId, authorization);
        poolService.syncShipped(tenantId, actor.account());
        poolService.syncFeeDetails(tenantId, actor.account());
        forecastPoolService.syncForecastFeeDetails(tenantId, actor.account());
        int confirmationsSent = autoConfirmService.dispatchDueConfirmations(
                tenantId, actor.account())
                + inventoryAutoPushService.dispatchDueInventoryPushes(
                        tenantId, actor.account());
        IntegrationOutboxService.DispatchResult result =
                outboxService.dispatchDue(tenantId, actor.account());
        return ApiResponse.ok(new IntegrationOutboxService.DispatchResult(
                result.sent() + confirmationsSent, result.retried(),
                result.deadLettered(), result.waiting()));
    }
}
