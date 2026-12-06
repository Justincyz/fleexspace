package com.fleexspace.outbound;

import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.repo.OutboundLineRepository;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.service.OutboundService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TC-WP05-001（批次 B §B3 / H §TC-H07）：超量下单必须显式提示截断并让客户确认，
 * 确认后按可用量成单。领星原行为是输入框静默截断（999→15）无提示——复刻禁止。
 */
class TruncationTest extends AbstractOutboundTest {

    @Autowired
    private OutboundService outboundService;
    @Autowired
    private OutboundOrderRepository orderRepository;
    @Autowired
    private OutboundLineRepository lineRepository;
    @Autowired
    private InventoryRepository inventoryRepository;

    @Test
    void tc001_overQuantityRequiresExplicitConfirmationThenOrdersAtAvailable() {
        WarehouseFixture fx = newWarehouseFixture("W511");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU511-A", "BC511A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 15);
        newCoverage("USPS", "90000", "99999", "70");

        OutboundOrder order = outboundService.createOrder(TENANT, new OutboundService.CreateOutboundCommand(
                customer.getId(), fx.warehouse().getId(), "USPS",
                OutboundOrder.ChannelType.WAREHOUSE_LABEL, "Tom", "US", "CA", "Los Angeles",
                "1 Main St", "90210", "USD", null,
                List.of(new OutboundService.LineSpec(product.getId(), 999))),
                customer.getAdminAccount(), OMS_OPERATOR);

        // 第一次提交：不成单、不锁定，返回截断确认要求（申请 999 / 可用 15 双值明示）
        OutboundService.SubmitResult first = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.TRUNCATION_CONFIRMATION_REQUIRED, first.outcome());
        assertEquals(1, first.truncations().size());
        assertEquals(999, first.truncations().get(0).requestedQty());
        assertEquals(15, first.truncations().get(0).availableQty());
        OutboundOrder pending = orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow();
        assertEquals(OutboundOrder.OmsStatus.PENDING_SUBMIT, pending.getOmsStatus());
        assertTrue(pending.getTruncationNotice().contains("999"));
        assertTrue(pending.getTruncationNotice().contains("15"));
        Inventory row = inventoryRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(
                        TENANT, customer.getId(), fx.warehouse().getId(), product.getId())
                .get(0);
        assertEquals(15, row.getQtyAvailable());
        assertEquals(0, row.getQtyLocked());

        // 未确认时重复提交仍回确认要求（不静默放行）
        OutboundService.SubmitResult again = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.TRUNCATION_CONFIRMATION_REQUIRED, again.outcome());

        // 客户确认后按可用量成单：成单量 15、锁定 15
        outboundService.confirmTruncation(TENANT, order.getId(), OMS_OPERATOR);
        OutboundService.SubmitResult done = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.SUBMITTED, done.outcome());
        assertEquals(15, lineRepository.findByTenantIdAndOutboundOrderId(TENANT, order.getId())
                .get(0).getConfirmedQty());
        Inventory locked = inventoryRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(
                        TENANT, customer.getId(), fx.warehouse().getId(), product.getId())
                .get(0);
        assertEquals(0, locked.getQtyAvailable());
        assertEquals(15, locked.getQtyLocked());
    }

    @Test
    void tc001_exactAvailableQuantityNeedsNoTruncation() {
        WarehouseFixture fx = newWarehouseFixture("W512");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU512-A", "BC512A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 14);
        newCoverage("USPS", "90000", "99999", "70");

        OutboundOrder order = outboundService.createOrder(TENANT, new OutboundService.CreateOutboundCommand(
                customer.getId(), fx.warehouse().getId(), "USPS",
                OutboundOrder.ChannelType.WAREHOUSE_LABEL, "Tom", "US", "CA", "Los Angeles",
                "1 Main St", "90210", "USD", null,
                List.of(new OutboundService.LineSpec(product.getId(), 14))),
                customer.getAdminAccount(), OMS_OPERATOR);
        OutboundService.SubmitResult result = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.SUBMITTED, result.outcome());
        assertEquals(null, orderRepository.findByTenantIdAndId(TENANT, order.getId())
                .orElseThrow().getTruncationNotice());
    }
}
