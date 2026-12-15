package com.fleexspace.integration.adapters.walmart;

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
 * Walmart Marketplace 适配器替身测试（D0017 B2 序列第五位）：卖家
 * client-credentials、订单/库存/发货接口与限流、dynamic sandbox 为
 * 调研 route1 §5 官方摘要实证；字段级形态、token 有效期（900 秒
 * 转述）、webhook 事件与签名口径为第三方转述、未核实（官方）。
 * 不接真实卖家账号、不冒充已联通；沙盒/真实凭证联通后逐项对齐。
 */
class WalmartPlatformAdapterTest {

    static final class FakeTransport implements WalmartTransport {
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
    private final WalmartPlatformAdapter adapter = new WalmartPlatformAdapter(transport,
            "Fleexspace", false, "https://marketplace.walmartapis.com");
    private final PlatformCanonical.ShopRef shop =
            new PlatformCanonical.ShopRef("walmart", "PARTNER-1", "Demo Seller");
    private final String credentials = "seller-client-1:seller-secret-1";

    private void tokenResponse() {
        transport.responses.add("""
                {"accessToken":"wm-at-1","tokenType":"Bearer","expiresIn":900}""");
    }

    @Test
    void sellerCredentialsVerifyByTokenExchangeWithBasicAuth() {
        assertTrue(adapter.supportsCustomToken());
        tokenResponse();
        PlatformCanonical.ShopProfile profile = adapter.verifyCustomToken(shop, credentials);
        assertEquals("PARTNER-1", profile.shopCode());
        assertTrue(transport.urls.get(0).endsWith("/v3/token"), transport.urls.get(0));
        assertTrue(transport.bodies.get(0).contains("grant_type=client_credentials"));
        String basic = transport.headers.get(0).get("Authorization");
        assertTrue(basic != null && basic.startsWith("Basic "), String.valueOf(basic));
        assertFalse(basic.contains("seller-secret-1"), "Basic 头不得明文带 secret");
        assertEquals("Fleexspace", transport.headers.get(0).get("WM_SVC.NAME"));
        assertTrue(transport.headers.get(0).containsKey("WM_QOS.CORRELATION_ID"));

        // 凭证格式错误明示拒绝，不发请求
        int calls = transport.urls.size();
        assertThrows(RuntimeException.class,
                () -> adapter.verifyCustomToken(shop, "no-colon-here"));
        assertEquals(calls, transport.urls.size());

        // 令牌响应缺 accessToken 明示拒绝（坏凭证不落库由通用层承接）
        transport.responses.add("{\"error\":[{\"code\":\"UNAUTHORIZED\"}]}");
        assertThrows(RuntimeException.class,
                () -> adapter.verifyCustomToken(shop, credentials));
    }

    @Test
    void solutionProviderOauthNotStartedExplicitlyRejected() {
        // App Store OAuth 资质未核实、Solution Provider 申请未启动：
        // 授权跳转明示拒绝并指引卖家凭证录入，不冒充可授权
        var ex = assertThrows(PlatformCanonical.PlatformNotConfiguredException.class,
                () -> adapter.buildAuthorizeUrl(shop, "state-1"));
        assertTrue(ex.getMessage().contains("卖家"), ex.getMessage());
        assertThrows(PlatformCanonical.PlatformNotConfiguredException.class,
                () -> adapter.exchangeCode(shop, "code-1"));
        assertThrows(PlatformCanonical.PlatformNotConfiguredException.class,
                () -> adapter.refreshTokens(shop, "rt-1"));
    }

    @Test
    void pullOrdersExchangesShortTokenAndExcludesWfsAndShipped() {
        tokenResponse();
        transport.responses.add("""
                {"list":{"meta":{"totalCount":3,"nextCursor":"cursor-2"},
                 "elements":{"order":[
                  {"purchaseOrderId":"PO-1","customerOrderId":"CO-1",
                   "orderDate":1797206400000,
                   "shippingInfo":{"postalAddress":{"name":"Ann","address1":"1 Main St",
                     "city":"Austin","state":"TX","postalCode":"78701","country":"USA"}},
                   "orderLines":{"orderLine":[
                     {"lineNumber":"1","item":{"productName":"Widget","sku":"SKU-1"},
                      "orderLineQuantity":{"amount":"2","unitOfMeasurement":"EACH"},
                      "orderLineStatuses":{"orderLineStatus":[
                        {"status":"Created","statusQuantity":{"amount":"2"}}]},
                      "charges":{"charge":[{"chargeType":"PRODUCT",
                        "chargeAmount":{"currency":"USD","amount":20.00}}]}}]}},
                  {"purchaseOrderId":"PO-2","orderDate":1797206500000,
                   "shipNode":{"type":"WFS"},
                   "orderLines":{"orderLine":[
                     {"lineNumber":"1","item":{"sku":"SKU-2"},
                      "orderLineQuantity":{"amount":"1"},
                      "orderLineStatuses":{"orderLineStatus":[
                        {"status":"Created","statusQuantity":{"amount":"1"}}]}}]}},
                  {"purchaseOrderId":"PO-3","orderDate":1797206600000,
                   "orderLines":{"orderLine":[
                     {"lineNumber":"1","item":{"sku":"SKU-3"},
                      "orderLineQuantity":{"amount":"1"},
                      "orderLineStatuses":{"orderLineStatus":[
                        {"status":"Shipped","statusQuantity":{"amount":"1"}}]}}]}}
                 ]}}}""");
        Instant since = Instant.parse("2026-12-14T00:00:00Z");
        PlatformCanonical.OrderPullPage page =
                adapter.pullOrders(shop, credentials, since, null);

        assertEquals(3, page.orders().size());
        var first = page.orders().get(0);
        assertTrue(first.fulfillable());
        assertEquals("PO-1", first.platformOrderId());
        assertEquals("Created", first.rawStatus());
        assertEquals("Ann", first.recipientName());
        assertEquals("78701", first.recipientZip());
        assertEquals(1, first.lines().size());
        assertEquals("SKU-1", first.lines().get(0).externalSku());
        assertEquals(2, first.lines().get(0).qty());
        assertFalse(page.orders().get(1).fulfillable(), "WFS 平台仓单硬排除");
        assertFalse(page.orders().get(2).fulfillable(), "已发货单硬排除");
        assertEquals("cursor-2", page.nextCursor());
        assertEquals(Instant.ofEpochMilli(1797206600000L), page.watermark());

        // 业务调用现换短令牌：先 /v3/token 再带 WM_SEC.ACCESS_TOKEN 拉单
        assertTrue(transport.urls.get(0).endsWith("/v3/token"));
        assertTrue(transport.urls.get(1).contains("/v3/orders?"), transport.urls.get(1));
        assertTrue(transport.urls.get(1).contains("createdStartDate="), transport.urls.get(1));
        assertEquals("wm-at-1", transport.headers.get(1).get("WM_SEC.ACCESS_TOKEN"));
    }

    @Test
    void setStockPlainAndShipNodeForms() {
        tokenResponse();
        transport.responses.add("{}");
        adapter.setStock(shop, credentials,
                new PlatformCanonical.InventoryLevelCommand("SKU-1", null, null, 7));
        assertEquals("PUT", transport.methods.get(1));
        assertTrue(transport.urls.get(1).contains("/v3/inventory?sku=SKU-1"),
                transport.urls.get(1));
        assertTrue(transport.bodies.get(1).contains("\"amount\":7"),
                transport.bodies.get(1));

        tokenResponse();
        transport.responses.add("{}");
        adapter.setStock(shop, credentials,
                new PlatformCanonical.InventoryLevelCommand("SKU-1", null, "NODE-9", 3));
        assertTrue(transport.urls.get(3).contains("/v3/inventories/SKU-1"),
                transport.urls.get(3));
        assertTrue(transport.bodies.get(3).contains("NODE-9"), transport.bodies.get(3));
        assertTrue(transport.bodies.get(3).contains("\"amount\":3"),
                transport.bodies.get(3));
    }

    @Test
    void confirmShipmentPostsShippingWithTracking() {
        tokenResponse();
        transport.responses.add("{}");
        adapter.confirmShipment(shop, credentials,
                new PlatformCanonical.ShipmentConfirmation("PO-1", null, "UPS",
                        "1Z999", false,
                        List.of(new PlatformCanonical.PlatformOrderLine(
                                "1", "SKU-1", 2, "Widget", null))));
        assertEquals("POST", transport.methods.get(1));
        assertTrue(transport.urls.get(1).endsWith("/v3/orders/PO-1/shipping"),
                transport.urls.get(1));
        String body = transport.bodies.get(1);
        assertTrue(body.contains("1Z999"), body);
        assertTrue(body.contains("UPS"), body);
        assertTrue(body.contains("Shipped"), body);
        assertEquals("wm-at-1", transport.headers.get(1).get("WM_SEC.ACCESS_TOKEN"));
    }

    @Test
    void webhookEnvelopeAndHmacVerifyFailClosed() throws Exception {
        String body = """
                {"eventType":"PO_CREATED","partnerId":"PARTNER-1",
                 "resourceId":"PO-1","eventId":"evt-1"}""";
        var envelope = adapter.parseWebhookEnvelope(Map.of(), body);
        assertEquals("PARTNER-1", envelope.shopCode());
        assertEquals("PO_CREATED", envelope.topic());
        assertEquals("evt-1", envelope.eventId());

        String secret = "hook-secret-1";
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String signature = HexFormat.of().formatHex(
                mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        assertTrue(adapter.verifyWebhookWithSecret(secret, "PARTNER-1", "PO_CREATED",
                signature, body));
        assertFalse(adapter.verifyWebhookWithSecret(secret, "PARTNER-1", "PO_CREATED",
                signature, body.replace("PO-1", "PO-2")), "篡改载荷验签须失败");
        assertFalse(adapter.verifyWebhook("PARTNER-1", "PO_CREATED", signature, body),
                "无连接级 secret 时 fail-closed，不放行");
        // 摘要事件不伪造订单进池，拉单对账补齐
        assertNull(adapter.parseWebhookOrder("PO_CREATED", body));
        assertFalse(adapter.isDeauthorizationEvent("PO_CREATED"));
    }
}
