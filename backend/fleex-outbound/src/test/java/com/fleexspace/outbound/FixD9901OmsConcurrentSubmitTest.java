package com.fleexspace.outbound;

import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.domain.InventoryLock;
import com.fleexspace.inventory.repo.InventoryLockRepository;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.service.OutboundService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * D-99-01 修复（QA 第 99 轮 R99-01）：OMS 面 submitForCustomer 先经
 * requireOwnedByAccount 把订单实体载入持久化上下文，随后行锁查询回一级缓存
 * 陈旧实例不刷新，状态复检失效——并发双提交双双 SUBMITTED、库存双锁。
 * 深挖十轮单测直调 submit() 无预载故未暴露；本类经 OMS 归属入口复现。
 */
class FixD9901OmsConcurrentSubmitTest extends AbstractOutboundTest {

    @Autowired
    private OutboundService outboundService;
    @Autowired
    private OutboundOrderRepository orderRepository;
    @Autowired
    private InventoryRepository inventoryRepository;
    @Autowired
    private InventoryLockRepository lockRepository;

    private int[] race(Runnable first, Runnable second) throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger success = new AtomicInteger();
        AtomicInteger failure = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        for (Runnable action : List.of(first, second)) {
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
    void concurrentSubmitForCustomer_locksExactlyOnce() throws Exception {
        WarehouseFixture fx = newWarehouseFixture("WD9901A");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-D9901A", "BCD9901A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 10);
        newCoverage("USPS", "90000", "99999", "70");
        OutboundOrder order = newOrder(customer, fx, product, 2);

        Runnable submit = () -> {
            OutboundService.SubmitResult result = outboundService.submitForCustomer(
                    TENANT, customer.getAdminAccount(), order.getId());
            if (result.outcome() != OutboundService.SubmitOutcome.SUBMITTED) {
                throw new IllegalStateException("非提交成功: " + result.outcome());
            }
        };
        int[] r = race(submit, submit);

        assertEquals(1, r[0], "OMS 并发双提交恰一成功");
        assertEquals(1, r[1], "OMS 并发双提交恰一被状态复检拦下");
        Inventory row = positiveRow(customer, fx, product);
        assertEquals(8, row.getQtyAvailable(), "可用只扣一次");
        assertEquals(2, row.getQtyLocked(), "锁定恰成单量一次，不得双锁");
        int activeLockQty = lockRepository.findByTenantIdAndDocNoAndStatus(
                        TENANT, order.getDocNo(), InventoryLock.Status.ACTIVE)
                .stream().mapToInt(InventoryLock::getQty).sum();
        assertEquals(2, activeLockQty, "ACTIVE 锁定明细合计恰成单量");
    }

    @Test
    void concurrentSubmitVsCancelForCustomer_exactlyOneWins() throws Exception {
        WarehouseFixture fx = newWarehouseFixture("WD9901B");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-D9901B", "BCD9901B", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 10);
        newCoverage("USPS", "90000", "99999", "70");
        OutboundOrder order = newOrder(customer, fx, product, 2);

        int[] r = race(
                () -> {
                    OutboundService.SubmitResult result = outboundService.submitForCustomer(
                            TENANT, customer.getAdminAccount(), order.getId());
                    if (result.outcome() != OutboundService.SubmitOutcome.SUBMITTED) {
                        throw new IllegalStateException("非提交成功: " + result.outcome());
                    }
                },
                () -> outboundService.cancelDraftForCustomer(
                        TENANT, customer.getAdminAccount(), order.getId()));

        assertEquals(1, r[0], "OMS 并发提交 vs 取消恰一成功");
        assertEquals(1, r[1], "OMS 并发提交 vs 取消恰一被状态复检拦下");
        OutboundOrder after = orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow();
        Inventory row = positiveRow(customer, fx, product);
        if (after.getOmsStatus() == OutboundOrder.OmsStatus.WAREHOUSE_PROCESSING) {
            assertEquals(2, row.getQtyLocked(), "提交胜出则锁定恰一次");
        } else {
            assertEquals(OutboundOrder.OmsStatus.CANCELLED, after.getOmsStatus());
            assertEquals(0, row.getQtyLocked(), "取消胜出则零锁定");
            assertEquals(10, row.getQtyAvailable());
        }
    }
}
