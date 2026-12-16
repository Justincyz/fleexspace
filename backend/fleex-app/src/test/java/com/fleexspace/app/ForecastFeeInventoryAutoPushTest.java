package com.fleexspace.app;

import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.domain.FeeDocumentLine;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.integration.canonical.IntegrationCanonical;
import com.fleexspace.integration.canonical.PlatformCanonical;
import com.fleexspace.integration.domain.ForecastPoolEntry;
import com.fleexspace.integration.domain.IntegrationConnection;
import com.fleexspace.integration.domain.IntegrationMessage;
import com.fleexspace.integration.domain.PlatformConnection;
import com.fleexspace.integration.repo.ForecastPoolEntryRepository;
import com.fleexspace.integration.repo.IntegrationConnectionRepository;
import com.fleexspace.integration.repo.IntegrationExceptionRepository;
import com.fleexspace.integration.repo.IntegrationMessageRepository;
import com.fleexspace.integration.service.ForecastPoolService;
import com.fleexspace.integration.service.PlatformConnectionService;
import com.fleexspace.integration.service.PlatformInventoryAutoPushService;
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
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * §108 预报费用回调 + 库存变动自动回写：入库/退件预报上架费用已计费后向
 * ERP 来源回传 FEE_DETAIL_REPORTED（应收行、成本行不对外、dedup 不重复）；
 * 正品库存变动对已授权且启用同步的平台连接防抖合并入队、到期回写最新量，
 * 失败入重试队列 + 异常落点不阻断库存作业。
 */
@TestPropertySource(properties = {
        "fleex.platform.shopify.enabled=false",
        "fleex.platform.inventory-push.debounce-seconds=60"})
class ForecastFeeInventoryAutoPushTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "forecastfee-op";
    static final List<PlatformCanonical.InventoryLevelCommand> STOCK_CALLS =
            new CopyOnWriteArrayList<>();
    static volatile boolean failStock;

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
                    "read_orders,write_inventory");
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
            if (failStock) {
                throw new IllegalStateException("Shopify inventorySetQuantities userErrors: [boom]");
            }
            STOCK_CALLS.add(cmd);
        }
        @Override public void confirmShipment(PlatformCanonical.ShopRef shop, String accessToken,
                                              PlatformCanonical.ShipmentConfirmation c) {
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
    @Autowired PlatformConnectionService platformConnectionService;
    @Autowired IntegrationConnectionRepository connectionRepository;
    @Autowired ForecastPoolEntryRepository forecastRepository;
    @Autowired FeeDocumentRepository feeDocumentRepository;
    @Autowired IntegrationMessageRepository messageRepository;
    @Autowired IntegrationExceptionRepository exceptionRepository;
    @Autowired ForecastPoolService forecastPoolService;
    @Autowired PlatformInventoryAutoPushService autoPushService;

    private record Fx(long tid, Customer customer, Warehouse warehouse, Location location,
                      Product product) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-FF-" + n, "预报费用租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("FFWH" + n);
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
        c.setCode("5PAE9" + String.format("%02d", n));
        c.setName("客户" + n);
        c.setAdminAccount("ffcust" + n);
        c.setStatus(Customer.Status.ACTIVE);
        c.getBalances().put("USD", new BigDecimal("1000.0000"));
        c = customerRepository.save(c);
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(c.getId());
        p.setSku("FF-SKU-" + n);
        p.setName("产品" + n);
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        p.setLengthCm(new BigDecimal("10"));
        p.setWidthCm(new BigDecimal("10"));
        p.setHeightCm(new BigDecimal("10"));
        p.setWeightKg(new BigDecimal("0.500"));
        p = productRepository.save(p);
        return new Fx(tid, c, w, loc, p);
    }

    private IntegrationConnection erpConnection(Fx fx, String code) {
        IntegrationConnection conn = new IntegrationConnection();
        conn.setTenantId(fx.tid());
        conn.setCustomerId(fx.customer().getId());
        conn.setSourceSystemCode(code);
        conn.setAdapterId("generic");
        conn.setCreatedBy(OP);
        conn.setUpdatedBy(OP);
        return connectionRepository.save(conn);
    }

    private ForecastPoolEntry releasedForecast(Fx fx, IntegrationConnection conn,
                                               ForecastPoolEntry.ForecastType type,
                                               String externalNo, long documentId,
                                               String documentDocNo) {
        ForecastPoolEntry pool = new ForecastPoolEntry();
        pool.setTenantId(fx.tid());
        pool.setDocNo("FPOOL-" + externalNo);
        pool.setForecastType(type);
        pool.setConnectionId(conn.getId());
        pool.setCustomerId(fx.customer().getId());
        pool.setWarehouseId(fx.warehouse().getId());
        pool.setExternalForecastNo(externalNo);
        pool.setBusinessIdentityKey("ERP:" + externalNo);
        pool.setStatus(ForecastPoolEntry.Status.RELEASED);
        pool.setDocumentId(documentId);
        pool.setDocumentDocNo(documentDocNo);
        pool.setPayloadJson("{}");
        pool.setPayloadFingerprint("fp-" + externalNo);
        pool.setCreatedBy(OP);
        pool.setUpdatedBy(OP);
        return forecastRepository.save(pool);
    }

    private FeeDocument fee(Fx fx, String docNo, FeeDocument.SourceType sourceType,
                            long sourceId, String sourceDocNo,
                            FeeDocument.Status status, String itemName) {
        FeeDocument fee = new FeeDocument();
        fee.setTenantId(fx.tid());
        fee.setDocNo(docNo);
        fee.setSourceType(sourceType);
        fee.setSourceId(sourceId);
        fee.setSourceDocNo(sourceDocNo);
        fee.setCustomerId(fx.customer().getId());
        fee.setWarehouseId(fx.warehouse().getId());
        fee.setCurrency("USD");
        fee.setTotalAmount(new BigDecimal("7.5000"));
        fee.setBusinessDate(LocalDate.now());
        fee.setStatus(status);
        FeeDocumentLine line = new FeeDocumentLine();
        line.setTenantId(fx.tid());
        line.setSide(FeeDocumentLine.Side.RECEIVABLE);
        line.setFeeItemName(itemName);
        line.setQty(3);
        line.setUnitPrice(new BigDecimal("2.5000"));
        line.setAmount(new BigDecimal("7.5000"));
        fee.getLines().add(line);
        FeeDocumentLine cost = new FeeDocumentLine();
        cost.setTenantId(fx.tid());
        cost.setSide(FeeDocumentLine.Side.COST);
        cost.setFeeItemName("成本行不对外");
        cost.setQty(3);
        cost.setUnitPrice(new BigDecimal("1.0000"));
        cost.setAmount(new BigDecimal("3.0000"));
        fee.getLines().add(cost);
        return feeDocumentRepository.save(fee);
    }

    private List<IntegrationMessage> messages(Fx fx, String type) {
        return messageRepository.findByTenantIdOrderByIdDesc(fx.tid()).stream()
                .filter(m -> type.equals(m.getMessageType())).toList();
    }

    @Test
    void forecastFeesReportedToErpWithDedup() {
        Fx fx = scenario();
        IntegrationConnection conn = erpConnection(fx, "ERP-FF");
        ForecastPoolEntry inbound = releasedForecast(fx, conn,
                ForecastPoolEntry.ForecastType.INBOUND, "IB-FF-1", 91001L, "IBDOC-1");
        ForecastPoolEntry ret = releasedForecast(fx, conn,
                ForecastPoolEntry.ForecastType.RETURN, "RT-FF-1", 91002L, "RTDOC-1");
        // 未计费不回传；已计费入库上架费 + 已出账退件处理费回传
        fee(fx, "FEE-FF-UNBILLED", FeeDocument.SourceType.INBOUND, 91001L, "IBDOC-1",
                FeeDocument.Status.UNBILLED, "未计费不回传");
        fee(fx, "FEE-FF-IN", FeeDocument.SourceType.INBOUND, 91001L, "IBDOC-1",
                FeeDocument.Status.BILLED, "入库上架费");
        fee(fx, "FEE-FF-RT", FeeDocument.SourceType.RETURN, 91002L, "RTDOC-1",
                FeeDocument.Status.POSTED, "退件处理费");

        assertEquals(2, forecastPoolService.syncForecastFeeDetails(fx.tid(), OP));
        var msgs = messages(fx, "FEE_DETAIL_REPORTED");
        assertEquals(2, msgs.size());
        assertTrue(msgs.stream().allMatch(m -> m.getForecastPoolEntryId() != null
                && m.getPoolEntryId() == null), "预报费用落点绑预报池条目，不混订单池");
        assertTrue(msgs.stream().anyMatch(m -> m.getForecastPoolEntryId().equals(inbound.getId())
                && m.getPayloadJson().contains("FEE-FF-IN")
                && m.getPayloadJson().contains("入库上架费")
                && m.getPayloadJson().contains("IB-FF-1")
                && !m.getPayloadJson().contains("成本行不对外")
                && !m.getPayloadJson().contains("未计费不回传")), msgs.toString());
        assertTrue(msgs.stream().anyMatch(m -> m.getForecastPoolEntryId().equals(ret.getId())
                && m.getPayloadJson().contains("FEE-FF-RT")
                && m.getPayloadJson().contains("RT-FF-1")));

        // 同内容重复同步不重复入队
        assertEquals(0, forecastPoolService.syncForecastFeeDetails(fx.tid(), OP));
        assertEquals(2, messages(fx, "FEE_DETAIL_REPORTED").size());
    }


    @Test
    void feeWithoutReceivableLinesNotReportedNorPulled() {
        // D-71-01：无应收行费用单（仅成本行/空行）不回传、不入拉取面
        Fx fx = scenario();
        IntegrationConnection conn = erpConnection(fx, "ERP-FF-EMPTY");
        releasedForecast(fx, conn, ForecastPoolEntry.ForecastType.INBOUND,
                "IB-FF-EMPTY", 91003L, "IBDOC-EMPTY");
        FeeDocument costOnly = fee(fx, "FEE-FF-COSTONLY", FeeDocument.SourceType.INBOUND,
                91003L, "IBDOC-EMPTY", FeeDocument.Status.BILLED, "应收行将被移除");
        costOnly.getLines().removeIf(l -> l.getSide() == FeeDocumentLine.Side.RECEIVABLE);
        feeDocumentRepository.save(costOnly);
        FeeDocument noLines = fee(fx, "FEE-FF-NOLINES", FeeDocument.SourceType.INBOUND,
                91003L, "IBDOC-EMPTY", FeeDocument.Status.POSTED, "应收行将被移除");
        noLines.getLines().clear();
        feeDocumentRepository.save(noLines);

        assertEquals(0, forecastPoolService.syncForecastFeeDetails(fx.tid(), OP),
                "无应收行费用单不回传");
        assertEquals(0, messages(fx, "FEE_DETAIL_REPORTED").size());
        assertTrue(forecastPoolService.feeDetailsOf(conn,
                ForecastPoolEntry.ForecastType.INBOUND, "IB-FF-EMPTY").isEmpty(),
                "无应收行费用单不入拉取面");
    }

    private PlatformConnection platformShop(Fx fx, boolean inventorySync) {
        int n = SEQ.incrementAndGet();
        PlatformConnection conn = platformConnectionService.create(fx.tid(),
                new PlatformConnectionService.CreateCommand(fx.customer().getId(), "shopify",
                        "ff" + n + ".myshopify.com", "Demo", null,
                        List.of(fx.warehouse().getId()), false, null, null), OP);
        conn = platformConnectionService.connectCustomToken(fx.tid(), conn.getId(),
                "shpat_good", null, OP);
        platformConnectionService.upsertSkuMapping(fx.tid(), conn.getId(),
                fx.product().getSku(), "prod-1", "var-1", "inv-item-1",
                fx.product().getId(), OP);
        platformConnectionService.upsertLocationMapping(fx.tid(), conn.getId(),
                "loc-1", "LOC1", fx.warehouse().getId(), OP);
        if (inventorySync) {
            conn = platformConnectionService.changeSyncSettings(fx.tid(), conn.getId(),
                    true, null, null, null, null, null, null, OP);
        }
        return conn;
    }

    private void putaway(Fx fx, int qty, String docNo) {
        inventoryService.putaway(fx.tid(), new InventoryService.PutawayCommand(
                fx.customer().getId(), fx.warehouse().getId(), fx.product().getId(),
                fx.location().getId(), LocalDate.now(), null,
                Inventory.Quality.POSITIVE, qty, "TEST", docNo), OP);
    }

    @Test
    void inventoryChangeDebouncesAndPushesLatestQty() {
        failStock = false;
        STOCK_CALLS.clear();
        Fx fx = scenario();
        platformShop(fx, true);

        putaway(fx, 10, "FF-IN-1");
        var msgs = messages(fx, PlatformInventoryAutoPushService.MESSAGE_TYPE);
        assertEquals(1, msgs.size(), "库存变动自动入队回写（防抖窗口内未到期）");
        assertEquals(IntegrationMessage.Status.PENDING, msgs.get(0).getStatus());
        assertTrue(msgs.get(0).getNextRetryAt().isAfter(Instant.now()),
                "防抖：到期时间在窗口之后");
        assertTrue(STOCK_CALLS.isEmpty(), "防抖窗口内不立即回写");

        // 窗口内再次变动合并为同一条，不重复入队
        putaway(fx, 5, "FF-IN-2");
        assertEquals(1, messages(fx, PlatformInventoryAutoPushService.MESSAGE_TYPE).size());

        // 到期冲刷：回写合并后的最新可用量 15，消息 SENT
        IntegrationMessage msg = msgs.get(0);
        msg.setNextRetryAt(Instant.now().minusSeconds(1));
        messageRepository.save(msg);
        assertEquals(1, autoPushService.dispatchDueInventoryPushes(fx.tid(), OP));
        assertEquals(1, STOCK_CALLS.size());
        assertEquals(15, STOCK_CALLS.get(0).absoluteQty());
        assertEquals(IntegrationMessage.Status.SENT,
                messageRepository.findByTenantIdAndId(fx.tid(), msg.getId())
                        .orElseThrow().getStatus());
    }

    @Test
    void inventoryPushFailureRetriesWithExceptionLanding() {
        failStock = true;
        STOCK_CALLS.clear();
        Fx fx = scenario();
        platformShop(fx, true);

        // 回写失败不阻断库存作业（上架照常落账）
        putaway(fx, 8, "FF-IN-3");
        var msgs = messages(fx, PlatformInventoryAutoPushService.MESSAGE_TYPE);
        assertEquals(1, msgs.size());
        IntegrationMessage msg = msgs.get(0);
        msg.setNextRetryAt(Instant.now().minusSeconds(1));
        messageRepository.save(msg);
        assertEquals(0, autoPushService.dispatchDueInventoryPushes(fx.tid(), OP));
        IntegrationMessage after = messageRepository
                .findByTenantIdAndId(fx.tid(), msg.getId()).orElseThrow();
        assertEquals(IntegrationMessage.Status.PENDING, after.getStatus());
        assertEquals(1, after.getAttempts());
        assertTrue(after.getLastError() != null && after.getLastError().contains("PARTIAL"),
                String.valueOf(after.getLastError()));
        assertTrue(exceptionRepository.findByTenantIdOrderByIdDesc(fx.tid()).stream()
                .anyMatch(e -> e.getReason() != null && e.getReason().contains("库存回写")
                        && e.getReason().contains("boom")),
                "失败根因须落接口异常队列");

        // 故障恢复 + 到期重试 → SENT
        failStock = false;
        after.setNextRetryAt(Instant.now().minusSeconds(1));
        messageRepository.save(after);
        assertEquals(1, autoPushService.dispatchDueInventoryPushes(fx.tid(), OP));
        assertEquals(1, STOCK_CALLS.size());
        assertEquals(8, STOCK_CALLS.get(0).absoluteQty());
    }

    @Test
    void inventoryChangeWithoutSyncEnabledDoesNotEnqueue() {
        failStock = false;
        STOCK_CALLS.clear();
        Fx fx = scenario();
        platformShop(fx, false);
        putaway(fx, 6, "FF-IN-4");
        assertTrue(messages(fx, PlatformInventoryAutoPushService.MESSAGE_TYPE).isEmpty(),
                "店铺库存同步开关未启用不自动回写");
    }
}
