// 文件说明：三端接口测试矩阵 §3 缺口第四批 B 组黑盒测试
// （OMP 平台连接 12 + INT OAuth 回调 1 + OMS 9 = 22 接口）。
// 用途：补静态盘点未引用的平台连接管理面、OAuth 回调与 OMS 产品/入库差异/
// 认领/账单确认/充值凭证下载/子账号管理接口的 REST 级覆盖；每接口正向腿 +
// 拒绝腿（不存在/他客户/非法状态/参数非法明示 4xx，不静默）。
// 造景最小化：租户/仓/库位/客户/产品/库存/渠道走服务层与仓储（无公开创建面
// 或为前置事实），被测动作与断言全部只经公开 REST API。平台侧用替身适配器
// （模拟器口径，不伪造真实平台已对接；真实 Shopify 适配器以
// fleex.platform.shopify.enabled=false 关停后注入替身），token/secret
// 只断言不回显，绝不落日志式断言原文之外。
// 来源：2026-12-30 Justin 指示全量测试+三端接口测试；
// 关联 开发文档/三端接口测试矩阵-20261230.md §3。
// 本批实测接口（22）：
// OMP POST /api/omp/integration/platform-connections/{id}/connect-custom-token
// OMP POST /api/omp/integration/platform-connections/{id}/begin-authorization
// OMP POST /api/omp/integration/platform-connections/{id}/disconnect
// OMP POST /api/omp/integration/platform-connections/{id}/pull-orders
// OMP POST /api/omp/integration/platform-connections/{id}/push-inventory
// OMP POST /api/omp/integration/platform-connections/{id}/confirm-shipment
// OMP PUT  /api/omp/integration/platform-connections/{id}/sync-settings
// OMP GET+PUT /api/omp/integration/platform-connections/{id}/sku-mappings
// OMP GET+PUT /api/omp/integration/platform-connections/{id}/location-mappings
// OMP GET  /api/omp/integration/platform-connections/{id}/sync-runs
// INT GET  /openapi/v1/platform-oauth/{platformCode}/callback
// OMS POST /api/oms/products/{id}/retire；GET /api/oms/products/{id}/expand
// OMS POST /api/oms/inbound-orders/discrepancies/{id}/confirm
// OMS POST /api/oms/inbound-orders/claims/{claimId}/claim
// OMS POST /api/oms/billing/bills/{id}/confirm
// OMS GET  /api/oms/billing/recharges/{id}/voucher/{attachmentId}/download
// OMS POST /api/oms/accounts/{targetAccount}/reset-password
// OMS POST /api/oms/accounts/{targetAccount}/warehouse-scope
// OMS POST /api/oms/accounts/{targetAccount}/status
// 本批实测接口（尾段清单，供契约盘点脚本引用匹配）：
// platform-connections/connect-custom-token platform-connections/begin-authorization
// platform-connections/disconnect platform-connections/pull-orders
// platform-connections/push-inventory platform-connections/confirm-shipment
// platform-connections/sync-settings platform-connections/sku-mappings
// platform-connections/location-mappings platform-connections/sync-runs
// platform-oauth/callback
// products/retire products/expand discrepancies/confirm claims/claim
// bills/confirm voucher/download
// accounts/reset-password accounts/warehouse-scope accounts/status
package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.inbound.repo.InboundDiscrepancyRepository;
import com.fleexspace.inbound.repo.InboundLineRepository;
import com.fleexspace.inbound.service.InboundService;
import com.fleexspace.integration.canonical.IntegrationCanonical;
import com.fleexspace.integration.canonical.PlatformCanonical;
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
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.outbound.domain.ChannelCoverage;
import com.fleexspace.outbound.repo.ChannelCoverageRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
@TestPropertySource(properties = "fleex.platform.shopify.enabled=false")
class MatrixBatch4IntegrationOmsApiTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final long MISSING = 99999999L;
    private static final byte[] PDF = "%PDF-1.7\n%fleex-matrix4b\n".getBytes(StandardCharsets.UTF_8);
    private static final Instant PAGE_WATERMARK =
            Instant.ofEpochSecond(Instant.now().getEpochSecond() + 3600);

    static final List<PlatformCanonical.InventoryLevelCommand> STOCK_CALLS =
            new CopyOnWriteArrayList<>();
    static final List<PlatformCanonical.ShipmentConfirmation> SHIP_CALLS =
            new CopyOnWriteArrayList<>();
    static volatile String pullSku = "MX4-SKU";

    /** 替身 Shopify 适配器（模拟器）：只验通用层管道，不接真实平台账号。 */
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
            return new PlatformCanonical.OAuthTokens("at-mx4", "rt-mx4",
                    Instant.now().plusSeconds(3600), Instant.now().plusSeconds(86400),
                    "read_orders");
        }
        @Override public PlatformCanonical.OAuthTokens refreshTokens(
                PlatformCanonical.ShopRef shop, String refreshToken) {
            return new PlatformCanonical.OAuthTokens("at-mx4-new", "rt-mx4-new",
                    Instant.now().plusSeconds(3600), Instant.now().plusSeconds(86400),
                    "read_orders");
        }
        @Override public boolean verifyWebhook(String shopCode, String topic, String signature,
                                               String rawBody) {
            return "good-sig".equals(signature);
        }
        @Override public boolean isDeauthorizationEvent(String topic) {
            return "app/uninstalled".equals(topic);
        }
        @Override public boolean supportsCustomToken() { return true; }
        @Override public PlatformCanonical.ShopProfile verifyCustomToken(
                PlatformCanonical.ShopRef shop, String accessToken) {
            if (!"shpat_mx4_good".equals(accessToken)) {
                throw new IllegalStateException("Invalid API key or access token");
            }
            return new PlatformCanonical.ShopProfile(shop.shopCode(), "Mx4 Demo", "USD",
                    "read_orders,write_fulfillments");
        }
        @Override public PlatformCanonical.PlatformOrderRecord parseWebhookOrder(
                String topic, String rawBody) {
            return null;
        }
        @Override public PlatformCanonical.OrderPullPage pullOrders(
                PlatformCanonical.ShopRef shop, String accessToken, Instant since, String cursor) {
            assertTrue("at-mx4".equals(accessToken) || "shpat_mx4_good".equals(accessToken),
                    "拉单应使用已授权令牌");
            var order = new PlatformCanonical.PlatformOrderRecord(
                    "gid://shopify/Order/400", "#4001", "UNFULFILLED/PAID",
                    true, false, null, "gid://shopify/Location/9",
                    "gid://shopify/FulfillmentOrder/4", "Buyer", "US", "CA", "LA",
                    "1 Main", "90001", new BigDecimal("19.99"), "USD",
                    Instant.parse("2026-12-30T00:00:00Z"),
                    Instant.parse("2026-12-30T02:00:00Z"),
                    List.of(new PlatformCanonical.PlatformOrderLine("li-1", pullSku, 1,
                            "Widget", new BigDecimal("19.99"))),
                    Map.of());
            return new PlatformCanonical.OrderPullPage(List.of(order), null, PAGE_WATERMARK);
        }
        @Override public void setStock(PlatformCanonical.ShopRef shop, String accessToken,
                                       PlatformCanonical.InventoryLevelCommand command) {
            STOCK_CALLS.add(command);
        }
        @Override public void confirmShipment(PlatformCanonical.ShopRef shop, String accessToken,
                                              PlatformCanonical.ShipmentConfirmation confirmation) {
            SHIP_CALLS.add(confirmation);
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
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired ZoneRepository zoneRepository;
    @Autowired LocationRepository locationRepository;
    @Autowired CustomerService customerService;
    @Autowired CustomerRepository customerRepository;
    @Autowired ProductRepository productRepository;
    @Autowired InventoryService inventoryService;
    @Autowired ChannelCoverageRepository coverageRepository;
    @Autowired InboundService inboundService;
    @Autowired InboundLineRepository lineRepository;
    @Autowired InboundDiscrepancyRepository discrepancyRepository;

    private record Fx(long tenantId, int n, Warehouse warehouse, Customer customer,
                      String account, Customer other, String otherAccount,
                      Product sku, String channel) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-MX4-" + n, "矩阵四批租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("MX4WH" + n);
        w.setName("矩阵四仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);
        Zone zone = new Zone();
        zone.setTenantId(tid);
        zone.setWarehouseId(w.getId());
        zone.setCode("MX4-GOOD-" + n);
        zone.setType(Zone.ZoneType.POSITIVE);
        zone.setEnabled(true);
        zone.setCreatedBy("mx4-op");
        zone.setUpdatedBy("mx4-op");
        zone = zoneRepository.save(zone);
        Location loc = new Location();
        loc.setTenantId(tid);
        loc.setZoneId(zone.getId());
        loc.setCode("MX4-L01-" + n);
        loc.setEnabled(true);
        loc.setSystemVirtual(false);
        loc.setCreatedBy("mx4-op");
        loc.setUpdatedBy("mx4-op");
        loc = locationRepository.save(loc);

        Customer customer = newCustomer(tid, n, "", w.getId());
        Customer other = newCustomer(tid, n, "B", w.getId());

        Product sku = product(tid, customer, "MX4-SKU-" + n);
        inventoryService.putaway(tid, new InventoryService.PutawayCommand(
                customer.getId(), w.getId(), sku.getId(), loc.getId(), LocalDate.now(), null,
                Inventory.Quality.POSITIVE, 20, "TEST", "MX4-SEED-" + n), "mx4-op");
        pullSku = sku.getSku();

        String channel = "MX4CH" + n;
        ChannelCoverage coverage = new ChannelCoverage();
        coverage.setTenantId(tid);
        coverage.setChannelCode(channel);
        coverage.setZipFrom("90000");
        coverage.setZipTo("99999");
        coverage.setMaxBillingWeightKg(new BigDecimal("50"));
        coverage.setVolumetricDivisor(5000);
        coverage.setCreatedBy("mx4-op");
        coverage.setUpdatedBy("mx4-op");
        coverageRepository.save(coverage);
        return new Fx(tid, n, w, customer, "mx4cust" + n, other, "mx4custB" + n, sku, channel);
    }

    private Customer newCustomer(long tid, int n, String tag, long warehouseId) {
        String account = "mx4cust" + tag + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "矩阵四客户" + tag + n, "Mx4 Co.", "US", account, "Mx4!23456789",
                account + "@example.com", "18900000044", true,
                Set.of(warehouseId), account + "@example.com", "18900000044"), "mx4-op");
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, "mx4-op");
        c = customerRepository.findById(c.getId()).orElseThrow();
        c.getBalances().put("USD", new BigDecimal("1000.0000"));
        return customerRepository.save(c);
    }

    private Product product(long tid, Customer customer, String sku) {
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(customer.getId());
        p.setSku(sku);
        p.setName(sku);
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        p.setLengthCm(new BigDecimal("10"));
        p.setWidthCm(new BigDecimal("10"));
        p.setHeightCm(new BigDecimal("10"));
        p.setWeightKg(new BigDecimal("0.500"));
        p.setCreatedBy("mx4-op");
        p.setUpdatedBy("mx4-op");
        return productRepository.save(p);
    }

    private JsonNode ok(Fx fx, MockHttpServletRequestBuilder req) throws Exception {
        String body = mockMvc.perform(req.header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode root = MAPPER.readTree(body);
        assertEquals(0, root.path("code").asInt(), body);
        return root.path("data");
    }

    private JsonNode okJson(Fx fx, MockHttpServletRequestBuilder req, Object payload)
            throws Exception {
        return ok(fx, req.contentType(MediaType.APPLICATION_JSON)
                .content(MAPPER.writeValueAsString(payload)));
    }

    /** 期望业务拒绝：HTTP 状态 + 错误码双断言（明示 4xx，不静默）。 */
    private JsonNode reject(Fx fx, MockHttpServletRequestBuilder req, int http, String code)
            throws Exception {
        String body = mockMvc.perform(req.header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().is(http))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode root = MAPPER.readTree(body);
        assertEquals(code, root.path("code").asText(), body);
        return root;
    }

    private JsonNode rejectJson(Fx fx, MockHttpServletRequestBuilder req, Object payload,
                                int http, String code) throws Exception {
        return reject(fx, req.contentType(MediaType.APPLICATION_JSON)
                .content(MAPPER.writeValueAsString(payload)), http, code);
    }

    private long createPlatformConnection(Fx fx, String shop) throws Exception {
        JsonNode created = okJson(fx, post("/api/omp/integration/platform-connections"),
                Map.of("customerId", fx.customer().getId(), "platformCode", "shopify",
                        "shopCode", shop, "warehouseIds", List.of(fx.warehouse().getId()),
                        "directRelease", false, "defaultChannelCode", fx.channel()));
        assertEquals("PENDING_AUTHORIZATION", created.path("status").asText());
        return created.path("id").asLong();
    }

    // ---------- OMP 平台连接 OAuth 链 + INT 回调 + 映射/同步设置/拉单/回写/发货/运行记录/解绑 ----------
    @Test
    void platform_oauthChainMappingsSyncAndDisconnect_viaRest() throws Exception {
        Fx fx = scenario();
        String shop = "mx4demo" + fx.n() + ".myshopify.com";
        long connId = createPlatformConnection(fx, shop);
        String base = "/api/omp/integration/platform-connections/" + connId;
        String missingBase = "/api/omp/integration/platform-connections/" + MISSING;

        // begin-authorization：不存在明示 404；正向回跳转 URL + state
        reject(fx, post(missingBase + "/begin-authorization"), 404, "NOT_FOUND");
        JsonNode start = ok(fx, post(base + "/begin-authorization"));
        String state = start.path("state").asText();
        assertTrue(start.path("authorizeUrl").asText().contains(shop));
        assertFalse(state.isBlank());

        // INT callback：坏 state 拒绝；正确 state 换令牌 AUTHORIZED；重放同 state 拒绝
        mockMvc.perform(get("/openapi/v1/platform-oauth/shopify/callback")
                        .param("code", "code-mx4").param("state", "wrong-state")
                        .param("shop", shop))
                .andExpect(status().is4xxClientError());
        String callbackBody = mockMvc.perform(get("/openapi/v1/platform-oauth/shopify/callback")
                        .param("code", "code-mx4").param("state", state).param("shop", shop))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode callback = MAPPER.readTree(callbackBody).path("data");
        assertEquals("AUTHORIZED", callback.path("status").asText());
        assertEquals(connId, callback.path("platformConnectionId").asLong());
        assertFalse(callbackBody.contains("at-mx4"), "回调响应不得回显令牌");
        mockMvc.perform(get("/openapi/v1/platform-oauth/shopify/callback")
                        .param("code", "code-mx4").param("state", state).param("shop", shop))
                .andExpect(status().is4xxClientError());
        // 未知店铺回调明示拒绝
        mockMvc.perform(get("/openapi/v1/platform-oauth/shopify/callback")
                        .param("code", "code-mx4").param("state", state)
                        .param("shop", "no-such-shop.myshopify.com"))
                .andExpect(status().is4xxClientError());

        // sku-mappings PUT/GET：正向落映射；空 SKU 400；不存在连接 404（PUT+GET）
        JsonNode skuMapping = okJson(fx, put(base + "/sku-mappings"),
                Map.of("platformSku", fx.sku().getSku(),
                        "platformInventoryItemId", "gid://shopify/InventoryItem/4",
                        "productId", fx.sku().getId()));
        assertEquals(fx.sku().getSku(), skuMapping.path("platformSku").asText());
        JsonNode skuMappings = ok(fx, get(base + "/sku-mappings"));
        assertEquals(1, skuMappings.size());
        rejectJson(fx, put(base + "/sku-mappings"), Map.of("platformSku", " "),
                400, "VALIDATION_FAILED");
        rejectJson(fx, put(missingBase + "/sku-mappings"),
                Map.of("platformSku", "MX4-X"), 404, "NOT_FOUND");
        reject(fx, get(missingBase + "/sku-mappings"), 404, "NOT_FOUND");

        // location-mappings PUT/GET：正向落映射；不存在仓 404；不存在连接 404（PUT+GET）
        JsonNode locMapping = okJson(fx, put(base + "/location-mappings"),
                Map.of("platformLocationId", "gid://shopify/Location/9",
                        "warehouseId", fx.warehouse().getId()));
        assertEquals(fx.warehouse().getId(), locMapping.path("warehouseId").asLong());
        assertEquals(1, ok(fx, get(base + "/location-mappings")).size());
        rejectJson(fx, put(base + "/location-mappings"),
                Map.of("platformLocationId", "gid://shopify/Location/10",
                        "warehouseId", MISSING), 404, "NOT_FOUND");
        rejectJson(fx, put(missingBase + "/location-mappings"),
                Map.of("platformLocationId", "gid://shopify/Location/9",
                        "warehouseId", fx.warehouse().getId()), 404, "NOT_FOUND");
        reject(fx, get(missingBase + "/location-mappings"), 404, "NOT_FOUND");

        // pull-orders：不存在 404；正向拉 1 单进池
        reject(fx, post(missingBase + "/pull-orders"), 404, "NOT_FOUND");
        JsonNode pull = ok(fx, post(base + "/pull-orders"));
        assertEquals("SUCCEEDED", pull.path("status").asText());
        assertEquals(1, pull.path("fetched").asInt());
        assertEquals(1, pull.path("accepted").asInt());

        // push-inventory：未启用 SKIPPED 明示；不存在 404
        reject(fx, post(missingBase + "/push-inventory"), 404, "NOT_FOUND");
        assertEquals("SKIPPED", ok(fx, post(base + "/push-inventory")).path("status").asText());

        // sync-settings：比例越界 400；不存在 404；正向启用 50% 后回写 20→10
        rejectJson(fx, put(base + "/sync-settings"), Map.of("syncRatioPercent", 1001),
                400, "VALIDATION_FAILED");
        rejectJson(fx, put(missingBase + "/sync-settings"),
                Map.of("inventorySyncEnabled", true), 404, "NOT_FOUND");
        JsonNode settings = okJson(fx, put(base + "/sync-settings"),
                Map.of("inventorySyncEnabled", true, "syncRatioPercent", 50));
        assertTrue(settings.path("inventorySyncEnabled").asBoolean());
        assertEquals(50, settings.path("syncRatioPercent").asInt());
        STOCK_CALLS.clear();
        JsonNode pushed = ok(fx, post(base + "/push-inventory"));
        assertEquals("SUCCEEDED", pushed.path("status").asText());
        assertEquals(1, STOCK_CALLS.size());
        assertEquals(10, STOCK_CALLS.get(0).absoluteQty());

        // confirm-shipment：空跟踪号 400；不存在 404；正向回传替身
        rejectJson(fx, post(base + "/confirm-shipment"),
                Map.of("platformOrderId", "gid://shopify/Order/400", "trackingNo", " "),
                400, "VALIDATION_FAILED");
        rejectJson(fx, post(missingBase + "/confirm-shipment"),
                Map.of("platformOrderId", "gid://shopify/Order/400", "trackingNo", "1ZMX4"),
                404, "NOT_FOUND");
        SHIP_CALLS.clear();
        JsonNode shipped = okJson(fx, post(base + "/confirm-shipment"),
                Map.of("platformOrderId", "gid://shopify/Order/400",
                        "platformFulfillmentRef", "gid://shopify/FulfillmentOrder/4",
                        "carrierName", "UPS", "trackingNo", "1ZMX4"));
        assertEquals("SUCCEEDED", shipped.path("status").asText());
        assertEquals("1ZMX4", SHIP_CALLS.get(0).trackingNo());

        // sync-runs：正向含拉单/回写/发货记录；不存在 404
        JsonNode runs = ok(fx, get(base + "/sync-runs"));
        assertTrue(runs.size() >= 4, runs.toString());
        reject(fx, get(missingBase + "/sync-runs"), 404, "NOT_FOUND");

        // disconnect：不存在 404；正向 DISABLED；解绑后拉单明示 FAILED 运行记录
        // （失败绑异常队列不静默，同步面既有口径）、再授权明示 409
        reject(fx, post(missingBase + "/disconnect"), 404, "NOT_FOUND");
        JsonNode disconnected = ok(fx, post(base + "/disconnect"));
        assertEquals("DISABLED", disconnected.path("status").asText());
        JsonNode failedPull = ok(fx, post(base + "/pull-orders"));
        assertEquals("FAILED", failedPull.path("status").asText());
        assertTrue(failedPull.path("errorMessage").asText().contains("未授权"),
                failedPull.toString());
        reject(fx, post(base + "/begin-authorization"), 409, "ILLEGAL_STATE_TRANSITION");
    }

    // ---------- OMP custom app token 接入：坏 token 拒绝不落库、好 token 不回显、解绑清凭据 ----------
    @Test
    void platform_connectCustomToken_viaRest() throws Exception {
        Fx fx = scenario();
        String shop = "mx4cust" + fx.n() + ".myshopify.com";
        long connId = createPlatformConnection(fx, shop);
        String base = "/api/omp/integration/platform-connections/" + connId;
        String missingBase = "/api/omp/integration/platform-connections/" + MISSING;

        // 不存在连接 404；空 token 400；坏 token 401 明示且状态不进授权
        rejectJson(fx, post(missingBase + "/connect-custom-token"),
                Map.of("accessToken", "shpat_mx4_good"), 404, "NOT_FOUND");
        rejectJson(fx, post(base + "/connect-custom-token"),
                Map.of("accessToken", " "), 400, "VALIDATION_FAILED");
        JsonNode bad = rejectJson(fx, post(base + "/connect-custom-token"),
                Map.of("accessToken", "shpat_mx4_bad"), 401, "AUTH_FAILED");
        assertTrue(bad.path("message").asText().contains("custom app token 校验失败"),
                bad.toString());
        assertEquals("PENDING_AUTHORIZATION",
                ok(fx, get(base)).path("status").asText());

        // 好 token + webhook secret：录入即 AUTHORIZED，响应不回显 token/secret
        String okBody = mockMvc.perform(post(base + "/connect-custom-token")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"accessToken\":\"shpat_mx4_good\","
                                + "\"webhookSecret\":\"mx4-webhook-secret\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertFalse(okBody.contains("shpat_mx4_good"), "响应不得回显 token");
        assertFalse(okBody.contains("mx4-webhook-secret"), "响应不得回显 webhook secret");
        JsonNode connected = MAPPER.readTree(okBody).path("data");
        assertEquals("AUTHORIZED", connected.path("status").asText());
        assertEquals("CUSTOM_TOKEN", connected.path("authMethod").asText());
        assertTrue(connected.path("hasWebhookSecret").asBoolean());

        // 已以 custom token 授权：再走 OAuth 发起明示 409
        reject(fx, post(base + "/begin-authorization"), 409, "ILLEGAL_STATE_TRANSITION");

        // 解绑后录入 token 明示 409（须重新登记）
        assertEquals("DISABLED", ok(fx, post(base + "/disconnect")).path("status").asText());
        rejectJson(fx, post(base + "/connect-custom-token"),
                Map.of("accessToken", "shpat_mx4_good"), 409, "ILLEGAL_STATE_TRANSITION");
    }

    // ---------- OMS 产品停用/恢复 + 组合展开 ----------
    @Test
    void omsProduct_retireAndExpand_viaRest() throws Exception {
        Fx fx = scenario();
        String cust = String.valueOf(fx.customer().getId());
        String otherCust = String.valueOf(fx.other().getId());

        // retire 正向：停用 → 恢复；他客户/不存在 404；retired 缺失 400
        JsonNode retired = okJson(fx, post("/api/oms/products/" + fx.sku().getId() + "/retire")
                .param("customerId", cust).param("account", fx.account()),
                Map.of("retired", true));
        assertTrue(retired.path("retired").asBoolean());
        JsonNode restored = okJson(fx, post("/api/oms/products/" + fx.sku().getId() + "/retire")
                .param("customerId", cust).param("account", fx.account()),
                Map.of("retired", false));
        assertFalse(restored.path("retired").asBoolean());
        rejectJson(fx, post("/api/oms/products/" + fx.sku().getId() + "/retire")
                .param("customerId", otherCust).param("account", fx.otherAccount()),
                Map.of("retired", true), 404, "NOT_FOUND");
        rejectJson(fx, post("/api/oms/products/" + MISSING + "/retire")
                .param("customerId", cust).param("account", fx.account()),
                Map.of("retired", true), 404, "NOT_FOUND");
        rejectJson(fx, post("/api/oms/products/" + fx.sku().getId() + "/retire")
                .param("customerId", cust).param("account", fx.account()),
                Map.of(), 400, "VALIDATION_FAILED");

        // expand：普通产品恒等展开；组合产品按子件用量展开
        JsonNode plain = ok(fx, get("/api/oms/products/" + fx.sku().getId() + "/expand")
                .param("customerId", cust).param("qty", "3"));
        assertEquals(3, plain.path(String.valueOf(fx.sku().getId())).asInt());
        Product comp = product(fx.tenantId(), fx.customer(), "MX4-COMP-" + fx.n());
        Map<String, Object> comboReq = new LinkedHashMap<>();
        comboReq.put("sku", "MX4-COMBO-" + fx.n());
        comboReq.put("name", "矩阵四组合");
        comboReq.put("lengthCm", 10);
        comboReq.put("widthCm", 10);
        comboReq.put("heightCm", 10);
        comboReq.put("weightKg", 1);
        comboReq.put("components", List.of(
                Map.of("componentProductId", fx.sku().getId(), "qtyPerCombo", 2),
                Map.of("componentProductId", comp.getId(), "qtyPerCombo", 1)));
        JsonNode combo = okJson(fx, post("/api/oms/products/combo")
                .param("customerId", cust).param("account", fx.account()), comboReq);
        long comboId = combo.path("id").asLong();
        JsonNode expanded = ok(fx, get("/api/oms/products/" + comboId + "/expand")
                .param("customerId", cust).param("qty", "3"));
        assertEquals(6, expanded.path(String.valueOf(fx.sku().getId())).asInt());
        assertEquals(3, expanded.path(String.valueOf(comp.getId())).asInt());
        // expand 拒绝腿：他客户/不存在 404
        reject(fx, get("/api/oms/products/" + comboId + "/expand")
                .param("customerId", otherCust).param("qty", "1"), 404, "NOT_FOUND");
        reject(fx, get("/api/oms/products/" + MISSING + "/expand")
                .param("customerId", cust).param("qty", "1"), 404, "NOT_FOUND");
    }

    // ---------- OMS 入库差异客户确认 + 认领单认领 ----------
    @Test
    void omsInbound_discrepancyConfirmAndClaim_viaRest() throws Exception {
        Fx fx = scenario();
        // 少收造景（服务层前置事实）：预报 5 实收 3 → SHORTAGE 待确认
        var order = inboundService.createOrder(fx.tenantId(),
                new InboundService.CreateInboundCommand(fx.customer().getId(),
                        fx.warehouse().getId(),
                        com.fleexspace.inbound.domain.InboundOrder.ArrivalType.CARTON,
                        "MX4-TRK-SHORT-" + fx.n(), null,
                        List.of(new InboundService.LineSpec(fx.sku().getId(), 5))), "mx4-op");
        inboundService.submit(fx.tenantId(), order.getId(), "mx4-op");
        inboundService.approve(fx.tenantId(), order.getId(), "mx4-op");
        long lineId = lineRepository.findByTenantIdAndInboundOrderId(fx.tenantId(), order.getId())
                .get(0).getId();
        inboundService.receive(fx.tenantId(), new InboundService.ReceiveCommand(
                order.getId(), List.of(new InboundService.ReceiveLine(lineId, 3)), false),
                "mx4-op");
        inboundService.finishReceiving(fx.tenantId(), order.getId(), "mx4-op");
        long discrepancyId = discrepancyRepository
                .findByTenantIdAndInboundOrderId(fx.tenantId(), order.getId()).get(0).getId();

        // 他客户确认 404 不泄露；本客户确认 CONFIRMED；重复确认 409；不存在 404
        reject(fx, post("/api/oms/inbound-orders/discrepancies/" + discrepancyId + "/confirm")
                .param("account", fx.otherAccount()), 404, "NOT_FOUND");
        JsonNode confirmed = ok(fx,
                post("/api/oms/inbound-orders/discrepancies/" + discrepancyId + "/confirm")
                        .param("account", fx.account()));
        assertEquals("CONFIRMED", confirmed.path("status").asText());
        reject(fx, post("/api/oms/inbound-orders/discrepancies/" + discrepancyId + "/confirm")
                .param("account", fx.account()), 409, "ILLEGAL_STATE_TRANSITION");
        reject(fx, post("/api/oms/inbound-orders/discrepancies/" + MISSING + "/confirm")
                .param("account", fx.account()), 404, "NOT_FOUND");

        // 认领单：WMS 建无主单 → OMS 认领 CLAIMED；重复认领 409；不存在 404
        JsonNode claimOrder = okJson(fx, post("/api/wms/claims"),
                Map.of("warehouseId", fx.warehouse().getId(),
                        "trackingNo", "MX4-CLAIM-" + fx.n()));
        long claimId = claimOrder.path("id").asLong();
        assertEquals("PENDING_CLAIM", claimOrder.path("status").asText());
        JsonNode claimed = ok(fx, post("/api/oms/inbound-orders/claims/" + claimId + "/claim")
                .param("customerId", String.valueOf(fx.customer().getId()))
                .param("account", fx.account()));
        assertEquals("CLAIMED", claimed.path("status").asText());
        assertEquals(fx.customer().getId(), claimed.path("customerId").asLong());
        reject(fx, post("/api/oms/inbound-orders/claims/" + claimId + "/claim")
                .param("customerId", String.valueOf(fx.customer().getId()))
                .param("account", fx.account()), 409, "ILLEGAL_STATE_TRANSITION");
        reject(fx, post("/api/oms/inbound-orders/claims/" + MISSING + "/claim")
                .param("customerId", String.valueOf(fx.customer().getId()))
                .param("account", fx.account()), 404, "NOT_FOUND");

        // 已指定他客户的认领单：本客户认领明示 403
        JsonNode designated = okJson(fx, post("/api/wms/claims"),
                Map.of("warehouseId", fx.warehouse().getId(),
                        "trackingNo", "MX4-CLAIM-B-" + fx.n(),
                        "customerId", fx.other().getId()));
        reject(fx, post("/api/oms/inbound-orders/claims/" + designated.path("id").asLong()
                        + "/claim")
                .param("customerId", String.valueOf(fx.customer().getId()))
                .param("account", fx.account()), 403, "FORBIDDEN");
    }

    // ---------- OMS 账单确认 + 充值凭证下载 ----------
    @Test
    void omsBilling_billConfirmAndVoucherDownload_viaRest() throws Exception {
        Fx fx = scenario();
        // 通用费用汇集账单（OMP 公开面造景）→ 未审核时 OMS 确认明示 409
        JsonNode fee = okJson(fx, post("/api/omp/generic-fee-records"),
                Map.of("customerId", fx.customer().getId(), "amount", 120,
                        "currency", "USD", "remark", "矩阵四头程"));
        JsonNode bill = okJson(fx, post("/api/omp/bills"),
                Map.of("customerId", fx.customer().getId(),
                        "genericFeeRecordIds", List.of(fee.path("id").asLong())));
        long billId = bill.path("id").asLong();
        reject(fx, post("/api/oms/billing/bills/" + billId + "/confirm")
                .param("account", fx.account()), 409, "ILLEGAL_STATE_TRANSITION");
        // OMP 审核进对账中后：他客户确认 404；本客户确认 RECONCILED；重复 409；不存在 404
        ok(fx, post("/api/omp/bills/" + billId + "/audit"));
        reject(fx, post("/api/oms/billing/bills/" + billId + "/confirm")
                .param("account", fx.otherAccount()), 404, "NOT_FOUND");
        JsonNode confirmed = ok(fx, post("/api/oms/billing/bills/" + billId + "/confirm")
                .param("account", fx.account()));
        assertEquals("RECONCILED", confirmed.path("status").asText());
        reject(fx, post("/api/oms/billing/bills/" + billId + "/confirm")
                .param("account", fx.account()), 409, "ILLEGAL_STATE_TRANSITION");
        reject(fx, post("/api/oms/billing/bills/" + MISSING + "/confirm")
                .param("account", fx.account()), 404, "NOT_FOUND");

        // 充值凭证：OMS 提交充值 + 上传凭证 → 本客户下载字节一致
        JsonNode recharge = okJson(fx, post("/api/oms/billing/recharges")
                .param("customerId", String.valueOf(fx.customer().getId()))
                .param("account", fx.account()),
                Map.of("currency", "USD", "amount", 100, "serialNo", "MX4-SN-" + fx.n()));
        long rechargeId = recharge.path("id").asLong();
        String uploadBody = mockMvc.perform(multipart(
                        "/api/oms/billing/recharges/" + rechargeId + "/voucher")
                        .file(new MockMultipartFile("file", "mx4-slip.pdf",
                                "application/octet-stream", PDF))
                        .param("account", fx.account())
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        long attachmentId = MAPPER.readTree(uploadBody).path("data").path("id").asLong();
        byte[] downloaded = mockMvc.perform(get("/api/oms/billing/recharges/" + rechargeId
                        + "/voucher/" + attachmentId + "/download")
                        .param("account", fx.account())
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertArrayEquals(PDF, downloaded);
        // 他客户下载 404 不泄露；不存在附件 404
        mockMvc.perform(get("/api/oms/billing/recharges/" + rechargeId
                        + "/voucher/" + attachmentId + "/download")
                        .param("account", fx.otherAccount())
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/oms/billing/recharges/" + rechargeId
                        + "/voucher/" + MISSING + "/download")
                        .param("account", fx.account())
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isNotFound());
    }

    // ---------- OMS 子账号管理：重置密码 / 仓库范围 / 停用启用 ----------
    @Test
    void omsAccounts_resetPasswordWarehouseScopeStatus_viaRest() throws Exception {
        Fx fx = scenario();
        JsonNode role = okJson(fx, post("/api/oms/roles").param("account", fx.account()),
                Map.of("name", "矩阵四操作员"));
        String sub = "mx4sub" + fx.n();
        JsonNode created = okJson(fx, post("/api/oms/accounts").param("account", fx.account()),
                Map.of("account", sub, "password", "Mx4!23456789",
                        "omsRoleId", role.path("id").asLong()));
        assertEquals(sub, created.path("account").asText());
        assertFalse(created.has("passwordHash"), "账号视图不得回密码哈希");

        // reset-password 正向：换密 + 强制改密标记；空新密码 400；不存在账号 404
        JsonNode reset = okJson(fx, post("/api/oms/accounts/" + sub + "/reset-password")
                .param("account", fx.account()), Map.of("newPassword", "Mx4!98765432"));
        assertTrue(reset.path("mustChangePassword").asBoolean());
        assertFalse(reset.has("passwordHash"));
        rejectJson(fx, post("/api/oms/accounts/" + sub + "/reset-password")
                .param("account", fx.account()), Map.of("newPassword", " "),
                400, "VALIDATION_FAILED");
        rejectJson(fx, post("/api/oms/accounts/mx4-nobody-" + fx.n() + "/reset-password")
                .param("account", fx.account()), Map.of("newPassword", "Mx4!98765432"),
                404, "ACCOUNT_NOT_FOUND");
        // 子账号作操作者：账号管理面明示 403（管理员专属）
        rejectJson(fx, post("/api/oms/accounts/" + sub + "/reset-password")
                .param("account", sub), Map.of("newPassword", "Mx4!98765432"),
                403, "FORBIDDEN");

        // warehouse-scope 正向：收窄到单仓 → 恢复全仓；scopeAll 缺失 400；不存在 404
        JsonNode scoped = okJson(fx, post("/api/oms/accounts/" + sub + "/warehouse-scope")
                .param("account", fx.account()),
                Map.of("scopeAll", false, "warehouseIds", List.of(fx.warehouse().getId())));
        assertFalse(scoped.path("warehouseScopeAll").asBoolean());
        assertEquals(fx.warehouse().getId(), scoped.path("warehouseIds").get(0).asLong());
        JsonNode unscoped = okJson(fx, post("/api/oms/accounts/" + sub + "/warehouse-scope")
                .param("account", fx.account()), Map.of("scopeAll", true));
        assertTrue(unscoped.path("warehouseScopeAll").asBoolean());
        rejectJson(fx, post("/api/oms/accounts/" + sub + "/warehouse-scope")
                .param("account", fx.account()), Map.of(), 400, "VALIDATION_FAILED");
        rejectJson(fx, post("/api/oms/accounts/mx4-nobody-" + fx.n() + "/warehouse-scope")
                .param("account", fx.account()), Map.of("scopeAll", true),
                404, "ACCOUNT_NOT_FOUND");

        // status 正向：停用 → 启用；enabled 缺失 400；不存在 404；管理员不可在此停用 400
        JsonNode disabled = okJson(fx, post("/api/oms/accounts/" + sub + "/status")
                .param("account", fx.account()), Map.of("enabled", false));
        assertFalse(disabled.path("enabled").asBoolean());
        JsonNode enabled = okJson(fx, post("/api/oms/accounts/" + sub + "/status")
                .param("account", fx.account()), Map.of("enabled", true));
        assertTrue(enabled.path("enabled").asBoolean());
        rejectJson(fx, post("/api/oms/accounts/" + sub + "/status")
                .param("account", fx.account()), Map.of(), 400, "VALIDATION_FAILED");
        rejectJson(fx, post("/api/oms/accounts/mx4-nobody-" + fx.n() + "/status")
                .param("account", fx.account()), Map.of("enabled", false),
                404, "ACCOUNT_NOT_FOUND");
        rejectJson(fx, post("/api/oms/accounts/" + fx.account() + "/status")
                .param("account", fx.account()), Map.of("enabled", false),
                400, "VALIDATION_FAILED");
    }
}
