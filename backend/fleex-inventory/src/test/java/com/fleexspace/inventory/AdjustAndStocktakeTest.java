package com.fleexspace.inventory;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.domain.InventoryTransaction;
import com.fleexspace.inventory.domain.StocktakeOrder;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.inventory.repo.InventoryTransactionRepository;
import com.fleexspace.inventory.repo.StocktakeLineRepository;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * WP-03 调整与盘点：TC-WP03-008 / 009 / 010（★盘点与锁定关系正置，规格 §5.8）。
 * 领星原行为：锁定挡盘点、盘点不挡出库（完全反置，缺陷 #17）；复刻目标与之相反。
 */
class AdjustAndStocktakeTest extends AbstractInventoryTest {

    @Autowired
    private InventoryService inventoryService;
    @Autowired
    private InventoryRepository inventoryRepository;
    @Autowired
    private InventoryTransactionRepository txRepository;
    @Autowired
    private StocktakeLineRepository stocktakeLineRepository;

    private record Fixture(Warehouse wh, Location loc, Customer customer, Product product) {
    }

    private Fixture fixture(String whCode) {
        Warehouse wh = newWarehouse(whCode);
        Zone zone = newZone(wh, whCode + "-AQ01", Zone.ZoneType.POSITIVE);
        Location loc = newLocation(zone, whCode + "-KW01");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-" + whCode);
        return new Fixture(wh, loc, customer, product);
    }

    private Inventory putaway(Fixture f, int qty, String docNo) {
        return inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                f.customer().getId(), f.wh().getId(), f.product().getId(), f.loc().getId(),
                LocalDate.of(2026, 11, 22), null, Inventory.Quality.POSITIVE, qty, "PUTAWAY", docNo), OPERATOR);
    }

    /** TC-WP03-008：库存调整即时生效、流水留痕；无流水的库存行不可调整。 */
    @Test
    void tc008_adjustImmediateWithTrace() {
        Fixture f = fixture("W008");
        Inventory row = putaway(f, 5, "PA-008");

        Inventory adjusted = inventoryService.adjust(TENANT, row.getId(), 1, "ADJ-008", OPERATOR);
        assertEquals(6, adjusted.getQtyTotal());
        assertEquals(6, adjusted.getQtyAvailable());
        InventoryTransaction adjTx = txRepository.findByTenantIdAndDocNo(TENANT, "ADJ-008").stream()
                .filter(t -> t.getType() == InventoryTransaction.TxType.ADJUST).findFirst().orElseThrow();
        assertEquals(1, adjTx.getDeltaTotal());

        // 直接落库的零库存行（从未产生过流水）→ 调整必须被拒
        Inventory ghost = new Inventory();
        ghost.setTenantId(TENANT);
        ghost.setCustomerId(f.customer().getId());
        ghost.setWarehouseId(f.wh().getId());
        ghost.setProductId(f.product().getId());
        ghost.setLocationId(f.loc().getId());
        ghost.setBatchNo(LocalDate.of(2026, 11, 23));
        ghost.setQuality(Inventory.Quality.POSITIVE);
        ghost = inventoryRepository.save(ghost);
        Long ghostId = ghost.getId();
        BizException ex = assertThrows(BizException.class,
                () -> inventoryService.adjust(TENANT, ghostId, 1, "ADJ-008-X", OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
    }

    /** TC-WP03-009：盘点账面 14、实盘 13 → 盘亏出库流水即时扣减、差异留痕（领星为异步延迟约 1 分钟，复刻同步即时）。 */
    @Test
    void tc009_stocktakeLossImmediateWithTrace() {
        Fixture f = fixture("W009");
        Inventory row = putaway(f, 14, "PA-009");

        StocktakeOrder order = inventoryService.startStocktake(TENANT,
                f.customer().getId(), f.wh().getId(), StocktakeOrder.ScopeType.PRODUCT,
                f.product().getId(), null, OPERATOR);
        assertNotNull(inventoryRepository.findByTenantIdAndId(TENANT, row.getId()).orElseThrow().getStocktakeId(),
                "盘点开始即冻结范围内库存行");

        StocktakeOrder done = inventoryService.submitStocktake(
                TENANT, order.getId(), Map.of(row.getId(), 13), OPERATOR);
        assertEquals(StocktakeOrder.Status.COMPLETED, done.getStatus());

        Inventory after = inventoryRepository.findByTenantIdAndId(TENANT, row.getId()).orElseThrow();
        assertEquals(13, after.getQtyTotal(), "盘亏提交即时扣减（同步可见）");
        assertEquals(13, after.getQtyAvailable());
        assertNull(after.getStocktakeId(), "盘点完成必须解冻");

        InventoryTransaction lossTx = txRepository.findByTenantIdAndInventoryIdOrderByIdAsc(TENANT, row.getId())
                .stream().filter(t -> t.getType() == InventoryTransaction.TxType.STOCKTAKE_LOSS)
                .findFirst().orElseThrow();
        assertEquals(-1, lossTx.getDeltaTotal());
        assertEquals(-1, stocktakeLineRepository.findByTenantIdAndStocktakeId(TENANT, order.getId())
                .get(0).getDiffQty(), "盘点行必须留差异痕");
    }

    /** TC-WP03-010(a)：库位有锁定库存时盘点必须能开始（领星为弹窗否决，复刻正置）。 */
    @Test
    void tc010a_stocktakeAllowedWithLockedStock() {
        Fixture f = fixture("W010A");
        Inventory row = putaway(f, 5, "PA-010A");
        inventoryService.lockForOrder(TENANT, new InventoryService.LockCommand(
                "OBS-010A", "OUTBOUND", f.customer().getId(), f.wh().getId(), f.product().getId(), 2), OPERATOR);

        StocktakeOrder order = inventoryService.startStocktake(TENANT,
                f.customer().getId(), f.wh().getId(), StocktakeOrder.ScopeType.PRODUCT,
                f.product().getId(), null, OPERATOR);
        assertEquals(StocktakeOrder.Status.IN_PROGRESS, order.getStatus(), "有锁定库存也必须允许盘点开始");
        Inventory frozen = inventoryRepository.findByTenantIdAndId(TENANT, row.getId()).orElseThrow();
        assertEquals(order.getId(), frozen.getStocktakeId());
        assertEquals(2, frozen.getQtyLocked(), "盘点不得动既有锁定");
    }

    /** TC-WP03-010(b)：盘点进行中，范围内库存冻结出库——下单锁定必须被挡（领星为不挡，复刻正置）。 */
    @Test
    void tc010b_stocktakeFreezesOutboundLocking() {
        Fixture f = fixture("W010B");
        Inventory row = putaway(f, 5, "PA-010B");
        inventoryService.startStocktake(TENANT,
                f.customer().getId(), f.wh().getId(), StocktakeOrder.ScopeType.PRODUCT,
                f.product().getId(), null, OPERATOR);

        BizException ex = assertThrows(BizException.class, () -> inventoryService.lockForOrder(TENANT,
                new InventoryService.LockCommand("OBS-010B", "OUTBOUND",
                        f.customer().getId(), f.wh().getId(), f.product().getId(), 1), OPERATOR));
        assertEquals(ErrorCode.INSUFFICIENT_STOCK, ex.errorCode(),
                "冻结行的可用量不得进入锁定候选");
        Inventory after = inventoryRepository.findByTenantIdAndId(TENANT, row.getId()).orElseThrow();
        assertEquals(5, after.getQtyAvailable());
        assertEquals(0, after.getQtyLocked());
    }
}
