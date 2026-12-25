package com.fleexspace.integration.adapters.simulation;

import com.fleexspace.integration.adapters.amazon.AmazonPlatformAdapter;
import com.fleexspace.integration.adapters.ebay.EbayPlatformAdapter;
import com.fleexspace.integration.adapters.shopify.ShopifyPlatformAdapter;
import com.fleexspace.integration.adapters.shopline.ShoplinePlatformAdapter;
import com.fleexspace.integration.adapters.temu.TemuPlatformAdapter;
import com.fleexspace.integration.adapters.tiktok.TikTokShopPlatformAdapter;
import com.fleexspace.integration.adapters.walmart.WalmartPlatformAdapter;
import com.fleexspace.integration.canonical.PlatformCanonical;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 七平台报文级模拟全链（设计：开发文档/第三方API对接模拟设计-20261218.md）：
 * 真实适配器 + 有状态模拟传输——分页拉单/硬排除/webhook 真签名验签/
 * 库存回写落定/发货确认后状态翻转/限流与错误注入明示抛出。
 * dummy data 全自造（SIM- 前缀），不接真实账号、不冒充已联通。
 */
class PlatformSimulationTest {

    private static List<PlatformCanonical.PlatformOrderRecord> pullAll(
            PlatformCanonical.PlatformAdapter adapter, PlatformCanonical.ShopRef shop,
            String token) {
        List<PlatformCanonical.PlatformOrderRecord> all = new ArrayList<>();
        String cursor = null;
        for (int guard = 0; guard < 20; guard++) {
            var page = adapter.pullOrders(shop, token,
                    Instant.parse("2026-12-14T00:00:00Z"), cursor);
            all.addAll(page.orders());
            cursor = page.nextCursor();
            if (cursor == null) {
                return all;
            }
        }
        throw new AssertionError("分页未收敛");
    }

    @Test
    void shopifyFullChain() {
        var sim = new SimulatedTransports.Shopify("sim.myshopify.com", "sim-secret");
        var adapter = new ShopifyPlatformAdapter(sim, "sim-client", "sim-secret",
                "https://omp.sim.example/callback", "read_orders", "2025-01");
        var shop = new PlatformCanonical.ShopRef("shopify", "sim.myshopify.com", "Sim");
        var tokens = adapter.exchangeCode(shop, "sim-code");
        assertEquals("sim-shopify-at", tokens.accessToken());
        assertEquals("sim.myshopify.com",
                adapter.verifyCustomToken(shop, "shpat_sim").shopCode());

        var all = pullAll(adapter, shop, tokens.accessToken());
        assertEquals(7, all.size());
        assertTrue(all.stream().anyMatch(PlatformCanonical.PlatformOrderRecord::fulfillable));
        assertTrue(all.stream().anyMatch(o -> !o.fulfillable()), "平台仓/已履约硬排除样本");

        var target = all.stream().filter(PlatformCanonical.PlatformOrderRecord::fulfillable)
                .findFirst().orElseThrow();
        // 深挖二十一轮：拉单 id 归一为数字 id（与 webhook 同键），
        // 模拟器内部仍以 gid 存单，查单补回前缀；断言口径不变。
        var hook = sim.webhook(sim.order("gid://shopify/Order/" + target.platformOrderId()));
        assertTrue(adapter.verifyWebhook(shop.shopCode(), hook.topic(),
                hook.signature(), hook.rawBody()));
        assertFalse(adapter.verifyWebhook(shop.shopCode(), hook.topic(),
                hook.signature(), hook.rawBody() + "x"), "篡改须验签失败");
        assertNotNull(adapter.parseWebhookOrder(hook.topic(), hook.rawBody()));

        adapter.setStock(shop, tokens.accessToken(),
                new PlatformCanonical.InventoryLevelCommand("SIM-SKU-1",
                        "gid://shopify/InventoryItem/SIM-SKU-1",
                        "gid://shopify/Location/9", 42));
        assertEquals(42, sim.inventory().get("gid://shopify/InventoryItem/SIM-SKU-1"));

        adapter.confirmShipment(shop, tokens.accessToken(),
                new PlatformCanonical.ShipmentConfirmation(target.platformOrderId(),
                        target.platformFulfillmentRef(), "UPS", "1ZSIM", true, List.of()));
        assertEquals("1ZSIM", sim.shipments().get(0).trackingNo());
        var after = pullAll(adapter, shop, tokens.accessToken());
        assertFalse(after.stream()
                .filter(o -> o.platformOrderId().equals(target.platformOrderId()))
                .findFirst().orElseThrow().fulfillable(), "发货后状态翻转");

        sim.failNext(PlatformSimulator.FailureMode.RATE_LIMITED);
        assertThrows(RuntimeException.class,
                () -> adapter.pullOrders(shop, tokens.accessToken(), null, null));
        sim.failNext(PlatformSimulator.FailureMode.USER_ERROR);
        assertThrows(RuntimeException.class, () -> adapter.setStock(shop,
                tokens.accessToken(), new PlatformCanonical.InventoryLevelCommand(
                        "SIM-SKU-1", "gid://shopify/InventoryItem/1",
                        "gid://shopify/Location/9", 1)));
    }

    @Test
    void tiktokFullChainWithSignVerification() {
        var sim = new SimulatedTransports.TikTok("7490000000000000001",
                "sim-app-key", "sim-app-secret");
        var adapter = new TikTokShopPlatformAdapter(sim, "sim-app-key", "sim-app-secret",
                "sim-service", "https://services.tiktokshop.com",
                "https://auth.tiktok-shops.com", "https://open-api.tiktokglobalshop.com");
        var shop = new PlatformCanonical.ShopRef("tiktok_shop",
                "7490000000000000001", "Sim Shop");
        var tokens = adapter.exchangeCode(shop, "sim-code");
        assertEquals("sim-tiktok-at", tokens.accessToken());

        var all = pullAll(adapter, shop, tokens.accessToken());
        assertEquals(7, all.size());
        var target = all.stream().filter(PlatformCanonical.PlatformOrderRecord::fulfillable)
                .findFirst().orElseThrow();
        assertTrue(all.stream().anyMatch(o -> !o.fulfillable()), "ON_HOLD/已发货硬排除");

        var hook = sim.webhook(sim.order(target.platformOrderId()));
        var envelope = adapter.parseWebhookEnvelope(hook.headers(), hook.rawBody());
        assertEquals(shop.shopCode(), envelope.shopCode());
        assertTrue(adapter.verifyWebhook(shop.shopCode(), hook.topic(),
                hook.signature(), hook.rawBody()));
        assertFalse(adapter.verifyWebhook(shop.shopCode(), hook.topic(),
                hook.signature(), hook.rawBody() + "x"));
        assertNull(adapter.parseWebhookOrder(hook.topic(), hook.rawBody()),
                "摘要事件不伪造订单");

        adapter.setStock(shop, tokens.accessToken(),
                new PlatformCanonical.InventoryLevelCommand("SIM-SKU-1",
                        "sim-prod/sim-sku", "sim-wh-1", 42));
        assertEquals(42, sim.inventory().get("sim-sku"));

        adapter.confirmShipment(shop, tokens.accessToken(),
                new PlatformCanonical.ShipmentConfirmation(target.platformOrderId(),
                        target.platformOrderId(), "provider-ups", "1ZSIM", true, List.of()));
        assertEquals("1ZSIM", sim.shipments().get(0).trackingNo());

        // 签名错误：模拟器验签拒绝，适配器明示抛出业务错误码
        var badAdapter = new TikTokShopPlatformAdapter(sim, "sim-app-key", "wrong-secret",
                "sim-service", "https://services.tiktokshop.com",
                "https://auth.tiktok-shops.com", "https://open-api.tiktokglobalshop.com");
        var ex = assertThrows(RuntimeException.class,
                () -> badAdapter.pullOrders(shop, tokens.accessToken(), null, null));
        assertTrue(ex.getMessage().contains("36009004"), ex.getMessage());

        sim.failNext(PlatformSimulator.FailureMode.RATE_LIMITED);
        assertThrows(RuntimeException.class,
                () -> adapter.pullOrders(shop, tokens.accessToken(), null, null));
    }

    @Test
    void ebayFullChain() {
        var sim = new SimulatedTransports.Ebay("sim_seller");
        var adapter = new EbayPlatformAdapter(sim, "sim-client", "sim-secret", "sim-ru",
                "https://api.ebay.com/oauth/api_scope/sell.fulfillment",
                "https://auth.ebay.com", "https://api.ebay.com");
        var shop = new PlatformCanonical.ShopRef("ebay", "sim_seller", "Sim Seller");
        var tokens = adapter.exchangeCode(shop, "sim-code");
        assertEquals("sim-ebay-rt", tokens.refreshToken());
        assertEquals("sim-ebay-rt",
                adapter.refreshTokens(shop, tokens.refreshToken()).refreshToken());

        var all = pullAll(adapter, shop, tokens.accessToken());
        assertEquals(7, all.size());
        var target = all.stream().filter(PlatformCanonical.PlatformOrderRecord::fulfillable)
                .findFirst().orElseThrow();

        var hook = sim.webhook(sim.order(target.platformOrderId()));
        assertTrue(adapter.verifyWebhook(shop.shopCode(), hook.topic(),
                hook.signature(), hook.rawBody()));
        assertFalse(adapter.verifyWebhook(shop.shopCode(), hook.topic(),
                hook.signature(), hook.rawBody() + "x"));
        assertNull(adapter.parseWebhookOrder(hook.topic(), hook.rawBody()));

        adapter.setStock(shop, tokens.accessToken(),
                new PlatformCanonical.InventoryLevelCommand("SIM-SKU-1", "sim-offer", null, 42));
        assertEquals(42, sim.inventory().get("sim-offer"));
        sim.failNext(PlatformSimulator.FailureMode.USER_ERROR);
        assertThrows(RuntimeException.class, () -> adapter.setStock(shop,
                tokens.accessToken(), new PlatformCanonical.InventoryLevelCommand(
                        "SIM-SKU-1", "sim-offer", null, 1)));

        adapter.confirmShipment(shop, tokens.accessToken(),
                new PlatformCanonical.ShipmentConfirmation(target.platformOrderId(), null,
                        "USPS", "9400SIM", true, target.lines()));
        assertEquals("9400SIM", sim.shipments().get(0).trackingNo());
        var after = pullAll(adapter, shop, tokens.accessToken());
        assertFalse(after.stream()
                .filter(o -> o.platformOrderId().equals(target.platformOrderId()))
                .findFirst().orElseThrow().fulfillable());

        sim.rateLimit(sim.requests().size());
        assertThrows(RuntimeException.class,
                () -> adapter.pullOrders(shop, tokens.accessToken(), null, null));
    }

    @Test
    void amazonFullChain() {
        var sim = new SimulatedTransports.Amazon("SIMSELLER1");
        var adapter = new AmazonPlatformAdapter(sim, "sim-lwa", "sim-lwa-secret",
                "amzn1.sp.solution.sim", "ATVPDKIKX0DER", "", false,
                "https://sellercentral.amazon.com", "https://api.amazon.com",
                "https://sellingpartnerapi-na.amazon.com");
        var shop = new PlatformCanonical.ShopRef("amazon", "SIMSELLER1", "Sim Seller");
        var tokens = adapter.exchangeCode(shop, "sim-code");
        assertEquals("Atza|sim-at", tokens.accessToken());

        var all = pullAll(adapter, shop, tokens.accessToken());
        assertEquals(7, all.size());
        var target = all.stream().filter(PlatformCanonical.PlatformOrderRecord::fulfillable)
                .findFirst().orElseThrow();
        assertFalse(target.lines().isEmpty(), "可履约单逐单拉 orderItems");
        assertTrue(all.stream().anyMatch(o -> !o.fulfillable()), "AFN/Shipped 硬排除");

        var hook = sim.webhook(sim.order(target.platformOrderId()));
        var envelope = adapter.parseWebhookEnvelope(Map.of(), hook.rawBody());
        assertEquals("SIMSELLER1", envelope.shopCode());
        assertTrue(adapter.verifyWebhook(shop.shopCode(), hook.topic(), null, hook.rawBody()));
        assertFalse(adapter.verifyWebhook(shop.shopCode(), hook.topic(), null,
                hook.rawBody().replace(target.platformOrderId(), "111-9999999-9999999")));
        assertNull(adapter.parseWebhookOrder(hook.topic(), hook.rawBody()));

        adapter.setStock(shop, tokens.accessToken(),
                new PlatformCanonical.InventoryLevelCommand("SIM-SKU-1", "LUGGAGE", null, 42));
        assertEquals(42, sim.inventory().get("SIM-SKU-1"));

        adapter.confirmShipment(shop, tokens.accessToken(),
                new PlatformCanonical.ShipmentConfirmation(target.platformOrderId(), null,
                        "USPS", "9400SIM", true, target.lines()));
        assertEquals("9400SIM", sim.shipments().get(0).trackingNo());

        sim.failNext(PlatformSimulator.FailureMode.RATE_LIMITED);
        assertThrows(RuntimeException.class,
                () -> adapter.pullOrders(shop, tokens.accessToken(), null, null));
    }

    @Test
    void walmartFullChain() {
        var sim = new SimulatedTransports.Walmart("SIM-PARTNER");
        var adapter = new WalmartPlatformAdapter(sim, "Fleexspace", false,
                "https://marketplace.walmartapis.com");
        var shop = new PlatformCanonical.ShopRef("walmart", "SIM-PARTNER", "Sim Seller");
        String credentials = "sim-client:sim-secret";
        assertEquals("SIM-PARTNER", adapter.verifyCustomToken(shop, credentials).shopCode());

        var all = pullAll(adapter, shop, credentials);
        assertEquals(7, all.size());
        var target = all.stream().filter(PlatformCanonical.PlatformOrderRecord::fulfillable)
                .findFirst().orElseThrow();
        assertTrue(all.stream().anyMatch(o -> !o.fulfillable()), "WFS/Shipped 硬排除");

        var hook = sim.webhook(sim.order(target.platformOrderId()), "sim-hook-secret");
        assertTrue(adapter.verifyWebhookWithSecret("sim-hook-secret", shop.shopCode(),
                hook.topic(), hook.signature(), hook.rawBody()));
        assertFalse(adapter.verifyWebhookWithSecret("sim-hook-secret", shop.shopCode(),
                hook.topic(), hook.signature(), hook.rawBody() + "x"));
        assertNull(adapter.parseWebhookOrder(hook.topic(), hook.rawBody()));

        adapter.setStock(shop, credentials,
                new PlatformCanonical.InventoryLevelCommand("SIM-SKU-1", null, null, 42));
        assertEquals(42, sim.inventory().get("SIM-SKU-1"));

        adapter.confirmShipment(shop, credentials,
                new PlatformCanonical.ShipmentConfirmation(target.platformOrderId(), null,
                        "UPS", "1ZSIM", false, target.lines()));
        assertEquals("1ZSIM", sim.shipments().get(0).trackingNo());
        assertEquals("UPS", sim.shipments().get(0).carrier());

        sim.failNext(PlatformSimulator.FailureMode.UNAUTHORIZED);
        assertThrows(RuntimeException.class, () -> adapter.pullOrders(shop, credentials,
                null, null));
    }

    @Test
    void temuFullChainWithSignVerification() {
        var sim = new SimulatedTransports.Temu("SIM-MALL", "sim-app-key", "sim-app-secret");
        var adapter = new TemuPlatformAdapter(sim, "sim-app-key", "sim-app-secret",
                "https://seller.temu.com", "https://openapi-b-global.temu.com");
        var shop = new PlatformCanonical.ShopRef("temu", "SIM-MALL", "Sim Mall");
        var tokens = adapter.exchangeCode(shop, "sim-code");
        assertEquals("sim-temu-at", tokens.accessToken());
        assertEquals("SIM-MALL",
                adapter.verifyCustomToken(shop, tokens.accessToken()).shopCode());

        var all = pullAll(adapter, shop, tokens.accessToken());
        assertEquals(105, all.size(), "pageSize=100 两页拉完");
        var target = all.stream().filter(PlatformCanonical.PlatformOrderRecord::fulfillable)
                .findFirst().orElseThrow();
        assertEquals("SHIPPING_INFO_PERMISSION_REQUIRED", target.extAttrs().get("address"));
        assertTrue(all.stream().anyMatch(o -> !o.fulfillable()), "全托管/已发货硬排除");

        var hook = sim.webhook(sim.order(target.platformOrderId()), "sim-hook-secret");
        assertTrue(adapter.verifyWebhookWithSecret("sim-hook-secret", shop.shopCode(),
                hook.topic(), hook.signature(), hook.rawBody()));
        assertFalse(adapter.verifyWebhook(shop.shopCode(), hook.topic(),
                hook.signature(), hook.rawBody()), "无连接级 secret fail-closed");
        assertNull(adapter.parseWebhookOrder(hook.topic(), hook.rawBody()));

        adapter.setStock(shop, tokens.accessToken(),
                new PlatformCanonical.InventoryLevelCommand("SIM-SKU-1",
                        "SIM-GOODS/SIM-SKUID", "SIM-WH", 42));
        assertEquals(42, sim.inventory().get("SIM-SKUID"));

        adapter.confirmShipment(shop, tokens.accessToken(),
                new PlatformCanonical.ShipmentConfirmation(target.platformOrderId(),
                        "SIM-WH", "CARRIER-9", "TRACK-SIM", false, target.lines()));
        assertEquals("TRACK-SIM", sim.shipments().get(0).trackingNo());

        var badAdapter = new TemuPlatformAdapter(sim, "sim-app-key", "wrong-secret",
                "https://seller.temu.com", "https://openapi-b-global.temu.com");
        var ex = assertThrows(RuntimeException.class,
                () -> badAdapter.pullOrders(shop, tokens.accessToken(), null, null));
        assertTrue(ex.getMessage().contains("40001"), ex.getMessage());

        sim.failNext(PlatformSimulator.FailureMode.RATE_LIMITED);
        assertThrows(RuntimeException.class,
                () -> adapter.pullOrders(shop, tokens.accessToken(), null, null));
    }

    @Test
    void shoplineFullChain() {
        var sim = new SimulatedTransports.Shopline("sim.myshopline.com", "sim-app-secret");
        var adapter = new ShoplinePlatformAdapter(sim, "sim-app-key", "sim-app-secret",
                "https://fleex.sim.example/callback", "read_orders", "v20240601");
        var shop = new PlatformCanonical.ShopRef("shopline", "sim.myshopline.com", "Sim");
        var tokens = adapter.exchangeCode(shop, "sim-code");
        assertEquals("sim-sl-at", tokens.accessToken());
        assertEquals("sim.myshopline.com",
                adapter.verifyCustomToken(shop, "private-sim-token").shopCode());

        var all = pullAll(adapter, shop, tokens.accessToken());
        assertEquals(55, all.size(), "limit=50 两页拉完");
        var target = all.stream().filter(PlatformCanonical.PlatformOrderRecord::fulfillable)
                .findFirst().orElseThrow();
        assertTrue(all.stream().anyMatch(o -> !o.fulfillable()), "已履约硬排除");

        var hook = sim.webhook(sim.order(target.platformOrderId()));
        assertTrue(adapter.verifyWebhook(shop.shopCode(), hook.topic(),
                hook.signature(), hook.rawBody()));
        assertFalse(adapter.verifyWebhook(shop.shopCode(), hook.topic(),
                hook.signature(), hook.rawBody() + "x"));
        assertNotNull(adapter.parseWebhookOrder(hook.topic(), hook.rawBody()));

        adapter.setStock(shop, tokens.accessToken(),
                new PlatformCanonical.InventoryLevelCommand("SIM-SKU-1",
                        "sim-inv-item", "sim-loc", 42));
        assertEquals(42, sim.inventory().get("sim-inv-item"));

        adapter.confirmShipment(shop, tokens.accessToken(),
                new PlatformCanonical.ShipmentConfirmation(target.platformOrderId(),
                        "sim-loc", "UPS", "1ZSIM", true, List.of()));
        assertEquals("1ZSIM", sim.shipments().get(0).trackingNo());
        var after = pullAll(adapter, shop, tokens.accessToken());
        assertFalse(after.stream()
                .filter(o -> o.platformOrderId().equals(target.platformOrderId()))
                .findFirst().orElseThrow().fulfillable());

        sim.failNext(PlatformSimulator.FailureMode.RATE_LIMITED);
        assertThrows(RuntimeException.class,
                () -> adapter.pullOrders(shop, tokens.accessToken(), null, null));
    }

    @Test
    void dummyDataDeterministicAndMarked() {
        var a = new SimulatedTransports.Shopify("sim.myshopify.com", "s");
        var b = new SimulatedTransports.Shopify("sim.myshopify.com", "s");
        assertEquals(a.orders().size(), b.orders().size());
        assertEquals(a.orders().get(0).id, b.orders().get(0).id);
        assertTrue(a.orders().stream().allMatch(o -> o.lines.stream()
                .allMatch(l -> l.sku().startsWith("SIM-"))), "dummy SKU 全带 SIM- 标记");
        assertEquals(new BigDecimal("19.99"),
                a.orders().get(0).lines.get(0).unitPrice());
    }
}
