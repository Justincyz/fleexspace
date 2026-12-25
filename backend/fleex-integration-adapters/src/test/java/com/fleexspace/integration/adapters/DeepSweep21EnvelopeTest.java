package com.fleexspace.integration.adapters;

import com.fleexspace.integration.adapters.amazon.AmazonPlatformAdapter;
import com.fleexspace.integration.adapters.ebay.EbayPlatformAdapter;
import com.fleexspace.integration.adapters.shopify.ShopifyPlatformAdapter;
import com.fleexspace.integration.adapters.shopline.ShoplinePlatformAdapter;
import com.fleexspace.integration.adapters.temu.TemuPlatformAdapter;
import com.fleexspace.integration.adapters.tiktok.TikTokShopPlatformAdapter;
import com.fleexspace.integration.adapters.walmart.WalmartPlatformAdapter;
import com.fleexspace.integration.canonical.PlatformCanonical;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.Queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖二十一轮·平台整包 A 信封 fail-closed（backend/README §146）：2xx 但
 * 信封缺容器字段此前返回空页假成功（Temu {} 即成功空页最重）；现拉单
 * 容器缺失/类型错明示抛错，空数组才算真空页。Shopify 取消单识别 +
 * gid/数字 id 归一（双通道同键）。TDD 先红后绿。
 */
class DeepSweep21EnvelopeTest {

    private static PlatformCanonical.ShopRef shop(String code) {
        return new PlatformCanonical.ShopRef(code, "shop-1", "Demo");
    }

    @Test
    void temuEmptyEnvelopeRejected() {
        Queue<String> responses = new ArrayDeque<>();
        var adapter = new TemuPlatformAdapter((url, body) -> responses.poll(),
                "k", "s", "https://seller.temu.com", "https://openapi-b-global.temu.com");
        responses.add("{}");
        assertThrows(RuntimeException.class,
                () -> adapter.pullOrders(shop("temu"), "at", null, null),
                "Temu 空信封不得假成功空页");
        responses.add("{\"success\":true,\"errorCode\":1000000,\"result\":{}}");
        assertThrows(RuntimeException.class,
                () -> adapter.pullOrders(shop("temu"), "at", null, null),
                "Temu result 缺订单容器不得假成功空页");
        responses.add("{\"success\":true,\"errorCode\":1000000,"
                + "\"result\":{\"total\":0,\"pageItems\":[]}}");
        assertEquals(0, adapter.pullOrders(shop("temu"), "at", null, null).orders().size(),
                "空数组是真空页");
    }

    @Test
    void shopifyMissingDataRejected_cancelledWebhookRecognized_idNormalized() {
        Queue<String> responses = new ArrayDeque<>();
        var adapter = new ShopifyPlatformAdapter((url, headers, body) -> responses.poll(),
                "cid", "secret", "https://omp.example/cb", "read_orders", "2025-01");
        responses.add("{}");
        assertThrows(RuntimeException.class,
                () -> adapter.pullOrders(shop("shopify"), "at", null, null),
                "Shopify 缺 data 不得假成功空页");
        responses.add("{\"data\":{\"orders\":{\"pageInfo\":{\"hasNextPage\":true},"
                + "\"nodes\":[]}}}");
        assertThrows(RuntimeException.class,
                () -> adapter.pullOrders(shop("shopify"), "at", null, null),
                "hasNextPage=true 缺 endCursor 不得截断推进");
        // 拉单 gid id 归一为数字 id，与 webhook 同键
        responses.add("{\"data\":{\"orders\":{\"pageInfo\":{\"hasNextPage\":false,"
                + "\"endCursor\":null},\"nodes\":[{\"id\":\"gid://shopify/Order/12345\","
                + "\"name\":\"#1001\",\"displayFulfillmentStatus\":\"UNFULFILLED\","
                + "\"displayFinancialStatus\":\"PAID\",\"fulfillmentOrders\":{\"nodes\":"
                + "[{\"id\":\"gid://shopify/FulfillmentOrder/1\",\"status\":\"OPEN\","
                + "\"assignedLocation\":{\"location\":{\"id\":\"gid://shopify/Location/9\"}}}]},"
                + "\"lineItems\":{\"nodes\":[]}}]}}}");
        var page = adapter.pullOrders(shop("shopify"), "at", null, null);
        assertEquals("12345", page.orders().get(0).platformOrderId());
        assertFalse(page.orders().get(0).cancelled());
        // 取消 webhook：cancelled_at 置位、不可履约
        var cancelled = adapter.parseWebhookOrder("orders/cancelled",
                "{\"id\":12345,\"name\":\"#1001\",\"fulfillment_status\":null,"
                        + "\"financial_status\":\"voided\","
                        + "\"cancelled_at\":\"2026-12-24T00:00:00Z\",\"line_items\":[]}");
        assertTrue(cancelled.cancelled(), "Shopify 取消单须识别 cancelled");
        assertFalse(cancelled.fulfillable());
        assertEquals("12345", cancelled.platformOrderId());
    }

    @Test
    void ebayAmazonShoplineWalmartMissingContainerRejected() {
        Queue<String> ebayResponses = new ArrayDeque<>();
        var ebay = new EbayPlatformAdapter(
                (m, url, h, body, ct) -> ebayResponses.poll(),
                "cid", "secret", "RuName", "scope",
                "https://auth.ebay.com", "https://api.ebay.com");
        ebayResponses.add("{}");
        assertThrows(RuntimeException.class,
                () -> ebay.pullOrders(shop("ebay"), "at", null, null));
        ebayResponses.add("{\"orders\":[]}");
        assertThrows(RuntimeException.class,
                () -> ebay.pullOrders(shop("ebay"), "at", null, null),
                "eBay 缺 total 不得截断收尾");

        Queue<String> amazonResponses = new ArrayDeque<>();
        var amazon = new AmazonPlatformAdapter(
                (m, url, h, body, ct) -> amazonResponses.poll(),
                "cid", "secret", "app-1", "ATVPDKIKX0DER", "", false,
                "https://sellercentral.amazon.com", "https://api.amazon.com",
                "https://sellingpartnerapi-na.amazon.com");
        amazonResponses.add("{}");
        assertThrows(RuntimeException.class,
                () -> amazon.pullOrders(shop("amazon"), "at", null, null));
        amazonResponses.add("{\"errors\":[{\"code\":\"Unauthorized\"}]}");
        assertThrows(RuntimeException.class,
                () -> amazon.pullOrders(shop("amazon"), "at", null, null),
                "Amazon 200 体内 errors 须抛错");

        Queue<String> shoplineResponses = new ArrayDeque<>();
        var shopline = new ShoplinePlatformAdapter(
                (m, url, h, body) -> shoplineResponses.poll(),
                "k", "s", "https://fleex.example/cb", "read_orders", "v20240601");
        shoplineResponses.add("{}");
        assertThrows(RuntimeException.class,
                () -> shopline.pullOrders(shop("shopline"), "at", null, null));

        Queue<String> walmartResponses = new ArrayDeque<>();
        var walmart = new WalmartPlatformAdapter(
                (m, url, h, body, ct) -> walmartResponses.poll(),
                "Fleexspace", false, "https://marketplace.walmartapis.com");
        walmartResponses.add("{}");
        assertThrows(RuntimeException.class,
                () -> walmart.pullOrders(shop("walmart"), "at", null, null));
    }

    @Test
    void tiktokMissingOrdersContainerRejected() {
        Queue<String> responses = new ArrayDeque<>();
        var adapter = new TikTokShopPlatformAdapter(
                (m, url, h, body) -> responses.poll(),
                "k", "s", "svc", "https://services.tiktokshop.com",
                "https://auth.tiktok-shops.com", "https://open-api.tiktokglobalshop.com");
        responses.add("{\"code\":0,\"data\":{\"shops\":[{\"id\":\"shop-1\","
                + "\"cipher\":\"cipher-1\"}]}}");
        responses.add("{\"code\":0,\"data\":{}}");
        assertThrows(RuntimeException.class,
                () -> adapter.pullOrders(shop("tiktok_shop"), "at", null, null),
                "TikTok data 缺 orders 不得假成功空页");
    }
}
