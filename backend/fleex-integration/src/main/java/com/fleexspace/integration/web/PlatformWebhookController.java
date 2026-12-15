package com.fleexspace.integration.web;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.integration.canonical.PlatformCanonical;
import com.fleexspace.integration.domain.PlatformConnection;
import com.fleexspace.integration.service.PlatformAdapterRegistry;
import com.fleexspace.integration.service.PlatformConnectionService;
import com.fleexspace.integration.service.PlatformSyncService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 平台层对外入站面（契约 integration v1.3.0，D0017 B2）：
 * OAuth 授权回调 + webhook 接收。路径与三端业务面隔离；
 * webhook 头按平台约定透传（Shopify: X-Shopify-Shop-Domain /
 * X-Shopify-Topic / X-Shopify-Webhook-Id / X-Shopify-Hmac-Sha256），
 * 验签算法在适配器内，通用层只收标准头组。
 */
@RestController
@RequestMapping("/openapi/v1")
public class PlatformWebhookController {

    public record OAuthCallbackView(Long platformConnectionId, String platformCode,
                                    String shopCode, String status) {
    }

    private final PlatformConnectionService connectionService;
    private final PlatformSyncService syncService;
    private final PlatformAdapterRegistry registry;

    public PlatformWebhookController(PlatformConnectionService connectionService,
                                     PlatformSyncService syncService,
                                     PlatformAdapterRegistry registry) {
        this.connectionService = connectionService;
        this.syncService = syncService;
        this.registry = registry;
    }

    /** OAuth 授权回调：code + state + shop 换令牌（state 哈希校验在服务层）。 */
    @GetMapping("/platform-oauth/{platformCode}/callback")
    public ApiResponse<OAuthCallbackView> oauthCallback(
            @PathVariable String platformCode,
            @RequestParam String code,
            @RequestParam String state,
            @RequestParam String shop) {
        PlatformConnection conn = connectionService.completeAuthorization(
                platformCode, shop, code, state);
        return ApiResponse.ok(new OAuthCallbackView(conn.getId(), conn.getPlatformCode(),
                conn.getShopCode(), conn.getStatus().name()));
    }

    /** webhook 接收：验签 → inbox 幂等 → 进池/解绑，重复事件回 duplicate。 */
    @PostMapping("/platform-webhooks/{platformCode}")
    public ApiResponse<PlatformSyncService.WebhookReceipt> webhook(
            @PathVariable String platformCode,
            @RequestHeader Map<String, String> headers,
            @RequestBody(required = false) String rawBody) {
        String shop = firstHeader(headers, "x-shopify-shop-domain", "x-platform-shop");
        String topic = firstHeader(headers, "x-shopify-topic", "x-platform-topic");
        String eventId = firstHeader(headers, "x-shopify-webhook-id", "x-platform-event-id");
        String signature = firstHeader(headers, "x-shopify-hmac-sha256", "x-platform-signature");
        String body = rawBody == null ? "" : rawBody;
        // 信封不在标准头的平台（TikTok Shop：载荷体 type/shop_id +
        // Authorization 头）由适配器解析，通用层只认标准信封对象
        if (registry.supports(platformCode)) {
            PlatformCanonical.WebhookEnvelope envelope =
                    registry.require(platformCode).parseWebhookEnvelope(headers, body);
            if (envelope != null) {
                shop = envelope.shopCode() != null ? envelope.shopCode() : shop;
                topic = envelope.topic() != null ? envelope.topic() : topic;
                eventId = envelope.eventId() != null ? envelope.eventId() : eventId;
                signature = envelope.signature() != null ? envelope.signature() : signature;
            }
        }
        return ApiResponse.ok(syncService.receiveWebhook(platformCode, shop, topic, eventId,
                signature, body));
    }

    private static String firstHeader(Map<String, String> headers, String... names) {
        for (String name : names) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if (e.getKey().equalsIgnoreCase(name)) {
                    return e.getValue();
                }
            }
        }
        return null;
    }
}
