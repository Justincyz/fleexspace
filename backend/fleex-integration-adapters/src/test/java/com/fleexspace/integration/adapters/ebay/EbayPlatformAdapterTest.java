package com.fleexspace.integration.adapters.ebay;

import com.fleexspace.integration.canonical.PlatformCanonical;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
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
 * eBay 适配器替身测试（D0017 B2 序列第三位）：机制按调研 route1 §4
 * 官方摘要实证、字段形态按第三方转述（未核实），不接真实平台账号、
 * 不冒充已联通；Developers Program 注册 + Sandbox 联通后逐项对齐。
 */
class EbayPlatformAdapterTest {

    static final class FakeTransport implements EbayTransport {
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
    private final EbayPlatformAdapter adapter = new EbayPlatformAdapter(transport,
            "client-1", "secret-1", "RuName-1",
            "https://api.ebay.com/oauth/api_scope/sell.fulfillment",
            "https://auth.ebay.com", "https://api.ebay.com");
    private final PlatformCanonical.ShopRef shop =
            new PlatformCanonical.ShopRef("ebay", "seller_demo", "Demo Seller");

    @Test
    void authorizeUrlAndTokenExchangeAndRefreshKeepsRefreshToken() {
        String url = adapter.buildAuthorizeUrl(shop, "state-1");
        assertTrue(url.startsWith("https://auth.ebay.com/oauth2/authorize?"), url);
        assertTrue(url.contains("client_id=client-1"), url);
        assertTrue(url.contains("response_type=code"), url);
        assertTrue(url.contains("state=state-1"), url);

        transport.responses.add("""
                {"access_token":"at-1","expires_in":7200,
                 "refresh_token":"rt-1","refresh_token_expires_in":47304000,
                 "token_type":"User Access Token"}""");
        PlatformCanonical.OAuthTokens tokens = adapter.exchangeCode(shop, "code-1");
        assertEquals("at-1", tokens.accessToken());
        assertEquals("rt-1", tokens.refreshToken());
        assertTrue(tokens.accessExpiresAt().isAfter(Instant.now()));
        assertTrue(transport.urls.get(0).endsWith("/identity/v1/oauth2/token"));
        assertTrue(transport.headers.get(0).get("Authorization").startsWith("Basic "));
        assertTrue(transport.bodies.get(0).contains("grant_type=authorization_code"));

        // refresh 响应无新 refresh（不轮换转述）：保留原值
        transport.responses.add("{\"access_token\":\"at-2\",\"expires_in\":7200}");
        PlatformCanonical.OAuthTokens refreshed = adapter.refreshTokens(shop, "rt-1");
        assertEquals("at-2", refreshed.accessToken());
        assertEquals("rt-1", refreshed.refreshToken());
        assertTrue(transport.bodies.get(1).contains("grant_type=refresh_token"));
    }

    @Test
    void unconfiguredRejectsExplicitly() {
        EbayPlatformAdapter bare = new EbayPlatformAdapter(transport,
                "", "", "", "scope", "https://auth.ebay.com", "https://api.ebay.com");
        assertThrows(PlatformCanonical.PlatformNotConfiguredException.class,
                () -> bare.buildAuthorizeUrl(shop, "s"));
        assertThrows(PlatformCanonical.PlatformNotConfiguredException.class,
                () -> bare.exchangeCode(shop, "c"));
        assertFalse(bare.verifyWebhook("seller_demo", "ORDER_CONFIRMATION", "{}", "{}"));
    }

    @Test
    void pullOrdersParsesFulfillableAndExcludesFulfilled() {
        transport.responses.add("""
                {"total":2,"orders":[
                  {"orderId":"12-00001-00001","orderFulfillmentStatus":"NOT_STARTED",
                   "creationDate":"2026-12-15T01:00:00.000Z",
                   "lastModifiedDate":"2026-12-15T02:00:00.000Z",
                   "pricingSummary":{"total":{"value":"59.98","currency":"USD"}},
                   "lineItems":[{"lineItemId":"1001","sku":"SKU-A","quantity":2,
                     "title":"Widget","lineItemCost":{"value":"29.99","currency":"USD"}}],
                   "fulfillmentStartInstructions":[{"shippingStep":{"shipTo":{
                     "fullName":"Jane Doe","contactAddress":{"addressLine1":"1 Main St",
                     "city":"Austin","stateOrProvince":"TX","postalCode":"78701",
                     "countryCode":"US"}}}}]},
                  {"orderId":"12-00002-00002","orderFulfillmentStatus":"FULFILLED",
                   "creationDate":"2026-12-14T01:00:00.000Z",
                   "lastModifiedDate":"2026-12-14T03:00:00.000Z",
                   "lineItems":[{"lineItemId":"1002","sku":"SKU-B","quantity":1}]}
                ]}""");
        PlatformCanonical.OrderPullPage page = adapter.pullOrders(shop, "at-1",
                Instant.parse("2026-12-14T00:00:00Z"), null);
        assertEquals(2, page.orders().size());
        PlatformCanonical.PlatformOrderRecord first = page.orders().get(0);
        assertTrue(first.fulfillable());
        assertEquals("Jane Doe", first.recipientName());
        assertEquals("US", first.recipientCountry());
        assertEquals(new BigDecimal("59.98"), first.declaredAmount());
        assertEquals(2, first.lines().get(0).qty());
        assertEquals("SKU-A", first.lines().get(0).externalSku());
        assertFalse(page.orders().get(1).fulfillable());
        assertTrue(page.orders().get(1).excludeReason().contains("FULFILLED"));
        assertNull(page.nextCursor());
        assertEquals(Instant.parse("2026-12-15T02:00:00Z"), page.watermark());
        assertTrue(transport.urls.get(0).contains("lastmodifieddate"));
        assertEquals("Bearer at-1", transport.headers.get(0).get("Authorization"));
    }

    @Test
    void setStockAndConfirmShipmentPayloadsAndMissingOfferRejected() {
        transport.responses.add("{\"responses\":[{\"statusCode\":200}]}");
        adapter.setStock(shop, "at-1", new PlatformCanonical.InventoryLevelCommand(
                "SKU-A", "offer-9", null, 42));
        assertTrue(transport.urls.get(0).endsWith("/sell/inventory/v1/bulk_update_price_quantity"));
        assertTrue(transport.bodies.get(0).contains("\"offerId\":\"offer-9\""));
        assertTrue(transport.bodies.get(0).contains("\"availableQuantity\":42"));

        assertThrows(EbayTransport.EbayApiException.class, () -> adapter.setStock(shop, "at-1",
                new PlatformCanonical.InventoryLevelCommand("SKU-A", null, null, 1)));

        transport.responses.add("{\"responses\":[{\"errors\":[{\"errorId\":25001}]}]}");
        assertThrows(EbayTransport.EbayApiException.class, () -> adapter.setStock(shop, "at-1",
                new PlatformCanonical.InventoryLevelCommand("SKU-A", "offer-9", null, 1)));

        transport.responses.add("{}");
        adapter.confirmShipment(shop, "at-1", new PlatformCanonical.ShipmentConfirmation(
                "12-00001-00001", null, "USPS", "9400111", true,
                List.of(new PlatformCanonical.PlatformOrderLine(
                        "1001", "SKU-A", 2, "Widget", new BigDecimal("29.99")))));
        assertTrue(transport.urls.get(2).contains(
                "/sell/fulfillment/v1/order/12-00001-00001/shipping_fulfillment"));
        assertTrue(transport.bodies.get(2).contains("\"trackingNumber\":\"9400111\""));
        assertTrue(transport.bodies.get(2).contains("\"shippingCarrierCode\":\"USPS\""));
        assertTrue(transport.bodies.get(2).contains("\"lineItemId\":\"1001\""));
    }

    @Test
    void webhookEnvelopeAndEcdsaVerifyAndSummaryNotFabricated() throws Exception {
        String body = """
                {"metadata":{"topic":"ORDER_CONFIRMATION"},
                 "notification":{"notificationId":"n-1",
                   "data":{"username":"seller_demo","orderId":"12-00001-00001"}}}""";
        PlatformCanonical.WebhookEnvelope envelope = adapter.parseWebhookEnvelope(
                Map.of("X-EBAY-SIGNATURE", "{\"kid\":\"k1\"}"), body);
        assertEquals("seller_demo", envelope.shopCode());
        assertEquals("ORDER_CONFIRMATION", envelope.topic());
        assertEquals("n-1", envelope.eventId());
        // 摘要通知不伪造订单进池
        assertNull(adapter.parseWebhookOrder("ORDER_CONFIRMATION", body));
        assertTrue(adapter.isDeauthorizationEvent("MARKETPLACE_ACCOUNT_DELETION"));
        assertFalse(adapter.isDeauthorizationEvent("ORDER_CONFIRMATION"));

        KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
        gen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair pair = gen.generateKeyPair();
        Signature signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(pair.getPrivate());
        signer.update(body.getBytes(StandardCharsets.UTF_8));
        String sig = Base64.getEncoder().encodeToString(signer.sign());
        String header = "{\"kid\":\"k1\",\"signature\":\"" + sig + "\"}";
        String publicKey = Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());

        transport.responses.add("{\"access_token\":\"app-at\",\"expires_in\":7200}");
        transport.responses.add("{\"key\":\"" + publicKey + "\"}");
        assertTrue(adapter.verifyWebhook("seller_demo", "ORDER_CONFIRMATION", header, body));
        assertTrue(transport.urls.get(1).contains("/commerce/notification/v1/public_key/k1"));

        transport.responses.add("{\"access_token\":\"app-at\",\"expires_in\":7200}");
        transport.responses.add("{\"key\":\"" + publicKey + "\"}");
        assertFalse(adapter.verifyWebhook("seller_demo", "ORDER_CONFIRMATION", header,
                body + "tampered"));
    }
}
