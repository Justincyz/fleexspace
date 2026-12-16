package com.fleexspace.app;

import com.fleexspace.integration.canonical.IntegrationCanonical;
import com.fleexspace.integration.canonical.PlatformCanonical;
import com.fleexspace.integration.domain.IntegrationMessage;
import com.fleexspace.integration.domain.OrderPoolEntry;
import com.fleexspace.integration.domain.PlatformConnection;
import com.fleexspace.integration.repo.IntegrationExceptionRepository;
import com.fleexspace.integration.repo.IntegrationMessageRepository;
import com.fleexspace.integration.repo.OrderPoolEntryRepository;
import com.fleexspace.integration.service.OrderPoolService;
import com.fleexspace.integration.service.PlatformAutoConfirmService;
import com.fleexspace.integration.service.PlatformConnectionService;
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
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.repo.ChannelCoverageRepository;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.service.OutboundService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.TestPropertySource;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * §105 出库完成自动发货确认：平台单完成即回传 tracking（失败入重试队列 +
 * 异常落点、不阻断出库），ERP 单不走平台确认、维持 ORDER_SHIPPED 回调。
 */
@TestPropertySource(properties = "fleex.platform.shopify.enabled=false")
@AutoConfigureMockMvc
class PlatformAutoConfirmTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "autoconfirm-op";
    static final List<PlatformCanonical.ShipmentConfirmation> SHIP_CALLS =
            new CopyOnWriteArrayList<>();
    static volatile boolean failConfirm;

    static class FakeShopifyAdapter implements PlatformCanonical.PlatformAdapter {
        @Override public String platformCode() { return "shopify"; }
        @Override public IntegrationCanonical.CapabilityMatrix capabilities() {
            return PlatformCanonical.platformChannel();
        }
        @Override public String buildAuthorizeUrl(PlatformCanonical.ShopRef shop, String state) {
            return "https://" + shop.shopCode() + "/authorize?state=" + state;
        }
        @Override public PlatformCanonical.OAuthTokens exchangeCode(
                PlatformCanonical.ShopRef shop, String code) {
            throw new UnsupportedOperationException();
        }
        @Override public PlatformCanonical.OAuthTokens refreshTokens(
                PlatformCanonical.ShopRef shop, String refreshToken) {
            throw new UnsupportedOperationException();
        }
        @Override public boolean supportsCustomToken() { return true; }
        @Override public PlatformCanonical.ShopProfile verifyCustomToken(
                PlatformCanonical.ShopRef shop, String accessToken) {
            return new PlatformCanonical.ShopProfile(shop.shopCode(), "Demo", "USD",
                    "read_orders,write_fulfillments");
        }
        @Override public boolean verifyWebhook(String shopCode, String topic, String signature,
                                               String rawBody) { return false; }
        @Override public boolean isDeauthorizationEvent(String topic) { return false; }
        @Override public PlatformCanonical.PlatformOrderRecord parseWebhookOrder(String topic,
                                                                                String rawBody) {
            return null;
        }
        @Override public PlatformCanonical.OrderPullPage pullOrders(
                PlatformCanonical.ShopRef shop, String accessToken, Instant watermark,
                String cursor) {
            return new PlatformCanonical.OrderPullPage(List.of(), null, watermark);
        }
        @Override public void setStock(PlatformCanonical.ShopRef shop, String accessToken,
                                       PlatformCanonical.InventoryLevelCommand cmd) {
        }
        @Override public void confirmShipment(PlatformCanonical.ShopRef shop, String accessToken,
                                              PlatformCanonical.ShipmentConfirmation c) {
            if (failConfirm) {
                throw new IllegalStateException("Shopify fulfillmentCreate userErrors: [boom]");
            }
            SHIP_CALLS.add(c);
        }
    }

    @TestConfiguration
    static class FakeAdapterConfig {
        @Bean
        PlatformCanonical.PlatformAdapter fakeShopifyAdapter() {
            return new FakeShopifyAdapter();
        }
    }

    @Autowired TenantService tenantService;
    @Autowired CustomerRepository customerRepository;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired ZoneRepository zoneRepository;
    @Autowired LocationRepository locationRepository;
    @Autowired ProductRepository productRepository;
    @Autowired InventoryService inventoryService;
    @Autowired ChannelCoverageRepository coverageRepository;
    @Autowired PlatformConnectionService platformConnectionService;
    @Autowired OrderPoolEntryRepository poolRepository;
    @Autowired IntegrationMessageRepository messageRepository;
    @Autowired IntegrationExceptionRepository exceptionRepository;
    @Autowired OutboundService outboundService;
    @Autowired OutboundOrderRepository outboundOrderRepository;
    @Autowired OrderPoolService orderPoolService;
    @Autowired PlatformAutoConfirmService autoConfirmService;
    @Autowired MockMvc mockMvc;

    private record Fx(long tid, Customer customer, Warehouse warehouse, Product product,
                      String channel, PlatformConnection platformConn) {
    }

    private Fx scenario() {
        return scenario(true);
    }

    private Fx scenario(boolean authorized) {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-AC-" + n, "自动确认租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("ACWH" + n);
        w.setName("仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);
        Zone zone = new Zone();
        zone.setTenantId(tid);
        zone.setWarehouseId(w.getId());
        zone.setCode("ZA" + n);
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
        c.setCode("5PAE8" + String.format("%02d", n));
        c.setName("客户" + n);
        c.setAdminAccount("accust" + n);
        c.setStatus(Customer.Status.ACTIVE);
        c.getBalances().put("USD", new BigDecimal("1000.0000"));
        c = customerRepository.save(c);
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(c.getId());
        p.setSku("AC-SKU-" + n);
        p.setName("产品" + n);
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
        String channel = "ACCH" + n;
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
        PlatformConnection conn = platformConnectionService.create(tid,
                new PlatformConnectionService.CreateCommand(c.getId(), "shopify",
                        "ac" + n + ".myshopify.com", "Demo", null, List.of(w.getId()),
                        false, channel, null), OP);
        if (authorized) {
            conn = platformConnectionService.connectCustomToken(tid, conn.getId(),
                    "shpat_good", null, OP);
        }
        return new Fx(tid, c, w, p, channel, conn);
    }

    /** 建出库单 + 池单绑定 + 提交/复核/打包，返回出库单（待 completeOutbound）。 */
    private OutboundOrder readyOrder(Fx fx, IntegrationCanonical.SourceType sourceType,
                                     String externalOrderNo, String trackingNo) {
        OutboundOrder order = outboundService.createOrderForExternalSource(fx.tid(),
                new OutboundService.CreateOutboundCommand(fx.customer().getId(),
                        fx.warehouse().getId(), fx.channel(),
                        OutboundOrder.ChannelType.WAREHOUSE_LABEL, "Tom", "US", "CA",
                        "Los Angeles", "1 Main St", "90210", "USD", null,
                        List.of(new OutboundService.LineSpec(fx.product().getId(), 1))), OP);
        OrderPoolEntry pool = new OrderPoolEntry();
        pool.setTenantId(fx.tid());
        pool.setDocNo("POOL-" + externalOrderNo);
        pool.setConnectionId(fx.platformConn().getIntegrationConnectionId());
        pool.setCustomerId(fx.customer().getId());
        pool.setWarehouseId(fx.warehouse().getId());
        pool.setExternalOrderNo(externalOrderNo);
        pool.setBusinessIdentityKey("shopify:ac:" + externalOrderNo);
        pool.setStatus(OrderPoolEntry.Status.RELEASED);
        pool.setSourceType(sourceType);
        pool.setOutboundOrderId(order.getId());
        pool.setOutboundDocNo(order.getDocNo());
        pool.setPayloadJson("{}");
        pool.setPayloadFingerprint("fp-" + externalOrderNo);
        pool.setCreatedBy(OP);
        pool.setUpdatedBy(OP);
        poolRepository.save(pool);
        assertEquals(OutboundService.SubmitOutcome.SUBMITTED,
                outboundService.submit(fx.tid(), order.getId(), OP).outcome());
        OutboundOrder fresh = outboundOrderRepository
                .findByTenantIdAndId(fx.tid(), order.getId()).orElseThrow();
        fresh.setReviewed(true);
        fresh.setWmsStatus(OutboundOrder.WmsStatus.PENDING_REVIEW);
        fresh.setUpdatedBy(OP);
        outboundOrderRepository.save(fresh);
        outboundService.pack(fx.tid(), order.getId(), List.of(
                new OutboundService.ParcelSpec(new BigDecimal("0.500"),
                        new BigDecimal("10"), new BigDecimal("10"), new BigDecimal("10"),
                        trackingNo)), OP);
        return order;
    }

    private List<IntegrationMessage> messages(Fx fx, String type) {
        return messageRepository.findByTenantIdOrderByIdDesc(fx.tid()).stream()
                .filter(m -> type.equals(m.getMessageType())).toList();
    }

    @Test
    void platformOrderCompletionAutoConfirmsTracking() {
        failConfirm = false;
        SHIP_CALLS.clear();
        Fx fx = scenario();
        OutboundOrder order = readyOrder(fx, IntegrationCanonical.SourceType.CHANNEL_STORE,
                "PLAT-1001", "TRK1001");
        outboundService.completeOutbound(fx.tid(), order.getId(), OP);

        assertEquals(1, SHIP_CALLS.size(), "exceptions=" + exceptionRepository
                .findByTenantIdOrderByIdDesc(fx.tid()).stream()
                .map(e -> e.getType() + ":" + e.getReason()).toList()
                + " messages=" + messageRepository.findByTenantIdOrderByIdDesc(fx.tid())
                .stream().map(m -> m.getMessageType() + ":" + m.getStatus()
                        + ":" + m.getLastError()).toList());
        assertEquals("PLAT-1001", SHIP_CALLS.get(0).platformOrderId());
        assertEquals("TRK1001", SHIP_CALLS.get(0).trackingNo());
        var msgs = messages(fx, PlatformAutoConfirmService.MESSAGE_TYPE);
        assertEquals(1, msgs.size());
        assertEquals(IntegrationMessage.Status.SENT, msgs.get(0).getStatus());

        // 平台单不重复发 ERP ORDER_SHIPPED 回调
        orderPoolService.syncShipped(fx.tid(), OP);
        assertTrue(messages(fx, "ORDER_SHIPPED").isEmpty());
    }

    @Test
    void confirmFailureRetriesWithoutBlockingOutbound() {
        failConfirm = true;
        SHIP_CALLS.clear();
        Fx fx = scenario();
        OutboundOrder order = readyOrder(fx, IntegrationCanonical.SourceType.CHANNEL_STORE,
                "PLAT-1002", "TRK1002");
        OutboundOrder done = outboundService.completeOutbound(fx.tid(), order.getId(), OP);
        assertEquals(OutboundOrder.OmsStatus.SHIPPED, done.getOmsStatus());
        assertTrue(SHIP_CALLS.isEmpty());

        var msgs = messages(fx, PlatformAutoConfirmService.MESSAGE_TYPE);
        assertEquals(1, msgs.size());
        assertEquals(IntegrationMessage.Status.PENDING, msgs.get(0).getStatus());
        assertEquals(1, msgs.get(0).getAttempts());
        assertTrue(exceptionRepository.findByTenantIdOrderByIdDesc(fx.tid()).stream()
                .anyMatch(e -> e.getReason() != null
                        && e.getReason().contains("发货确认回传失败")));

        // 故障恢复 + 到期冲刷重试队列 → SENT
        failConfirm = false;
        IntegrationMessage msg = msgs.get(0);
        msg.setNextRetryAt(Instant.now().minusSeconds(1));
        messageRepository.save(msg);
        assertEquals(1, autoConfirmService.dispatchDueConfirmations(fx.tid(), OP));
        assertEquals(1, SHIP_CALLS.size());
        assertEquals(IntegrationMessage.Status.SENT,
                messageRepository.findByTenantIdAndId(fx.tid(), msg.getId())
                        .orElseThrow().getStatus());
    }

    /** D-68-01：未授权连接真栈——确认必然失败，消息入重试队列 + 异常落点绑池单，不成孤儿。 */
    @Test
    void unauthorizedConnectionFailureLandsInRetryQueueAndException() {
        failConfirm = false;
        SHIP_CALLS.clear();
        Fx fx = scenario(false);
        OutboundOrder order = readyOrder(fx, IntegrationCanonical.SourceType.CHANNEL_STORE,
                "PLAT-1003", "TRK1003");
        OutboundOrder done = outboundService.completeOutbound(fx.tid(), order.getId(), OP);
        assertEquals(OutboundOrder.OmsStatus.SHIPPED, done.getOmsStatus());
        assertTrue(SHIP_CALLS.isEmpty());

        var msgs = messages(fx, PlatformAutoConfirmService.MESSAGE_TYPE);
        assertEquals(1, msgs.size(), "未授权失败须入重试队列，不得消息/异常双缺失");
        assertEquals(IntegrationMessage.Status.PENDING, msgs.get(0).getStatus());
        assertEquals(1, msgs.get(0).getAttempts());
        assertTrue(msgs.get(0).getNextRetryAt() != null);
        assertTrue(msgs.get(0).getLastError() != null
                && msgs.get(0).getLastError().contains("未授权"),
                "原始错误须完整落消息: " + msgs.get(0).getLastError());
        var pool = poolRepository.findByTenantIdAndOutboundOrderId(fx.tid(), order.getId())
                .orElseThrow();
        assertEquals(pool.getId(), msgs.get(0).getPoolEntryId());
        assertTrue(exceptionRepository.findByTenantIdOrderByIdDesc(fx.tid()).stream()
                .anyMatch(e -> e.getReason() != null
                        && e.getReason().contains("发货确认回传失败")
                        && e.getReason().contains("未授权")
                        && pool.getConnectionId().equals(e.getConnectionId())),
                "异常落点须绑池单 connectionId 且含原始错误");

        // 未到期连续 dispatch 不重复入队、不提前重试（R68-02 口径）
        autoConfirmService.dispatchDueConfirmations(fx.tid(), OP);
        autoConfirmService.dispatchDueConfirmations(fx.tid(), OP);
        assertEquals(1, messages(fx, PlatformAutoConfirmService.MESSAGE_TYPE).size());
        assertEquals(1, messages(fx, PlatformAutoConfirmService.MESSAGE_TYPE).get(0)
                .getAttempts());
    }

    @Test
    void erpOrderSkipsPlatformConfirmKeepsCallback() {
        failConfirm = false;
        SHIP_CALLS.clear();
        Fx fx = scenario();
        OutboundOrder order = readyOrder(fx, IntegrationCanonical.SourceType.ERP_CONNECTION,
                "ERP-2001", "TRK2001");
        outboundService.completeOutbound(fx.tid(), order.getId(), OP);

        assertTrue(SHIP_CALLS.isEmpty());
        assertTrue(messages(fx, PlatformAutoConfirmService.MESSAGE_TYPE).isEmpty());
        orderPoolService.syncShipped(fx.tid(), OP);
        assertEquals(1, messages(fx, "ORDER_SHIPPED").size());
    }

    /** D-69-01：调度主开关默认 OFF 时，运营手动 dispatch 须同轮冲刷到期确认。 */
    @Test
    void manualDispatchFlushesDueConfirmation() throws Exception {
        failConfirm = true;
        SHIP_CALLS.clear();
        Fx fx = scenario();
        OutboundOrder order = readyOrder(fx, IntegrationCanonical.SourceType.CHANNEL_STORE,
                "PLAT-1004", "TRK1004");
        outboundService.completeOutbound(fx.tid(), order.getId(), OP);
        var msgs = messages(fx, PlatformAutoConfirmService.MESSAGE_TYPE);
        assertEquals(1, msgs.size());
        assertEquals(1, msgs.get(0).getAttempts());
        IntegrationMessage msg = msgs.get(0);
        msg.setNextRetryAt(Instant.now().minusSeconds(1));
        messageRepository.save(msg);

        mockMvc.perform(post("/api/omp/integration/dispatch")
                        .header("X-Tenant-Id", fx.tid()))
                .andExpect(status().isOk());

        IntegrationMessage after = messageRepository
                .findByTenantIdAndId(fx.tid(), msg.getId()).orElseThrow();
        assertEquals(2, after.getAttempts(), "手动 dispatch 须冲刷到期确认（D-69-01）");
        assertEquals(IntegrationMessage.Status.PENDING, after.getStatus());
        assertTrue(after.getNextRetryAt() != null
                && after.getNextRetryAt().isAfter(Instant.now()));
        failConfirm = false;
    }
}
