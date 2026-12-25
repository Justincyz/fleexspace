package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.integration.canonical.IntegrationCanonical;
import com.fleexspace.integration.canonical.PlatformCanonical;
import com.fleexspace.integration.domain.IntegrationExceptionRecord;
import com.fleexspace.integration.repo.IntegrationExceptionRepository;
import com.fleexspace.integration.repo.OrderPoolEntryRepository;
import com.fleexspace.integration.repo.PlatformConnectionRepository;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.repo.LocationRepository;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.repo.ZoneRepository;
import com.fleexspace.outbound.domain.ChannelCoverage;
import com.fleexspace.outbound.repo.ChannelCoverageRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 平台层骨架 REST 全链（D0017 B2，Shopify 首发，替身适配器不接真实账号）：
 * 登记 → 授权发起/回调（state 校验、令牌密文、backing ACTIVE）→
 * 映射维护 → webhook 验签进池/重复幂等/坏签名拒绝 → 水位拉单
 * （平台仓硬排除、未知 SKU 挂起）→ 库存回写公式 → 发货确认 →
 * 令牌临期刷新轮换 → 解绑清令牌。
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = "fleex.platform.shopify.enabled=false")
class PlatformSkeletonEndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String OP = "plat-test-op";
    /** 桩页水位须晚于初始水位（授权时 now-5d）才会推进；固定日期会在
     *  运行日越过后变时间炸弹（2026-12-19 实证），故取相对时刻，断言不变。 */
    private static final Instant PAGE_WATERMARK = Instant.ofEpochSecond(Instant.now().getEpochSecond() + 3600);

    static final List<PlatformCanonical.InventoryLevelCommand> STOCK_CALLS =
            new CopyOnWriteArrayList<>();
    static final List<PlatformCanonical.ShipmentConfirmation> SHIP_CALLS =
            new CopyOnWriteArrayList<>();
    static volatile String pullSku = "PLAT-SKU-1";

    /** 替身 Shopify 适配器：官方形态语义的最小实现，记录回写调用。 */
    static class FakeShopifyAdapter implements PlatformCanonical.PlatformAdapter {
        @Override public String platformCode() { return "shopify"; }
        @Override public IntegrationCanonical.CapabilityMatrix capabilities() {
            return PlatformCanonical.platformChannel();
        }
        @Override public String buildAuthorizeUrl(PlatformCanonical.ShopRef shop, String state) {
            return "https://" + shop.shopCode() + "/admin/oauth/authorize?state=" + state;
        }
        @Override public PlatformCanonical.OAuthTokens exchangeCode(
                PlatformCanonical.ShopRef shop, String code) {
            // access token 临期（已过期）以触发刷新腿
            return new PlatformCanonical.OAuthTokens("at-old", "rt-old",
                    Instant.now().minusSeconds(60), Instant.now().plusSeconds(86400),
                    "read_orders");
        }
        @Override public PlatformCanonical.OAuthTokens refreshTokens(
                PlatformCanonical.ShopRef shop, String refreshToken) {
            assertEquals("rt-old", refreshToken);
            return new PlatformCanonical.OAuthTokens("at-new", "rt-new",
                    Instant.now().plusSeconds(3600), Instant.now().plusSeconds(86400),
                    "read_orders");
        }
        @Override public boolean verifyWebhook(String shopCode, String topic, String signature,
                                               String rawBody) {
            return "good-sig".equals(signature);
        }
        @Override public boolean supportsCustomToken() { return true; }
        @Override public PlatformCanonical.ShopProfile verifyCustomToken(
                PlatformCanonical.ShopRef shop, String accessToken) {
            if (!"shpat_good".equals(accessToken)) {
                throw new IllegalStateException("Shopify GraphQL 错误: [Invalid API key or access token]");
            }
            return new PlatformCanonical.ShopProfile(shop.shopCode(), "Custom Demo", "USD",
                    "read_orders,write_fulfillments");
        }
        @Override public boolean verifyWebhookWithSecret(String secret, String shopCode,
                                                         String topic, String signature,
                                                         String rawBody) {
            return "cust-secret".equals(secret) && "cust-sig".equals(signature);
        }
        @Override public boolean isDeauthorizationEvent(String topic) {
            return "app/uninstalled".equals(topic);
        }
        @Override public PlatformCanonical.PlatformOrderRecord parseWebhookOrder(String topic,
                                                                                String rawBody) {
            if (!topic.startsWith("orders/")) return null;
            try {
                JsonNode node = MAPPER.readTree(rawBody);
                return order(node.path("id").asText(), node.path("sku").asText(), true);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
        @Override public PlatformCanonical.OrderPullPage pullOrders(
                PlatformCanonical.ShopRef shop, String accessToken, Instant since, String cursor) {
            assertTrue("at-new".equals(accessToken) || "shpat_good".equals(accessToken),
                    accessToken);
            return new PlatformCanonical.OrderPullPage(List.of(
                    order("gid://shopify/Order/200", pullSku, true),
                    order("gid://shopify/Order/201", pullSku, false)),
                    null, PAGE_WATERMARK);
        }
        @Override public void setStock(PlatformCanonical.ShopRef shop, String accessToken,
                                       PlatformCanonical.InventoryLevelCommand command) {
            STOCK_CALLS.add(command);
        }
        @Override public void confirmShipment(PlatformCanonical.ShopRef shop, String accessToken,
                                              PlatformCanonical.ShipmentConfirmation confirmation) {
            SHIP_CALLS.add(confirmation);
        }
        private PlatformCanonical.PlatformOrderRecord order(String id, String sku,
                                                            boolean fulfillable) {
            return new PlatformCanonical.PlatformOrderRecord(id, "#1001", "UNFULFILLED/PAID",
                    fulfillable, false, fulfillable ? null : "平台仓单硬排除",
                    "gid://shopify/Location/9", "gid://shopify/FulfillmentOrder/1",
                    "Buyer", "US", "CA", "LA", "1 Main", "90001",
                    new BigDecimal("19.99"), "USD",
                    Instant.parse("2026-12-14T00:00:00Z"),
                    Instant.parse("2026-12-14T02:00:00Z"),
                    List.of(new PlatformCanonical.PlatformOrderLine("li-1", sku, 1, "Widget",
                            new BigDecimal("19.99"))),
                    Map.of());
        }
    }

    @TestConfiguration
    static class FakeAdapterConfig {
        @Bean
        PlatformCanonical.PlatformAdapter fakeShopifyAdapter() {
            return new FakeShopifyAdapter();
        }
    }

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired CustomerRepository customerRepository;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired ZoneRepository zoneRepository;
    @Autowired LocationRepository locationRepository;
    @Autowired ProductRepository productRepository;
    @Autowired InventoryService inventoryService;
    @Autowired ChannelCoverageRepository coverageRepository;
    @Autowired PlatformConnectionRepository platformConnectionRepository;
    @Autowired OrderPoolEntryRepository poolEntryRepository;
    @Autowired IntegrationExceptionRepository exceptionRepository;

    private record Fx(long tid, Customer customer, Warehouse warehouse, Product product,
                      String channel) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-PLAT-" + n, "平台租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("PLATWH" + n);
        w.setName("平台仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);
        Zone zone = new Zone();
        zone.setTenantId(tid);
        zone.setWarehouseId(w.getId());
        zone.setCode("ZP" + n);
        zone.setType(Zone.ZoneType.POSITIVE);
        zone.setEnabled(true);
        zone = zoneRepository.save(zone);
        Location loc = new Location();
        loc.setTenantId(tid);
        loc.setZoneId(zone.getId());
        loc.setCode("KW" + n);
        loc.setEnabled(true);
        loc = locationRepository.save(loc);
        Customer c = new Customer();
        c.setTenantId(tid);
        c.setCode("5PAE9" + String.format("%02d", n));
        c.setName("平台客户" + n);
        c.setAdminAccount("platcust" + n);
        c.setStatus(Customer.Status.ACTIVE);
        c.getBalances().put("USD", new BigDecimal("1000.0000"));
        c = customerRepository.save(c);
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(c.getId());
        p.setSku("PLAT-SKU-" + n);
        p.setName("平台产品" + n);
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        p.setLengthCm(new BigDecimal("10"));
        p.setWidthCm(new BigDecimal("10"));
        p.setHeightCm(new BigDecimal("10"));
        p.setWeightKg(new BigDecimal("0.500"));
        p = productRepository.save(p);
        inventoryService.putaway(tid, new InventoryService.PutawayCommand(
                c.getId(), w.getId(), p.getId(), loc.getId(), LocalDate.now(), null,
                Inventory.Quality.POSITIVE, 20, "TEST", "SEED-" + p.getSku()), OP);
        String channel = "PLATCH" + n;
        ChannelCoverage coverage = new ChannelCoverage();
        coverage.setTenantId(tid);
        coverage.setChannelCode(channel);
        coverage.setZipFrom("90000");
        coverage.setZipTo("99999");
        coverage.setMaxBillingWeightKg(new BigDecimal("50"));
        coverage.setVolumetricDivisor(5000);
        coverage.setCreatedBy(OP);
        coverage.setUpdatedBy(OP);
        coverageRepository.save(coverage);
        pullSku = p.getSku();
        return new Fx(tid, c, w, p, channel);
    }

    private JsonNode omp(long tid, MockHttpServletRequestBuilder req) throws Exception {
        String resp = mockMvc.perform(req.header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(resp).path("data");
    }

    @Test
    void platformSkeletonFullChain() throws Exception {
        Fx fx = scenario();
        String shop = "demo" + SEQ.get() + ".myshopify.com";

        // 登记平台连接
        String createBody = MAPPER.writeValueAsString(Map.of(
                "customerId", fx.customer().getId(),
                "platformCode", "shopify",
                "shopCode", shop,
                "shopName", "Demo",
                "warehouseIds", List.of(fx.warehouse().getId()),
                "directRelease", false,
                "defaultChannelCode", fx.channel()));
        JsonNode created = omp(fx.tid(), post("/api/omp/integration/platform-connections")
                .contentType(MediaType.APPLICATION_JSON).content(createBody));
        assertEquals("PENDING_AUTHORIZATION", created.path("status").asText());
        long connId = created.path("id").asLong();
        long backingId = created.path("integrationConnectionId").asLong();
        assertTrue(backingId > 0);

        // 未实现平台明示拒绝（七平台序列已收官，取虚构平台码）
        mockMvc.perform(post("/api/omp/integration/platform-connections")
                        .header("X-Tenant-Id", fx.tid())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody.replace("shopify", "unknown_platform")))
                .andExpect(status().is4xxClientError());

        // 发起授权 + 坏 state 回调拒绝 + 正确回调
        JsonNode start = omp(fx.tid(), post(
                "/api/omp/integration/platform-connections/" + connId + "/begin-authorization"));
        String state = start.path("state").asText();
        assertTrue(start.path("authorizeUrl").asText().contains(shop));
        mockMvc.perform(get("/openapi/v1/platform-oauth/shopify/callback")
                        .param("code", "code-1").param("state", "wrong").param("shop", shop))
                .andExpect(status().is4xxClientError());
        JsonNode callback = MAPPER.readTree(mockMvc.perform(
                        get("/openapi/v1/platform-oauth/shopify/callback")
                                .param("code", "code-1").param("state", state).param("shop", shop))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8)).path("data");
        assertEquals("AUTHORIZED", callback.path("status").asText());
        var stored = platformConnectionRepository.findById(connId).orElseThrow();
        assertNotEquals("at-old", stored.getAccessTokenCipher());
        assertTrue(stored.getAccessTokenCipher() != null
                && !stored.getAccessTokenCipher().contains("at-old"));

        // 映射维护：位置 + SKU（同步配对中心）
        omp(fx.tid(), put("/api/omp/integration/platform-connections/" + connId
                        + "/location-mappings")
                .contentType(MediaType.APPLICATION_JSON)
                .content(MAPPER.writeValueAsString(Map.of(
                        "platformLocationId", "gid://shopify/Location/9",
                        "warehouseId", fx.warehouse().getId()))));
        omp(fx.tid(), put("/api/omp/integration/platform-connections/" + connId + "/sku-mappings")
                .contentType(MediaType.APPLICATION_JSON)
                .content(MAPPER.writeValueAsString(Map.of(
                        "platformSku", fx.product().getSku(),
                        "platformInventoryItemId", "gid://shopify/InventoryItem/1",
                        "productId", fx.product().getId()))));

        // webhook 坏签名拒绝；好签名进池；重复事件幂等
        String whBody = "{\"id\":\"gid://shopify/Order/100\",\"sku\":\""
                + fx.product().getSku() + "\"}";
        mockMvc.perform(post("/openapi/v1/platform-webhooks/shopify")
                        .header("X-Shopify-Shop-Domain", shop)
                        .header("X-Shopify-Topic", "orders/create")
                        .header("X-Shopify-Webhook-Id", "evt-1")
                        .header("X-Shopify-Hmac-Sha256", "bad")
                        .contentType(MediaType.APPLICATION_JSON).content(whBody))
                .andExpect(status().isUnauthorized());
        // D-64-01：验签失败异常登记须落库（不随 401 事务回滚），异常必有落点
        var sigExceptions = exceptionRepository.findByTenantIdOrderByIdDesc(fx.tid()).stream()
                .filter(e -> e.getReason() != null && e.getReason().contains("验签失败"))
                .toList();
        assertEquals(1, sigExceptions.size());
        assertEquals(IntegrationExceptionRecord.Type.VALIDATION_FAILED,
                sigExceptions.get(0).getType());
        assertEquals(IntegrationExceptionRecord.Status.OPEN, sigExceptions.get(0).getStatus());
        assertEquals(backingId, sigExceptions.get(0).getConnectionId());
        JsonNode wh = MAPPER.readTree(mockMvc.perform(post("/openapi/v1/platform-webhooks/shopify")
                        .header("X-Shopify-Shop-Domain", shop)
                        .header("X-Shopify-Topic", "orders/create")
                        .header("X-Shopify-Webhook-Id", "evt-1")
                        .header("X-Shopify-Hmac-Sha256", "good-sig")
                        .contentType(MediaType.APPLICATION_JSON).content(whBody))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8)).path("data");
        assertEquals("ACCEPTED", wh.path("outcome").asText());
        assertEquals("PENDING_RELEASE", wh.path("poolStatus").asText());
        JsonNode whDup = MAPPER.readTree(mockMvc.perform(
                        post("/openapi/v1/platform-webhooks/shopify")
                                .header("X-Shopify-Shop-Domain", shop)
                                .header("X-Shopify-Topic", "orders/create")
                                .header("X-Shopify-Webhook-Id", "evt-1")
                                .header("X-Shopify-Hmac-Sha256", "good-sig")
                                .contentType(MediaType.APPLICATION_JSON).content(whBody))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8)).path("data");
        assertEquals("DUPLICATE", whDup.path("outcome").asText());

        // 池单来源标记 CHANNEL_STORE + 业务身份键
        var pool = poolEntryRepository.findByTenantIdAndConnectionIdAndExternalOrderNo(
                fx.tid(), backingId, "gid://shopify/Order/100").orElseThrow();
        assertEquals("CHANNEL_STORE", pool.getSourceType().name());
        assertEquals("shopify:" + shop + ":gid://shopify/Order/100",
                pool.getBusinessIdentityKey());

        // 水位拉单：临期令牌先刷新轮换；1 单进池 + 1 单平台仓硬排除
        JsonNode pull = omp(fx.tid(), post(
                "/api/omp/integration/platform-connections/" + connId + "/pull-orders"));
        assertEquals("SUCCEEDED", pull.path("status").asText());
        assertEquals(2, pull.path("fetched").asInt());
        assertEquals(1, pull.path("accepted").asInt());
        assertEquals(1, pull.path("excluded").asInt());
        stored = platformConnectionRepository.findById(connId).orElseThrow();
        assertEquals(PAGE_WATERMARK, stored.getOrderWatermark());

        // 库存回写：未启用 SKIPPED → 启用比例 50% 后 20 件可用推 10
        JsonNode skipped = omp(fx.tid(), post(
                "/api/omp/integration/platform-connections/" + connId + "/push-inventory"));
        assertEquals("SKIPPED", skipped.path("status").asText());
        omp(fx.tid(), put("/api/omp/integration/platform-connections/" + connId + "/sync-settings")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"inventorySyncEnabled\":true,\"syncRatioPercent\":50}"));
        STOCK_CALLS.clear();
        JsonNode pushed = omp(fx.tid(), post(
                "/api/omp/integration/platform-connections/" + connId + "/push-inventory"));
        assertEquals("SUCCEEDED", pushed.path("status").asText());
        assertEquals(1, STOCK_CALLS.size());
        assertEquals(10, STOCK_CALLS.get(0).absoluteQty());

        // 发货确认
        SHIP_CALLS.clear();
        JsonNode shipped = omp(fx.tid(), post(
                "/api/omp/integration/platform-connections/" + connId + "/confirm-shipment")
                .contentType(MediaType.APPLICATION_JSON)
                .content(MAPPER.writeValueAsString(Map.of(
                        "platformOrderId", "gid://shopify/Order/100",
                        "platformFulfillmentRef", "gid://shopify/FulfillmentOrder/1",
                        "carrierName", "UPS", "trackingNo", "1Z999"))));
        assertEquals("SUCCEEDED", shipped.path("status").asText());
        assertEquals("1Z999", SHIP_CALLS.get(0).trackingNo());

        // 同步运行记录可查
        JsonNode runs = omp(fx.tid(), get(
                "/api/omp/integration/platform-connections/" + connId + "/sync-runs"));
        assertTrue(runs.size() >= 4);

        // 解绑事件清令牌
        JsonNode uninstalled = MAPPER.readTree(mockMvc.perform(
                        post("/openapi/v1/platform-webhooks/shopify")
                                .header("X-Shopify-Shop-Domain", shop)
                                .header("X-Shopify-Topic", "app/uninstalled")
                                .header("X-Shopify-Webhook-Id", "evt-2")
                                .header("X-Shopify-Hmac-Sha256", "good-sig")
                                .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8)).path("data");
        assertEquals("DEAUTHORIZED", uninstalled.path("outcome").asText());
        stored = platformConnectionRepository.findById(connId).orElseThrow();
        assertEquals("DISABLED", stored.getStatus().name());
        assertEquals(null, stored.getAccessTokenCipher());
    }

    /**
     * custom app token 接入（Justin 2026-12-15 定案：不是 public app，
     * 只取客户 Shopify 发货信息）：坏 token 明示拒绝不落库；好 token
     * 校验通过即 AUTHORIZED、密文落库不回显、webhook 以客户 app
     * secret 验签进池、拉单走同一管道；解绑清 token 与 secret。
     */
    @Test
    void customAppTokenConnectChain() throws Exception {
        Fx fx = scenario();
        String shop = "cust" + SEQ.get() + ".myshopify.com";
        JsonNode created = omp(fx.tid(), post("/api/omp/integration/platform-connections")
                .contentType(MediaType.APPLICATION_JSON)
                .content(MAPPER.writeValueAsString(Map.of(
                        "customerId", fx.customer().getId(),
                        "platformCode", "shopify",
                        "shopCode", shop,
                        "warehouseIds", List.of(fx.warehouse().getId()),
                        "directRelease", false,
                        "defaultChannelCode", fx.channel()))));
        long connId = created.path("id").asLong();
        assertEquals("OAUTH", created.path("authMethod").asText());

        // 坏 token：明示拒绝、状态不进授权、token 不落库、异常有落点
        String badResp = mockMvc.perform(post(
                        "/api/omp/integration/platform-connections/" + connId + "/connect-custom-token")
                        .header("X-Tenant-Id", fx.tid())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"accessToken\":\"shpat_bad\"}"))
                .andExpect(status().is4xxClientError())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(badResp.contains("custom app token 校验失败"), badResp);
        var stored = platformConnectionRepository.findById(connId).orElseThrow();
        assertEquals("PENDING_AUTHORIZATION", stored.getStatus().name());
        assertEquals(null, stored.getAccessTokenCipher());
        assertTrue(exceptionRepository.findByTenantIdOrderByIdDesc(fx.tid()).stream()
                .anyMatch(e -> e.getReason() != null && e.getReason().contains("custom app token")));

        // 好 token + webhook secret：录入即已授权，响应不回显 token/secret
        String okResp = mockMvc.perform(post(
                        "/api/omp/integration/platform-connections/" + connId + "/connect-custom-token")
                        .header("X-Tenant-Id", fx.tid())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"accessToken\":\"shpat_good\",\"webhookSecret\":\"cust-secret\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(!okResp.contains("shpat_good") && !okResp.contains("cust-secret"), okResp);
        JsonNode connected = MAPPER.readTree(okResp).path("data");
        assertEquals("AUTHORIZED", connected.path("status").asText());
        assertEquals("CUSTOM_TOKEN", connected.path("authMethod").asText());
        assertEquals("Custom Demo", connected.path("shopName").asText());
        assertEquals("read_orders,write_fulfillments", connected.path("scopes").asText());
        assertTrue(connected.path("hasWebhookSecret").asBoolean());
        stored = platformConnectionRepository.findById(connId).orElseThrow();
        assertTrue(stored.getAccessTokenCipher() != null
                && !stored.getAccessTokenCipher().contains("shpat_good"));
        assertTrue(stored.getWebhookSecretCipher() != null
                && !stored.getWebhookSecretCipher().contains("cust-secret"));
        assertEquals(null, stored.getRefreshTokenCipher());
        assertEquals(null, stored.getTokenExpiresAt());

        // 已授权 custom 连接不可再走 OAuth 发起（防状态机打架，明示）
        mockMvc.perform(post("/api/omp/integration/platform-connections/" + connId
                        + "/begin-authorization").header("X-Tenant-Id", fx.tid()))
                .andExpect(status().is4xxClientError());

        // 位置映射（订单分仓落点，同骨架链口径）
        omp(fx.tid(), put("/api/omp/integration/platform-connections/" + connId
                        + "/location-mappings")
                .contentType(MediaType.APPLICATION_JSON)
                .content(MAPPER.writeValueAsString(Map.of(
                        "platformLocationId", "gid://shopify/Location/9",
                        "warehouseId", fx.warehouse().getId()))));

        // webhook 以客户 app secret 验签进池；全局签名口径不通
        String whBody = "{\"id\":\"gid://shopify/Order/300\",\"sku\":\""
                + fx.product().getSku() + "\"}";
        mockMvc.perform(post("/openapi/v1/platform-webhooks/shopify")
                        .header("X-Shopify-Shop-Domain", shop)
                        .header("X-Shopify-Topic", "orders/create")
                        .header("X-Shopify-Webhook-Id", "evt-c1")
                        .header("X-Shopify-Hmac-Sha256", "good-sig")
                        .contentType(MediaType.APPLICATION_JSON).content(whBody))
                .andExpect(status().isUnauthorized());
        JsonNode wh = MAPPER.readTree(mockMvc.perform(post("/openapi/v1/platform-webhooks/shopify")
                        .header("X-Shopify-Shop-Domain", shop)
                        .header("X-Shopify-Topic", "orders/create")
                        .header("X-Shopify-Webhook-Id", "evt-c1")
                        .header("X-Shopify-Hmac-Sha256", "cust-sig")
                        .contentType(MediaType.APPLICATION_JSON).content(whBody))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8)).path("data");
        assertEquals("ACCEPTED", wh.path("outcome").asText());

        // 拉单走同一管道（custom token 无刷新）
        JsonNode pull = omp(fx.tid(), post(
                "/api/omp/integration/platform-connections/" + connId + "/pull-orders"));
        assertEquals("SUCCEEDED", pull.path("status").asText());

        // 解绑清 token 与 webhook secret
        omp(fx.tid(), post("/api/omp/integration/platform-connections/" + connId + "/disconnect"));
        stored = platformConnectionRepository.findById(connId).orElseThrow();
        assertEquals("DISABLED", stored.getStatus().name());
        assertEquals(null, stored.getAccessTokenCipher());
        assertEquals(null, stored.getWebhookSecretCipher());
    }
}
