package com.fleexspace.integration.adapters.temu;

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
 * Temu 适配器替身测试（D0017 B2 序列第六位）：官方仅核实到 1 个
 * 方法页（公共参数 type/app_key/access_token/sign/timestamp、
 * 区域 router、单方法限流注记，调研 route1 §6）；授权流程、MD5
 * 签名、订单/库存/发货方法名与字段、webhook 口径全部第三方
 * 转述、未核实（官方）。不接真实卖家账号、不冒充已联通；
 * Partner Platform 登录态复核后逐项对齐。
 */
class TemuPlatformAdapterTest {

    static final class FakeTransport implements TemuTransport {
        final List<String> urls = new ArrayList<>();
        final List<String> bodies = new ArrayList<>();
        final Queue<String> responses = new ArrayDeque<>();

        @Override
        public String request(String url, String jsonBody) {
            urls.add(url);
            bodies.add(jsonBody);
            return responses.isEmpty() ? "{}" : responses.poll();
        }
    }

    private final FakeTransport transport = new FakeTransport();
    private final TemuPlatformAdapter adapter = new TemuPlatformAdapter(transport,
            "temu-app-key", "temu-app-secret",
            "https://seller.temu.com", "https://openapi-b-global.temu.com");
    private final PlatformCanonical.ShopRef shop =
            new PlatformCanonical.ShopRef("temu", "MALL-1", "Demo Mall");

    @Test
    void authorizeExchangeAndCustomTokenVerify() {
        String url = adapter.buildAuthorizeUrl(shop, "state-1");
        assertTrue(url.contains("app_key=temu-app-key"), url);
        assertTrue(url.contains("state=state-1"), url);

        transport.responses.add("""
                {"success":true,"errorCode":1000000,"result":{
                  "accessToken":"temu-at-1","mallId":"MALL-1",
                  "expireTime":1800000000}}""");
        PlatformCanonical.OAuthTokens tokens = adapter.exchangeCode(shop, "code-1");
        assertEquals("temu-at-1", tokens.accessToken());
        assertNull(tokens.refreshToken(), "refresh 机制未核实，不伪造 refresh token");
        assertEquals(Instant.ofEpochSecond(1800000000L), tokens.accessExpiresAt());
        assertTrue(transport.urls.get(0).endsWith("/openapi/router"), transport.urls.get(0));
        String body = transport.bodies.get(0);
        assertTrue(body.contains("\"type\":\"bg.open.accesstoken.create\""), body);
        assertTrue(body.contains("\"app_key\":\"temu-app-key\""), body);
        assertTrue(body.contains("\"code\":\"code-1\""), body);
        assertTrue(body.contains("\"sign\":\""), body);
        assertFalse(body.contains("temu-app-secret"), "app_secret 不得出现在请求体");

        // 业务错误码明示抛出，不吞
        transport.responses.add("""
                {"success":false,"errorCode":40001,"errorMsg":"invalid code"}""");
        var ex = assertThrows(RuntimeException.class,
                () -> adapter.exchangeCode(shop, "bad-code"));
        assertTrue(ex.getMessage().contains("40001"), ex.getMessage());

        // refresh 未核实：明示拒绝并指引重新授权，不冒充可刷新
        var rex = assertThrows(RuntimeException.class,
                () -> adapter.refreshTokens(shop, "rt-1"));
        assertTrue(rex.getMessage().contains("重新授权"), rex.getMessage());

        // 卖家手动授权 token 录入校验（转述路径）：订单列表探活成功即有效
        assertTrue(adapter.supportsCustomToken());
        transport.responses.add("""
                {"success":true,"errorCode":1000000,"result":{"total":0,"pageItems":[]}}""");
        PlatformCanonical.ShopProfile profile =
                adapter.verifyCustomToken(shop, "seller-delivered-token");
        assertEquals("MALL-1", profile.shopCode());
        String probe = transport.bodies.get(transport.bodies.size() - 1);
        assertTrue(probe.contains("\"type\":\"bg.order.list.v2.get\""), probe);
        assertTrue(probe.contains("\"access_token\":\"seller-delivered-token\""), probe);
    }

    @Test
    void unconfiguredExplicitlyRejected() {
        TemuPlatformAdapter bare = new TemuPlatformAdapter(transport, "", "",
                "https://seller.temu.com", "https://openapi-b-global.temu.com");
        var ex = assertThrows(PlatformCanonical.PlatformNotConfiguredException.class,
                () -> bare.buildAuthorizeUrl(shop, "state-1"));
        assertTrue(ex.getMessage().contains("FLEEX_TEMU_APP_KEY"), ex.getMessage());
        assertThrows(PlatformCanonical.PlatformNotConfiguredException.class,
                () -> bare.pullOrders(shop, "at-1", null, null));
        assertThrows(PlatformCanonical.PlatformNotConfiguredException.class,
                () -> bare.verifyCustomToken(shop, "at-1"));
    }

    @Test
    void signDeterministicMd5Uppercase() {
        // 签名口径（转述，未核实）：secret + 参数升序 k+v（sign 除外）
        // + secret，MD5 大写 hex
        Map<String, String> params = Map.of(
                "type", "bg.order.list.v2.get",
                "app_key", "k1",
                "access_token", "at-1",
                "timestamp", "1700000000",
                "sign", "IGNORED");
        String sign = TemuPlatformAdapter.sign("s3cret", params);
        assertEquals(sign, TemuPlatformAdapter.sign("s3cret", params));
        assertEquals(32, sign.length());
        assertEquals(sign.toUpperCase(), sign);
        assertFalse(sign.equals(TemuPlatformAdapter.sign("other", params)));
    }

    @Test
    void pullOrdersExcludesShippedAndFullManagedAndMarksAddressPermission() {
        transport.responses.add("""
                {"success":true,"errorCode":1000000,"result":{"total":3,"pageItems":[
                  {"parentOrderSn":"PO-1","orderStatus":"PENDING_SHIPMENT",
                   "createTime":1797206400,"updateTime":1797206500,
                   "orderList":[
                     {"orderSn":"SO-1","extCode":"SKU-1","quantity":2,
                      "goodsName":"Widget","unitPrice":1000,"currency":"USD"}]},
                  {"parentOrderSn":"PO-2","orderStatus":"SHIPPED",
                   "createTime":1797206400,"updateTime":1797206600,
                   "orderList":[
                     {"orderSn":"SO-2","extCode":"SKU-2","quantity":1}]},
                  {"parentOrderSn":"PO-3","orderStatus":"PENDING_SHIPMENT",
                   "fulfillmentMode":"FULL_MANAGED",
                   "createTime":1797206400,"updateTime":1797206700,
                   "orderList":[
                     {"orderSn":"SO-3","extCode":"SKU-3","quantity":1}]}
                ]}}""");
        Instant since = Instant.ofEpochSecond(1797200000L);
        PlatformCanonical.OrderPullPage page =
                adapter.pullOrders(shop, "temu-at-1", since, null);
        String body = transport.bodies.get(0);
        assertTrue(body.contains("\"type\":\"bg.order.list.v2.get\""), body);
        assertTrue(body.contains("\"access_token\":\"temu-at-1\""), body);
        assertTrue(body.contains("\"pageNumber\":1"), body);
        assertEquals(3, page.orders().size());
        var first = page.orders().get(0);
        assertTrue(first.fulfillable());
        assertEquals("PO-1", first.platformOrderId());
        assertEquals("SKU-1", first.lines().get(0).externalSku());
        assertEquals(2, first.lines().get(0).qty());
        // 地址单独接口 + 解密 + 权限（转述）：未核实前不伪造地址，
        // 明示留痕不丢单（同 Amazon PII 口径）
        assertNull(first.recipientAddress());
        assertEquals("SHIPPING_INFO_PERMISSION_REQUIRED",
                first.extAttrs().get("address"));
        assertFalse(page.orders().get(1).fulfillable(), "已发货硬排除");
        assertFalse(page.orders().get(2).fulfillable(), "全托管平台仓单硬排除");
        assertTrue(page.orders().get(2).excludeReason().contains("全托管"),
                page.orders().get(2).excludeReason());
        assertEquals(Instant.ofEpochSecond(1797206700L), page.watermark());
        assertNull(page.nextCursor(), "total 已拉完无下一页");
    }

    @Test
    void stockAndShipmentPayloadsAndMissingMappingRejected() {
        transport.responses.add("{\"success\":true,\"errorCode\":1000000,\"result\":{}}");
        adapter.setStock(shop, "temu-at-1",
                new PlatformCanonical.InventoryLevelCommand(
                        "SKU-1", "GOODS-1/SKU-ID-1", "WH-TEMU-1", 42));
        String stock = transport.bodies.get(0);
        assertTrue(stock.contains("\"type\":\"bg.local.goods.stock.edit\""), stock);
        assertTrue(stock.contains("\"goodsId\":\"GOODS-1\""), stock);
        assertTrue(stock.contains("\"skuId\":\"SKU-ID-1\""), stock);
        assertTrue(stock.contains("\"warehouseId\":\"WH-TEMU-1\""), stock);
        assertTrue(stock.contains("\"stockQuantity\":42"), stock);

        // 缺 goodsId/skuId 映射明示拒绝，不猜、不发请求
        int calls = transport.bodies.size();
        assertThrows(RuntimeException.class, () -> adapter.setStock(shop, "temu-at-1",
                new PlatformCanonical.InventoryLevelCommand("SKU-1", null, null, 1)));
        assertEquals(calls, transport.bodies.size());

        transport.responses.add("{\"success\":true,\"errorCode\":1000000,\"result\":{}}");
        adapter.confirmShipment(shop, "temu-at-1",
                new PlatformCanonical.ShipmentConfirmation(
                        "PO-1", "WH-TEMU-1", "CARRIER-9", "TRACK-1", false,
                        List.of(new PlatformCanonical.PlatformOrderLine(
                                "SO-1", "SKU-1", 2, "Widget", null))));
        String ship = transport.bodies.get(transport.bodies.size() - 1);
        assertTrue(ship.contains("\"type\":\"bg.logistics.shipment.v2.confirm\""), ship);
        assertTrue(ship.contains("\"parentOrderSn\":\"PO-1\""), ship);
        assertTrue(ship.contains("\"carrierId\":\"CARRIER-9\""), ship);
        assertTrue(ship.contains("\"trackingNumber\":\"TRACK-1\""), ship);
        assertTrue(ship.contains("\"warehouseId\":\"WH-TEMU-1\""), ship);
    }

    @Test
    void webhookEnvelopeSecretVerifyFailClosedAndSummaryNotPooled() throws Exception {
        String raw = """
                {"eventType":"ORDER_STATUS_CHANGE","mallId":"MALL-1",
                 "eventId":"EV-1","data":{"parentOrderSn":"PO-1"}}""";
        PlatformCanonical.WebhookEnvelope env =
                adapter.parseWebhookEnvelope(Map.of(), raw);
        assertEquals("MALL-1", env.shopCode());
        assertEquals("ORDER_STATUS_CHANGE", env.topic());
        assertEquals("EV-1", env.eventId());

        // 签名口径未核实：无连接级 secret 一律 false（fail-closed）
        assertFalse(adapter.verifyWebhook("MALL-1", "ORDER_STATUS_CHANGE", "x", raw));
        assertFalse(adapter.verifyWebhookWithSecret(null, "MALL-1",
                "ORDER_STATUS_CHANGE", "x", raw));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("wh-secret".getBytes(StandardCharsets.UTF_8),
                "HmacSHA256"));
        String good = HexFormat.of().formatHex(
                mac.doFinal(raw.getBytes(StandardCharsets.UTF_8)));
        assertTrue(adapter.verifyWebhookWithSecret("wh-secret", "MALL-1",
                "ORDER_STATUS_CHANGE", good, raw));
        assertFalse(adapter.verifyWebhookWithSecret("wh-secret", "MALL-1",
                "ORDER_STATUS_CHANGE", good, raw + " "));

        // 摘要事件不伪造进池；解绑事件名未核实不臆造
        assertNull(adapter.parseWebhookOrder("ORDER_STATUS_CHANGE", raw));
        assertFalse(adapter.isDeauthorizationEvent("ORDER_STATUS_CHANGE"));
    }
}
