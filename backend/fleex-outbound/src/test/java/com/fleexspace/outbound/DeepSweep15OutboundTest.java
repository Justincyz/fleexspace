package com.fleexspace.outbound;

import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.domain.StocktakeOrder;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.repo.OutboundLineRepository;
import com.fleexspace.outbound.service.OutboundService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 深挖十五轮·后端（backend/README §141）：截断确认后可用量再降须重新确认
 * （确认的成单量不得静默二次截断）；盘点冻结量不计入截断判定可用量
 * （与锁定候选口径一致）。TDD 先红后绿。
 */
class DeepSweep15OutboundTest extends AbstractOutboundTest {

    @Autowired
    private OutboundService outboundService;
    @Autowired
    private InventoryService inventoryService;
    @Autowired
    private InventoryRepository inventoryRepository;
    @Autowired
    private OutboundLineRepository lineRepository;

    private OutboundOrder newOrder(WarehouseFixture fx, Customer customer, Product product, int qty) {
        return outboundService.createOrder(TENANT, new OutboundService.CreateOutboundCommand(
                customer.getId(), fx.warehouse().getId(), "USPS",
                OutboundOrder.ChannelType.WAREHOUSE_LABEL, "Tom", "US", "CA", "Los Angeles",
                "1 Main St", "90210", "USD", null,
                List.of(new OutboundService.LineSpec(product.getId(), qty))),
                customer.getAdminAccount(), OMS_OPERATOR);
    }

    private Inventory row(WarehouseFixture fx, Customer customer, Product product) {
        return inventoryRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(
                        TENANT, customer.getId(), fx.warehouse().getId(), product.getId()).get(0);
    }

    @Test
    void truncationReconfirmRequiredWhenAvailableDropsAfterConfirmation() {
        WarehouseFixture fx = newWarehouseFixture("W1511");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU1511-A", "BC1511A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 15);
        newCoverage("USPS", "90000", "99999", "70");
        OutboundOrder order = newOrder(fx, customer, product, 999);

        assertEquals(OutboundService.SubmitOutcome.TRUNCATION_CONFIRMATION_REQUIRED,
                outboundService.submit(TENANT, order.getId(), OMS_OPERATOR).outcome());
        outboundService.confirmTruncation(TENANT, order.getId(), OMS_OPERATOR);

        // 确认后可用量从 15 降到 5：不得静默按 5 成单，须重新确认
        inventoryService.adjust(TENANT, row(fx, customer, product).getId(), -10, "ADJ1511", OPERATOR);
        OutboundService.SubmitResult result = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.TRUNCATION_CONFIRMATION_REQUIRED, result.outcome());
        assertEquals(5, result.truncations().get(0).availableQty());
        assertEquals(0, row(fx, customer, product).getQtyLocked(), "重新确认前不得锁定");

        // 再次确认后按 5 成单
        outboundService.confirmTruncation(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.SUBMITTED,
                outboundService.submit(TENANT, order.getId(), OMS_OPERATOR).outcome());
        assertEquals(5, lineRepository.findByTenantIdAndOutboundOrderId(TENANT, order.getId())
                .get(0).getConfirmedQty());
    }

    @Test
    void stocktakeFrozenQtyNotCountedAsAvailableForTruncation() {
        WarehouseFixture fx = newWarehouseFixture("W1512");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU1512-A", "BC1512A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 10);
        newCoverage("USPS", "90000", "99999", "70");
        inventoryService.startStocktake(TENANT, customer.getId(), fx.warehouse().getId(),
                StocktakeOrder.ScopeType.PRODUCT, product.getId(), null, OPERATOR);

        OutboundOrder order = newOrder(fx, customer, product, 10);
        OutboundService.SubmitResult result = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.TRUNCATION_CONFIRMATION_REQUIRED, result.outcome(),
                "冻结量不可锁定，截断判定可用量须为 0 而非提交后锁定失败");
        assertEquals(0, result.truncations().get(0).availableQty());
    }
}
