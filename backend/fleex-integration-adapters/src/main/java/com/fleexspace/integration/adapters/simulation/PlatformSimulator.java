package com.fleexspace.integration.adapters.simulation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 平台模拟器共通内核（设计：开发文档/第三方API对接模拟设计-20261218.md）：
 * 有状态 dummy 店铺——订单表/库存表/发货记录/请求日志，确定性种子，
 * 分页/水位/验签/错误注入按各平台公开样例结构模拟。
 * 只用自造 dummy data（SIM- 前缀），不含任何真实店铺/买家数据；
 * 非 Spring 组件，不进生产装配（生产走 Http*Transport），
 * 模拟通过不构成真实联通证明。
 */
public class PlatformSimulator {

    /** 错误注入模式：限流/未授权/服务端错误/业务拒绝（userErrors 类）。 */
    public enum FailureMode {RATE_LIMITED, UNAUTHORIZED, SERVER_ERROR, USER_ERROR}

    /** dummy 订单行。 */
    public record DummyLine(String lineId, String sku, int qty, String name,
                            BigDecimal unitPrice) {
    }

    /** dummy 订单：status 为平台状态词，platformWarehouse=true 为平台仓单样本。 */
    public static final class DummyOrder {
        public final String id;
        public final String orderNo;
        public String status;
        public final boolean platformWarehouse;
        public final Instant createdAt;
        public Instant updatedAt;
        public final List<DummyLine> lines;
        public final String recipientName = "Sim Buyer";
        public final String country = "US";
        public final String state = "CA";
        public final String city = "Los Angeles";
        public final String address = "1 Sim Street";
        public final String zip = "90001";
        public final String currency = "USD";

        DummyOrder(String id, String orderNo, String status, boolean platformWarehouse,
                   Instant createdAt, List<DummyLine> lines) {
            this.id = id;
            this.orderNo = orderNo;
            this.status = status;
            this.platformWarehouse = platformWarehouse;
            this.createdAt = createdAt;
            this.updatedAt = createdAt.plusSeconds(3600);
            this.lines = lines;
        }

        public BigDecimal total() {
            return lines.stream()
                    .map(l -> l.unitPrice().multiply(BigDecimal.valueOf(l.qty())))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
        }
    }

    /** 一次被模拟平台收到的请求（可断言）。 */
    public record SimRequest(String method, String url, Map<String, String> headers,
                             String body) {
    }

    /** 已发货记录。 */
    public record SimShipment(String orderId, String carrier, String trackingNo) {
    }

    /** webhook 事件：主题 + 原始体 + 签名（置于平台约定头/字段）。 */
    public record SimWebhook(String topic, String rawBody, String signature,
                             Map<String, String> headers) {
    }

    protected final ObjectMapper mapper = new ObjectMapper();
    protected final String platformCode;
    protected final String shopCode;
    protected final String appKey;
    protected final String appSecret;
    protected final List<DummyOrder> orders = new ArrayList<>();
    protected final Map<String, Integer> inventory = new LinkedHashMap<>();
    protected final List<SimShipment> shipments = new ArrayList<>();
    protected final List<SimRequest> requests = new ArrayList<>();
    protected int pageSize = 2;
    private FailureMode failNext;
    private int rateLimit = Integer.MAX_VALUE;
    private int requestCount;

    protected PlatformSimulator(String platformCode, String shopCode,
                                String appKey, String appSecret) {
        this.platformCode = platformCode;
        this.shopCode = shopCode;
        this.appKey = appKey;
        this.appSecret = appSecret;
    }

    // ------------------------------------------------------------ 种子与状态

    /**
     * 确定性种子：n 单中每第 5 单为平台仓单样本、每第 7 单为已发货样本
     * （状态词由子类词表给出），其余可履约；SKU 带 SIM- 前缀。
     */
    public PlatformSimulator seedOrders(int n, String fulfillableStatus,
                                        String shippedStatus) {
        Instant base = Instant.parse("2026-12-15T00:00:00Z");
        for (int i = 1; i <= n; i++) {
            boolean warehouse = i % 5 == 0;
            String status = i % 7 == 0 ? shippedStatus : fulfillableStatus;
            orders.add(new DummyOrder(orderId(i), orderNo(i), status, warehouse,
                    base.plusSeconds(i * 600L),
                    List.of(new DummyLine(lineId(i), "SIM-SKU-" + (1 + i % 3),
                            1 + i % 2, "Sim Widget " + i,
                            new BigDecimal("19.99")))));
        }
        return this;
    }

    protected String orderId(int i) {
        return "SIM-ORDER-" + i;
    }

    protected String orderNo(int i) {
        return "SIM-" + (1000 + i);
    }

    protected String lineId(int i) {
        return "SIM-LINE-" + i;
    }

    public PlatformSimulator pageSize(int pageSize) {
        this.pageSize = pageSize;
        return this;
    }

    /** 下一次请求注入失败（消费一次）。 */
    public PlatformSimulator failNext(FailureMode mode) {
        this.failNext = mode;
        return this;
    }

    /** 请求数上限：超过后恒限流（模拟平台配额）。 */
    public PlatformSimulator rateLimit(int maxRequests) {
        this.rateLimit = maxRequests;
        return this;
    }

    public List<DummyOrder> orders() {
        return orders;
    }

    public Map<String, Integer> inventory() {
        return inventory;
    }

    public List<SimShipment> shipments() {
        return shipments;
    }

    public List<SimRequest> requests() {
        return requests;
    }

    public DummyOrder order(String id) {
        return orders.stream().filter(o -> o.id.equals(id)).findFirst().orElse(null);
    }

    // ------------------------------------------------------------ 请求管线

    /** 记录请求并消费错误注入/限流；返回非 null 表示应按该模式失败。 */
    protected FailureMode gate(String method, String url,
                               Map<String, String> headers, String body) {
        requests.add(new SimRequest(method, url,
                headers == null ? Map.of() : headers, body));
        requestCount++;
        if (requestCount > rateLimit) {
            return FailureMode.RATE_LIMITED;
        }
        FailureMode mode = failNext;
        failNext = null;
        return mode;
    }

    /** 按水位过滤 + offset 分页，返回 [本页, 下一 offset 或 -1]。 */
    protected List<DummyOrder> page(Instant since, int offset, int size) {
        List<DummyOrder> filtered = orders.stream()
                .filter(o -> since == null || !o.updatedAt.isBefore(since))
                .toList();
        if (offset >= filtered.size()) {
            return List.of();
        }
        return filtered.subList(offset, Math.min(filtered.size(), offset + size));
    }

    protected int total(Instant since) {
        return (int) orders.stream()
                .filter(o -> since == null || !o.updatedAt.isBefore(since)).count();
    }

    /** 发货确认落状态：单翻已发货词、更新时间推进、记录 tracking。 */
    protected void markShipped(String orderId, String shippedStatus,
                               String carrier, String trackingNo) {
        DummyOrder order = order(orderId);
        if (order != null) {
            order.status = shippedStatus;
            order.updatedAt = order.updatedAt.plusSeconds(7200);
        }
        shipments.add(new SimShipment(orderId, carrier, trackingNo));
    }

    // ------------------------------------------------------------ 工具

    protected String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("模拟报文构造失败", e);
        }
    }

    protected JsonNode parse(String body) {
        try {
            return body == null || body.isBlank()
                    ? mapper.createObjectNode() : mapper.readTree(body);
        } catch (Exception e) {
            return mapper.createObjectNode();
        }
    }

    protected static Map<String, String> queryParams(String url) {
        Map<String, String> params = new LinkedHashMap<>();
        int q = url.indexOf('?');
        if (q < 0) {
            return params;
        }
        for (String pair : url.substring(q + 1).split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                params.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                        URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
            }
        }
        return params;
    }

    protected static String pathOf(String url) {
        String noQuery = url.split("\\?")[0];
        int scheme = noQuery.indexOf("://");
        int slash = scheme < 0 ? -1 : noQuery.indexOf('/', scheme + 3);
        return slash < 0 ? noQuery : noQuery.substring(slash);
    }

    protected static String hmacHex(String secret, String plain) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8),
                    "HmacSHA256"));
            return HexFormat.of().formatHex(
                    mac.doFinal(plain.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    protected static String hmacBase64(String secret, String plain) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8),
                    "HmacSHA256"));
            return Base64.getEncoder().encodeToString(
                    mac.doFinal(plain.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    protected static String md5Upper(String plain) {
        try {
            return HexFormat.of().withUpperCase().formatHex(MessageDigest
                    .getInstance("MD5").digest(plain.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** TikTok 请求签名独立复算（secret+path+参数升序 k+v+body+secret）。 */
    protected boolean verifyTikTokSign(String url, String body) {
        Map<String, String> params = queryParams(url);
        String sign = params.get("sign");
        if (sign == null) {
            return false;
        }
        StringBuilder plain = new StringBuilder(appSecret).append(pathOf(url));
        new TreeMap<>(params).forEach((k, v) -> {
            if (!"sign".equals(k) && !"access_token".equals(k)) {
                plain.append(k).append(v);
            }
        });
        if (body != null) {
            plain.append(body);
        }
        plain.append(appSecret);
        return hmacHex(appSecret, plain.toString()).equals(sign);
    }

    /** Temu 请求签名独立复算（secret+参数升序 k+v+secret，MD5 大写）。 */
    protected boolean verifyTemuSign(JsonNode body) {
        String sign = body.path("sign").asText(null);
        if (sign == null) {
            return false;
        }
        Map<String, String> params = new TreeMap<>();
        body.fields().forEachRemaining(e -> {
            if (!"sign".equals(e.getKey())) {
                params.put(e.getKey(), e.getValue().isNumber()
                        ? e.getValue().numberValue().toString()
                        : e.getValue().asText());
            }
        });
        StringBuilder plain = new StringBuilder(appSecret);
        params.forEach((k, v) -> plain.append(k).append(v));
        plain.append(appSecret);
        return md5Upper(plain.toString()).equals(sign);
    }
}
