package com.fleexspace.integration.adapters.tiktok;

import com.fleexspace.integration.canonical.PlatformCanonical;
import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TikTok Shop 适配器替身测试（D0017 B2 序列第二位）：载荷形态按
 * 第三方转述（调研 route1 §2，官方文档未取回、全部未核实），
 * 不接真实平台账号、不冒充已联通；Partner Center 登录态复核后
 * 逐项对齐字段与签名。
 */
class TikTokShopPlatformAdapterTest {

    static final class FakeTransport implements TikTokTransport {
        final List<String> methods = new ArrayList<>();
        final List<String> urls = new ArrayList<>();
        final List<String> bodies = new ArrayList<>();
        final List<Map<String, String>> headers = new ArrayList<>();
        final Queue<String> responses = new ArrayDeque<>();

        @Override
        public String request(String method, String url, Map<String, String> headers,
                              String jsonBody) {
            methods.add(method);
            urls.add(url);
            bodies.add(jsonBody);
            this.headers.add(headers);
            return responses.isEmpty() ? "{}" : responses.poll();
        }
    }

    private final FakeTransport transport = new FakeTransport();
    private final TikTokShopPlatformAdapter adapter = new TikTokShopPlatformAdapter(transport,
            "app-key-1", "app-secret-1", "service-1",
            "https://services.tiktokshop.com", "https://auth.tiktok-shops.com",
            "https://open-api.tiktokglobalshop.com");
    private final PlatformCanonical.ShopRef shop =
            new PlatformCanonical.ShopRef("tiktok_shop", "7490000000000000001", "Demo Shop");

    @Test
    void authorizeUrlAndTokenExchangeAndRefresh() {
        String url = adapter.buildAuthorizeUrl(shop, "state-1");
        assertTrue(url.startsWith("https://services.tiktokshop.com/open/authorize?"), url);
        assertTrue(url.contains("service_id=service-1"), url);
        assertTrue(url.contains("state=state-1"), url);

        long accessExp = Instant.now().getEpochSecond() + 7 * 24 * 3600;
        long refreshExp = Instant.now().getEpochSecond() + 90L * 24 * 3600;
        transport.responses.add("{\"code\":0,\"message\":\"Success\",\"data\":{"
                + "\"access_token\":\"at-1\",\"refresh_token\":\"rt-1\","
                + "\"access_token_expire_in\":" + accessExp + ","
                + "\"refresh_token_expire_in\":" + refreshExp + ","
                + "\"granted_scopes\":[\"seller.order.info\",\"seller.fulfillment.basic\"]}}");
        var tokens = adapter.exchangeCode(shop, "code-1");
        assertEquals("at-1", tokens.accessToken());
        assertEquals("rt-1", tokens.refreshToken());
        assertEquals(accessExp, tokens.accessExpiresAt().getEpochSecond());
        assertEquals(refreshExp, tokens.refreshExpiresAt().getEpochSecond());
        assertEquals("seller.order.info,seller.fulfillment.basic", tokens.scopes());
        assertTrue(transport.urls.get(0).contains("/api/v2/token/get"), transport.urls.get(0));
        assertTrue(transport.urls.get(0).contains("auth_code=code-1"), transport.urls.get(0));
        assertTrue(transport.urls.get(0).contains("grant_type=authorized_code"),
                transport.urls.get(0));

        transport.responses.add("{\"code\":0,\"data\":{\"access_token\":\"at-2\","
                + "\"refresh_token\":\"rt-2\",\"access_token_expire_in\":" + accessExp + "}}");
        var refreshed = adapter.refreshTokens(shop, "rt-1");
        assertEquals("at-2", refreshed.accessToken());
        assertTrue(transport.urls.get(1).contains("/api/v2/token/refresh"), transport.urls.get(1));
        assertTrue(transport.urls.get(1).contains("grant_type=refresh_token"),
                transport.urls.get(1));

        // 平台业务错误码明示抛出，不吞
        transport.responses.add("{\"code\":36009004,\"message\":\"invalid auth code\"}");
        var ex = assertThrows(TikTokTransport.TikTokApiException.class,
                () -> adapter.exchangeCode(shop, "bad"));
        assertTrue(ex.getMessage().contains("36009004"), ex.getMessage());
    }

    @Test
    void unconfiguredCredentialsRefusedExplicitly() {
        var bare = new TikTokShopPlatformAdapter(transport, "", "", "",
                "https://services.tiktokshop.com", "https://auth.tiktok-shops.com",
                "https://open-api.tiktokglobalshop.com");
        var ex = assertThrows(PlatformCanonical.PlatformNotConfiguredException.class,
                () -> bare.buildAuthorizeUrl(shop, "s"));
        assertTrue(ex.getMessage().contains("TikTok Shop 应用凭证未配置"), ex.getMessage());
        assertFalse(bare.verifyWebhook(shop.shopCode(), "ORDER_STATUS_CHANGE", "sig", "{}"));
        assertFalse(adapter.supportsCustomToken());
    }

    @Test
    void requestSigningDeterministic() {
        // 签名口径（第三方转述，未核实）：secret + path + 参数 k+v 升序拼接
        // + body + secret，HMAC-SHA256 hex；sign/access_token 不入签
        String sign = TikTokShopPlatformAdapter.sign("app-secret-1",
                "/order/202309/orders/search",
                Map.of("app_key", "app-key-1", "timestamp", "1700000000",
                        "shop_cipher", "cipher-1", "sign", "ignored",
                        "access_token", "ignored"),
                "{\"page_size\":100}");
        String plain = "app-secret-1/order/202309/orders/search"
                + "app_keyapp-key-1shop_ciphercipher-1timestamp1700000000"
                + "{\"page_size\":100}app-secret-1";
        assertEquals(hmacHex("app-secret-1", plain), sign);
    }

    @Test
    void webhookVerifyEnvelopeAndOrderParse() {
        String body = "{\"type\":\"ORDER_STATUS_CHANGE\",\"shop_id\":\"7490000000000000001\","
                + "\"timestamp\":1700000000,\"data\":{\"order_id\":\"576000000000000001\","
                + "\"order_status\":\"AWAITING_SHIPMENT\"}}";
        // webhook 签名（第三方转述，未核实）：HMAC-SHA256(app_key + rawBody) hex，
        // 置于 Authorization 头
        String sig = hmacHex("app-secret-1", "app-key-1" + body);
        assertTrue(adapter.verifyWebhook(shop.shopCode(), "ORDER_STATUS_CHANGE", sig, body));
        assertFalse(adapter.verifyWebhook(shop.shopCode(), "ORDER_STATUS_CHANGE", sig, body + "x"));

        var envelope = adapter.parseWebhookEnvelope(
                Map.of("Authorization", sig), body);
        assertEquals("7490000000000000001", envelope.shopCode());
        assertEquals("ORDER_STATUS_CHANGE", envelope.topic());
        assertEquals(sig, envelope.signature());

        // 状态事件不带订单明细：不伪造订单进池，靠拉单对账补齐（登记口径）
        assertNull(adapter.parseWebhookOrder("ORDER_STATUS_CHANGE", body));
        assertFalse(adapter.isDeauthorizationEvent("ORDER_STATUS_CHANGE"));
        assertTrue(adapter.isDeauthorizationEvent("SELLER_DEAUTHORIZATION"));
    }

    @Test
    void pullOrdersResolvesShopCipherSignsAndParses() {
        // ① 授权店铺列表解析 shop_cipher（按 shop id 匹配登记店铺）
        transport.responses.add("{\"code\":0,\"data\":{\"shops\":["
                + "{\"id\":\"7490000000000000001\",\"name\":\"Demo Shop\","
                + "\"cipher\":\"cipher-1\",\"region\":\"US\"}]}}");
        // ② 订单搜索：一单待发货 + 一单 ON_HOLD（地址不返回，硬排除）
        transport.responses.add("{\"code\":0,\"data\":{\"next_page_token\":\"tok-2\","
                + "\"orders\":["
                + "{\"id\":\"576000000000000001\",\"status\":\"AWAITING_SHIPMENT\","
                + "\"create_time\":1700000000,\"update_time\":1700003600,"
                + "\"warehouse_id\":\"wh-tt-1\","
                + "\"recipient_address\":{\"name\":\"Buyer\",\"region_code\":\"US\","
                + "\"state\":\"California\",\"city\":\"Los Angeles\","
                + "\"full_address\":\"1 Main St\",\"postal_code\":\"90001\"},"
                + "\"payment\":{\"total_amount\":\"19.99\",\"currency\":\"USD\"},"
                + "\"line_items\":[{\"id\":\"li-1\",\"seller_sku\":\"SKU-1\","
                + "\"product_name\":\"Widget\",\"sale_price\":\"19.99\"},"
                + "{\"id\":\"li-2\",\"seller_sku\":\"SKU-1\","
                + "\"product_name\":\"Widget\",\"sale_price\":\"19.99\"}]},"
                + "{\"id\":\"576000000000000002\",\"status\":\"ON_HOLD\","
                + "\"create_time\":1700000000,\"update_time\":1700007200,"
                + "\"line_items\":[{\"id\":\"li-3\",\"seller_sku\":\"SKU-2\","
                + "\"product_name\":\"Gadget\",\"sale_price\":\"9.99\"}]}"
                + "]}}");
        var page = adapter.pullOrders(shop, "at-1",
                Instant.ofEpochSecond(1699990000), null);
        assertEquals(2, page.orders().size());
        var first = page.orders().get(0);
        assertTrue(first.fulfillable());
        assertEquals("wh-tt-1", first.platformLocationId());
        assertEquals("US", first.recipientCountry());
        assertEquals("90001", first.recipientZip());
        // TikTok line_items 一件一行：同 seller_sku 聚合数量
        assertEquals(1, first.lines().size());
        assertEquals("SKU-1", first.lines().get(0).externalSku());
        assertEquals(2, first.lines().get(0).qty());
        var held = page.orders().get(1);
        assertFalse(held.fulfillable());
        assertTrue(held.excludeReason().contains("ON_HOLD"), held.excludeReason());
        assertEquals("tok-2", page.nextCursor());
        assertEquals(1700007200, page.watermark().getEpochSecond());

        String searchUrl = transport.urls.get(1);
        assertTrue(searchUrl.contains("/order/202309/orders/search"), searchUrl);
        assertTrue(searchUrl.contains("shop_cipher=cipher-1"), searchUrl);
        assertTrue(searchUrl.contains("sign="), searchUrl);
        assertEquals("at-1", transport.headers.get(1).get("x-tts-access-token"));
        assertTrue(transport.bodies.get(1).contains("\"update_time_ge\":1699990000"),
                transport.bodies.get(1));
    }

    @Test
    void setStockAndConfirmShipmentPayloadsAndExplicitRejects() {
        transport.responses.add(shopsResponse());
        transport.responses.add("{\"code\":0,\"data\":{}}");
        // platformInventoryItemId 约定承载 productId/skuId（映射维护口径，登记）
        adapter.setStock(shop, "at-1", new PlatformCanonical.InventoryLevelCommand(
                "SKU-1", "prod-1/sku-1", "wh-tt-1", 42));
        assertTrue(transport.urls.get(1).contains(
                "/product/202309/products/prod-1/inventory/update"), transport.urls.get(1));
        assertTrue(transport.bodies.get(1).contains("\"id\":\"sku-1\""),
                transport.bodies.get(1));
        assertTrue(transport.bodies.get(1).contains("\"quantity\":42"),
                transport.bodies.get(1));
        assertTrue(transport.bodies.get(1).contains("\"warehouse_id\":\"wh-tt-1\""),
                transport.bodies.get(1));

        var ex = assertThrows(TikTokTransport.TikTokApiException.class,
                () -> adapter.setStock(shop, "at-1",
                        new PlatformCanonical.InventoryLevelCommand("SKU-1", null, null, 1)));
        assertTrue(ex.getMessage().contains("productId/skuId"), ex.getMessage());

        transport.responses.add(shopsResponse());
        transport.responses.add("{\"code\":0,\"data\":{}}");
        adapter.confirmShipment(shop, "at-1", new PlatformCanonical.ShipmentConfirmation(
                "576000000000000001", "pkg-1", "provider-ups", "1Z999", true, List.of()));
        String shipUrl = transport.urls.get(transport.urls.size() - 1);
        assertTrue(shipUrl.contains("/fulfillment/202309/packages/pkg-1/ship"), shipUrl);
        String shipBody = transport.bodies.get(transport.bodies.size() - 1);
        assertTrue(shipBody.contains("\"tracking_number\":\"1Z999\""), shipBody);
        assertTrue(shipBody.contains("\"shipping_provider_id\":\"provider-ups\""), shipBody);

        var ex2 = assertThrows(TikTokTransport.TikTokApiException.class,
                () -> adapter.confirmShipment(shop, "at-1",
                        new PlatformCanonical.ShipmentConfirmation(
                                "576000000000000001", null, "UPS", "1Z999", true, List.of())));
        assertTrue(ex2.getMessage().contains("包裹"), ex2.getMessage());
    }

    private static String shopsResponse() {
        return "{\"code\":0,\"data\":{\"shops\":[{\"id\":\"7490000000000000001\","
                + "\"cipher\":\"cipher-1\"}]}}";
    }

    private static String hmacHex(String secret, String plain) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(plain.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
