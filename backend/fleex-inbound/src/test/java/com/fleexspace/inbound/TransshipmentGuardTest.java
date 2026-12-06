package com.fleexspace.inbound;

import com.fleexspace.common.error.BizException;
import com.fleexspace.inbound.service.BoxInventoryService;
import com.fleexspace.inbound.service.TransshipmentGuardService;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TC-WP04-017（批次 I 卡点 6 的服务层口径）：转运 FBA 附件前置校验 + 按箱出库选箱框引导。
 * 转运全链（建单/收货/出库状态机）属 WP-05，本类只验两个卡点的守卫行为，不留空框无路。
 */
class TransshipmentGuardTest extends AbstractInboundTest {

    @Autowired
    private TransshipmentGuardService guardService;
    @Autowired
    private BoxInventoryService boxInventoryService;
    @Autowired
    private InventoryService inventoryService;

    @Test
    void tc017_fbaDraftRequiresAttachmentUpFront() {
        BizException ex = assertThrows(BizException.class, () -> guardService.validateDraft(
                TransshipmentGuardService.DestinationType.FBA, 0));
        assertTrue(ex.getMessage().contains("附件"), "FBA 无附件须在建单前明确提示，实际: " + ex.getMessage());
        // 有附件 / 非 FBA 目的地均放行（不抛异常即通过）
        guardService.validateDraft(TransshipmentGuardService.DestinationType.FBA, 1);
        guardService.validateDraft(TransshipmentGuardService.DestinationType.OTHER, 0);
    }

    @Test
    void tc017_boxFrameSelectionFallsBackToLooseProductGuidance() {
        WarehouseFixture fx = newWarehouseFixture("W437");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU437-1");

        // 无任何库存：明确 NONE（页面据此提示无可用库存，而非空框无路）
        TransshipmentGuardService.BoxFrameSelection none = guardService.selectBoxFrame(
                TENANT, customer.getId(), fx.warehouse().getId(), product.getId());
        assertEquals(TransshipmentGuardService.BoxFrameKind.NONE, none.kind());

        // 只有散件库存：引导按产品出库，并给出散件所在库位
        inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                customer.getId(), fx.warehouse().getId(), product.getId(), fx.positiveLocation().getId(),
                LocalDate.now(), null, Inventory.Quality.POSITIVE, 5, "TEST", "TC017"), OPERATOR);
        TransshipmentGuardService.BoxFrameSelection loose = guardService.selectBoxFrame(
                TENANT, customer.getId(), fx.warehouse().getId(), product.getId());
        assertEquals(TransshipmentGuardService.BoxFrameKind.LOOSE_PRODUCT_GUIDANCE, loose.kind());
        assertTrue(loose.productLocationIds().contains(fx.positiveLocation().getId()));

        // 有箱库存：直接给箱框选项
        boxInventoryService.putawayBox(TENANT, new BoxInventoryService.PutawayBoxCommand(
                customer.getId(), fx.warehouse().getId(), product.getId(), fx.positiveLocation().getId(),
                "BOX437", 2, 10, "TC017"), OPERATOR);
        TransshipmentGuardService.BoxFrameSelection boxed = guardService.selectBoxFrame(
                TENANT, customer.getId(), fx.warehouse().getId(), product.getId());
        assertEquals(TransshipmentGuardService.BoxFrameKind.BOX_FRAME, boxed.kind());
        assertEquals(1, boxed.boxInventoryIds().size());
    }
}
