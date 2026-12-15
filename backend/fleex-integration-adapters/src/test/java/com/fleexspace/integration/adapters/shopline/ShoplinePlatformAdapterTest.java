package com.fleexspace.integration.adapters.shopline;

import com.fleexspace.integration.canonical.PlatformCanonical;
import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Shopline 适配器替身测试（D0017 B2 序列第七位，收官）：机制为
 * 调研 route1 §7 官方实证（OAuth code grant、code 10 分钟、token
 * 10 小时需提前 refresh、换 token 请求要签名、private app token
 * 3 年、custom app IP allowlist、webhook X-Shopline-Hmac-Sha256
 * 验签、fulfillment order 模型 + tracking 回传、REST 4 QPS/店）；
 * 接口路径/字段形态/签名算法/验签编码未打开官方页核实，按
 * Shopify 同构形态实现并逐项标注。不接真实店铺、不冒充已联通；
 * Partner Portal 注册 + development store 联通后逐项对齐。
 */
class ShoplinePlatformAdapterTest {

    static final class FakeTransport implements ShoplineTransport {
        final List<String> methods = new ArrayList<>();
        final List<String> urls = new ArrayList<>();
        final List<Map<String, String>> headers = new ArrayList<>();
        final List<String> bodies = new ArrayList<>();
        final Queue<String> responses = new ArrayDeque<>();

        @Override
        public String request(String method, String url,
                              Map<String, String> headers, String jsonBody) {
            methods.add(method);
            urls.add(url);
            this.headers.add(headers);
            bodies.add(jsonBody);
            return responses.isEmpty() ? "{}" : responses.poll();
        }
    }

    private final FakeTransport transport = new FakeTransport();
    private final ShoplinePlatformAdapter adapter = new ShoplinePlatformAdapter(transport,
            "sl-app-key", "sl-app-secret", "https://fleex.example/callback",
            "read_orders,write_orders,read_inventory,write_inventory",
            "v20240601");
    private final PlatformCanonical.ShopRef shop = new PlatformCanonical.ShopRef(
            "shopline", "demo.myshopline.com", "Demo");

    @Test
    void authorizeExchangeAndRefresh() {
        String url = adapter.buildAuthorizeUrl(shop, "state-1");
        assertTrue(url.contains("demo.myshopline.com"), url);
        assertTrue(url.contains("state=state-1"), url);
        assertTrue(url.contains("read_orders"), url);

        transport.responses.add("""
                {"access_token":"sl-at-1","refresh_token":"sl-rt-1",
                 "scope":"read_orders,write_orders"}""");
        Instant before = Instant.now();
        PlatformCanonical.OAuthTokens tokens = adapter.exchangeCode(shop, "code-1");
        assertEquals("sl-at-1", tokens.accessToken());
        assertEquals("sl-rt-1", tokens.refreshToken());
        assertEquals("read_orders,write_orders", tokens.scopes());
        // token 10 小时（官方实证）：响应无 expires_in 时按 10 小时落过期
        assertNotNull(tokens.accessExpiresAt());
        assertTrue(Duration.between(before, tokens.accessExpiresAt())
                .compareTo(Duration.ofHours(9)) > 0);
        assertTrue(Duration.between(before, tokens.accessExpiresAt())
                .compareTo(Duration.ofHours(11)) < 0);
        // 换 token 请求要签名（官方实证机制，算法未核实）：签名头存在、
        // secret 不入请求体
        assertTrue(transport.headers.get(0).keySet().stream()
                .anyMatch(k -> k.toLowerCase().contains("sign")),
                transport.headers.get(0).toString());
        assertFalse(transport.bodies.get(0).contains("sl-app-secret"),
                "app secret 不得出现在请求体");
        assertTrue(transport.bodies.get(0).contains("code-1"));

        transport.responses.add("""
                {"access_token":"sl-at-2","refresh_token":"sl-rt-2",
                 "expires_in":36000}""");
        PlatformCanonical.OAuthTokens refreshed =
                adapter.refreshTokens(shop, "sl-rt-1");
        assertEquals("sl-at-2", refreshed.accessToken());
        assertEquals("sl-rt-2", refreshed.refreshToken());
        assertTrue(transport.bodies.get(1).contains("refresh_token"));
        assertTrue(transport.bodies.get(1).contains("sl-rt-1"));

        // 令牌响应缺 access_token 明示抛出，不吞
        transport.responses.add("{\"error\":\"invalid_code\"}");
        var ex = assertThrows(RuntimeException.class,
                () -> adapter.exchangeCode(shop, "bad"));
        assertTrue(ex.getMessage().contains("access_token"), ex.getMessage());
    }

    @Test
    void notConfiguredRejectsExplicitly() {
        ShoplinePlatformAdapter bare = new ShoplinePlatformAdapter(
                transport, "", "", "", "read_orders", "v20240601");
        var ex = assertThrows(
                PlatformCanonical.PlatformNotConfiguredException.class,
                () -> bare.buildAuthorizeUrl(shop, "state-1"));
        assertTrue(ex.getMessage().contains("FLEEX_SHOPLINE"), ex.getMessage());
        assertThrows(PlatformCanonical.PlatformNotConfiguredException.class,
                () -> bare.exchangeCode(shop, "code-1"));
    }

    @Test
    void privateAppTokenVerifyChecksShopDomain() {
        assertTrue(adapter.supportsCustomToken());
        transport.responses.add("""
                {"shop":{"name":"Demo Store","domain":"demo.myshopline.com",
                 "currency":"USD"}}""");
        PlatformCanonical.ShopProfile profile =
                adapter.verifyCustomToken(shop, "private-token-1");
        assertEquals("demo.myshopline.com", profile.shopCode());
        assertEquals("Demo Store", profile.shopName());
        assertEquals("USD", profile.currencyCode());
        assertTrue(transport.headers.get(0).values().stream()
                .anyMatch(v -> v.contains("private-token-1")));

        // token 所属店铺与登记不一致明示拒绝（防串店）
        transport.responses.add("""
                {"shop":{"name":"Other","domain":"other.myshopline.com"}}""");
        var ex = assertThrows(RuntimeException.class,
                () -> adapter.verifyCustomToken(shop, "private-token-2"));
        assertTrue(ex.getMessage().contains("other.myshopline.com"),
                ex.getMessage());
    }

    @Test
    void pullOrdersExcludesFulfilledAndCancelled() {
        transport.responses.add("""
                {"orders":[
                  {"id":"1001","name":"#1001","financial_status":"paid",
                   "fulfillment_status":null,"cancelled_at":null,
                   "currency":"USD","total_price":"59.90",
                   "created_at":"2026-12-15T01:00:00Z",
                   "updated_at":"2026-12-15T02:00:00Z",
                   "shipping_address":{"name":"Ann","country_code":"US",
                     "province_code":"CA","city":"LA",
                     "address1":"1 Main St","zip":"90001"},
                   "line_items":[{"id":"11","sku":"SKU-A","quantity":2,
                     "name":"Widget","price":"29.95"}]},
                  {"id":"1002","name":"#1002","financial_status":"paid",
                   "fulfillment_status":"fulfilled","cancelled_at":null,
                   "currency":"USD","total_price":"10.00",
                   "created_at":"2026-12-15T01:00:00Z",
                   "updated_at":"2026-12-15T03:00:00Z","line_items":[]},
                  {"id":"1003","name":"#1003","financial_status":"voided",
                   "fulfillment_status":null,
                   "cancelled_at":"2026-12-15T04:00:00Z",
                   "currency":"USD","total_price":"10.00",
                   "created_at":"2026-12-15T01:00:00Z",
                   "updated_at":"2026-12-15T04:00:00Z","line_items":[]}
                ]}""");
        PlatformCanonical.OrderPullPage page = adapter.pullOrders(
                shop, "sl-at-1", Instant.parse("2026-12-15T00:00:00Z"), null);
        assertEquals(3, page.orders().size());
        assertTrue(page.orders().get(0).fulfillable());
        assertEquals("SKU-A", page.orders().get(0).lines().get(0).externalSku());
        assertEquals("90001", page.orders().get(0).recipientZip());
        assertFalse(page.orders().get(1).fulfillable(), "已履约硬排除");
        assertNotNull(page.orders().get(1).excludeReason());
        assertFalse(page.orders().get(2).fulfillable(), "已取消硬排除");
        assertEquals(Instant.parse("2026-12-15T04:00:00Z"), page.watermark());
        assertNull(page.nextCursor(), "不足一页无下一页游标");
        assertTrue(transport.urls.get(0).contains("demo.myshopline.com"),
                transport.urls.get(0));
        assertTrue(transport.urls.get(0).contains("updated_at_min"),
                transport.urls.get(0));
    }

    @Test
    void setStockAndConfirmShipmentPayloads() {
        adapter.setStock(shop, "sl-at-1",
                new PlatformCanonical.InventoryLevelCommand(
                        "SKU-A", "inv-item-9", "loc-3", 42));
        assertTrue(transport.bodies.get(0).contains("inv-item-9"));
        assertTrue(transport.bodies.get(0).contains("loc-3"));
        assertTrue(transport.bodies.get(0).contains("42"));

        // 缺映射明示拒绝，不猜
        var ex = assertThrows(RuntimeException.class, () -> adapter.setStock(
                shop, "sl-at-1", new PlatformCanonical.InventoryLevelCommand(
                        "SKU-A", null, "loc-3", 1)));
        assertTrue(ex.getMessage().contains("SKU-A"), ex.getMessage());

        adapter.confirmShipment(shop, "sl-at-1",
                new PlatformCanonical.ShipmentConfirmation(
                        "1001", "loc-3", "UPS", "1Z999", true, List.of()));
        String body = transport.bodies.get(transport.bodies.size() - 1);
        assertTrue(body.contains("1Z999"), body);
        assertTrue(body.contains("UPS"), body);
        assertTrue(transport.urls.get(transport.urls.size() - 1)
                .contains("1001"), transport.urls.toString());
    }

    @Test
    void webhookVerifyAndParseOrder() throws Exception {
        String raw = """
                {"id":"1001","name":"#1001","financial_status":"paid",
                 "fulfillment_status":null,"cancelled_at":null,
                 "currency":"USD","total_price":"59.90",
                 "created_at":"2026-12-15T01:00:00Z",
                 "updated_at":"2026-12-15T02:00:00Z",
                 "line_items":[{"id":"11","sku":"SKU-A","quantity":2,
                   "name":"Widget","price":"29.95"}]}""";
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("sl-app-secret".getBytes(StandardCharsets.UTF_8),
                "HmacSHA256"));
        byte[] digest = mac.doFinal(raw.getBytes(StandardCharsets.UTF_8));
        String base64 = Base64.getEncoder().encodeToString(digest);
        String hex = HexFormat.of().formatHex(digest);
        // X-Shopline-Hmac-Sha256 验签（官方实证头名，编码未核实：
        // base64 与 hex 两种形态都接受，联通后收敛）
        assertTrue(adapter.verifyWebhook("demo.myshopline.com",
                "orders/update", base64, raw));
        assertTrue(adapter.verifyWebhook("demo.myshopline.com",
                "orders/update", hex, raw));
        assertFalse(adapter.verifyWebhook("demo.myshopline.com",
                "orders/update", base64, raw + " "));
        assertFalse(adapter.verifyWebhook("demo.myshopline.com",
                "orders/update", null, raw));
        // 连接级 secret（private/custom app 随店）同口径
        assertTrue(adapter.verifyWebhookWithSecret("sl-app-secret",
                "demo.myshopline.com", "orders/update", base64, raw));
        assertFalse(adapter.verifyWebhookWithSecret(null,
                "demo.myshopline.com", "orders/update", base64, raw));

        PlatformCanonical.PlatformOrderRecord record =
                adapter.parseWebhookOrder("orders/update", raw);
        assertNotNull(record);
        assertEquals("1001", record.platformOrderId());
        assertTrue(record.fulfillable());
        assertNull(adapter.parseWebhookOrder("products/update", raw),
                "非订单主题不伪造进池");
        assertFalse(adapter.isDeauthorizationEvent("app/uninstalled"),
                "解绑事件名未核实，不臆造");
    }
}
