package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.OmpActorResolver;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.integration.canonical.PlatformCanonical;
import com.fleexspace.integration.domain.PlatformConnection;
import com.fleexspace.integration.domain.PlatformLocationMapping;
import com.fleexspace.integration.domain.PlatformSkuMapping;
import com.fleexspace.integration.domain.PlatformSyncRun;
import com.fleexspace.integration.service.PlatformConnectionService;
import com.fleexspace.integration.service.PlatformHealthService;
import com.fleexspace.integration.service.PlatformSyncService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

/**
 * OMP 平台层管理面（D0017 B2，契约 OMP v1.0.37，权限挂点 OMP-11.7）：
 * 平台连接登记/授权发起/解绑、SKU 与位置映射、拉单/库存回写/
 * 发货确认手动触发、同步运行记录。令牌永不回显。
 */
@RestController
@RequestMapping("/api/omp/integration/platform-connections")
public class OmpPlatformController {

    private final PlatformConnectionService connectionService;
    private final PlatformSyncService syncService;
    private final PlatformHealthService healthService;
    private final OmpActorResolver actorResolver;

    public OmpPlatformController(PlatformConnectionService connectionService,
                                 PlatformSyncService syncService,
                                 PlatformHealthService healthService,
                                 OmpActorResolver actorResolver) {
        this.connectionService = connectionService;
        this.syncService = syncService;
        this.healthService = healthService;
        this.actorResolver = actorResolver;
    }

    private OmpActorResolver.Actor actor(Long tenantId, String authorization) {
        OmpActorResolver.Actor actor = actorResolver.resolve(tenantId, authorization);
        actor.require(actor.covers("OMP-11.7"), "无接口推送记录/对接管理权限");
        return actor;
    }

    public record PlatformConnectionView(Long id, Long customerId, String platformCode,
                                         String shopCode, String shopName, Long storeId,
                                         Long integrationConnectionId, String status,
                                         String authMethod, boolean hasWebhookSecret,
                                         String scopes, Instant tokenExpiresAt,
                                         Instant refreshExpiresAt, Instant authorizedAt,
                                         Instant orderWatermark, Instant lastInventorySyncAt,
                                         boolean inventorySyncEnabled, String inventoryMode,
                                         int syncRatioPercent, int fixedQty, int thresholdQty,
                                         String thresholdAction, String defaultChannelCode,
                                         String remark, Instant createdAt, Instant updatedAt) {
    }

    private static PlatformConnectionView view(PlatformConnection c) {
        return new PlatformConnectionView(c.getId(), c.getCustomerId(), c.getPlatformCode(),
                c.getShopCode(), c.getShopName(), c.getStoreId(), c.getIntegrationConnectionId(),
                c.getStatus().name(), c.getAuthMethod().name(), c.getWebhookSecretCipher() != null,
                c.getScopes(), c.getTokenExpiresAt(), c.getRefreshExpiresAt(),
                c.getAuthorizedAt(), c.getOrderWatermark(), c.getLastInventorySyncAt(),
                c.isInventorySyncEnabled(), c.getInventoryMode().name(), c.getSyncRatioPercent(),
                c.getFixedQty(), c.getThresholdQty(), c.getThresholdAction().name(),
                c.getDefaultChannelCode(), c.getRemark(), c.getCreatedAt(), c.getUpdatedAt());
    }

    public record CreateRequest(@NotNull(message = "客户不能为空") Long customerId,
                                @NotBlank(message = "平台编码不能为空") String platformCode,
                                @NotBlank(message = "店铺标识不能为空") String shopCode,
                                String shopName, Long storeId, List<Long> warehouseIds,
                                boolean directRelease, String defaultChannelCode, String remark) {
    }

    public record SyncSettingsRequest(Boolean inventorySyncEnabled,
                                      PlatformConnection.InventoryMode inventoryMode,
                                      Integer syncRatioPercent, Integer fixedQty,
                                      Integer thresholdQty,
                                      PlatformConnection.ThresholdAction thresholdAction,
                                      String defaultChannelCode) {
    }

    public record SkuMappingRequest(@NotBlank(message = "平台 SKU 不能为空") String platformSku,
                                    String platformProductId, String platformVariantId,
                                    String platformInventoryItemId, Long productId) {
    }

    public record LocationMappingRequest(
            @NotBlank(message = "平台位置标识不能为空") String platformLocationId,
            String platformLocationCode,
            @NotNull(message = "系统仓不能为空") Long warehouseId) {
    }

    public record ConfirmShipmentRequest(
            @NotBlank(message = "平台订单号不能为空") String platformOrderId,
            String platformFulfillmentRef, String carrierName,
            @NotBlank(message = "跟踪号不能为空") String trackingNo,
            boolean notifyCustomer) {
    }

    @PostMapping
    public ApiResponse<PlatformConnectionView> create(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody CreateRequest req) {
        var actor = actor(tenantId, authorization);
        return ApiResponse.ok(view(connectionService.create(tenantId,
                new PlatformConnectionService.CreateCommand(req.customerId(), req.platformCode(),
                        req.shopCode(), req.shopName(), req.storeId(), req.warehouseIds(),
                        req.directRelease(), req.defaultChannelCode(), req.remark()),
                actor.account())));
    }

    @GetMapping
    public ApiResponse<List<PlatformConnectionView>> list(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        actor(tenantId, authorization);
        return ApiResponse.ok(connectionService.list(tenantId).stream()
                .map(OmpPlatformController::view).toList());
    }

    @GetMapping("/{id}")
    public ApiResponse<PlatformConnectionView> get(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id) {
        actor(tenantId, authorization);
        return ApiResponse.ok(view(connectionService.get(tenantId, id)));
    }

    public record CustomTokenRequest(
            @NotBlank(message = "custom app access token 不能为空") String accessToken,
            String webhookSecret) {
    }

    /**
     * custom app token 录入（Justin 2026-12-15 定案：不是 public app，
     * 客户自建 custom app 交付 token）：校验通过即授权，token/secret
     * 密文落库永不回显；校验失败明示拒绝不落库。
     */
    @PostMapping("/{id}/connect-custom-token")
    public ApiResponse<PlatformConnectionView> connectCustomToken(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id, @Valid @RequestBody CustomTokenRequest req) {
        var actor = actor(tenantId, authorization);
        return ApiResponse.ok(view(connectionService.connectCustomToken(tenantId, id,
                req.accessToken(), req.webhookSecret(), actor.account())));
    }

    /** 发起授权：回跳转 URL（state 明文仅本响应，落库为哈希）。 */
    @PostMapping("/{id}/begin-authorization")
    public ApiResponse<PlatformCanonical.AuthorizationStart> beginAuthorization(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id) {
        var actor = actor(tenantId, authorization);
        return ApiResponse.ok(connectionService.beginAuthorization(tenantId, id, actor.account()));
    }

    @PostMapping("/{id}/disconnect")
    public ApiResponse<PlatformConnectionView> disconnect(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id) {
        var actor = actor(tenantId, authorization);
        return ApiResponse.ok(view(connectionService.disconnect(tenantId, id, actor.account(),
                "运营手动解绑")));
    }

    @PutMapping("/{id}/sync-settings")
    public ApiResponse<PlatformConnectionView> syncSettings(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id, @Valid @RequestBody SyncSettingsRequest req) {
        var actor = actor(tenantId, authorization);
        return ApiResponse.ok(view(connectionService.changeSyncSettings(tenantId, id,
                req.inventorySyncEnabled(), req.inventoryMode(), req.syncRatioPercent(),
                req.fixedQty(), req.thresholdQty(), req.thresholdAction(),
                req.defaultChannelCode(), actor.account())));
    }

    @GetMapping("/{id}/sku-mappings")
    public ApiResponse<List<PlatformSkuMapping>> skuMappings(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id) {
        actor(tenantId, authorization);
        return ApiResponse.ok(connectionService.skuMappings(tenantId, id));
    }

    @PutMapping("/{id}/sku-mappings")
    public ApiResponse<PlatformSkuMapping> upsertSkuMapping(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id, @Valid @RequestBody SkuMappingRequest req) {
        var actor = actor(tenantId, authorization);
        return ApiResponse.ok(connectionService.upsertSkuMapping(tenantId, id, req.platformSku(),
                req.platformProductId(), req.platformVariantId(), req.platformInventoryItemId(),
                req.productId(), actor.account()));
    }

    @GetMapping("/{id}/location-mappings")
    public ApiResponse<List<PlatformLocationMapping>> locationMappings(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id) {
        actor(tenantId, authorization);
        return ApiResponse.ok(connectionService.locationMappings(tenantId, id));
    }

    @PutMapping("/{id}/location-mappings")
    public ApiResponse<PlatformLocationMapping> upsertLocationMapping(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id, @Valid @RequestBody LocationMappingRequest req) {
        var actor = actor(tenantId, authorization);
        return ApiResponse.ok(connectionService.upsertLocationMapping(tenantId, id,
                req.platformLocationId(), req.platformLocationCode(), req.warehouseId(),
                actor.account()));
    }

    @PostMapping("/{id}/pull-orders")
    public ApiResponse<PlatformSyncRun> pullOrders(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id) {
        var actor = actor(tenantId, authorization);
        return ApiResponse.ok(syncService.pullOrders(tenantId, id, actor.account()));
    }

    @PostMapping("/{id}/push-inventory")
    public ApiResponse<PlatformSyncRun> pushInventory(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id) {
        var actor = actor(tenantId, authorization);
        return ApiResponse.ok(syncService.pushInventory(tenantId, id, actor.account()));
    }

    @PostMapping("/{id}/confirm-shipment")
    public ApiResponse<PlatformSyncRun> confirmShipment(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id, @Valid @RequestBody ConfirmShipmentRequest req) {
        var actor = actor(tenantId, authorization);
        return ApiResponse.ok(syncService.confirmShipment(tenantId, id,
                new PlatformCanonical.ShipmentConfirmation(req.platformOrderId(),
                        req.platformFulfillmentRef(), req.carrierName(), req.trackingNo(),
                        req.notifyCustomer(), List.of()),
                actor.account()));
    }

    /** 连接健康状态面（令牌临期/过期派生，令牌永不回显）。 */
    @GetMapping("/health")
    public ApiResponse<List<PlatformHealthService.ConnectionHealth>> health(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        actor(tenantId, authorization);
        return ApiResponse.ok(healthService.health(tenantId));
    }

    /** 手动健康巡检：临期/过期落异常队列（去重），过期置 AUTH_EXPIRED。 */
    @PostMapping("/health/patrol")
    public ApiResponse<PlatformHealthService.PatrolResult> patrol(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        var actor = actor(tenantId, authorization);
        return ApiResponse.ok(healthService.patrol(tenantId, actor.account()));
    }

    @GetMapping("/{id}/sync-runs")
    public ApiResponse<List<PlatformSyncRun>> syncRuns(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id) {
        actor(tenantId, authorization);
        return ApiResponse.ok(syncService.runs(tenantId, id));
    }
}
