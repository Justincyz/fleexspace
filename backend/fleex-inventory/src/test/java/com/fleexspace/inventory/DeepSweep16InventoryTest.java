package com.fleexspace.inventory;

import com.fleexspace.common.error.BizException;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.domain.StocktakeOrder;
import com.fleexspace.inventory.domain.TransferOrder;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 深挖十六轮·后端（backend/README §142）：盘点新粒度行绕冻结（范围级守卫）、
 * 移库在途列表出清。TDD 先红后绿。
 */
class DeepSweep16InventoryTest extends AbstractInventoryTest {

    @Autowired
    private InventoryService inventoryService;

    private Inventory putaway(Customer customer, Warehouse wh, Product product, Location loc,
                              LocalDate batch, int qty, String docNo) {
        return inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                customer.getId(), wh.getId(), product.getId(), loc.getId(), batch, null,
                Inventory.Quality.POSITIVE, qty, "PUTAWAY", docNo), OPERATOR);
    }

    @Test
    void stocktakeProductScopeBlocksNewGrainPutaway() {
        Warehouse wh = newWarehouse("W1601");
        Zone zone = newZone(wh, "W1601-AQ", Zone.ZoneType.POSITIVE);
        Location loc1 = newLocation(zone, "KW1601-1");
        Location loc2 = newLocation(zone, "KW1601-2");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU1601");
        Product other = newProduct(customer, "SKU1601-OTHER");
        putaway(customer, wh, product, loc1, LocalDate.of(2026, 12, 20), 10, "PA1601");

        inventoryService.startStocktake(TENANT, customer.getId(), wh.getId(),
                StocktakeOrder.ScopeType.PRODUCT, product.getId(), null, OPERATOR);

        // 同产品换库位新粒度行：范围级冻结须拒绝
        assertThrows(BizException.class, () -> putaway(customer, wh, product, loc2,
                LocalDate.of(2026, 12, 20), 5, "PA1601B"));
        // 同产品同库位新批次新粒度行：同样拒绝
        assertThrows(BizException.class, () -> putaway(customer, wh, product, loc1,
                LocalDate.of(2026, 12, 21), 5, "PA1601C"));
        // 他产品不受影响
        putaway(customer, wh, other, loc2, LocalDate.of(2026, 12, 20), 5, "PA1601D");
    }

    @Test
    void stocktakeLocationScopeBlocksNewProductPutaway() {
        Warehouse wh = newWarehouse("W1602");
        Zone zone = newZone(wh, "W1602-AQ", Zone.ZoneType.POSITIVE);
        Location loc = newLocation(zone, "KW1602-1");
        Location loc2 = newLocation(zone, "KW1602-2");
        Customer customer = newCustomer();
        Product productA = newProduct(customer, "SKU1602-A");
        Product productB = newProduct(customer, "SKU1602-B");
        putaway(customer, wh, productA, loc, LocalDate.of(2026, 12, 20), 10, "PA1602");

        inventoryService.startStocktake(TENANT, customer.getId(), wh.getId(),
                StocktakeOrder.ScopeType.LOCATION, null, loc.getId(), OPERATOR);

        assertThrows(BizException.class, () -> putaway(customer, wh, productB, loc,
                LocalDate.of(2026, 12, 20), 5, "PA1602B"),
                "按库位盘点期间新产品入同库位须被范围冻结拒绝");
        putaway(customer, wh, productB, loc2, LocalDate.of(2026, 12, 20), 5, "PA1602C");
    }

    @Test
    void inTransitTransfersListableByWarehouse() {
        Warehouse wh = newWarehouse("W1603");
        Zone zone = newZone(wh, "W1603-AQ", Zone.ZoneType.POSITIVE);
        Location loc1 = newLocation(zone, "KW1603-1");
        Location loc2 = newLocation(zone, "KW1603-2");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU1603");
        Inventory source = putaway(customer, wh, product, loc1, LocalDate.of(2026, 12, 20), 7, "PA1603");

        TransferOrder order = inventoryService.createTransfer(
                TENANT, source.getId(), loc2.getId(), 3, "TF1603", OPERATOR);

        var inTransit = inventoryService.listTransfers(TENANT, wh.getId(),
                TransferOrder.Status.IN_TRANSIT);
        assertEquals(1, inTransit.size(), "在途移库单须可按仓列表找回出清");
        assertEquals(order.getId(), inTransit.get(0).getId());

        inventoryService.completeTransfer(TENANT, inTransit.get(0).getId(), OPERATOR);
        assertEquals(0, inventoryService.listTransfers(TENANT, wh.getId(),
                TransferOrder.Status.IN_TRANSIT).size());
        assertEquals(1, inventoryService.listTransfers(TENANT, wh.getId(), null).size());
    }
}
