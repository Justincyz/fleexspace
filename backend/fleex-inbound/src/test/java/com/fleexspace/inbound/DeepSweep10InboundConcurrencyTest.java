package com.fleexspace.inbound;

import com.fleexspace.inbound.domain.DefectiveDisposal;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.repo.InboundLineRepository;
import com.fleexspace.inbound.service.DefectiveDisposalService;
import com.fleexspace.inbound.service.InboundService;
import com.fleexspace.inbound.service.PutawayService;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 深挖十轮·后端（入库面）：上架完成/次品弃置审批状态查后改无行锁——
 * 并发双触发不得双入账/双出仓（PDA 双扫、双人同点审批为真实场景）。
 */
class DeepSweep10InboundConcurrencyTest extends AbstractInboundTest {

    @Autowired
    private InboundService inboundService;
    @Autowired
    private PutawayService putawayService;
    @Autowired
    private DefectiveDisposalService disposalService;
    @Autowired
    private InventoryService inventoryService;
    @Autowired
    private InboundLineRepository lineRepository;
    @Autowired
    private InventoryRepository inventoryRepository;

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

    @Test
    void concurrentCompleteLine_creditsExactlyOnce() throws Exception {
        WarehouseFixture fx = newWarehouseFixture("WD10N1");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-D10N1");
        InboundOrder order = inboundService.createOrder(TENANT, new InboundService.CreateInboundCommand(
                customer.getId(), fx.warehouse().getId(), InboundOrder.ArrivalType.EXPRESS_PARCEL,
                "TRK-D10N1", fx.virtualLocation().getId(),
                List.of(new InboundService.LineSpec(product.getId(), 4))), OMS_OPERATOR);
        inboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        inboundService.approve(TENANT, order.getId(), OPERATOR);
        Long lineId = lineRepository.findByTenantIdAndInboundOrderId(TENANT, order.getId()).get(0).getId();
        inboundService.receive(TENANT, new InboundService.ReceiveCommand(order.getId(),
                List.of(new InboundService.ReceiveLine(lineId, 4)), false), OPERATOR);
        inboundService.finishReceiving(TENANT, order.getId(), OPERATOR);
        var putaway = putawayService.listPutawayOrders(TENANT, order.getId()).get(0);
        var paLine = putawayService.listLines(TENANT, putaway.getId()).get(0);

        race(() -> putawayService.completeLine(TENANT, putaway.getId(), paLine.getId(),
                fx.positiveLocation().getId(), 4, OPERATOR));

        int total = inventoryRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(
                        TENANT, customer.getId(), fx.warehouse().getId(), product.getId())
                .stream().mapToInt(Inventory::getQtyTotal).sum();
        assertEquals(4, total, "并发双上架完成只入账一次");
        assertEquals(4, putawayService.listLines(TENANT, putaway.getId()).get(0).getDoneQty());
    }

    @Test
    void concurrentApproveDisposal_executesExactlyOnce() throws Exception {
        WarehouseFixture fx = newWarehouseFixture("WD10N2");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-D10N2");
        Inventory row = inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                customer.getId(), fx.warehouse().getId(), product.getId(), fx.defectiveLocation().getId(),
                LocalDate.of(2026, 12, 1), null, Inventory.Quality.DEFECTIVE, 10, "RETURN", "RT-D10N2"),
                OPERATOR);
        DefectiveDisposal disposal = disposalService.requestDisposal(TENANT, row.getId(), 3,
                "废弃物处理", "破损", true, OPERATOR);

        int[] r = race(() -> disposalService.approveDisposal(TENANT, disposal.getId(), "approver01"));

        assertEquals(1, r[0], "并发双审批恰一成功");
        assertEquals(1, r[1], "并发双审批恰一被状态检查拦下");
        Inventory after = inventoryRepository.findByTenantIdAndId(TENANT, row.getId()).orElseThrow();
        assertEquals(7, after.getQtyTotal(), "次品只出仓一次");
    }
}
