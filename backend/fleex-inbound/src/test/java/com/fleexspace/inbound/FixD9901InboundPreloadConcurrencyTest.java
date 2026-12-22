package com.fleexspace.inbound;

import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.repo.InboundLineRepository;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.inbound.service.InboundService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.platform.service.OmsAccountService;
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
 * D-99-01 同类入口（入库面）：① OMS submitForCustomer 归属守卫预载订单后
 * 行锁取单回陈旧实例，并发双提交不得双成功；② receive 先探针预载单与行
 * （新品门只读段）再行锁复检，并发双收货不得超收/丢失更新。
 * 行锁查询统一刷新托管实例后，后到者按库内最新状态复检。
 */
class FixD9901InboundPreloadConcurrencyTest extends AbstractInboundTest {

    @Autowired
    private InboundService inboundService;
    @Autowired
    private InboundOrderRepository orderRepository;
    @Autowired
    private InboundLineRepository lineRepository;
    @Autowired
    private OmsAccountService omsAccountService;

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

    private Customer customerWithAccount() {
        Customer c = newCustomer();
        omsAccountService.createAdminAccount(TENANT, c.getId(), c.getAdminAccount(),
                "Wp04Init!234", "wp04@example.com", "18900000004");
        return c;
    }

    private InboundOrder newOrder(WarehouseFixture fx, Customer customer, Product product,
                                  int qty, String trackingNo) {
        return inboundService.createOrder(TENANT, new InboundService.CreateInboundCommand(
                customer.getId(), fx.warehouse().getId(), InboundOrder.ArrivalType.EXPRESS_PARCEL,
                trackingNo, fx.virtualLocation().getId(),
                List.of(new InboundService.LineSpec(product.getId(), qty))), OMS_OPERATOR);
    }

    @Test
    void concurrentSubmitForCustomer_exactlyOneSucceeds() throws Exception {
        WarehouseFixture fx = newWarehouseFixture("WD9901N1");
        Customer customer = customerWithAccount();
        Product product = newProduct(customer, "SKU-D9901N1");
        InboundOrder order = newOrder(fx, customer, product, 4, "TRK-D9901N1");

        int[] r = race(() -> inboundService.submitForCustomer(
                TENANT, customer.getAdminAccount(), order.getId()));

        assertEquals(1, r[0], "OMS 并发双提交入库单恰一成功");
        assertEquals(1, r[1], "OMS 并发双提交入库单恰一被状态复检拦下");
        assertEquals(InboundOrder.Status.PENDING_REVIEW,
                orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow().getStatus());
    }

    @Test
    void concurrentReceive_probePreload_neverOverReceives() throws Exception {
        WarehouseFixture fx = newWarehouseFixture("WD9901N2");
        Customer customer = customerWithAccount();
        Product product = newProduct(customer, "SKU-D9901N2");
        InboundOrder order = newOrder(fx, customer, product, 10, "TRK-D9901N2");
        inboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        inboundService.approve(TENANT, order.getId(), OPERATOR);
        Long lineId = lineRepository.findByTenantIdAndInboundOrderId(TENANT, order.getId()).get(0).getId();

        // 预报 10，两路各收 6：恰一路成功，另一路超收被拦，实收恰 6 不丢失更新/不超收
        int[] r = race(() -> inboundService.receive(TENANT, new InboundService.ReceiveCommand(
                order.getId(), List.of(new InboundService.ReceiveLine(lineId, 6)), false), OPERATOR));

        assertEquals(1, r[0], "并发双收货恰一成功");
        assertEquals(1, r[1], "并发双收货后到者超收被拦");
        assertEquals(6, lineRepository.findByTenantIdAndInboundOrderId(TENANT, order.getId())
                .get(0).getReceivedQty(), "实收恰一次收货量");
    }
}
