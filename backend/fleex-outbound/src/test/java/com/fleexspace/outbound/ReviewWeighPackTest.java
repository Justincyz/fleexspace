package com.fleexspace.outbound;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.domain.OutboundParcel;
import com.fleexspace.outbound.repo.OutboundLineRepository;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.service.OutboundService;
import com.fleexspace.outbound.service.ReviewService;
import com.fleexspace.outbound.service.WaveService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 复核/称重/打包用例：TC-WP05-006（两路同口径）/ 007 ★（未复核拦截）/ 008（首扫登记 + 双通道）/
 * 009（称重口径）/ 010（拆包状态与包裹维度）。
 */
class ReviewWeighPackTest extends AbstractOutboundTest {

    @Autowired
    private OutboundService outboundService;
    @Autowired
    private WaveService waveService;
    @Autowired
    private ReviewService reviewService;
    @Autowired
    private OutboundOrderRepository orderRepository;
    @Autowired
    private OutboundLineRepository lineRepository;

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

    private OutboundOrder toPendingReview(Customer customer, WarehouseFixture fx, Product product, int qty) {
        OutboundOrder order = submittedOrder(customer, fx, product, qty);
        var wave = waveService.createManualWave(TENANT, List.of(order.getId()), OPERATOR);
        waveService.completePicking(TENANT, wave.getId(), OPERATOR);
        return order;
    }

    private OutboundService.ParcelSpec box(String weight) {
        return new OutboundService.ParcelSpec(new BigDecimal(weight), new BigDecimal("10"),
                new BigDecimal("8"), new BigDecimal("5"), null);
    }

    // ---------------------------------------------------------------- TC-WP05-006 两路同口径

    @Test
    void tc006_packageScanAndInspectionWriteSameReviewedMarker() {
        WarehouseFixture fx = newWarehouseFixture("W531");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU531-A", "BC531A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 10);
        newCoverage("USPS", "90000", "99999", "70");

        // 路径一：包裹复核（逐件扫）
        OutboundOrder byScan = toPendingReview(customer, fx, product, 2);
        reviewService.scanItem(TENANT, byScan.getId(), "BC531A", ReviewService.EntryChannel.SCAN, OPERATOR);
        assertFalse(orderRepository.findByTenantIdAndId(TENANT, byScan.getId()).orElseThrow().isReviewed());
        reviewService.scanItem(TENANT, byScan.getId(), "BC531A", ReviewService.EntryChannel.SCAN, OPERATOR);
        OutboundOrder scanDone = orderRepository.findByTenantIdAndId(TENANT, byScan.getId()).orElseThrow();
        assertTrue(scanDone.isReviewed());
        assertTrue(scanDone.getReviewChannel().startsWith("PACKAGE_SCAN"));

        // 路径二：复核/验货——写同一 reviewed 字段、同一 reviewedQty 语义
        OutboundOrder byInspect = toPendingReview(customer, fx, product, 2);
        reviewService.inspectOrder(TENANT, byInspect.getId(), OPERATOR);
        OutboundOrder inspectDone = orderRepository.findByTenantIdAndId(TENANT, byInspect.getId()).orElseThrow();
        assertTrue(inspectDone.isReviewed());
        assertEquals("INSPECTION", inspectDone.getReviewChannel());
        assertEquals(2, lineRepository.findByTenantIdAndOutboundOrderId(TENANT, byScan.getId())
                .get(0).getReviewedQty());
        assertEquals(2, lineRepository.findByTenantIdAndOutboundOrderId(TENANT, byInspect.getId())
                .get(0).getReviewedQty());
    }

    // ---------------------------------------------------------------- TC-WP05-007 ★ 未复核拦截

    @Test
    void tc007_unreviewedParcelCannotShipByEitherPath() {
        WarehouseFixture fx = newWarehouseFixture("W532");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU532-A", "BC532A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 6);
        newCoverage("USPS", "90000", "99999", "70");

        OutboundOrder order = toPendingReview(customer, fx, product, 2);
        outboundService.pack(TENANT, order.getId(), List.of(box("1")), OPERATOR);
        BizException ex = assertThrows(BizException.class,
                () -> outboundService.completeOutbound(TENANT, order.getId(), OPERATOR));
        assertEquals(ErrorCode.PARCEL_NOT_REVIEWED, ex.errorCode());

        OutboundOrder quick = submittedOrder(customer, fx, product, 1);
        BizException ex2 = assertThrows(BizException.class,
                () -> outboundService.quickOutbound(TENANT, quick.getId(), OPERATOR));
        assertEquals(ErrorCode.PARCEL_NOT_REVIEWED, ex2.errorCode());

        // 复核后两路放行
        reviewService.inspectOrder(TENANT, order.getId(), OPERATOR);
        outboundService.completeOutbound(TENANT, order.getId(), OPERATOR);
        assertEquals(OutboundOrder.OmsStatus.SHIPPED,
                orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow().getOmsStatus());
    }

    // ---------------------------------------------------------------- TC-WP05-008 首扫登记 + 双通道

    @Test
    void tc008_firstScanRegisters_scanAndManualChannelsBothWork() {
        WarehouseFixture fx = newWarehouseFixture("W533");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU533-A", "BC533A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 5);
        newCoverage("USPS", "90000", "99999", "70");

        OutboundOrder order = toPendingReview(customer, fx, product, 2);
        // 首次扫码（按条码）必须登记成功，不得报「商品不存在，请重试」
        reviewService.scanItem(TENANT, order.getId(), "BC533A", ReviewService.EntryChannel.SCAN, OPERATOR);
        assertEquals(1, lineRepository.findByTenantIdAndOutboundOrderId(TENANT, order.getId())
                .get(0).getReviewedQty());
        // 人工录入通道（按 SKU 键入）同解析、同计件
        reviewService.scanItem(TENANT, order.getId(), "SKU533-A", ReviewService.EntryChannel.MANUAL, OPERATOR);
        assertEquals(2, lineRepository.findByTenantIdAndOutboundOrderId(TENANT, order.getId())
                .get(0).getReviewedQty());
        assertTrue(orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow().isReviewed());
    }

    // ---------------------------------------------------------------- TC-WP05-009 称重

    @Test
    void tc009_weighingSetsBillingWeight_validatesRange_splitOrderCannotWeigh() {
        WarehouseFixture fx = newWarehouseFixture("W534");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU534-A", "BC534A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 5);
        newCoverage("USPS", "90000", "99999", "70");

        OutboundOrder order = submittedOrder(customer, fx, product, 1);
        // 提交时计费重 = 产品重 0.5；称重录入实重 1kg 后，称重值成为计费重
        OutboundOrder weighed = outboundService.weigh(TENANT, order.getId(), new BigDecimal("1"), OPERATOR);
        assertEquals(new BigDecimal("1.000"), weighed.getActualWeightKg());
        assertEquals(new BigDecimal("1.000"), weighed.getBillingWeightKg());

        // 范围 0.001–9999.999 之外报红
        assertThrows(BizException.class,
                () -> outboundService.weigh(TENANT, order.getId(), new BigDecimal("0"), OPERATOR));
        assertThrows(BizException.class,
                () -> outboundService.weigh(TENANT, order.getId(), new BigDecimal("10000"), OPERATOR));

        // 拆包完成后不可再称重
        var wave = waveService.createManualWave(TENANT, List.of(order.getId()), OPERATOR);
        waveService.completePicking(TENANT, wave.getId(), OPERATOR);
        outboundService.pack(TENANT, order.getId(), List.of(box("1")), OPERATOR);
        BizException ex = assertThrows(BizException.class,
                () -> outboundService.weigh(TENANT, order.getId(), new BigDecimal("2"), OPERATOR));
        assertEquals(ErrorCode.ILLEGAL_STATE_TRANSITION, ex.errorCode());
    }

    // ---------------------------------------------------------------- TC-WP05-010 拆包

    @Test
    void tc010_packingOnlyInReviewStates_boxesNeedDims_parcelsVisibleAndRemovable() {
        WarehouseFixture fx = newWarehouseFixture("W535");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU535-A", "BC535A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 5);
        newCoverage("USPS", "90000", "99999", "70");

        OutboundOrder order = submittedOrder(customer, fx, product, 2);
        // 待处理（未到待复核）不可拆
        BizException ex = assertThrows(BizException.class,
                () -> outboundService.pack(TENANT, order.getId(), List.of(box("1")), OPERATOR));
        assertEquals(ErrorCode.ILLEGAL_STATE_TRANSITION, ex.errorCode());

        var wave = waveService.createManualWave(TENANT, List.of(order.getId()), OPERATOR);
        waveService.completePicking(TENANT, wave.getId(), OPERATOR);
        // 每箱必填重量与长宽高：缺高报红
        BizException ex2 = assertThrows(BizException.class, () -> outboundService.pack(TENANT, order.getId(),
                List.of(new OutboundService.ParcelSpec(new BigDecimal("1"), new BigDecimal("10"),
                        new BigDecimal("8"), null, null)), OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex2.errorCode());

        // 拆 2 包：序号 1、2 记于同单，OMS 侧包裹维度可见
        outboundService.pack(TENANT, order.getId(), List.of(box("0.5"), box("0.5")), OPERATOR);
        OutboundService.OmsOrderView view = outboundService.getOmsView(TENANT, order.getId());
        assertEquals(2, view.parcels().size());
        assertEquals(1, view.parcels().get(0).getParcelNo());
        assertEquals(2, view.parcels().get(1).getParcelNo());

        // 子包裹可单独管理：移除 2 号包
        outboundService.removeParcel(TENANT, order.getId(), 2, OPERATOR);
        OutboundService.OmsOrderView after = outboundService.getOmsView(TENANT, order.getId());
        assertEquals(OutboundParcel.Status.REMOVED, after.parcels().get(1).getStatus());
        assertEquals(OutboundParcel.Status.PACKED, after.parcels().get(0).getStatus());
    }
}
