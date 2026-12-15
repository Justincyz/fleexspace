package com.fleexspace.integration.adapters.amazon;

import com.fleexspace.integration.canonical.PlatformCanonical;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Amazon SP-API 适配器替身测试（D0017 B2 序列第四位）：LWA/角色/RDT/
 * confirmShipment/沙盒为调研 route1 §3 官方摘要实证，接口字段形态
 * （Orders v0 等）为第三方转述、未核实（官方现行 v2026-01-01），
 * 不接真实卖家账号、不冒充已联通；Solution Provider 审核 + 沙盒
 * 联通后逐项对齐。
 */
class AmazonPlatformAdapterTest {

    static final class FakeTransport implements AmazonTransport {
        final List<String> methods = new ArrayList<>();
        final List<String> urls = new ArrayList<>();
        final List<String> bodies = new ArrayList<>();
        final List<Map<String, String>> headers = new ArrayList<>();
        final Queue<String> responses = new ArrayDeque<>();

        @Override
        public String request(String method, String url, Map<String, String> headers,
                              String body, String contentType) {
            methods.add(method);
            urls.add(url);
            bodies.add(body);
            this.headers.add(headers);
            return responses.isEmpty() ? "{}" : responses.poll();
        }
    }

    private final FakeTransport transport = new FakeTransport();
    private final AmazonPlatformAdapter adapter = new AmazonPlatformAdapter(transport,
            "lwa-client-1", "lwa-secret-1", "amzn1.sp.solution.app-1",
            "ATVPDKIKX0DER", "", false,
            "https://sellercentral.amazon.com", "https://api.amazon.com",
            "https://sellingpartnerapi-na.amazon.com");
    private final PlatformCanonical.ShopRef shop =
            new PlatformCanonical.ShopRef("amazon", "A1SELLERID", "Demo Seller");

    @Test
    void authorizeUrlAndLwaTokenExchangeAndRefreshKeepsRefreshToken() {
        String url = adapter.buildAuthorizeUrl(shop, "state-1");
        assertTrue(url.startsWith(
                "https://sellercentral.amazon.com/apps/authorize/consent?"), url);
        assertTrue(url.contains("application_id=amzn1.sp.solution.app-1"), url);
        assertTrue(url.contains("state=state-1"), url);

        transport.responses.add("""
                {"access_token":"Atza|at-1","refresh_token":"Atzr|rt-1",
                 "token_type":"bearer","expires_in":3600}""");
        PlatformCanonical.OAuthTokens tokens = adapter.exchangeCode(shop, "spapi_oauth_code-1");
        assertEquals("Atza|at-1", tokens.accessToken());
        assertEquals("Atzr|rt-1", tokens.refreshToken());
        assertTrue(tokens.accessExpiresAt().isAfter(Instant.now()));
        assertTrue(transport.urls.get(0).endsWith("/auth/o2/token"));
        assertTrue(transport.bodies.get(0).contains("grant_type=authorization_code"));
        assertTrue(transport.bodies.get(0).contains("client_id=lwa-client-1"));

        // LWA refresh 不轮换（转述，未核实）：响应无新 refresh 时保留原值
        transport.responses.add("{\"access_token\":\"Atza|at-2\",\"expires_in\":3600}");
        PlatformCanonical.OAuthTokens refreshed = adapter.refreshTokens(shop, "Atzr|rt-1");
        assertEquals("Atza|at-2", refreshed.accessToken());
        assertEquals("Atzr|rt-1", refreshed.refreshToken());
        assertTrue(transport.bodies.get(1).contains("grant_type=refresh_token"));
    }

    @Test
    void unconfiguredRejectsExplicitly() {
        AmazonPlatformAdapter bare = new AmazonPlatformAdapter(transport,
                "", "", "", "", "", false,
                "https://sellercentral.amazon.com", "https://api.amazon.com",
                "https://sellingpartnerapi-na.amazon.com");
        assertThrows(PlatformCanonical.PlatformNotConfiguredException.class,
                () -> bare.buildAuthorizeUrl(shop, "s"));
        assertThrows(PlatformCanonical.PlatformNotConfiguredException.class,
                () -> bare.exchangeCode(shop, "c"));
        assertFalse(bare.verifyWebhook("A1SELLERID", "ORDER_CHANGE", "{}", "{}"));
    }

    @Test
    void pullOrdersMfnFulfillableAfnAndShippedExcluded() {
        transport.responses.add("""
                {"payload":{"Orders":[
                  {"AmazonOrderId":"111-0000001-0000001","OrderStatus":"Unshipped",
                   "FulfillmentChannel":"MFN","MarketplaceId":"ATVPDKIKX0DER",
                   "PurchaseDate":"2026-12-15T01:00:00Z",
                   "LastUpdateDate":"2026-12-15T02:00:00Z",
                   "OrderTotal":{"CurrencyCode":"USD","Amount":"59.98"},
                   "ShippingAddress":{"Name":"Jane Doe","AddressLine1":"1 Main St",
                     "City":"Austin","StateOrRegion":"TX","PostalCode":"78701",
                     "CountryCode":"US"}},
                  {"AmazonOrderId":"111-0000002-0000002","OrderStatus":"Unshipped",
                   "FulfillmentChannel":"AFN","MarketplaceId":"ATVPDKIKX0DER",
                   "PurchaseDate":"2026-12-15T01:30:00Z",
                   "LastUpdateDate":"2026-12-15T02:30:00Z"},
                  {"AmazonOrderId":"111-0000003-0000003","OrderStatus":"Shipped",
                   "FulfillmentChannel":"MFN","MarketplaceId":"ATVPDKIKX0DER",
                   "PurchaseDate":"2026-12-14T01:00:00Z",
                   "LastUpdateDate":"2026-12-14T03:00:00Z"}
                ]}}""");
        transport.responses.add("""
                {"payload":{"OrderItems":[
                  {"OrderItemId":"item-1","SellerSKU":"SKU-A","Title":"Widget",
                   "QuantityOrdered":2,
                   "ItemPrice":{"CurrencyCode":"USD","Amount":"59.98"}}
                ]}}""");
        PlatformCanonical.OrderPullPage page = adapter.pullOrders(shop, "Atza|at-1",
                Instant.parse("2026-12-14T00:00:00Z"), null);
        assertEquals(3, page.orders().size());
        PlatformCanonical.PlatformOrderRecord first = page.orders().get(0);
        assertTrue(first.fulfillable());
        assertEquals("Jane Doe", first.recipientName());
        assertEquals("US", first.recipientCountry());
        assertEquals(new BigDecimal("59.98"), first.declaredAmount());
        assertEquals("SKU-A", first.lines().get(0).externalSku());
        assertEquals(2, first.lines().get(0).qty());
        // FBA（AFN）单由 Amazon 履约，硬排除不进池
        assertFalse(page.orders().get(1).fulfillable());
        assertTrue(page.orders().get(1).excludeReason().contains("AFN"));
        assertFalse(page.orders().get(2).fulfillable());
        assertTrue(page.orders().get(2).excludeReason().contains("Shipped"));
        assertNull(page.nextCursor());
        assertEquals(Instant.parse("2026-12-15T02:30:00Z"), page.watermark());
        assertTrue(transport.urls.get(0).contains("/orders/v0/orders?"));
        assertTrue(transport.urls.get(0).contains("LastUpdatedAfter="));
        assertEquals("Atza|at-1", transport.headers.get(0).get("x-amz-access-token"));
        assertTrue(transport.urls.get(1).contains(
                "/orders/v0/orders/111-0000001-0000001/orderItems"));
    }

    @Test
    void pullOrdersWithPiiUsesRestrictedDataToken() {
        AmazonPlatformAdapter piiAdapter = new AmazonPlatformAdapter(transport,
                "lwa-client-1", "lwa-secret-1", "amzn1.sp.solution.app-1",
                "ATVPDKIKX0DER", "", true,
                "https://sellercentral.amazon.com", "https://api.amazon.com",
                "https://sellingpartnerapi-na.amazon.com");
        transport.responses.add("{\"restrictedDataToken\":\"rdt-1\",\"expiresIn\":3600}");
        transport.responses.add("""
                {"payload":{"Orders":[
                  {"AmazonOrderId":"111-0000001-0000001","OrderStatus":"Unshipped",
                   "FulfillmentChannel":"MFN","MarketplaceId":"ATVPDKIKX0DER",
                   "PurchaseDate":"2026-12-15T01:00:00Z",
                   "LastUpdateDate":"2026-12-15T02:00:00Z",
                   "ShippingAddress":{"Name":"Jane Doe","AddressLine1":"1 Main St",
                     "City":"Austin","StateOrRegion":"TX","PostalCode":"78701",
                     "CountryCode":"US"}}
                ]}}""");
        transport.responses.add("""
                {"payload":{"OrderItems":[
                  {"OrderItemId":"item-1","SellerSKU":"SKU-A","QuantityOrdered":1}
                ]}}""");
        PlatformCanonical.OrderPullPage page = piiAdapter.pullOrders(shop, "Atza|at-1",
                Instant.parse("2026-12-14T00:00:00Z"), null);
        assertEquals(1, page.orders().size());
        assertEquals("Jane Doe", page.orders().get(0).recipientName());
        assertTrue(transport.urls.get(0).contains(
                "/tokens/2021-03-01/restrictedDataToken"));
        assertTrue(transport.bodies.get(0).contains("restrictedResources"));
        assertEquals("Atza|at-1", transport.headers.get(0).get("x-amz-access-token"));
        // PII 受限操作以 RDT 代替 LWA access token（实证机制、字段转述）
        assertEquals("rdt-1", transport.headers.get(1).get("x-amz-access-token"));
    }

    @Test
    void setStockAndConfirmShipmentPayloadsAndMissingProductTypeRejected() {
        transport.responses.add("{\"status\":\"ACCEPTED\",\"submissionId\":\"sub-1\"}");
        adapter.setStock(shop, "Atza|at-1", new PlatformCanonical.InventoryLevelCommand(
                "SKU-A", "LUGGAGE", null, 42));
        assertEquals("PATCH", transport.methods.get(0));
        assertTrue(transport.urls.get(0).contains(
                "/listings/2021-08-01/items/A1SELLERID/SKU-A"));
        assertTrue(transport.bodies.get(0).contains("\"productType\":\"LUGGAGE\""));
        assertTrue(transport.bodies.get(0).contains("\"quantity\":42"));

        // productType 映射与默认均缺失：明示拒绝，不猜
        assertThrows(AmazonTransport.AmazonApiException.class, () -> adapter.setStock(
                shop, "Atza|at-1", new PlatformCanonical.InventoryLevelCommand(
                        "SKU-A", null, null, 1)));

        transport.responses.add("{}");
        adapter.confirmShipment(shop, "Atza|at-1",
                new PlatformCanonical.ShipmentConfirmation(
                        "111-0000001-0000001", null, "USPS", "9400111", true,
                        List.of(new PlatformCanonical.PlatformOrderLine(
                                "item-1", "SKU-A", 2, "Widget",
                                new BigDecimal("29.99")))));
        assertTrue(transport.urls.get(1).contains(
                "/orders/v0/orders/111-0000001-0000001/shipmentConfirmation"));
        assertTrue(transport.bodies.get(1).contains("\"trackingNumber\":\"9400111\""));
        assertTrue(transport.bodies.get(1).contains("\"carrierCode\":\"USPS\""));
        assertTrue(transport.bodies.get(1).contains("\"orderItemId\":\"item-1\""));
    }

    @Test
    void notificationEnvelopeAndSnsVerifyAndSummaryNotFabricated() throws Exception {
        // Notifications 经 SQS/EventBridge（实证非 HTTP webhook）；
        // SNS 转发形态为转述未核实，验签按 SNS 签名口径实现
        String message = "{\"NotificationType\":\"ORDER_CHANGE\","
                + "\"Payload\":{\"OrderChangeNotification\":{"
                + "\"SellerId\":\"A1SELLERID\","
                + "\"AmazonOrderId\":\"111-0000001-0000001\"}}}";
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair pair = gen.generateKeyPair();
        String canonical = "Message\n" + message + "\n"
                + "MessageId\nmsg-1\n"
                + "Timestamp\n2026-12-15T03:00:00.000Z\n"
                + "TopicArn\narn:aws:sns:us-east-1:123456789012:spapi\n"
                + "Type\nNotification\n";
        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(pair.getPrivate());
        signer.update(canonical.getBytes(StandardCharsets.UTF_8));
        String sig = Base64.getEncoder().encodeToString(signer.sign());
        String body = "{\"Type\":\"Notification\",\"MessageId\":\"msg-1\","
                + "\"TopicArn\":\"arn:aws:sns:us-east-1:123456789012:spapi\","
                + "\"Message\":" + quote(message) + ","
                + "\"Timestamp\":\"2026-12-15T03:00:00.000Z\","
                + "\"SignatureVersion\":\"2\",\"Signature\":\"" + sig + "\","
                + "\"SigningCertURL\":\"https://sns.us-east-1.amazonaws.com/cert.pem\"}";

        PlatformCanonical.WebhookEnvelope envelope =
                adapter.parseWebhookEnvelope(Map.of(), body);
        assertEquals("A1SELLERID", envelope.shopCode());
        assertEquals("ORDER_CHANGE", envelope.topic());
        assertEquals("msg-1", envelope.eventId());
        // 通知不带订单明细：不伪造进池，拉单对账补齐
        assertNull(adapter.parseWebhookOrder("ORDER_CHANGE", body));
        assertFalse(adapter.isDeauthorizationEvent("ORDER_CHANGE"));

        String pem = "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder().encodeToString(pair.getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----";
        transport.responses.add(pem);
        assertTrue(adapter.verifyWebhook("A1SELLERID", "ORDER_CHANGE", null, body));
        assertEquals("https://sns.us-east-1.amazonaws.com/cert.pem",
                transport.urls.get(0));

        transport.responses.add(pem);
        assertFalse(adapter.verifyWebhook("A1SELLERID", "ORDER_CHANGE", null,
                body.replace("111-0000001", "111-9999999")));

        // 非 Amazon SNS 证书域名：拒绝取证（防 SSRF），不发请求
        int before = transport.urls.size();
        assertFalse(adapter.verifyWebhook("A1SELLERID", "ORDER_CHANGE", null,
                body.replace("sns.us-east-1.amazonaws.com", "evil.example.com")));
        assertEquals(before, transport.urls.size());
    }

    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
