package com.fleexspace.inbound;

import com.fleexspace.common.error.BizException;
import com.fleexspace.inbound.service.BoxInventoryService;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.domain.StocktakeOrder;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 深挖十七轮·后端（backend/README §143）：箱库存上架不走账本 putaway，
 * 此前绕过盘点范围冻结（§142 范围级守卫只接账本入账两路）。
 * TDD 先红后绿。
 */
class DeepSweep17InboundTest extends AbstractInboundTest {

    @Autowired
    private BoxInventoryService boxInventoryService;
    @Autowired
    private InventoryService inventoryService;

    @Test
    void boxPutawayBlockedDuringProductStocktake() {
        WarehouseFixture fx = newWarehouseFixture("W1705");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU1705");
        Product other = newProduct(customer, "SKU1705-OTHER");
        inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                customer.getId(), fx.warehouse().getId(), product.getId(),
                fx.positiveLocation().getId(), LocalDate.of(2026, 12, 20), null,
                Inventory.Quality.POSITIVE, 10, "PUTAWAY", "PA1705"), OPERATOR);
        inventoryService.startStocktake(TENANT, customer.getId(), fx.warehouse().getId(),
                StocktakeOrder.ScopeType.PRODUCT, product.getId(), null, OPERATOR);

        assertThrows(BizException.class, () -> boxInventoryService.putawayBox(TENANT,
                new BoxInventoryService.PutawayBoxCommand(customer.getId(), fx.warehouse().getId(),
                        product.getId(), fx.positiveLocation().getId(), "BOX1705", 2, 5, "PB1705"),
                OPERATOR), "盘点期间同产品箱上架须被范围冻结拒绝");
        assertEquals(0, boxInventoryService.listAvailable(TENANT, customer.getId(),
                fx.warehouse().getId(), product.getId()).size(), "被拦箱量不得落库");

        // 他产品箱上架不受影响
        boxInventoryService.putawayBox(TENANT,
                new BoxInventoryService.PutawayBoxCommand(customer.getId(), fx.warehouse().getId(),
                        other.getId(), fx.positiveLocation().getId(), "BOX1705B", 1, 5, "PB1705B"),
                OPERATOR);
        assertEquals(1, boxInventoryService.listAvailable(TENANT, customer.getId(),
                fx.warehouse().getId(), other.getId()).size());
    }
}
