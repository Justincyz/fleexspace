package com.fleexspace.inventory;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.domain.InventoryTransaction;
import com.fleexspace.inventory.domain.TransferOrder;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.inventory.repo.InventoryTransactionRepository;
import com.fleexspace.inventory.service.InventoryQueryService;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * WP-03 移库：TC-WP03-006（跨区属性转换）、TC-WP03-007（★在途隔离）。
 * 领星原行为「创建即执行、无在途状态」为缺陷（批次 H §TC-H05），复刻按 §5.8 目标实现两段式移库。
 */
class TransferTest extends AbstractInventoryTest {

    @Autowired
    private InventoryService inventoryService;
    @Autowired
    private InventoryQueryService queryService;
    @Autowired
    private InventoryRepository inventoryRepository;
    @Autowired
    private InventoryTransactionRepository txRepository;

    /** TC-WP03-006：正品区 → 次品区移库即属性转换，流水两条（正品 −1 / 次品 +1），总量守恒、不收费（内核无费用动作）。 */
    @Test
    void tc006_transferAcrossZonesConvertsQuality() {
        Warehouse wh = newWarehouse("W006");
        Zone posZone = newZone(wh, "W006-AQ01", Zone.ZoneType.POSITIVE);
        Zone defZone = newZone(wh, "W006-AQ02", Zone.ZoneType.DEFECTIVE);
        Location kw01 = newLocation(posZone, "MUSEKW01");
        Location kw02 = newLocation(defZone, "MUSEKW02");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "MUSETESTSKU01");

        Inventory source = inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                customer.getId(), wh.getId(), product.getId(), kw01.getId(),
                LocalDate.of(2026, 11, 22), null, Inventory.Quality.POSITIVE, 5, "PUTAWAY", "PA-006"), OPERATOR);

        TransferOrder order = inventoryService.createTransfer(
                TENANT, source.getId(), kw02.getId(), 1, "TF-006", OPERATOR);
        inventoryService.completeTransfer(TENANT, order.getId(), OPERATOR);

        Inventory srcAfter = inventoryRepository.findByTenantIdAndId(TENANT, source.getId()).orElseThrow();
        assertEquals(4, srcAfter.getQtyTotal());
        assertEquals(4, srcAfter.getQtyAvailable());

        List<Inventory> defRows = inventoryRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndProductIdAndQuality(
                        TENANT, customer.getId(), wh.getId(), product.getId(), Inventory.Quality.DEFECTIVE);
        assertEquals(1, defRows.size(), "移入次品区应生成次品库存行");
        Inventory defRow = defRows.get(0);
        assertEquals(1, defRow.getQtyTotal());
        assertEquals(kw02.getId(), defRow.getLocationId());
        assertEquals(LocalDate.of(2026, 11, 22), defRow.getBatchNo(), "移库不改变上架日期（批次号）");

        List<InventoryTransaction> outTxs = txRepository.findByTenantIdAndInventoryIdOrderByIdAsc(TENANT, source.getId())
                .stream().filter(t -> t.getType() == InventoryTransaction.TxType.TRANSFER_OUT).toList();
        assertEquals(1, outTxs.size());
        assertEquals(-1, outTxs.get(0).getDeltaTotal());
        List<InventoryTransaction> inTxs = txRepository.findByTenantIdAndInventoryIdOrderByIdAsc(TENANT, defRow.getId())
                .stream().filter(t -> t.getType() == InventoryTransaction.TxType.TRANSFER_IN).toList();
        assertEquals(1, inTxs.size());
        assertEquals(1, inTxs.get(0).getDeltaTotal());
    }

    /** TC-WP03-007：移库在途量不得被下单锁定、不得双算可用；在途由移库单承载，完成才落目标行。 */
    @Test
    void tc007_inTransitNotLockableNorDoubleCounted() {
        Warehouse wh = newWarehouse("W007");
        Zone posZone = newZone(wh, "W007-AQ01", Zone.ZoneType.POSITIVE);
        Location kw01 = newLocation(posZone, "KW-007-1");
        Location kw03 = newLocation(posZone, "KW-007-3");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-W007");

        Inventory source = inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                customer.getId(), wh.getId(), product.getId(), kw01.getId(),
                LocalDate.of(2026, 11, 22), null, Inventory.Quality.POSITIVE, 7, "PUTAWAY", "PA-007"), OPERATOR);

        TransferOrder order = inventoryService.createTransfer(
                TENANT, source.getId(), kw03.getId(), 3, "TF-007", OPERATOR);
        assertEquals(TransferOrder.Status.IN_TRANSIT, order.getStatus());
        assertEquals(3, order.getQty());

        Inventory srcDuring = inventoryRepository.findByTenantIdAndId(TENANT, source.getId()).orElseThrow();
        assertEquals(4, srcDuring.getQtyTotal(), "在途量已离源行，由移库单承载");
        assertEquals(4, srcDuring.getQtyAvailable());
        InventoryQueryService.StockSummary during = queryService.stockOf(
                TENANT, customer.getId(), wh.getId(), product.getId());
        assertEquals(4, during.total(), "在途不得双算进账本总量");
        assertEquals(4, during.available());

        // 在途期间下单 5 件：只有 4 件可用 → 必须不足，不许动在途的 3 件
        BizException ex = assertThrows(BizException.class, () -> inventoryService.lockForOrder(TENANT,
                new InventoryService.LockCommand("OBS-007", "OUTBOUND",
                        customer.getId(), wh.getId(), product.getId(), 5), OPERATOR));
        assertEquals(ErrorCode.INSUFFICIENT_STOCK, ex.errorCode());
        // 下单 4 件可以
        inventoryService.lockForOrder(TENANT, new InventoryService.LockCommand(
                "OBS-007-B", "OUTBOUND", customer.getId(), wh.getId(), product.getId(), 4), OPERATOR);

        inventoryService.completeTransfer(TENANT, order.getId(), OPERATOR);
        InventoryQueryService.StockSummary after = queryService.stockOf(
                TENANT, customer.getId(), wh.getId(), product.getId());
        assertEquals(7, after.total(), "移库完成后总量守恒回到 7");
        assertEquals(3, after.available(), "4 件被锁定，目标行 3 件可用");
        assertEquals(4, after.locked());
    }
}
