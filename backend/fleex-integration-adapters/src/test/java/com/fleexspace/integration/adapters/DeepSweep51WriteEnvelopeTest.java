package com.fleexspace.integration.adapters;

import com.fleexspace.integration.adapters.amazon.AmazonPlatformAdapter;
import com.fleexspace.integration.adapters.ebay.EbayPlatformAdapter;
import com.fleexspace.integration.adapters.shopline.ShoplinePlatformAdapter;
import com.fleexspace.integration.adapters.walmart.WalmartPlatformAdapter;
import com.fleexspace.integration.canonical.PlatformCanonical;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;

import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 深挖五十一轮（§149「适配器写面信封 fail-open」销项）：Amazon/
 * Walmart/Shopline/eBay 写面（库存回写/发货确认）此前忽略响应体，
 * 2xx 体内 errors/error 信封被当成功（假回写/假确认，平台实际
 * 未生效且无异常落点）。现解析响应，错误信封明示抛错；空体/
 * 无错误容器维持成功（部分接口 204/空体合法）。TDD 先红后绿。
 */
class DeepSweep51WriteEnvelopeTest {

    private static PlatformCanonical.ShopRef shop(String code) {
        return new PlatformCanonical.ShopRef(code, "shop-1", "Demo");
    }

    private static PlatformCanonical.ShipmentConfirmation confirmation() {
        return new PlatformCanonical.ShipmentConfirmation("ORD-1", null, "UPS", "TRK-1",
                false,
                List.of(new PlatformCanonical.PlatformOrderLine("L1", "SKU-1", 1, "Demo", null)));
    }

    @Test
    void writeFaceErrorEnvelopesRejected() {
        // Amazon 发货确认：200 体内 errors 此前忽略
        Queue<String> amazonResponses = new ArrayDeque<>();
        var amazon = new AmazonPlatformAdapter(
                (m, url, h, body, ct) -> amazonResponses.poll(),
                "cid", "secret", "app-1", "ATVPDKIKX0DER", "", false,
                "https://sellercentral.amazon.com", "https://api.amazon.com",
                "https://sellingpartnerapi-na.amazon.com");
        amazonResponses.add("{\"errors\":[{\"code\":\"InvalidInput\",\"message\":\"bad\"}]}");
        assertThrows(RuntimeException.class,
                () -> amazon.confirmShipment(shop("amazon"), "at", confirmation()),
                "Amazon 发货确认 errors 信封不得假成功");

        // Walmart 库存回写 + 发货确认：error 信封此前忽略
        Queue<String> walmartResponses = new ArrayDeque<>();
        var walmart = new WalmartPlatformAdapter(
                (m, url, h, body, ct) -> walmartResponses.poll(),
                "Fleexspace", false, "https://marketplace.walmartapis.com");
        walmartResponses.add("{\"error\":[{\"code\":\"INVALID\",\"description\":\"bad\"}]}");
        assertThrows(RuntimeException.class,
                () -> walmart.setStock(shop("walmart"), "at",
                        new PlatformCanonical.InventoryLevelCommand("SKU-1", null, null, 5)),
                "Walmart 库存回写 error 信封不得假成功");
        walmartResponses.add("{\"errors\":[{\"code\":\"INVALID\"}]}");
        assertThrows(RuntimeException.class,
                () -> walmart.confirmShipment(shop("walmart"), "at", confirmation()),
                "Walmart 发货确认 errors 信封不得假成功");

        // Shopline 库存回写 + 发货确认：errors 信封此前忽略
        Queue<String> shoplineResponses = new ArrayDeque<>();
        var shopline = new ShoplinePlatformAdapter(
                (m, url, h, body) -> shoplineResponses.poll(),
                "k", "s", "https://fleex.example/cb", "read_orders", "v20240601");
        shoplineResponses.add("{\"errors\":{\"inventory_item_id\":[\"not found\"]}}");
        assertThrows(RuntimeException.class,
                () -> shopline.setStock(shop("shopline"), "at",
                        new PlatformCanonical.InventoryLevelCommand("SKU-1", "inv-1", "loc-1", 5)),
                "Shopline 库存回写 errors 信封不得假成功");
        shoplineResponses.add("{\"errors\":\"order not fulfillable\"}");
        assertThrows(RuntimeException.class,
                () -> shopline.confirmShipment(shop("shopline"), "at", confirmation()),
                "Shopline 发货确认 errors 信封不得假成功");

        // eBay 发货确认：errors 信封此前忽略（库存回写已有容器校验）
        Queue<String> ebayResponses = new ArrayDeque<>();
        var ebay = new EbayPlatformAdapter(
                (m, url, h, body, ct) -> ebayResponses.poll(),
                "cid", "secret", "RuName", "scope",
                "https://auth.ebay.com", "https://api.ebay.com");
        ebayResponses.add("{\"errors\":[{\"errorId\":1,\"message\":\"bad\"}]}");
        assertThrows(RuntimeException.class,
                () -> ebay.confirmShipment(shop("ebay"), "at", confirmation()),
                "eBay 发货确认 errors 信封不得假成功");
    }
}
