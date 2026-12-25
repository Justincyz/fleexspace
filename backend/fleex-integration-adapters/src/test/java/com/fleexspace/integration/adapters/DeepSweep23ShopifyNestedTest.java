package com.fleexspace.integration.adapters;

import com.fleexspace.integration.adapters.shopify.ShopifyPlatformAdapter;
import com.fleexspace.integration.canonical.PlatformCanonical;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.Queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 深挖二十三轮·Shopify 嵌套连接截断 fail-closed（backend/README §147）：
 * lineItems(first:100)/fulfillmentOrders(first:10) 此前无 pageInfo，
 * >100 行单静默少行进池、前 10 履约单无 OPEN 误判硬排除。现查询带
 * pageInfo.hasNextPage，明确 true 整页抛错（水位不推进、异常落点），
 * false/缺失（旧模拟报文）不误伤。真嵌套续拉待真实店铺联通核实登记。
 */
class DeepSweep23ShopifyNestedTest {

    private static String page(String linePageInfo, String foPageInfo) {
        return "{\"data\":{\"orders\":{\"pageInfo\":{\"hasNextPage\":false,\"endCursor\":null},"
                + "\"nodes\":[{\"id\":\"gid://shopify/Order/777\",\"name\":\"#777\","
                + "\"displayFulfillmentStatus\":\"UNFULFILLED\",\"displayFinancialStatus\":\"PAID\","
                + "\"fulfillmentOrders\":{" + foPageInfo + "\"nodes\":[{"
                + "\"id\":\"gid://shopify/FulfillmentOrder/1\",\"status\":\"OPEN\","
                + "\"assignedLocation\":{\"location\":{\"id\":\"gid://shopify/Location/9\"}}}]},"
                + "\"lineItems\":{" + linePageInfo + "\"nodes\":[{"
                + "\"id\":\"gid://shopify/LineItem/1\",\"sku\":\"SKU-1\",\"quantity\":1}]}}]}}}";
    }

    @Test
    void nestedHasNextPage_rejected_falseAndAbsentPass() {
        Queue<String> responses = new ArrayDeque<>();
        var adapter = new ShopifyPlatformAdapter((url, headers, body) -> responses.poll(),
                "cid", "secret", "https://omp.example/cb", "read_orders", "2025-01");
        var shop = new PlatformCanonical.ShopRef("shopify", "shop-1", "Demo");

        responses.add(page("\"pageInfo\":{\"hasNextPage\":true},",
                "\"pageInfo\":{\"hasNextPage\":false},"));
        assertThrows(RuntimeException.class, () -> adapter.pullOrders(shop, "at", null, null),
                "lineItems 未走完不得截断进池");

        responses.add(page("\"pageInfo\":{\"hasNextPage\":false},",
                "\"pageInfo\":{\"hasNextPage\":true},"));
        assertThrows(RuntimeException.class, () -> adapter.pullOrders(shop, "at", null, null),
                "fulfillmentOrders 未走完不得误判硬排除");

        responses.add(page("\"pageInfo\":{\"hasNextPage\":false},",
                "\"pageInfo\":{\"hasNextPage\":false},"));
        var ok = adapter.pullOrders(shop, "at", null, null);
        assertEquals(1, ok.orders().size());
        assertEquals(1, ok.orders().get(0).lines().size());

        // 旧模拟报文无嵌套 pageInfo：不误伤
        responses.add(page("", ""));
        assertEquals(1, adapter.pullOrders(shop, "at", null, null).orders().size());
    }
}
