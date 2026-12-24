package com.fleexspace.inventory;

import com.fleexspace.common.error.BizException;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.domain.StocktakeOrder;
import com.fleexspace.inventory.domain.TransferOrder;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.inventory.repo.TransferOrderRepository;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖十七轮·后端（backend/README §143）：§142 登记可修项——移库取消退回/
 * 在途滞留筛选出清、盘点 PRODUCT 范围与并发上架共同锁。TDD 先红后绿。
 */
class DeepSweep17InventoryTest extends AbstractInventoryTest {

    @Autowired
    private InventoryService inventoryService;
    @Autowired
    private InventoryRepository inventoryRepository;
    @Autowired
    private TransferOrderRepository transferRepository;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @PersistenceContext
    private EntityManager entityManager;

    private Inventory putaway(Customer customer, Warehouse wh, Product product, Location loc,
                              int qty, String docNo) {
        return inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                customer.getId(), wh.getId(), product.getId(), loc.getId(),
                LocalDate.of(2026, 12, 20), null, Inventory.Quality.POSITIVE, qty,
                "PUTAWAY", docNo), OPERATOR);
    }

    @Test
    void cancelTransferReturnsQtyToSourceGrain() {
        Warehouse wh = newWarehouse("W1701");
        Zone zone = newZone(wh, "W1701-AQ", Zone.ZoneType.POSITIVE);
        Location loc1 = newLocation(zone, "KW1701-1");
        Location loc2 = newLocation(zone, "KW1701-2");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU1701");
        Inventory source = putaway(customer, wh, product, loc1, 10, "PA1701");

        TransferOrder order = inventoryService.createTransfer(
                TENANT, source.getId(), loc2.getId(), 4, "TF1701", OPERATOR);
        assertEquals(6, inventoryRepository.findByTenantIdAndId(TENANT, source.getId())
                .orElseThrow().getQtyAvailable());

        TransferOrder cancelled = inventoryService.cancelTransfer(TENANT, order.getId(), OPERATOR);
        assertEquals(TransferOrder.Status.CANCELLED, cancelled.getStatus());
        Inventory back = inventoryRepository.findByTenantIdAndId(TENANT, source.getId()).orElseThrow();
        assertEquals(10, back.getQtyTotal(), "取消须全量退回源行");
        assertEquals(10, back.getQtyAvailable());

        // 终态不可再取消/完成
        assertThrows(BizException.class,
                () -> inventoryService.cancelTransfer(TENANT, order.getId(), OPERATOR));
        assertThrows(BizException.class,
                () -> inventoryService.completeTransfer(TENANT, order.getId(), OPERATOR));
        assertEquals(1, inventoryService.listTransfers(TENANT, wh.getId(),
                TransferOrder.Status.CANCELLED).size());
    }

    @Test
    void cancelTransferBlockedWhileSourceInStocktakeScope() {
        Warehouse wh = newWarehouse("W1702");
        Zone zone = newZone(wh, "W1702-AQ", Zone.ZoneType.POSITIVE);
        Location loc1 = newLocation(zone, "KW1702-1");
        Location loc2 = newLocation(zone, "KW1702-2");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU1702");
        Inventory source = putaway(customer, wh, product, loc1, 10, "PA1702");
        TransferOrder order = inventoryService.createTransfer(
                TENANT, source.getId(), loc2.getId(), 4, "TF1702", OPERATOR);

        inventoryService.startStocktake(TENANT, customer.getId(), wh.getId(),
                StocktakeOrder.ScopeType.PRODUCT, product.getId(), null, OPERATOR);

        assertThrows(BizException.class,
                () -> inventoryService.cancelTransfer(TENANT, order.getId(), OPERATOR),
                "盘点冻结期间取消退回会击穿账面快照，须拒绝");
        assertEquals(TransferOrder.Status.IN_TRANSIT,
                transferRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow().getStatus());
    }

    @Test
    void staleInTransitTransfersFilterable() {
        Warehouse wh = newWarehouse("W1703");
        Zone zone = newZone(wh, "W1703-AQ", Zone.ZoneType.POSITIVE);
        Location loc1 = newLocation(zone, "KW1703-1");
        Location loc2 = newLocation(zone, "KW1703-2");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU1703");
        Inventory source = putaway(customer, wh, product, loc1, 10, "PA1703");
        TransferOrder fresh = inventoryService.createTransfer(
                TENANT, source.getId(), loc2.getId(), 2, "TF1703A", OPERATOR);
        TransferOrder stale = inventoryService.createTransfer(
                TENANT, source.getId(), loc2.getId(), 3, "TF1703B", OPERATOR);
        // 造景：把一张在途单创建时间拨回 48 小时前（仓储直改，断言口径不变）
        transactionTemplate.executeWithoutResult(tx -> {
            entityManager.createNativeQuery(
                            "update inv_transfer_order set created_at = :t where id = :id")
                    .setParameter("t", Instant.now().minus(48, ChronoUnit.HOURS))
                    .setParameter("id", stale.getId())
                    .executeUpdate();
        });

        var staleList = inventoryService.listTransfers(TENANT, wh.getId(),
                TransferOrder.Status.IN_TRANSIT, 24);
        assertEquals(1, staleList.size(), "滞留超 24h 在途单须可筛出出清");
        assertEquals(stale.getId(), staleList.get(0).getId());
        assertEquals(2, inventoryService.listTransfers(TENANT, wh.getId(),
                TransferOrder.Status.IN_TRANSIT, null).size());
        assertThrows(BizException.class, () -> inventoryService.listTransfers(
                TENANT, wh.getId(), TransferOrder.Status.IN_TRANSIT, -1));
        assertTrue(fresh.getId() != stale.getId());
    }

    @Test
    void productStocktakeVsConcurrentNewGrainPutaway_noUnfrozenEscape() throws Exception {
        for (int round = 0; round < 8; round++) {
            Warehouse wh = newWarehouse("W1704-" + round);
            Zone zone = newZone(wh, "W1704-AQ-" + round, Zone.ZoneType.POSITIVE);
            Location loc1 = newLocation(zone, "KW1704-1-" + round);
            Location loc2 = newLocation(zone, "KW1704-2-" + round);
            Customer customer = newCustomer();
            Product product = newProduct(customer, "SKU1704-" + round);
            putaway(customer, wh, product, loc1, 10, "PA1704-" + round);

            CountDownLatch go = new CountDownLatch(1);
            AtomicReference<StocktakeOrder> stocktake = new AtomicReference<>();
            AtomicReference<Exception> putawayError = new AtomicReference<>();
            ExecutorService pool = Executors.newFixedThreadPool(2);
            pool.submit(() -> {
                go.await(10, TimeUnit.SECONDS);
                stocktake.set(inventoryService.startStocktake(TENANT, customer.getId(), wh.getId(),
                        StocktakeOrder.ScopeType.PRODUCT, product.getId(), null, OPERATOR));
                return null;
            });
            pool.submit(() -> {
                go.await(10, TimeUnit.SECONDS);
                try {
                    putaway(customer, wh, product, loc2, 5, "PA1704B");
                } catch (Exception e) {
                    putawayError.set(e);
                }
                return null;
            });
            go.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(60, TimeUnit.SECONDS));

            // 不变量：盘点进行中，该产品全部账本行须被本单冻结——
            // 并发上架要么先落账被快照纳入冻结，要么被范围冻结拒绝，不得逃逸。
            var rows = inventoryRepository.findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(
                    TENANT, customer.getId(), wh.getId(), product.getId());
            for (Inventory row : rows) {
                assertEquals(stocktake.get().getId(), row.getStocktakeId(),
                        "round " + round + " 并发上架新行逃逸盘点冻结 inventory=" + row.getId()
                                + " putawayError=" + putawayError.get());
            }
        }
    }
}
