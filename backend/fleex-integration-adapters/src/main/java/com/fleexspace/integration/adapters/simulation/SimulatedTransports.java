package com.fleexspace.integration.adapters.simulation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fleexspace.integration.adapters.amazon.AmazonTransport;
import com.fleexspace.integration.adapters.ebay.EbayTransport;
import com.fleexspace.integration.adapters.shopify.ShopifyTransport;
import com.fleexspace.integration.adapters.shopline.ShoplineTransport;
import com.fleexspace.integration.adapters.temu.TemuTransport;
import com.fleexspace.integration.adapters.tiktok.TikTokTransport;
import com.fleexspace.integration.adapters.walmart.WalmartTransport;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 七平台模拟传输（设计：开发文档/第三方API对接模拟设计-20261218.md）：
 * 按官方文档样例结构造 dummy 报文，有状态（拉单/回写/确认互相推进），
 * 验签/验参/分页/水位/限流/错误码按平台口径模拟；适配器零改动注入即跑全链。
 * 非 Spring 组件、不进生产装配；模拟通过不构成真实联通证明，
 * 未核实字段口径维持 backend/README §92–§103 登记。
 */
public final class SimulatedTransports {

    private SimulatedTransports() {
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    // ------------------------------------------------------------ Shopify

    /** Shopify 模拟：GraphQL orders/inventorySetQuantities/fulfillmentCreate + REST webhook。 */
    public static final class Shopify extends PlatformSimulator implements ShopifyTransport {
        public Shopify(String shopCode, String clientSecret) {
            super("shopify", shopCode, "sim-client", clientSecret);
            seedOrders(7, "OPEN", "CLOSED");
        }

        @Override
        protected String orderId(int i) {
            return "gid://shopify/Order/" + (9000 + i);
        }

        @Override
        protected String orderNo(int i) {
            return "#" + (1000 + i);
        }

        @Override
        protected String lineId(int i) {
            return "gid://shopify/LineItem/" + (7000 + i);
        }

        public String fulfillmentRef(DummyOrder o) {
            return "gid://shopify/FulfillmentOrder/"
                    + o.id.substring(o.id.lastIndexOf('/') + 1);
        }

        @Override
        public String postJson(String url, Map<String, String> headers, String jsonBody) {
            FailureMode fail = gate("POST", url, headers, jsonBody);
            if (fail == FailureMode.RATE_LIMITED) {
                throw new ShopifyApiException("Shopify API HTTP 429: {\"errors\":\"Throttled\"}");
            }
            if (fail == FailureMode.UNAUTHORIZED) {
                throw new ShopifyApiException("Shopify API HTTP 401: [API] Invalid API key or access token");
            }
            if (fail == FailureMode.SERVER_ERROR) {
                throw new ShopifyApiException("Shopify API HTTP 500: Internal Server Error");
            }
            if (url.contains("/admin/oauth/access_token")) {
                return json(map("access_token", "sim-shopify-at", "refresh_token",
                        "sim-shopify-rt", "expires_in", 3600,
                        "refresh_token_expires_in", 7776000, "scope", "read_orders"));
            }
            JsonNode body = parse(jsonBody);
            String query = body.path("query").asText("");
            JsonNode variables = body.path("variables");
            if (query.contains("currentAppInstallation")) {
                return json(map("data", map("shop", map("name", "Sim Store",
                                "myshopifyDomain", shopCode, "currencyCode", "USD"),
                        "currentAppInstallation", map("accessScopes",
                                List.of(map("handle", "read_orders"),
                                        map("handle", "write_fulfillments"))))));
            }
            if (query.contains("inventorySetQuantities")) {
                if (fail == FailureMode.USER_ERROR) {
                    return json(map("data", map("inventorySetQuantities", map("userErrors",
                            List.of(map("field", List.of("input"),
                                    "message", "simulated user error"))))));
                }
                JsonNode q = variables.path("input").path("quantities").path(0);
                inventory.put(q.path("inventoryItemId").asText(),
                        q.path("quantity").asInt());
                return json(map("data", map("inventorySetQuantities",
                        map("inventoryAdjustmentGroup", map("id", "gid://shopify/InventoryAdjustmentGroup/1"),
                                "userErrors", List.of()))));
            }
            if (query.contains("fulfillmentCreate")) {
                JsonNode f = variables.path("fulfillment");
                String ref = f.path("lineItemsByFulfillmentOrder").path(0)
                        .path("fulfillmentOrderId").asText();
                DummyOrder target = orders.stream()
                        .filter(o -> fulfillmentRef(o).equals(ref)).findFirst().orElse(null);
                if (target == null || fail == FailureMode.USER_ERROR) {
                    return json(map("data", map("fulfillmentCreate", map("userErrors",
                            List.of(map("field", List.of("fulfillment"),
                                    "message", "fulfillment order not found"))))));
                }
                markShipped(target.id, "CLOSED",
                        f.path("trackingInfo").path("company").asText(null),
                        f.path("trackingInfo").path("number").asText(null));
                return json(map("data", map("fulfillmentCreate",
                        map("fulfillment", map("id", "gid://shopify/Fulfillment/1",
                                "status", "SUCCESS"), "userErrors", List.of()))));
            }
            // orders 拉单：cursor 为 offset 字符串
            String cursor = variables.path("cursor").isNull()
                    ? null : variables.path("cursor").asText(null);
            int offset = cursor == null ? 0 : Integer.parseInt(cursor);
            List<DummyOrder> slice = page(null, offset, pageSize);
            List<Object> nodes = new ArrayList<>();
            for (DummyOrder o : slice) {
                boolean open = "OPEN".equals(o.status) && !o.platformWarehouse;
                nodes.add(map("id", o.id, "name", o.orderNo,
                        "createdAt", o.createdAt.toString(),
                        "updatedAt", o.updatedAt.toString(),
                        "displayFinancialStatus", "PAID",
                        "displayFulfillmentStatus", open ? "UNFULFILLED" : "FULFILLED",
                        "currencyCode", o.currency,
                        "totalPriceSet", map("shopMoney", map("amount",
                                o.total().toPlainString(), "currencyCode", o.currency)),
                        "shippingAddress", map("name", o.recipientName,
                                "countryCode", o.country, "provinceCode", o.state,
                                "city", o.city, "address1", o.address, "zip", o.zip),
                        "lineItems", map("nodes", o.lines.stream().map(l -> map(
                                "id", l.lineId(), "sku", l.sku(), "quantity", l.qty(),
                                "name", l.name(),
                                "variant", map("id", "gid://shopify/ProductVariant/1",
                                        "inventoryItem", map("id",
                                                "gid://shopify/InventoryItem/" + l.sku())),
                                "originalUnitPriceSet", map("shopMoney",
                                        map("amount", l.unitPrice().toPlainString())))).toList()),
                        "fulfillmentOrders", map("nodes", List.of(map(
                                "id", fulfillmentRef(o),
                                "status", open ? "OPEN" : "CLOSED",
                                "assignedLocation", map("location",
                                        map("id", "gid://shopify/Location/9")),
                                "supportedActions",
                                List.of(map("action", "CREATE_FULFILLMENT")))))));
            }
            boolean hasNext = offset + slice.size() < orders.size();
            return json(map("data", map("orders", map(
                    "pageInfo", map("hasNextPage", hasNext,
                            "endCursor", hasNext ? String.valueOf(offset + slice.size()) : null),
                    "nodes", nodes))));
        }

        /** orders/create webhook：REST 形态 + HMAC-SHA256 base64 真签名。 */
        public SimWebhook webhook(DummyOrder o) {
            String body = json(map("id", 9001, "name", o.orderNo,
                    "fulfillment_status", null, "financial_status", "paid",
                    "total_price", o.total().toPlainString(), "currency", o.currency,
                    "created_at", o.createdAt.toString(),
                    "updated_at", o.updatedAt.toString(),
                    "shipping_address", map("name", o.recipientName,
                            "country_code", o.country, "province_code", o.state,
                            "city", o.city, "address1", o.address, "zip", o.zip),
                    "line_items", o.lines.stream().map(l -> map("id", 1, "sku", l.sku(),
                            "quantity", l.qty(), "name", l.name(),
                            "price", l.unitPrice().toPlainString())).toList()));
            String sig = hmacBase64(appSecret, body);
            return new SimWebhook("orders/create", body, sig,
                    Map.of("X-Shopify-Hmac-Sha256", sig, "X-Shopify-Topic", "orders/create"));
        }
    }

    // ------------------------------------------------------------ TikTok Shop

    /** TikTok Shop 模拟：逐请求验 sign、shop_cipher、orders/search 分页 token。 */
    public static final class TikTok extends PlatformSimulator implements TikTokTransport {
        public TikTok(String shopCode, String appKey, String appSecret) {
            super("tiktok_shop", shopCode, appKey, appSecret);
            seedOrders(7, "AWAITING_SHIPMENT", "IN_TRANSIT");
        }

        @Override
        protected String orderId(int i) {
            return "57600000000000000" + i;
        }

        private String error(long code, String message) {
            return json(map("code", code, "message", message, "data", map()));
        }

        @Override
        public String request(String method, String url, Map<String, String> headers,
                              String jsonBody) {
            FailureMode fail = gate(method, url, headers, jsonBody);
            if (fail == FailureMode.RATE_LIMITED) {
                return error(36009003, "rate limit exceeded (simulated)");
            }
            if (fail == FailureMode.SERVER_ERROR) {
                throw new TikTokApiException("TikTok Shop API HTTP 500: simulated");
            }
            String path = pathOf(url);
            if (path.contains("/api/v2/token/")) {
                long now = Instant.now().getEpochSecond();
                return json(map("code", 0, "message", "Success", "data", map(
                        "access_token", "sim-tiktok-at", "refresh_token", "sim-tiktok-rt",
                        "access_token_expire_in", now + 7 * 24 * 3600,
                        "refresh_token_expire_in", now + 90L * 24 * 3600,
                        "granted_scopes", List.of("seller.order.info"))));
            }
            if (!verifyTikTokSign(url, jsonBody)) {
                return error(36009004, "invalid sign (simulated)");
            }
            if (fail == FailureMode.UNAUTHORIZED) {
                return error(105002, "access token expired (simulated)");
            }
            if (path.contains("/authorization/202309/shops")) {
                return json(map("code", 0, "data", map("shops", List.of(map(
                        "id", shopCode, "name", "Sim Shop", "cipher", "sim-cipher",
                        "region", "US")))));
            }
            if (path.contains("/order/202309/orders/search")) {
                JsonNode body = parse(jsonBody);
                Instant since = body.hasNonNull("update_time_ge")
                        ? Instant.ofEpochSecond(body.path("update_time_ge").asLong()) : null;
                int offset = body.hasNonNull("page_token")
                        ? Integer.parseInt(body.path("page_token").asText()) : 0;
                List<DummyOrder> slice = page(since, offset, pageSize);
                List<Object> list = new ArrayList<>();
                for (DummyOrder o : slice) {
                    List<Object> items = new ArrayList<>();
                    for (DummyLine l : o.lines) {
                        for (int k = 0; k < l.qty(); k++) {
                            items.add(map("id", l.lineId() + "-" + k,
                                    "seller_sku", l.sku(), "product_name", l.name(),
                                    "sale_price", l.unitPrice().toPlainString()));
                        }
                    }
                    list.add(map("id", o.id,
                            "status", o.platformWarehouse ? "ON_HOLD" : o.status,
                            "create_time", o.createdAt.getEpochSecond(),
                            "update_time", o.updatedAt.getEpochSecond(),
                            "warehouse_id", "sim-wh-1",
                            "recipient_address", map("name", o.recipientName,
                                    "region_code", o.country, "state", o.state,
                                    "city", o.city, "full_address", o.address,
                                    "postal_code", o.zip),
                            "payment", map("total_amount", o.total().toPlainString(),
                                    "currency", o.currency),
                            "line_items", items));
                }
                boolean hasNext = offset + slice.size() < total(since);
                return json(map("code", 0, "data", map("orders", list,
                        "next_page_token", hasNext
                                ? String.valueOf(offset + slice.size()) : "")));
            }
            if (path.contains("/inventory/update")) {
                JsonNode sku = parse(jsonBody).path("skus").path(0);
                inventory.put(sku.path("id").asText(),
                        sku.path("inventory").path(0).path("quantity").asInt());
                return json(map("code", 0, "data", map()));
            }
            if (path.contains("/ship")) {
                JsonNode body = parse(jsonBody);
                String pkg = path.split("/packages/")[1].split("/")[0];
                markShipped(pkg, "IN_TRANSIT",
                        body.path("shipping_provider_id").asText(null),
                        body.path("tracking_number").asText(null));
                return json(map("code", 0, "data", map()));
            }
            return error(404, "unknown path (simulated): " + path);
        }

        /** ORDER_STATUS_CHANGE webhook：Authorization = HMAC(app_key+rawBody) hex。 */
        public SimWebhook webhook(DummyOrder o) {
            String body = json(map("type", "ORDER_STATUS_CHANGE", "shop_id", shopCode,
                    "timestamp", Instant.now().getEpochSecond(),
                    "data", map("order_id", o.id, "order_status", o.status)));
            String sig = hmacHex(appSecret, appKey + body);
            return new SimWebhook("ORDER_STATUS_CHANGE", body, sig,
                    Map.of("Authorization", sig));
        }
    }

    // ------------------------------------------------------------ eBay

    /** eBay 模拟：limit/offset 分页、bulk_update_price_quantity、ECDSA webhook。 */
    public static final class Ebay extends PlatformSimulator implements EbayTransport {
        private final KeyPair keyPair;

        public Ebay(String shopCode) {
            super("ebay", shopCode, "sim-client", "sim-secret");
            seedOrders(7, "NOT_STARTED", "FULFILLED");
            try {
                KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
                gen.initialize(new ECGenParameterSpec("secp256r1"));
                keyPair = gen.generateKeyPair();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        protected String orderId(int i) {
            return "12-0000" + i + "-0000" + i;
        }

        @Override
        public String request(String method, String url, Map<String, String> headers,
                              String body, String contentType) {
            FailureMode fail = gate(method, url, headers, body);
            if (fail == FailureMode.RATE_LIMITED) {
                throw new EbayApiException("eBay API HTTP 429: {\"errors\":[{\"errorId\":2001,\"message\":\"rate limit (simulated)\"}]}");
            }
            if (fail == FailureMode.UNAUTHORIZED) {
                throw new EbayApiException("eBay API HTTP 401: {\"errors\":[{\"errorId\":1001}]}");
            }
            if (fail == FailureMode.SERVER_ERROR) {
                throw new EbayApiException("eBay API HTTP 500: simulated");
            }
            String path = pathOf(url);
            if (path.endsWith("/identity/v1/oauth2/token")) {
                boolean refresh = body != null && body.contains("grant_type=refresh_token");
                Map<String, Object> token = map("access_token", "sim-ebay-at",
                        "expires_in", 7200, "token_type", "User Access Token");
                if (!refresh) {
                    token.put("refresh_token", "sim-ebay-rt");
                    token.put("refresh_token_expires_in", 47304000);
                }
                return json(token);
            }
            if (path.contains("/commerce/notification/v1/public_key/")) {
                return json(map("key", Base64.getEncoder()
                        .encodeToString(keyPair.getPublic().getEncoded())));
            }
            if (path.endsWith("/sell/fulfillment/v1/order")) {
                Map<String, String> params = queryParams(url);
                int offset = Integer.parseInt(params.getOrDefault("offset", "0"));
                List<DummyOrder> slice = page(null, offset, pageSize);
                List<Object> list = new ArrayList<>();
                for (DummyOrder o : slice) {
                    list.add(map("orderId", o.id,
                            "orderFulfillmentStatus",
                            o.platformWarehouse ? "FULFILLED" : o.status,
                            "creationDate", o.createdAt.toString(),
                            "lastModifiedDate", o.updatedAt.toString(),
                            "pricingSummary", map("total", map("value",
                                    o.total().toPlainString(), "currency", o.currency)),
                            "lineItems", o.lines.stream().map(l -> map(
                                    "lineItemId", l.lineId(), "sku", l.sku(),
                                    "quantity", l.qty(), "title", l.name(),
                                    "lineItemCost", map("value",
                                            l.unitPrice().toPlainString(),
                                            "currency", o.currency))).toList(),
                            "fulfillmentStartInstructions", List.of(map("shippingStep",
                                    map("shipTo", map("fullName", o.recipientName,
                                            "contactAddress", map(
                                                    "addressLine1", o.address,
                                                    "city", o.city,
                                                    "stateOrProvince", o.state,
                                                    "postalCode", o.zip,
                                                    "countryCode", o.country)))))));
                }
                return json(map("total", orders.size(), "orders", list));
            }
            if (path.endsWith("/sell/inventory/v1/bulk_update_price_quantity")) {
                if (fail == FailureMode.USER_ERROR) {
                    return json(map("responses", List.of(map("errors",
                            List.of(map("errorId", 25001))))));
                }
                JsonNode offer = parse(body).path("requests").path(0)
                        .path("offers").path(0);
                inventory.put(offer.path("offerId").asText(),
                        offer.path("availableQuantity").asInt());
                return json(map("responses", List.of(map("statusCode", 200))));
            }
            if (path.contains("/shipping_fulfillment")) {
                String orderId = path.split("/order/")[1].split("/")[0];
                JsonNode b = parse(body);
                markShipped(orderId, "FULFILLED",
                        b.path("shippingCarrierCode").asText(null),
                        b.path("trackingNumber").asText(null));
                return json(map("fulfillmentId", "sim-fulfillment-1"));
            }
            throw new EbayApiException("eBay API HTTP 404: unknown path (simulated) " + path);
        }

        /** ORDER_CONFIRMATION webhook：ECDSA 真签名，公钥经模拟端点下发。 */
        public SimWebhook webhook(DummyOrder o) {
            String body = json(map("metadata", map("topic", "ORDER_CONFIRMATION"),
                    "notification", map("notificationId", "sim-n-1",
                            "data", map("username", shopCode, "orderId", o.id))));
            try {
                Signature signer = Signature.getInstance("SHA256withECDSA");
                signer.initSign(keyPair.getPrivate());
                signer.update(body.getBytes(StandardCharsets.UTF_8));
                String header = json(map("kid", "sim-k1", "signature",
                        Base64.getEncoder().encodeToString(signer.sign())));
                return new SimWebhook("ORDER_CONFIRMATION", body, header,
                        Map.of("X-EBAY-SIGNATURE", header));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }

    // ------------------------------------------------------------ Amazon

    /** Amazon SP-API 模拟：LWA/RDT、payload 信封、NextToken、MFN/AFN、SNS webhook。 */
    public static final class Amazon extends PlatformSimulator implements AmazonTransport {
        private final KeyPair keyPair;

        public Amazon(String sellerId) {
            super("amazon", sellerId, "sim-lwa-client", "sim-lwa-secret");
            seedOrders(7, "Unshipped", "Shipped");
            try {
                KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
                gen.initialize(2048);
                keyPair = gen.generateKeyPair();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        protected String orderId(int i) {
            return "111-000000" + i + "-000000" + i;
        }

        @Override
        public String request(String method, String url, Map<String, String> headers,
                              String body, String contentType) {
            FailureMode fail = gate(method, url, headers, body);
            if (fail == FailureMode.RATE_LIMITED) {
                throw new AmazonApiException("Amazon SP-API HTTP 429: {\"errors\":[{\"code\":\"QuotaExceeded\"}]}");
            }
            if (fail == FailureMode.UNAUTHORIZED) {
                throw new AmazonApiException("Amazon SP-API HTTP 401: {\"errors\":[{\"code\":\"Unauthorized\"}]}");
            }
            if (fail == FailureMode.SERVER_ERROR) {
                throw new AmazonApiException("Amazon SP-API HTTP 500: simulated");
            }
            String path = pathOf(url);
            if (path.endsWith("/auth/o2/token")) {
                boolean refresh = body != null && body.contains("grant_type=refresh_token");
                Map<String, Object> token = map("access_token", "Atza|sim-at",
                        "token_type", "bearer", "expires_in", 3600);
                if (!refresh) {
                    token.put("refresh_token", "Atzr|sim-rt");
                }
                return json(token);
            }
            if (path.contains("/tokens/2021-03-01/restrictedDataToken")) {
                return json(map("restrictedDataToken", "sim-rdt", "expiresIn", 3600));
            }
            if (url.contains("sns.") && url.endsWith("cert.pem")) {
                return "-----BEGIN PUBLIC KEY-----\n"
                        + Base64.getMimeEncoder().encodeToString(keyPair.getPublic().getEncoded())
                        + "\n-----END PUBLIC KEY-----";
            }
            if (path.endsWith("/orders/v0/orders")) {
                Map<String, String> params = queryParams(url);
                int offset = params.containsKey("NextToken")
                        ? Integer.parseInt(params.get("NextToken")) : 0;
                List<DummyOrder> slice = page(null, offset, pageSize);
                List<Object> list = new ArrayList<>();
                for (DummyOrder o : slice) {
                    list.add(map("AmazonOrderId", o.id, "OrderStatus", o.status,
                            "FulfillmentChannel", o.platformWarehouse ? "AFN" : "MFN",
                            "MarketplaceId", "ATVPDKIKX0DER",
                            "PurchaseDate", o.createdAt.toString(),
                            "LastUpdateDate", o.updatedAt.toString(),
                            "OrderTotal", map("CurrencyCode", o.currency,
                                    "Amount", o.total().toPlainString()),
                            "ShippingAddress", map("Name", o.recipientName,
                                    "AddressLine1", o.address, "City", o.city,
                                    "StateOrRegion", o.state, "PostalCode", o.zip,
                                    "CountryCode", o.country)));
                }
                Map<String, Object> payload = map("Orders", list);
                if (offset + slice.size() < orders.size()) {
                    payload.put("NextToken", String.valueOf(offset + slice.size()));
                }
                return json(map("payload", payload));
            }
            if (path.contains("/orderItems")) {
                String[] seg = path.split("/");
                String orderId = seg[seg.length - 2];
                DummyOrder o = order(orderId);
                List<Object> items = o == null ? List.of() : o.lines.stream()
                        .map(l -> (Object) map("OrderItemId", l.lineId(),
                                "SellerSKU", l.sku(), "Title", l.name(),
                                "QuantityOrdered", l.qty(),
                                "ItemPrice", map("CurrencyCode", o.currency,
                                        "Amount", l.unitPrice()
                                                .multiply(java.math.BigDecimal.valueOf(l.qty()))
                                                .toPlainString()))).toList();
                return json(map("payload", map("OrderItems", items)));
            }
            if (path.contains("/listings/2021-08-01/items/")) {
                JsonNode patch = parse(body).path("patches").path(0);
                String sku = path.substring(path.lastIndexOf('/') + 1);
                inventory.put(sku, patch.path("value").path(0)
                        .path("quantity").asInt(0));
                return json(map("status", "ACCEPTED", "submissionId", "sim-sub-1"));
            }
            if (path.contains("/shipmentConfirmation")) {
                String[] seg2 = path.split("/");
                String orderId = seg2[seg2.length - 2];
                JsonNode pkg = parse(body).path("packageDetail");
                markShipped(orderId, "Shipped", pkg.path("carrierCode").asText(null),
                        pkg.path("trackingNumber").asText(null));
                return json(map());
            }
            throw new AmazonApiException("Amazon SP-API HTTP 404: unknown path (simulated) " + path);
        }

        /** ORDER_CHANGE 通知：SNS 信封 + RSA 真签名，证书经模拟端点下发。 */
        public SimWebhook webhook(DummyOrder o) {
            String message = json(map("NotificationType", "ORDER_CHANGE",
                    "Payload", map("OrderChangeNotification",
                            map("SellerId", shopCode, "AmazonOrderId", o.id))));
            String timestamp = "2026-12-15T03:00:00.000Z";
            String topicArn = "arn:aws:sns:us-east-1:123456789012:spapi";
            String canonical = "Message\n" + message + "\nMessageId\nsim-msg-1\n"
                    + "Timestamp\n" + timestamp + "\nTopicArn\n" + topicArn
                    + "\nType\nNotification\n";
            try {
                Signature signer = Signature.getInstance("SHA256withRSA");
                signer.initSign(keyPair.getPrivate());
                signer.update(canonical.getBytes(StandardCharsets.UTF_8));
                String sig = Base64.getEncoder().encodeToString(signer.sign());
                String body = json(map("Type", "Notification", "MessageId", "sim-msg-1",
                        "TopicArn", topicArn, "Message", message,
                        "Timestamp", timestamp, "SignatureVersion", "2",
                        "Signature", sig,
                        "SigningCertURL", "https://sns.us-east-1.amazonaws.com/cert.pem"));
                return new SimWebhook("ORDER_CHANGE", body, sig, Map.of());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }

    // ------------------------------------------------------------ Walmart

    /** Walmart 模拟：client-credentials 短令牌、nextCursor、WFS 硬排除。 */
    public static final class Walmart extends PlatformSimulator implements WalmartTransport {
        public Walmart(String partnerId) {
            super("walmart", partnerId, "sim-seller-client", "sim-seller-secret");
            seedOrders(7, "Created", "Shipped");
        }

        @Override
        protected String orderId(int i) {
            return "SIM-PO-" + i;
        }

        @Override
        public String request(String method, String url, Map<String, String> headers,
                              String body, String contentType) {
            FailureMode fail = gate(method, url, headers, body);
            if (fail == FailureMode.RATE_LIMITED) {
                throw new WalmartApiException("Walmart Marketplace HTTP 429: {\"error\":[{\"code\":\"REQUEST_THRESHOLD_VIOLATED\"}]}");
            }
            if (fail == FailureMode.UNAUTHORIZED) {
                throw new WalmartApiException("Walmart Marketplace HTTP 401: {\"error\":[{\"code\":\"UNAUTHORIZED\"}]}");
            }
            if (fail == FailureMode.SERVER_ERROR) {
                throw new WalmartApiException("Walmart Marketplace HTTP 500: simulated");
            }
            String path = pathOf(url);
            if (path.endsWith("/v3/token")) {
                return json(map("accessToken", "sim-wm-at", "tokenType", "Bearer",
                        "expiresIn", 900));
            }
            if (path.endsWith("/v3/orders")) {
                Map<String, String> params = queryParams(url);
                int offset = params.containsKey("nextCursor")
                        ? Integer.parseInt(params.get("nextCursor")) : 0;
                List<DummyOrder> slice = page(null, offset, pageSize);
                List<Object> list = new ArrayList<>();
                for (DummyOrder o : slice) {
                    Map<String, Object> order = map("purchaseOrderId", o.id,
                            "customerOrderId", "SIM-CO-" + o.id,
                            "orderDate", o.createdAt.toEpochMilli(),
                            "shippingInfo", map("postalAddress", map(
                                    "name", o.recipientName, "address1", o.address,
                                    "city", o.city, "state", o.state,
                                    "postalCode", o.zip, "country", "USA")),
                            "orderLines", map("orderLine", o.lines.stream()
                                    .map(l -> map("lineNumber", "1",
                                            "item", map("productName", l.name(),
                                                    "sku", l.sku()),
                                            "orderLineQuantity", map("amount",
                                                    String.valueOf(l.qty()),
                                                    "unitOfMeasurement", "EACH"),
                                            "orderLineStatuses", map("orderLineStatus",
                                                    List.of(map("status", o.status,
                                                            "statusQuantity",
                                                            map("amount",
                                                                    String.valueOf(l.qty()))))),
                                            "charges", map("charge", List.of(map(
                                                    "chargeType", "PRODUCT",
                                                    "chargeAmount", map("currency", o.currency,
                                                            "amount", o.total())))))).toList()));
                    if (o.platformWarehouse) {
                        order.put("shipNode", map("type", "WFS"));
                    }
                    list.add(order);
                }
                Map<String, Object> meta = map("totalCount", orders.size());
                if (offset + slice.size() < orders.size()) {
                    meta.put("nextCursor", String.valueOf(offset + slice.size()));
                }
                return json(map("list", map("meta", meta,
                        "elements", map("order", list))));
            }
            if (path.contains("/v3/inventory") || path.contains("/v3/inventories/")) {
                JsonNode b = parse(body);
                String sku = queryParams(url).getOrDefault("sku",
                        path.substring(path.lastIndexOf('/') + 1));
                inventory.put(sku, b.path("quantity").path("amount").asInt(
                        b.path("amount").asInt(0)));
                return json(map());
            }
            if (path.contains("/shipping")) {
                String orderId = path.split("/orders/")[1].split("/")[0];
                JsonNode line = parse(body).path("orderShipment").path("orderLines")
                        .path("orderLine").path(0);
                JsonNode tracking = line.path("orderLineStatuses")
                        .path("orderLineStatus").path(0).path("trackingInfo");
                markShipped(orderId, "Shipped",
                        tracking.path("carrierName").path("carrier").asText(null),
                        tracking.path("trackingNumber").asText(null));
                return json(map());
            }
            throw new WalmartApiException("Walmart Marketplace HTTP 404: unknown path (simulated) " + path);
        }

        /** PO_CREATED webhook：连接级 secret HMAC hex 真签名。 */
        public SimWebhook webhook(DummyOrder o, String secret) {
            String body = json(map("eventType", "PO_CREATED", "partnerId", shopCode,
                    "resourceId", o.id, "eventId", "sim-evt-1"));
            String sig = hmacHex(secret, body);
            return new SimWebhook("PO_CREATED", body, sig, Map.of());
        }
    }

    // ------------------------------------------------------------ Temu

    /** Temu 模拟：router 单端点、逐请求验 MD5 sign、pageNumber 分页。 */
    public static final class Temu extends PlatformSimulator implements TemuTransport {
        public Temu(String mallId, String appKey, String appSecret) {
            super("temu", mallId, appKey, appSecret);
            seedOrders(105, "PENDING_SHIPMENT", "SHIPPED");
        }

        @Override
        protected String orderId(int i) {
            return "SIM-PO-" + i;
        }

        private String error(long code, String msg) {
            return json(map("success", false, "errorCode", code, "errorMsg", msg));
        }

        private String ok(Object result) {
            return json(map("success", true, "errorCode", 1000000, "result", result));
        }

        @Override
        public String request(String url, String jsonBody) {
            FailureMode fail = gate("POST", url, Map.of(), jsonBody);
            if (fail == FailureMode.RATE_LIMITED) {
                return error(4000001, "rate limit exceeded (simulated)");
            }
            if (fail == FailureMode.SERVER_ERROR) {
                throw new TemuApiException("Temu API HTTP 500: simulated");
            }
            JsonNode body = parse(jsonBody);
            if (!verifyTemuSign(body)) {
                return error(40001, "invalid sign (simulated)");
            }
            if (fail == FailureMode.UNAUTHORIZED) {
                return error(40002, "access token expired (simulated)");
            }
            String type = body.path("type").asText("");
            switch (type) {
                case "bg.open.accesstoken.create" -> {
                    return ok(map("accessToken", "sim-temu-at", "mallId", shopCode,
                            "expireTime", Instant.now().getEpochSecond() + 30L * 24 * 3600));
                }
                case "bg.order.list.v2.get" -> {
                    int pageNo = body.path("pageNumber").asInt(1);
                    int size = body.path("pageSize").asInt(100);
                    Instant since = body.hasNonNull("updateAfter")
                            ? Instant.ofEpochSecond(body.path("updateAfter").asLong()) : null;
                    List<DummyOrder> slice = page(since, (pageNo - 1) * size, size);
                    List<Object> items = new ArrayList<>();
                    for (DummyOrder o : slice) {
                        Map<String, Object> item = map("parentOrderSn", o.id,
                                "orderStatus", o.status,
                                "createTime", o.createdAt.getEpochSecond(),
                                "updateTime", o.updatedAt.getEpochSecond(),
                                "orderList", o.lines.stream().map(l -> map(
                                        "orderSn", l.lineId(), "extCode", l.sku(),
                                        "quantity", l.qty(), "goodsName", l.name(),
                                        "unitPrice", l.unitPrice()
                                                .movePointRight(2).intValue(),
                                        "currency", o.currency)).toList());
                        if (o.platformWarehouse) {
                            item.put("fulfillmentMode", "FULL_MANAGED");
                        }
                        items.add(item);
                    }
                    return ok(map("total", total(since), "pageItems", items));
                }
                case "bg.local.goods.stock.edit" -> {
                    inventory.put(body.path("skuId").asText(),
                            body.path("stockQuantity").asInt());
                    return ok(map());
                }
                case "bg.logistics.shipment.v2.confirm" -> {
                    markShipped(body.path("parentOrderSn").asText(), "SHIPPED",
                            body.path("carrierId").asText(null),
                            body.path("trackingNumber").asText(null));
                    return ok(map());
                }
                default -> {
                    return error(40404, "unknown type (simulated): " + type);
                }
            }
        }

        /** ORDER_STATUS_CHANGE webhook：连接级 secret HMAC hex 真签名。 */
        public SimWebhook webhook(DummyOrder o, String secret) {
            String body = json(map("eventType", "ORDER_STATUS_CHANGE",
                    "mallId", shopCode, "eventId", "sim-ev-1",
                    "data", map("parentOrderSn", o.id)));
            String sig = hmacHex(secret, body);
            return new SimWebhook("ORDER_STATUS_CHANGE", body, sig, Map.of());
        }
    }

    // ------------------------------------------------------------ Shopline

    /** Shopline 模拟：Shopify 同构 REST、page 分页、HMAC webhook。 */
    public static final class Shopline extends PlatformSimulator implements ShoplineTransport {
        public Shopline(String shopCode, String appSecret) {
            super("shopline", shopCode, "sim-app-key", appSecret);
            seedOrders(55, "null", "fulfilled");
        }

        @Override
        protected String orderId(int i) {
            return String.valueOf(1000 + i);
        }

        @Override
        protected String orderNo(int i) {
            return "#" + (1000 + i);
        }

        private Map<String, Object> orderJson(DummyOrder o) {
            boolean fulfilled = "fulfilled".equals(o.status) || o.platformWarehouse;
            return map("id", o.id, "name", o.orderNo, "financial_status", "paid",
                    "fulfillment_status", fulfilled ? "fulfilled" : null,
                    "cancelled_at", null, "currency", o.currency,
                    "total_price", o.total().toPlainString(),
                    "created_at", o.createdAt.toString(),
                    "updated_at", o.updatedAt.toString(),
                    "shipping_address", map("name", o.recipientName,
                            "country_code", o.country, "province_code", o.state,
                            "city", o.city, "address1", o.address, "zip", o.zip),
                    "line_items", o.lines.stream().map(l -> map("id", l.lineId(),
                            "sku", l.sku(), "quantity", l.qty(), "name", l.name(),
                            "price", l.unitPrice().toPlainString())).toList());
        }

        @Override
        public String request(String method, String url, Map<String, String> headers,
                              String jsonBody) {
            FailureMode fail = gate(method, url, headers, jsonBody);
            if (fail == FailureMode.RATE_LIMITED) {
                throw new ShoplineApiException("Shopline API HTTP 429: rate limit (simulated)");
            }
            if (fail == FailureMode.UNAUTHORIZED) {
                throw new ShoplineApiException("Shopline API HTTP 401: simulated");
            }
            if (fail == FailureMode.SERVER_ERROR) {
                throw new ShoplineApiException("Shopline API HTTP 500: simulated");
            }
            String path = pathOf(url);
            if (path.endsWith("/admin/oauth/token")) {
                return json(map("access_token", "sim-sl-at",
                        "refresh_token", "sim-sl-rt", "expires_in", 36000,
                        "scope", "read_orders,write_orders"));
            }
            if (path.endsWith("/shop.json")) {
                return json(map("shop", map("name", "Sim Store", "domain", shopCode,
                        "currency", "USD")));
            }
            if (path.endsWith("/orders.json")) {
                Map<String, String> params = queryParams(url);
                int pageNo = Integer.parseInt(params.getOrDefault("page", "1"));
                int limit = Integer.parseInt(params.getOrDefault("limit", "50"));
                Instant since = params.containsKey("updated_at_min")
                        ? Instant.parse(params.get("updated_at_min")) : null;
                List<Object> list = page(since, (pageNo - 1) * limit, limit)
                        .stream().map(o -> (Object) orderJson(o)).toList();
                return json(map("orders", list));
            }
            if (path.endsWith("/inventory_levels/set.json")) {
                JsonNode b = parse(jsonBody);
                inventory.put(b.path("inventory_item_id").asText(),
                        b.path("available").asInt());
                return json(map());
            }
            if (path.contains("/fulfillments.json")) {
                String orderId = path.split("/orders/")[1].split("/")[0];
                JsonNode f = parse(jsonBody).path("fulfillment");
                markShipped(orderId, "fulfilled",
                        f.path("tracking_company").asText(null),
                        f.path("tracking_number").asText(null));
                return json(map("fulfillment", map("id", "sim-f-1")));
            }
            throw new ShoplineApiException("Shopline API HTTP 404: unknown path (simulated) " + path);
        }

        /** orders/update webhook：HMAC-SHA256 base64 真签名。 */
        public SimWebhook webhook(DummyOrder o) {
            String body = json(orderJson(o));
            String sig = hmacBase64(appSecret, body);
            return new SimWebhook("orders/update", body, sig,
                    Map.of("X-Shopline-Hmac-Sha256", sig));
        }
    }
}
