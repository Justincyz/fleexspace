package com.fleexspace.outbound;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.outbound.domain.OutboundException;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.domain.WaveOrder;
import com.fleexspace.outbound.domain.WavePickLine;
import com.fleexspace.outbound.domain.WaveRule;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.service.OutboundExceptionService;
import com.fleexspace.outbound.service.OutboundService;
import com.fleexspace.outbound.service.WaveService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 波次用例：TC-WP05-003（规则波次不足量口径）/ 004（同 SKU 合并 + 手动波次）/ 005（波次内异常流转）。
 */
class WaveTest extends AbstractOutboundTest {

    @Autowired
    private OutboundService outboundService;
    @Autowired
    private WaveService waveService;
    @Autowired
    private OutboundExceptionService exceptionService;
    @Autowired
    private OutboundOrderRepository orderRepository;
    @Autowired
    private InventoryRepository inventoryRepository;

    private OutboundOrder submittedOrder(Customer customer, WarehouseFixture fx, Product product, int qty) {
        OutboundOrder order = outboundService.createOrder(TENANT, new OutboundService.CreateOutboundCommand(
                customer.getId(), fx.warehouse().getId(), "USPS",
                OutboundOrder.ChannelType.WAREHOUSE_LABEL, "Tom", "US", "CA", "Los Angeles",
                "1 Main St", "90210", "USD", null,
                List.of(new OutboundService.LineSpec(product.getId(), qty))),
                customer.getAdminAccount(), OMS_OPERATOR);
        outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        return order;
    }

    // ---------------------------------------------------------------- TC-WP05-003

    @Test
    void tc003_ruleWaveBelowCapacityWithoutPartialFlagFailsWithTrueReason() {
        WarehouseFixture fx = newWarehouseFixture("W521");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU521-A", "BC521A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 30);
        newCoverage("USPS", "90000", "99999", "70");
        submittedOrder(customer, fx, product, 1);
        submittedOrder(customer, fx, product, 1);
        submittedOrder(customer, fx, product, 1);

        WaveRule strict = waveService.createRule(TENANT, "每波100", fx.warehouse().getId(), 100, false, OPERATOR);
        BizException ex = assertThrows(BizException.class,
                () -> waveService.generateRuleWave(TENANT, strict.getId(), OPERATOR));
        // 提示与真实原因一致：单量 3 < 上限 100 且未勾不足量成波——不得报「无符合规则的出库单」
        assertTrue(ex.getMessage().contains("3"));
        assertTrue(ex.getMessage().contains("100"));
        assertTrue(ex.getMessage().contains("不足量"));

        // 允许不足量成波的规则可正常成波（3 单）
        WaveRule lenient = waveService.createRule(TENANT, "每波100可不足量", fx.warehouse().getId(), 100, true, OPERATOR);
        WaveOrder wave = waveService.generateRuleWave(TENANT, lenient.getId(), OPERATOR);
        assertEquals(WaveOrder.Type.RULE, wave.getType());
        assertEquals("每波100可不足量", wave.getRuleName());
        assertEquals(3, orderRepository.findByTenantIdAndWaveId(TENANT, wave.getId()).size());
    }

    // ---------------------------------------------------------------- TC-WP05-004

    @Test
    void tc004_sameSkuOrdersMergeIntoOneSummaryPickLine_manualWaveHasNoRuleName() {
        WarehouseFixture fx = newWarehouseFixture("W522");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU522-A", "BC522A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 20);
        newCoverage("USPS", "90000", "99999", "70");
        OutboundOrder o1 = submittedOrder(customer, fx, product, 3);
        OutboundOrder o2 = submittedOrder(customer, fx, product, 4);

        WaveOrder wave = waveService.createManualWave(TENANT, List.of(o1.getId(), o2.getId()), OPERATOR);
        assertEquals(WaveOrder.Type.MANUAL, wave.getType());
        assertNull(wave.getRuleName());

        // 汇总拣货：同 SKU 同库位合并一行 7 件
        List<WavePickLine> summary = waveService.pickList(TENANT, wave.getId(), WavePickLine.ViewType.SUMMARY);
        assertEquals(1, summary.size());
        assertEquals(7, summary.get(0).getQty());
        assertEquals(product.getId(), summary.get(0).getProductId());
        assertEquals(fx.positiveLocation().getId(), summary.get(0).getLocationId());
        // 分拣拣货：逐单两行（3 / 4）
        List<WavePickLine> perOrder = waveService.pickList(TENANT, wave.getId(), WavePickLine.ViewType.PER_ORDER);
        assertEquals(2, perOrder.size());
        assertEquals(7, perOrder.stream().mapToInt(WavePickLine::getQty).sum());
    }

    // ---------------------------------------------------------------- TC-WP05-005

    @Test
    void tc005_markAbnormalLeavesWaveAndDissolves_removeRestores_confirmNeedsReasonAndIsOmsVisible() {
        WarehouseFixture fx = newWarehouseFixture("W523");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU523-A", "BC523A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 10);
        newCoverage("USPS", "90000", "99999", "70");
        OutboundOrder order = submittedOrder(customer, fx, product, 2);
        WaveOrder wave = waveService.createManualWave(TENANT, List.of(order.getId()), OPERATOR);

        // 标记异常 → 移出波次、波次归零自动消散、订单异常挂起（锁定保留）
        waveService.markAbnormalInWave(TENANT, order.getId(), OPERATOR);
        OutboundOrder held = orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow();
        assertEquals(OutboundOrder.WmsStatus.ABNORMAL_HOLD, held.getWmsStatus());
        assertNull(held.getWaveId());
        assertEquals(WaveOrder.Status.DISSOLVED, waveService.getWave(TENANT, wave.getId()).getStatus());
        Inventory row = inventoryRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(
                        TENANT, customer.getId(), fx.warehouse().getId(), product.getId()).get(0);
        assertEquals(2, row.getQtyLocked());

        // 移除异常 → 回待处理、可重建波次
        waveService.removeAbnormal(TENANT, order.getId(), OPERATOR);
        assertEquals(OutboundOrder.WmsStatus.PENDING,
                orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow().getWmsStatus());
        WaveOrder wave2 = waveService.createManualWave(TENANT, List.of(order.getId()), OPERATOR);
        waveService.markAbnormalInWave(TENANT, order.getId(), OPERATOR);

        // 确认异常：原因必填
        BizException ex = assertThrows(BizException.class,
                () -> exceptionService.confirmAbnormal(TENANT, order.getId(), " ", OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
        OutboundException exception = exceptionService.confirmAbnormal(
                TENANT, order.getId(), "外箱破损，待客户确认", OPERATOR);
        assertEquals(OutboundException.Type.ABNORMAL_CONFIRMED, exception.getType());
        assertEquals("外箱破损，待客户确认", exception.getReason());
        assertTrue(exception.isOmsVisible());
        assertEquals(OutboundOrder.OmsStatus.ABNORMAL,
                orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow().getOmsStatus());
        // OMS 异常队列可见（队列含类型与原因）
        List<OutboundException> queue = outboundService.omsExceptionQueue(TENANT, customer.getId());
        assertTrue(queue.stream().anyMatch(e -> e.getId().equals(exception.getId())));

        // 处置入口存在且可出清：释放锁定并取消 → 库存回基线、异常单关闭
        exceptionService.dispose(TENANT, exception.getId(),
                OutboundException.Disposition.RELEASE_AND_CANCEL, "客户同意取消", OPERATOR);
        Inventory after = inventoryRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(
                        TENANT, customer.getId(), fx.warehouse().getId(), product.getId()).get(0);
        assertEquals(10, after.getQtyAvailable());
        assertEquals(0, after.getQtyLocked());
        assertEquals(OutboundOrder.OmsStatus.CANCELLED,
                orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow().getOmsStatus());
        assertEquals(WaveOrder.Status.DISSOLVED, waveService.getWave(TENANT, wave2.getId()).getStatus());
    }
}
