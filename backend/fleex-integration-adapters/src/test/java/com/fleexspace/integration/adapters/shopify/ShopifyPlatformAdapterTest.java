package com.fleexspace.integration.adapters.shopify;

import com.fleexspace.integration.canonical.PlatformCanonical;
import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Shopify 适配器替身测试（D0017 B2 骨架）：官方形态载荷回放，
 * 不接真实平台账号、不冒充已联通。
 */
class ShopifyPlatformAdapterTest {

    static final class FakeTransport implements ShopifyTransport {
        final List<String> urls = new ArrayList<>();
        final List<String> bodies = new ArrayList<>();
        final List<Map<String, String>> headers = new ArrayList<>();
        String nextResponse = "{}";

        @Override
        public String postJson(String url, Map<String, String> headers, String jsonBody) {
            urls.add(url);
            bodies.add(jsonBody);
            this.headers.add(headers);
            return nextResponse;
        }
    }

    private final FakeTransport transport = new FakeTransport();
    private final ShopifyPlatformAdapter adapter = new ShopifyPlatformAdapter(transport,
            "client-123", "secret-xyz", "https://omp.example.com/openapi/v1/platform-oauth/shopify/callback",
            "read_orders,write_orders", "2025-01");
    private final PlatformCanonical.ShopRef shop =
            new PlatformCanonical.ShopRef("shopify", "demo.myshopify.com", "Demo");

    @Test
    void authorizeUrlAndTokenExchangeAndRefresh() {
        String url = adapter.buildAuthorizeUrl(shop, "state-1");
        assertTrue(url.startsWith("https://demo.myshopify.com/admin/oauth/authorize?"));
        assertTrue(url.contains("client_id=client-123"));
        assertTrue(url.contains("state=state-1"));

        transport.nextResponse = "{\"access_token\":\"at-1\",\"refresh_token\":\"rt-1\","
                + "\"expires_in\":3600,\"refresh_token_expires_in\":7776000,"
                + "\"scope\":\"read_orders\"}";
        var tokens = adapter.exchangeCode(shop, "code-1");
        assertEquals("at-1", tokens.accessToken());
        assertEquals("rt-1", tokens.refreshToken());
        assertTrue(tokens.accessExpiresAt().isAfter(Instant.now()));
        assertTrue(transport.bodies.get(0).contains("\"code\":\"code-1\""));

        transport.nextResponse = "{\"access_token\":\"at-2\",\"refresh_token\":\"rt-2\","
                + "\"expires_in\":3600}";
        var refreshed = adapter.refreshTokens(shop, "rt-1");
        assertEquals("at-2", refreshed.accessToken());
        assertTrue(transport.bodies.get(1).contains("refresh_token"));
    }

    @Test
    void unconfiguredCredentialsRefusedExplicitly() {
        var bare = new ShopifyPlatformAdapter(transport, "", "", "", "read_orders", "2025-01");
        var ex = assertThrows(PlatformCanonical.PlatformNotConfiguredException.class,
                () -> bare.buildAuthorizeUrl(shop, "s"));
        assertTrue(ex.getMessage().contains("Shopify 应用凭证未配置"), ex.getMessage());
        assertFalse(bare.verifyWebhook("demo.myshopify.com", "orders/create", "sig", "{}"));
    }

    @Test
    void webhookHmacVerifyAndOrderParse() throws Exception {
        String body = "{\"id\":12345,\"name\":\"#1001\",\"fulfillment_status\":null,"
                + "\"financial_status\":\"paid\",\"total_price\":\"19.99\",\"currency\":\"USD\","
                + "\"created_at\":\"2026-12-14T00:00:00Z\",\"updated_at\":\"2026-12-14T01:00:00Z\","
                + "\"shipping_address\":{\"name\":\"Buyer\",\"country_code\":\"US\","
                + "\"province_code\":\"CA\",\"city\":\"LA\",\"address1\":\"1 Main\",\"zip\":\"90001\"},"
                + "\"line_items\":[{\"id\":1,\"sku\":\"SKU-1\",\"quantity\":2,\"name\":\"Widget\",\"price\":\"9.99\"}]}";
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("secret-xyz".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sig = Base64.getEncoder().encodeToString(
                mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        assertTrue(adapter.verifyWebhook("demo.myshopify.com", "orders/create", sig, body));
        assertFalse(adapter.verifyWebhook("demo.myshopify.com", "orders/create", sig, body + "x"));
        assertTrue(adapter.isDeauthorizationEvent("app/uninstalled"));

        var record = adapter.parseWebhookOrder("orders/create", body);
        assertEquals("12345", record.platformOrderId());
        assertTrue(record.fulfillable());
        assertEquals("SKU-1", record.lines().get(0).externalSku());
        assertEquals(2, record.lines().get(0).qty());
    }

    @Test
    void pullOrdersGraphqlParseAndHardExclusion() {
        transport.nextResponse = "{\"data\":{\"orders\":{"
                + "\"pageInfo\":{\"hasNextPage\":false,\"endCursor\":null},\"nodes\":["
                + "{\"id\":\"gid://shopify/Order/1\",\"name\":\"#1001\","
                + "\"createdAt\":\"2026-12-14T00:00:00Z\",\"updatedAt\":\"2026-12-14T02:00:00Z\","
                + "\"displayFinancialStatus\":\"PAID\",\"displayFulfillmentStatus\":\"UNFULFILLED\","
                + "\"currencyCode\":\"USD\","
                + "\"totalPriceSet\":{\"shopMoney\":{\"amount\":\"19.99\",\"currencyCode\":\"USD\"}},"
                + "\"shippingAddress\":{\"name\":\"Buyer\",\"countryCode\":\"US\",\"provinceCode\":\"CA\","
                + "\"city\":\"LA\",\"address1\":\"1 Main\",\"zip\":\"90001\"},"
                + "\"lineItems\":{\"nodes\":[{\"id\":\"gid://shopify/LineItem/1\",\"sku\":\"SKU-1\","
                + "\"quantity\":1,\"name\":\"Widget\",\"variant\":{\"id\":\"gid://shopify/ProductVariant/1\","
                + "\"inventoryItem\":{\"id\":\"gid://shopify/InventoryItem/1\"}},"
                + "\"originalUnitPriceSet\":{\"shopMoney\":{\"amount\":\"19.99\"}}}]}"
                + ",\"fulfillmentOrders\":{\"nodes\":[{\"id\":\"gid://shopify/FulfillmentOrder/1\","
                + "\"status\":\"OPEN\",\"assignedLocation\":{\"location\":{\"id\":\"gid://shopify/Location/9\"}},"
                + "\"supportedActions\":[{\"action\":\"CREATE_FULFILLMENT\"}]}]}},"
                + "{\"id\":\"gid://shopify/Order/2\",\"name\":\"#1002\","
                + "\"createdAt\":\"2026-12-14T00:00:00Z\",\"updatedAt\":\"2026-12-14T03:00:00Z\","
                + "\"displayFinancialStatus\":\"PAID\",\"displayFulfillmentStatus\":\"FULFILLED\","
                + "\"lineItems\":{\"nodes\":[]},"
                + "\"fulfillmentOrders\":{\"nodes\":[{\"id\":\"gid://shopify/FulfillmentOrder/2\","
                + "\"status\":\"CLOSED\",\"assignedLocation\":{\"location\":{\"id\":\"gid://shopify/Location/9\"}}}]}}"
                + "]}}}";
        var page = adapter.pullOrders(shop, "at-1", Instant.parse("2026-12-13T00:00:00Z"), null);
        assertEquals(2, page.orders().size());
        assertTrue(page.orders().get(0).fulfillable());
        assertEquals("gid://shopify/Location/9", page.orders().get(0).platformLocationId());
        assertFalse(page.orders().get(1).fulfillable());
        assertEquals(Instant.parse("2026-12-14T03:00:00Z"), page.watermark());
        assertTrue(transport.urls.get(0).contains("/admin/api/2025-01/graphql.json"));
        assertEquals("at-1", transport.headers.get(0).get("X-Shopify-Access-Token"));
    }

    @Test
    void inventorySetAndFulfillmentCreatePayloads() {
        transport.nextResponse = "{\"data\":{\"inventorySetQuantities\":{\"userErrors\":[]}}}";
        adapter.setStock(shop, "at-1", new PlatformCanonical.InventoryLevelCommand(
                "SKU-1", "gid://shopify/InventoryItem/1", "gid://shopify/Location/9", 17));
        assertTrue(transport.bodies.get(0).contains("inventorySetQuantities"));
        assertTrue(transport.bodies.get(0).contains("\"quantity\":17"));

        transport.nextResponse = "{\"data\":{\"fulfillmentCreate\":{\"userErrors\":[]}}}";
        adapter.confirmShipment(shop, "at-1", new PlatformCanonical.ShipmentConfirmation(
                "gid://shopify/Order/1", "gid://shopify/FulfillmentOrder/1", "UPS", "1Z999",
                false, List.of()));
        assertTrue(transport.bodies.get(1).contains("fulfillmentCreate"));
        assertTrue(transport.bodies.get(1).contains("1Z999"));

        transport.nextResponse = "{\"data\":{\"inventorySetQuantities\":{\"userErrors\":"
                + "[{\"field\":[\"input\"],\"message\":\"bad location\"}]}}}";
        assertThrows(ShopifyTransport.ShopifyApiException.class, () -> adapter.setStock(shop, "at-1",
                new PlatformCanonical.InventoryLevelCommand("SKU-1",
                        "gid://shopify/InventoryItem/1", "gid://shopify/Location/9", 1)));
    }

    /** custom app token 连通性校验：shop 回读 + 域名核对 + scopes 采集（替身）。 */
    @Test
    void customTokenVerifyShopReadbackAndDomainMismatch() throws Exception {
        assertTrue(adapter.supportsCustomToken());
        transport.nextResponse = "{\"data\":{\"shop\":{\"name\":\"Demo Store\","
                + "\"myshopifyDomain\":\"demo.myshopify.com\",\"currencyCode\":\"USD\"},"
                + "\"currentAppInstallation\":{\"accessScopes\":[{\"handle\":\"read_orders\"},"
                + "{\"handle\":\"write_fulfillments\"}]}}}";
        var profile = adapter.verifyCustomToken(shop, "shpat_test_token");
        assertEquals("demo.myshopify.com", profile.shopCode());
        assertEquals("Demo Store", profile.shopName());
        assertEquals("USD", profile.currencyCode());
        assertEquals("read_orders,write_fulfillments", profile.scopes());
        assertEquals("shpat_test_token",
                transport.headers.get(0).get("X-Shopify-Access-Token"));

        // token 属另一店铺：域名不一致明示拒绝，不冒充连通
        transport.nextResponse = "{\"data\":{\"shop\":{\"name\":\"Other\","
                + "\"myshopifyDomain\":\"other.myshopify.com\",\"currencyCode\":\"EUR\"},"
                + "\"currentAppInstallation\":{\"accessScopes\":[]}}}";
        var ex = assertThrows(ShopifyTransport.ShopifyApiException.class,
                () -> adapter.verifyCustomToken(shop, "shpat_test_token"));
        assertTrue(ex.getMessage().contains("other.myshopify.com"), ex.getMessage());

        // custom app webhook 以客户 app secret 验签（与全局 client secret 分开）
        String body = "{\"id\":1}";
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("cust-secret".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sig = Base64.getEncoder().encodeToString(
                mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        assertTrue(adapter.verifyWebhookWithSecret("cust-secret", shop.shopCode(),
                "orders/create", sig, body));
        assertFalse(adapter.verifyWebhook(shop.shopCode(), "orders/create", sig, body));
    }
}
