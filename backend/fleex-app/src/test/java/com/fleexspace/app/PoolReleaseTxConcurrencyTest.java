package com.fleexspace.app;

import com.fleexspace.common.error.BizException;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.inbound.repo.ReturnOrderRepository;
import com.fleexspace.integration.domain.ForecastPoolEntry;
import com.fleexspace.integration.domain.IntegrationConnection;
import com.fleexspace.integration.domain.OrderPoolEntry;
import com.fleexspace.integration.repo.ForecastPoolEntryRepository;
import com.fleexspace.integration.repo.IntegrationExceptionRepository;
import com.fleexspace.integration.repo.OrderPoolEntryRepository;
import com.fleexspace.integration.service.ForecastPoolService;
import com.fleexspace.integration.service.IntegrationConnectionService;
import com.fleexspace.integration.service.OrderPoolService;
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
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 订单池/预报池放行事务边界重构（承接 backend/README §131 登记）：
 * 放行全程持池单行锁串行化——并发双放行只建一张核心单据、库存只锁一次；
 * 提交受阻时 RELEASE_HELD + 异常落点 + 已建草稿回填同事务落定，不假报。
 */
class PoolReleaseTxConcurrencyTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "pooltx-op";

    @Autowired TenantService tenantService;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired ZoneRepository zoneRepository;
    @Autowired LocationRepository locationRepository;
    @Autowired CustomerRepository customerRepository;
    @Autowired ProductRepository productRepository;
    @Autowired InventoryService inventoryService;
    @Autowired ChannelCoverageRepository coverageRepository;
    @Autowired IntegrationConnectionService connectionService;
    @Autowired OrderPoolService orderPoolService;
    @Autowired ForecastPoolService forecastPoolService;
    @Autowired OrderPoolEntryRepository poolRepository;
    @Autowired ForecastPoolEntryRepository forecastRepository;
    @Autowired OutboundOrderRepository outboundOrderRepository;
    @Autowired InboundOrderRepository inboundOrderRepository;
    @Autowired ReturnOrderRepository returnOrderRepository;
    @Autowired IntegrationExceptionRepository exceptionRepository;

    private record Fx(long tid, Customer customer, Warehouse warehouse, Product product,
                      String channel, IntegrationConnection conn) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-POOLTX-" + n, "池放行租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("POOLTXWH" + n);
        w.setName("池放行仓" + n);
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
        c.setName("池放行客户" + n);
        c.setAdminAccount("pooltxcust" + n);
        c.setStatus(Customer.Status.ACTIVE);
        c.getBalances().put("USD", new BigDecimal("1000.0000"));
        c = customerRepository.save(c);

        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(c.getId());
        p.setSku("POOLTX-SKU-" + n);
        p.setName("池放行产品" + n);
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

        String channel = "POOLTXCH" + n;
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

        IntegrationConnection conn = connectionService.create(tid,
                new IntegrationConnectionService.CreateConnectionCommand(c.getId(),
                        "POOLTX-ERP-" + n, null, List.of(w.getId()), false, null, null), OP);
        conn = connectionService.approve(tid, conn.getId(), OP).connection();
        return new Fx(tid, c, w, p, channel, conn);
    }

    private OrderPoolEntry pushOrder(Fx fx, String extNo, int qty) {
        var cmd = new OrderPoolService.PushOrderCommand(extNo, "POOLTX:" + extNo, null, null,
                fx.warehouse().getCode(), fx.channel(), "收件人", "US", "CA", "LA",
                "1 Main St", "90001", new BigDecimal("10"), "USD",
                List.of(new OrderPoolService.PushLine(fx.product().getSku(), qty, null,
                        null, null, null, new BigDecimal("0.5"), null)));
        var receipt = orderPoolService.push(fx.conn(), cmd, "payload-" + extNo);
        assertEquals("PENDING_RELEASE", receipt.status(), "推单进池待放行: " + receipt);
        return poolRepository.findByTenantIdAndConnectionIdAndExternalOrderNo(
                fx.tid(), fx.conn().getId(), extNo).orElseThrow();
    }

    private <T> List<T> concurrently(Callable<T> task) throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch go = new CountDownLatch(1);
            Callable<T> gated = () -> {
                ready.countDown();
                go.await();
                return task.call();
            };
            Future<T> a = pool.submit(gated);
            Future<T> b = pool.submit(gated);
            ready.await();
            go.countDown();
            return List.of(a.get(), b.get());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void orderPool_concurrentDoubleRelease_createsOneOutbound() throws Exception {
        Fx fx = scenario();
        OrderPoolEntry pool = pushOrder(fx, "POOLTX-ORD-1", 2);

        List<OrderPoolEntry> results = concurrently(
                () -> orderPoolService.release(fx.tid(), pool.getId(), OP));

        assertTrue(results.stream().allMatch(
                r -> r.getStatus() == OrderPoolEntry.Status.RELEASED), "双放行均回 RELEASED");
        assertEquals(results.get(0).getOutboundOrderId(), results.get(1).getOutboundOrderId(),
                "双放行回同一出库单");
        assertEquals(1, outboundOrderRepository
                        .findByTenantIdAndCustomerId(fx.tid(), fx.customer().getId()).size(),
                "并发双放行只建一张出库单");
        OrderPoolEntry fresh = poolRepository.findByTenantIdAndId(fx.tid(), pool.getId())
                .orElseThrow();
        assertEquals(OrderPoolEntry.Status.RELEASED, fresh.getStatus());
        assertNotNull(fresh.getOutboundOrderId());
    }

    @Test
    void forecastInbound_concurrentDoubleRelease_createsOneInbound() throws Exception {
        Fx fx = scenario();
        var receipt = forecastPoolService.pushInbound(fx.conn(),
                new ForecastPoolService.InboundForecastCommand("POOLTX-FC-IN-1",
                        "POOLTX:FC-IN-1", fx.warehouse().getCode(), "TRK-IN-1", null, null,
                        List.of(new OrderPoolService.PushLine(fx.product().getSku(), 3, null,
                                null, null, null, new BigDecimal("0.5"), null)), null),
                "payload-fc-in-1");
        assertEquals("PENDING_RELEASE", receipt.status(), "预报进池待放行: " + receipt);
        ForecastPoolEntry pool = forecastRepository
                .findByTenantIdAndConnectionIdAndForecastTypeAndExternalForecastNo(
                        fx.tid(), fx.conn().getId(), ForecastPoolEntry.ForecastType.INBOUND,
                        "POOLTX-FC-IN-1").orElseThrow();

        List<ForecastPoolEntry> results = concurrently(
                () -> forecastPoolService.release(fx.tid(), pool.getId(), OP));

        assertTrue(results.stream().allMatch(
                r -> r.getStatus() == ForecastPoolEntry.Status.RELEASED), "双放行均回 RELEASED");
        assertEquals(results.get(0).getDocumentId(), results.get(1).getDocumentId(),
                "双放行回同一入库单");
        var inbound = inboundOrderRepository.findByTenantIdAndId(fx.tid(),
                results.get(0).getDocumentId()).orElseThrow();
        assertEquals(InboundOrder.Status.SUBMITTED, inbound.getStatus(),
                "入库单推进至待入库");
        assertEquals(1, inboundOrderRepository.findByTenantIdAndCustomerIdAndWarehouseIdAndStatusIn(
                        fx.tid(), fx.customer().getId(), fx.warehouse().getId(),
                        List.of(InboundOrder.Status.SUBMITTED)).size(),
                "并发双放行只建一张入库单");
    }

    @Test
    void forecastReturn_concurrentDoubleRelease_createsOneReturn() throws Exception {
        Fx fx = scenario();
        var receipt = forecastPoolService.pushReturn(fx.conn(),
                new ForecastPoolService.ReturnForecastCommand("POOLTX-FC-RT-1",
                        "POOLTX:FC-RT-1", fx.warehouse().getCode(), "TRK-RT-1", "BUYER",
                        null, false,
                        List.of(new OrderPoolService.PushLine(fx.product().getSku(), 1, null,
                                null, null, null, new BigDecimal("0.5"), null))),
                "payload-fc-rt-1");
        assertEquals("PENDING_RELEASE", receipt.status(), "退件预报进池待放行: " + receipt);
        ForecastPoolEntry pool = forecastRepository
                .findByTenantIdAndConnectionIdAndForecastTypeAndExternalForecastNo(
                        fx.tid(), fx.conn().getId(), ForecastPoolEntry.ForecastType.RETURN,
                        "POOLTX-FC-RT-1").orElseThrow();

        List<ForecastPoolEntry> results = concurrently(
                () -> forecastPoolService.release(fx.tid(), pool.getId(), OP));

        assertTrue(results.stream().allMatch(
                r -> r.getStatus() == ForecastPoolEntry.Status.RELEASED), "双放行均回 RELEASED");
        assertEquals(results.get(0).getDocumentId(), results.get(1).getDocumentId(),
                "双放行回同一退件单");
        assertEquals(1, returnOrderRepository.findAll().stream()
                        .filter(r -> r.getTenantId().equals(fx.tid())).count(),
                "并发双放行只建一张退件单");
    }

    @Test
    void orderPool_releaseBlocked_heldAndDraftLinkPersist() {
        Fx fx = scenario();
        // 库存 20、订单 25：提交受阻（截断/校验异常），池单须落 RELEASE_HELD
        OrderPoolEntry pool = pushOrder(fx, "POOLTX-ORD-BLOCKED", 25);

        assertThrows(BizException.class,
                () -> orderPoolService.release(fx.tid(), pool.getId(), OP));

        OrderPoolEntry fresh = poolRepository.findByTenantIdAndId(fx.tid(), pool.getId())
                .orElseThrow();
        assertEquals(OrderPoolEntry.Status.RELEASE_HELD, fresh.getStatus(),
                "提交受阻落 RELEASE_HELD 明示");
        assertNotNull(fresh.getHoldReason());
        assertNotNull(fresh.getOutboundOrderId(), "已建出库草稿回填保留，续放行复用不重复建单");
        assertEquals(1, outboundOrderRepository
                        .findByTenantIdAndCustomerId(fx.tid(), fx.customer().getId()).size(),
                "受阻只留一张草稿");
    }
}
