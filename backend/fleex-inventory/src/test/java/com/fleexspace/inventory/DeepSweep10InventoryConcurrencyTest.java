package com.fleexspace.inventory;

import com.fleexspace.common.error.BizException;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.domain.StocktakeOrder;
import com.fleexspace.inventory.domain.TransferOrder;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 深挖十轮·后端（库存内核）：账本行变更口径自称「一律悲观行锁」，但上架入账/
 * 移库完成目标行 find-or-create 无锁（并发丢更新）、移库单/盘点单状态查后改无锁
 * （并发双完成双入账、双提交差异双落账）；盘点冻结行仍可被调整/上架入账
 * （与锁定/扣减/移库的冻结守卫不一致，账面快照被击穿）。
 */
class DeepSweep10InventoryConcurrencyTest extends AbstractInventoryTest {

    @Autowired
    private InventoryService inventoryService;
    @Autowired
    private InventoryRepository inventoryRepository;

    private record Fixture(Warehouse wh, Zone zone, Location loc, Location loc2,
                           Customer customer, Product product) {
    }

    private Fixture fixture(String whCode) {
        Warehouse wh = newWarehouse(whCode);
        Zone zone = newZone(wh, whCode + "-AQ01", Zone.ZoneType.POSITIVE);
        Location loc = newLocation(zone, whCode + "-KW01");
        Location loc2 = newLocation(zone, whCode + "-KW02");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-" + whCode);
        return new Fixture(wh, zone, loc, loc2, customer, product);
    }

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

    private Inventory putaway(Fixture f, Location loc, int qty, String docNo) {
        return inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                f.customer().getId(), f.wh().getId(), f.product().getId(), loc.getId(),
                LocalDate.of(2026, 12, 21), null, Inventory.Quality.POSITIVE, qty, "PUTAWAY", docNo),
                OPERATOR);
    }

    @Test
    void concurrentPutawaySameGrain_noLostUpdate() throws Exception {
        Fixture f = fixture("WD10I1");
        Inventory row = putaway(f, f.loc(), 10, "PA-D10I1-SEED");

        int[] r = race(() -> putaway(f, f.loc(), 5, "PA-D10I1"));

        assertEquals(2, r[0], "并发上架同账本行应双双成功串行入账");
        Inventory after = inventoryRepository.findByTenantIdAndId(TENANT, row.getId()).orElseThrow();
        assertEquals(20, after.getQtyTotal(), "10+5+5 不得丢更新");
        assertEquals(20, after.getQtyAvailable());
    }

    @Test
    void concurrentCompleteTransfer_creditsExactlyOnce() throws Exception {
        Fixture f = fixture("WD10I2");
        Inventory source = putaway(f, f.loc(), 10, "PA-D10I2");
        TransferOrder transfer = inventoryService.createTransfer(
                TENANT, source.getId(), f.loc2().getId(), 4, "TR-D10I2", OPERATOR);

        int[] r = race(() -> inventoryService.completeTransfer(TENANT, transfer.getId(), OPERATOR));

        assertEquals(1, r[0], "并发双完成恰一成功");
        assertEquals(1, r[1], "并发双完成恰一被状态检查拦下");
        int total = inventoryRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(
                        TENANT, f.customer().getId(), f.wh().getId(), f.product().getId())
                .stream().mapToInt(Inventory::getQtyTotal).sum();
        assertEquals(10, total, "移库总量守恒，不得双入账");
    }

    @Test
    void concurrentSubmitStocktake_diffAppliedExactlyOnce() throws Exception {
        Fixture f = fixture("WD10I3");
        Inventory row = putaway(f, f.loc(), 10, "PA-D10I3");
        StocktakeOrder stocktake = inventoryService.startStocktake(TENANT, f.customer().getId(),
                f.wh().getId(), StocktakeOrder.ScopeType.PRODUCT, f.product().getId(), null, OPERATOR);

        int[] r = race(() -> inventoryService.submitStocktake(
                TENANT, stocktake.getId(), Map.of(row.getId(), 8), OPERATOR));

        assertEquals(1, r[0], "并发双提交恰一成功");
        assertEquals(1, r[1], "并发双提交恰一被状态检查拦下");
        Inventory after = inventoryRepository.findByTenantIdAndId(TENANT, row.getId()).orElseThrow();
        assertEquals(8, after.getQtyTotal(), "盘亏 -2 只落账一次");
        assertEquals(8, after.getQtyAvailable());
    }

    @Test
    void stocktakeFrozenRow_rejectsAdjustAndPutaway() {
        Fixture f = fixture("WD10I4");
        Inventory row = putaway(f, f.loc(), 10, "PA-D10I4");
        inventoryService.startStocktake(TENANT, f.customer().getId(), f.wh().getId(),
                StocktakeOrder.ScopeType.PRODUCT, f.product().getId(), null, OPERATOR);

        assertThrows(BizException.class,
                () -> inventoryService.adjust(TENANT, row.getId(), 1, "ADJ-D10I4", OPERATOR),
                "盘点冻结行不得调整（账面快照保护）");
        assertThrows(BizException.class,
                () -> putaway(f, f.loc(), 1, "PA-D10I4-B"),
                "盘点冻结行不得上架入账（账面快照保护）");
        Inventory after = inventoryRepository.findByTenantIdAndId(TENANT, row.getId()).orElseThrow();
        assertEquals(10, after.getQtyTotal());
    }
}
