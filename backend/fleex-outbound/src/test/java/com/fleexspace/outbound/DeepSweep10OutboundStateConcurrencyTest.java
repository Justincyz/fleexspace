package com.fleexspace.outbound;

import com.fleexspace.common.error.BizException;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.domain.InventoryLock;
import com.fleexspace.inventory.repo.InventoryLockRepository;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.outbound.domain.OutboundException;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.repo.OutboundExceptionRepository;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.service.OutboundExceptionService;
import com.fleexspace.outbound.service.OutboundService;
import com.fleexspace.outbound.service.ReviewService;
import com.fleexspace.outbound.service.WaveService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 深挖十轮·后端（出库面）：单据状态机查后改无行锁的并发实锤 + 异常落点出清完整性。
 * ① 并发双 submit 同一出库单不得双锁定；② 确认异常不得重复落 OPEN 异常单、
 * 已确认异常后不得经 removeAbnormal 绕过异常单回主线；③ 出库后实扣类异常
 * （余额为负/超限）处置只关异常单、不得复活已出库订单、不得因无锁定可释放而卡死。
 */
class DeepSweep10OutboundStateConcurrencyTest extends AbstractOutboundTest {

    @Autowired
    private OutboundService outboundService;
    @Autowired
    private OutboundExceptionService exceptionService;
    @Autowired
    private WaveService waveService;
    @Autowired
    private ReviewService reviewService;
    @Autowired
    private OutboundOrderRepository orderRepository;
    @Autowired
    private OutboundExceptionRepository exceptionRepository;
    @Autowired
    private InventoryRepository inventoryRepository;
    @Autowired
    private InventoryLockRepository lockRepository;

    private int[] race(Runnable action) throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger success = new AtomicInteger();
        AtomicInteger failure = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        for (int i = 0; i < 2; i++) {
            pool.submit(() -> {
                ready.countDown();
                try {
                    go.await(10, TimeUnit.SECONDS);
                    action.run();
                    success.incrementAndGet();
                } catch (Exception e) {
                    failure.incrementAndGet();
                }
            });
        }
        ready.await(10, TimeUnit.SECONDS);
        go.countDown();
        pool.shutdown();
        pool.awaitTermination(60, TimeUnit.SECONDS);
        return new int[]{success.get(), failure.get()};
    }

    private OutboundOrder newOrder(Customer customer, WarehouseFixture fx, Product product, int qty) {
        return outboundService.createOrder(TENANT, new OutboundService.CreateOutboundCommand(
                customer.getId(), fx.warehouse().getId(), "USPS",
                OutboundOrder.ChannelType.WAREHOUSE_LABEL, "Tom", "US", "CA", "Los Angeles",
                "1 Main St", "90210", "USD", null,
                List.of(new OutboundService.LineSpec(product.getId(), qty))),
                customer.getAdminAccount(), OMS_OPERATOR);
    }

    private Inventory positiveRow(Customer customer, WarehouseFixture fx, Product product) {
        return inventoryRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(
                        TENANT, customer.getId(), fx.warehouse().getId(), product.getId())
                .stream().filter(r -> r.getQuality() == Inventory.Quality.POSITIVE).findFirst().orElseThrow();
    }

    @Test
    void concurrentSubmit_locksExactlyOnce() throws Exception {
        WarehouseFixture fx = newWarehouseFixture("WD10A");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-D10A", "BCD10A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 10);
        newCoverage("USPS", "90000", "99999", "70");
        OutboundOrder order = newOrder(customer, fx, product, 3);

        int[] r = race(() -> {
            OutboundService.SubmitResult result = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
            if (result.outcome() != OutboundService.SubmitOutcome.SUBMITTED) {
                throw new IllegalStateException("非提交成功: " + result.outcome());
            }
        });

        assertEquals(1, r[0], "并发双提交恰一成功");
        assertEquals(1, r[1], "并发双提交恰一被状态检查拦下");
        Inventory row = positiveRow(customer, fx, product);
        assertEquals(10, row.getQtyTotal());
        assertEquals(7, row.getQtyAvailable(), "可用只扣一次");
        assertEquals(3, row.getQtyLocked(), "锁定恰成单量一次，不得双锁");
        int activeLockQty = lockRepository.findByTenantIdAndDocNoAndStatus(
                        TENANT, order.getDocNo(), InventoryLock.Status.ACTIVE)
                .stream().mapToInt(InventoryLock::getQty).sum();
        assertEquals(3, activeLockQty, "ACTIVE 锁定明细合计恰成单量");
    }

    @Test
    void confirmAbnormalTwice_secondRejected_andRemoveAbnormalCannotBypassOpenException() {
        WarehouseFixture fx = newWarehouseFixture("WD10B");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-D10B", "BCD10B", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 4);
        newCoverage("USPS", "90000", "99999", "70");
        OutboundOrder order = newOrder(customer, fx, product, 1);
        outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        var wave = waveService.createManualWave(TENANT, List.of(order.getId()), OPERATOR);
        waveService.markAbnormalInWave(TENANT, order.getId(), OPERATOR);

        exceptionService.confirmAbnormal(TENANT, order.getId(), "库位无货", OPERATOR);
        assertThrows(BizException.class,
                () -> exceptionService.confirmAbnormal(TENANT, order.getId(), "重复确认", OPERATOR),
                "已有 OPEN 异常单时不得重复确认落第二张");
        assertEquals(1, outboundService.omsExceptionQueue(TENANT, customer.getId()).size(),
                "异常队列恰一张 OPEN");
        assertThrows(BizException.class,
                () -> waveService.removeAbnormal(TENANT, order.getId(), OPERATOR),
                "已确认异常（OPEN 异常单在队）不得经移除异常绕过处置回主线");
        OutboundOrder after = orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow();
        assertEquals(OutboundOrder.WmsStatus.ABNORMAL_HOLD, after.getWmsStatus());
        assertEquals(OutboundOrder.OmsStatus.ABNORMAL, after.getOmsStatus());
        // 出清路径仍完整：处置回待处理
        OutboundException exception = outboundService.omsExceptionQueue(TENANT, customer.getId()).get(0);
        exceptionService.dispose(TENANT, exception.getId(),
                OutboundException.Disposition.RETURN_TO_PENDING, "已补货", OPERATOR);
        OutboundOrder back = orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow();
        assertEquals(OutboundOrder.WmsStatus.PENDING, back.getWmsStatus());
    }

    @Test
    void disposePostShipmentException_closesOnly_orderStaysShipped() {
        WarehouseFixture fx = newWarehouseFixture("WD10C");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-D10C", "BCD10C", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 4);
        newCoverage("USPS", "90000", "99999", "70");
        OutboundOrder order = newOrder(customer, fx, product, 1);
        outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        var wave = waveService.createManualWave(TENANT, List.of(order.getId()), OPERATOR);
        waveService.completePicking(TENANT, wave.getId(), OPERATOR);
        reviewService.inspectOrder(TENANT, order.getId(), OPERATOR);
        outboundService.pack(TENANT, order.getId(), List.of(new OutboundService.ParcelSpec(
                new BigDecimal("0.5"), new BigDecimal("10"), new BigDecimal("8"),
                new BigDecimal("5"), "TRK-D10C")), OPERATOR);
        outboundService.completeOutbound(TENANT, order.getId(), OPERATOR);
        assertEquals(OutboundOrder.OmsStatus.SHIPPED,
                orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow().getOmsStatus());

        // 模拟出库实扣后落点的两类异常（余额为负 / 超限）：货已出仓，处置只能关单
        for (OutboundException.Type type : List.of(
                OutboundException.Type.BALANCE_NEGATIVE, OutboundException.Type.ORDER_LIMIT_EXCEEDED)) {
            OutboundException exception = new OutboundException();
            exception.setTenantId(TENANT);
            exception.setDocNo("OEX-D10-" + type.name());
            exception.setOutboundOrderId(order.getId());
            exception.setType(type);
            exception.setReason("实扣后落点模拟");
            exception.setStatus(OutboundException.Status.OPEN);
            exception.setOmsVisible(true);
            exception.setCreatedBy(OPERATOR);
            exception.setUpdatedBy(OPERATOR);
            exception = exceptionRepository.save(exception);
            OutboundException.Disposition disposition = type == OutboundException.Type.BALANCE_NEGATIVE
                    ? OutboundException.Disposition.RETURN_TO_PENDING
                    : OutboundException.Disposition.RELEASE_AND_CANCEL;
            OutboundException closed = exceptionService.dispose(
                    TENANT, exception.getId(), disposition, "充值恢复后关闭", OPERATOR);
            assertEquals(OutboundException.Status.RESOLVED, closed.getStatus(),
                    "已出库订单的实扣异常处置须能出清关单: " + type);
            OutboundOrder after = orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow();
            assertEquals(OutboundOrder.OmsStatus.SHIPPED, after.getOmsStatus(),
                    "处置不得复活/取消已出库订单: " + type);
            assertEquals(OutboundOrder.WmsStatus.SHIPPED, after.getWmsStatus());
        }
        Inventory row = positiveRow(customer, fx, product);
        assertEquals(3, row.getQtyTotal(), "库存只扣减一次");
        assertEquals(0, row.getQtyLocked());
    }
}
