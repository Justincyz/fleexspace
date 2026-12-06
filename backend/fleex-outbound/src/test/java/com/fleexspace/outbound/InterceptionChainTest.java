package com.fleexspace.outbound;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.domain.InventoryLock;
import com.fleexspace.inventory.repo.InventoryLockRepository;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.outbound.domain.InterceptionRequest;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.domain.OutboundParcel;
import com.fleexspace.outbound.domain.WaveOrder;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.repo.OutboundParcelRepository;
import com.fleexspace.outbound.service.InterceptionService;
import com.fleexspace.outbound.service.OutboundService;
import com.fleexspace.outbound.service.ReviewService;
import com.fleexspace.outbound.service.WaveService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 截单全流程（规格 §5.3 / §10.1 / §10.2 #2 #3；用例 TC-WP06-006/007/008/009）：
 * 各阶段截单必须事务性闭环——锁定释放、货回库位、单据终态；
 * 截单处理中的订单被波次/复核/出库四路硬排除，禁止重蹈领星坏死与错发缺陷。
 */
class InterceptionChainTest extends AbstractOutboundTest {

    @Autowired
    private OutboundService outboundService;
    @Autowired
    private WaveService waveService;
    @Autowired
    private ReviewService reviewService;
    @Autowired
    private InterceptionService interceptionService;
    @Autowired
    private OutboundOrderRepository orderRepository;
    @Autowired
    private OutboundParcelRepository parcelRepository;
    @Autowired
    private InventoryRepository inventoryRepository;
    @Autowired
    private InventoryLockRepository lockRepository;
    @Autowired
    private FeeDocumentRepository feeDocumentRepository;

    private OutboundOrder submittedOrder(Customer customer, WarehouseFixture fx, Product product, int qty) {
        OutboundOrder order = outboundService.createOrder(TENANT, new OutboundService.CreateOutboundCommand(
                customer.getId(), fx.warehouse().getId(), "USPS",
                OutboundOrder.ChannelType.WAREHOUSE_LABEL, "Tom", "US", "CA", "Los Angeles",
                "1 Main St", "90210", "USD", null,
                List.of(new OutboundService.LineSpec(product.getId(), qty))),
                customer.getAdminAccount(), OMS_OPERATOR);
        OutboundService.SubmitResult result = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.SUBMITTED, result.outcome());
        return order;
    }

    private Inventory positiveRow(Customer customer, WarehouseFixture fx, Product product) {
        return inventoryRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(
                        TENANT, customer.getId(), fx.warehouse().getId(), product.getId())
                .stream().filter(r -> r.getQuality() == Inventory.Quality.POSITIVE).findFirst().orElseThrow();
    }

    private OutboundOrder reload(Long orderId) {
        return orderRepository.findByTenantIdAndId(TENANT, orderId).orElseThrow();
    }

    private void assertNoFeeDoc(Long orderId) {
        assertTrue(feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.OUTBOUND, orderId).isEmpty(), "截单取消不得产生费用单");
    }

    // ---------------------------------------------------------------- TC-WP06-006 波次前截单

    @Test
    void tc006_preWaveInterception_directCancel_releasesLock_noFeeDoc() {
        WarehouseFixture fx = newWarehouseFixture("W601");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU601-A", "BC601A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 5);
        newCoverage("USPS", "90000", "99999", "70");
        OutboundOrder order = submittedOrder(customer, fx, product, 2);
        assertEquals(2, positiveRow(customer, fx, product).getQtyLocked());

        InterceptionRequest request = interceptionService.requestInterception(
                TENANT, order.getId(), "客户改址取消", OMS_OPERATOR);
        assertEquals(InterceptionRequest.Stage.PRE_WAVE, request.getStage());
        assertEquals(InterceptionRequest.Status.REQUESTED, request.getStatus());
        // 落 WMS 截单处理队列（可见、可处置）
        List<InterceptionRequest> queue = interceptionService.wmsInterceptionQueue(
                TENANT, fx.warehouse().getId());
        assertEquals(1, queue.size());
        assertEquals(request.getId(), queue.get(0).getId());
        assertEquals(OutboundOrder.InterceptionStatus.REQUESTED,
                reload(order.getId()).getInterceptionStatus());

        InterceptionRequest done = interceptionService.confirmInterception(
                TENANT, request.getId(), OPERATOR);
        assertEquals(InterceptionRequest.Status.COMPLETED, done.getStatus());
        assertEquals(InterceptionRequest.CompletionMode.DIRECT_CANCEL, done.getCompletionMode());
        assertNull(done.getReturnToStockDocNo());
        // 订单已取消、锁定全释放、无费用单、队列出清
        OutboundOrder cancelled = reload(order.getId());
        assertEquals(OutboundOrder.OmsStatus.CANCELLED, cancelled.getOmsStatus());
        assertEquals(OutboundOrder.InterceptionStatus.NONE, cancelled.getInterceptionStatus());
        Inventory row = positiveRow(customer, fx, product);
        assertEquals(5, row.getQtyAvailable());
        assertEquals(0, row.getQtyLocked());
        assertTrue(lockRepository.findByTenantIdAndDocNoAndStatus(
                TENANT, cancelled.getDocNo(), InventoryLock.Status.ACTIVE).isEmpty());
        assertNoFeeDoc(order.getId());
        assertTrue(interceptionService.wmsInterceptionQueue(TENANT, fx.warehouse().getId()).isEmpty());
    }

    // ---------------------------------------------------------------- TC-WP06-007 已波次/已拣货截单回库上架

    @Test
    void tc007_interceptionInWave_returnToStock_closesLoop() {
        WarehouseFixture fx = newWarehouseFixture("W602");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU602-A", "BC602A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 5);
        newCoverage("USPS", "90000", "99999", "70");
        OutboundOrder order = submittedOrder(customer, fx, product, 2);
        WaveOrder wave = waveService.createManualWave(TENANT, List.of(order.getId()), OPERATOR);
        assertEquals(OutboundOrder.WmsStatus.PICKING, reload(order.getId()).getWmsStatus());

        InterceptionRequest request = interceptionService.requestInterception(
                TENANT, order.getId(), null, OMS_OPERATOR);
        assertEquals(InterceptionRequest.Stage.IN_WAVE, request.getStage());

        InterceptionRequest done = interceptionService.confirmInterception(
                TENANT, request.getId(), OPERATOR);
        assertEquals(InterceptionRequest.Status.COMPLETED, done.getStatus());
        assertEquals(InterceptionRequest.CompletionMode.RETURN_TO_STOCK, done.getCompletionMode());
        // 回库上架单：凭截单单精确关联（不跳错单号）、明细完整（明细不为空）
        assertNotNull(done.getReturnToStockDocNo());
        InterceptionService.ReturnToStockView rts = interceptionService.returnToStockOf(TENANT, request.getId());
        assertEquals(done.getReturnToStockDocNo(), rts.order().getDocNo());
        assertEquals(request.getDocNo(), rts.order().getInterceptionDocNo());
        assertEquals(1, rts.lines().size());
        assertEquals(product.getId(), rts.lines().get(0).getProductId());
        assertEquals(2, rts.lines().get(0).getQty());
        assertEquals(fx.positiveLocation().getId(), rts.lines().get(0).getLocationId());
        // 货回库位：可用恢复、锁定清零；订单取消、摘出波次、空波消散
        Inventory row = positiveRow(customer, fx, product);
        assertEquals(5, row.getQtyAvailable());
        assertEquals(0, row.getQtyLocked());
        assertTrue(lockRepository.findByTenantIdAndDocNoAndStatus(
                TENANT, order.getDocNo(), InventoryLock.Status.ACTIVE).isEmpty());
        assertEquals(1, lockRepository.findByTenantIdAndDocNoAndStatus(
                TENANT, order.getDocNo(), InventoryLock.Status.RELEASED).size());
        OutboundOrder cancelled = reload(order.getId());
        assertEquals(OutboundOrder.OmsStatus.CANCELLED, cancelled.getOmsStatus());
        assertNull(cancelled.getWaveId());
        assertEquals(WaveOrder.Status.DISSOLVED, waveService.getWave(TENANT, wave.getId()).getStatus());
        assertNoFeeDoc(order.getId());
    }

    @Test
    void tc007_interceptionAfterPicking_returnToStock_closesLoop() {
        WarehouseFixture fx = newWarehouseFixture("W603");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU603-A", "BC603A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 3);
        newCoverage("USPS", "90000", "99999", "70");
        OutboundOrder order = submittedOrder(customer, fx, product, 1);
        WaveOrder wave = waveService.createManualWave(TENANT, List.of(order.getId()), OPERATOR);
        waveService.completePicking(TENANT, wave.getId(), OPERATOR);
        assertEquals(OutboundOrder.WmsStatus.PENDING_REVIEW, reload(order.getId()).getWmsStatus());

        InterceptionRequest request = interceptionService.requestInterception(
                TENANT, order.getId(), "拦截已拣货单", OMS_OPERATOR);
        assertEquals(InterceptionRequest.Stage.PICKED, request.getStage());
        InterceptionRequest done = interceptionService.confirmInterception(
                TENANT, request.getId(), OPERATOR);
        assertEquals(InterceptionRequest.CompletionMode.RETURN_TO_STOCK, done.getCompletionMode());
        InterceptionService.ReturnToStockView rts = interceptionService.returnToStockOf(TENANT, request.getId());
        assertEquals(1, rts.lines().size());
        assertEquals(1, rts.lines().get(0).getQty());
        assertEquals(fx.positiveLocation().getId(), rts.lines().get(0).getLocationId());
        Inventory row = positiveRow(customer, fx, product);
        assertEquals(3, row.getQtyAvailable());
        assertEquals(0, row.getQtyLocked());
        assertEquals(OutboundOrder.OmsStatus.CANCELLED, reload(order.getId()).getOmsStatus());
    }

    @Test
    void tc007_interceptionAfterPacking_parcelsReturnedAndStockRestored() {
        WarehouseFixture fx = newWarehouseFixture("W604");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU604-A", "BC604A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 2);
        newCoverage("USPS", "90000", "99999", "70");
        OutboundOrder order = submittedOrder(customer, fx, product, 1);
        WaveOrder wave = waveService.createManualWave(TENANT, List.of(order.getId()), OPERATOR);
        waveService.completePicking(TENANT, wave.getId(), OPERATOR);
        reviewService.inspectOrder(TENANT, order.getId(), OPERATOR);
        outboundService.pack(TENANT, order.getId(), List.of(new OutboundService.ParcelSpec(
                new BigDecimal("0.5"), new BigDecimal("10"), new BigDecimal("8"),
                new BigDecimal("5"), "TRK604")), OPERATOR);
        assertEquals(OutboundOrder.WmsStatus.PENDING_OUTBOUND, reload(order.getId()).getWmsStatus());

        InterceptionRequest request = interceptionService.requestInterception(
                TENANT, order.getId(), null, OMS_OPERATOR);
        assertEquals(InterceptionRequest.Stage.PACKED, request.getStage());
        interceptionService.confirmInterception(TENANT, request.getId(), OPERATOR);
        // 包裹拆包回架（置移除）、库存恢复、订单取消
        List<OutboundParcel> parcels = parcelRepository
                .findByTenantIdAndOutboundOrderIdOrderByParcelNo(TENANT, order.getId());
        assertEquals(1, parcels.size());
        assertEquals(OutboundParcel.Status.REMOVED, parcels.get(0).getStatus());
        Inventory row = positiveRow(customer, fx, product);
        assertEquals(2, row.getQtyAvailable());
        assertEquals(0, row.getQtyLocked());
        assertEquals(OutboundOrder.OmsStatus.CANCELLED, reload(order.getId()).getOmsStatus());
    }

    // ---------------------------------------------------------------- TC-WP06-008 截单中硬排除

    @Test
    void tc008_interceptingOrder_hardExcludedFromWaveReviewAndShip() {
        WarehouseFixture fx = newWarehouseFixture("W605");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU605-A", "BC605A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 10);
        newCoverage("USPS", "90000", "99999", "70");
        OutboundOrder intercepted = submittedOrder(customer, fx, product, 1);
        OutboundOrder normal = submittedOrder(customer, fx, product, 1);
        interceptionService.requestInterception(TENANT, intercepted.getId(), null, OMS_OPERATOR);

        // 规则波次扫描：只扫入正常单，截单中订单被硬排除（非软警告）
        var rule = waveService.createRule(TENANT, "W605规则", fx.warehouse().getId(), 100, true, OPERATOR);
        WaveOrder wave = waveService.generateRuleWave(TENANT, rule.getId(), OPERATOR);
        List<OutboundOrder> inWave = orderRepositoryProbe(wave.getId());
        assertEquals(1, inWave.size());
        assertEquals(normal.getId(), inWave.get(0).getId());
        assertEquals(OutboundOrder.WmsStatus.PENDING, reload(intercepted.getId()).getWmsStatus());
        // 手工入波同样硬拦
        BizException manualEx = assertThrows(BizException.class,
                () -> waveService.createManualWave(TENANT, List.of(intercepted.getId()), OPERATOR));
        assertTrue(manualEx.getMessage().contains("截单"));
        // 复核硬拦
        BizException reviewEx = assertThrows(BizException.class,
                () -> reviewService.inspectOrder(TENANT, intercepted.getId(), OPERATOR));
        assertTrue(reviewEx.getMessage().contains("截单"));
        // 出库硬拦（快捷出库同路）
        BizException shipEx = assertThrows(BizException.class,
                () -> outboundService.quickOutbound(TENANT, intercepted.getId(), OPERATOR));
        assertTrue(shipEx.getMessage().contains("截单"));

        // 拒绝截单后状态位清零 → 规则波次可正常扫入（继续出库路径恢复）
        InterceptionRequest request = interceptionService.requestsOfOrder(TENANT, intercepted.getId()).get(0);
        interceptionService.rejectInterception(TENANT, request.getId(), "仓库已排产，不予截单", OPERATOR);
        assertEquals(OutboundOrder.InterceptionStatus.NONE, reload(intercepted.getId()).getInterceptionStatus());
        WaveOrder wave2 = waveService.generateRuleWave(TENANT, rule.getId(), OPERATOR);
        assertEquals(OutboundOrder.WmsStatus.PICKING, reload(intercepted.getId()).getWmsStatus());
        assertNotNull(wave2);
    }

    private List<OutboundOrder> orderRepositoryProbe(Long waveId) {
        return orderRepository.findByTenantIdAndWaveId(TENANT, waveId);
    }

    @Test
    void rejectInterception_requiresReason_orderFlowUntouched() {
        WarehouseFixture fx = newWarehouseFixture("W606");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU606-A", "BC606A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 2);
        newCoverage("USPS", "90000", "99999", "70");
        OutboundOrder order = submittedOrder(customer, fx, product, 1);
        WaveOrder wave = waveService.createManualWave(TENANT, List.of(order.getId()), OPERATOR);
        InterceptionRequest request = interceptionService.requestInterception(
                TENANT, order.getId(), null, OMS_OPERATOR);

        BizException ex = assertThrows(BizException.class,
                () -> interceptionService.rejectInterception(TENANT, request.getId(), " ", OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
        InterceptionRequest rejected = interceptionService.rejectInterception(
                TENANT, request.getId(), "已进入拣货排程", OPERATOR);
        assertEquals(InterceptionRequest.Status.REJECTED, rejected.getStatus());
        assertEquals("已进入拣货排程", rejected.getRejectReason());
        // 订单分毫不动：仍在波次内、仍拣货中、锁定保留
        OutboundOrder after = reload(order.getId());
        assertEquals(OutboundOrder.WmsStatus.PICKING, after.getWmsStatus());
        assertEquals(wave.getId(), after.getWaveId());
        assertEquals(1, positiveRow(customer, fx, product).getQtyLocked());
        // 拣货可继续完成（拒绝后继续出库）
        waveService.completePicking(TENANT, wave.getId(), OPERATOR);
        assertEquals(OutboundOrder.WmsStatus.PENDING_REVIEW, reload(order.getId()).getWmsStatus());
    }

    // ---------------------------------------------------------------- TC-WP06-009 取消矩阵 + 已出库拒绝

    @Test
    void tc009_cancelMatrix_draftDirect_submittedOnlyViaInterception() {
        WarehouseFixture fx = newWarehouseFixture("W607");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU607-A", "BC607A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 5);
        newCoverage("USPS", "90000", "99999", "70");

        // 草稿（待提交）：OMS 直接取消，未同步 WMS
        OutboundOrder draft = outboundService.createOrder(TENANT, new OutboundService.CreateOutboundCommand(
                customer.getId(), fx.warehouse().getId(), "USPS",
                OutboundOrder.ChannelType.WAREHOUSE_LABEL, "Tom", "US", "CA", "Los Angeles",
                "1 Main St", "90210", "USD", null,
                List.of(new OutboundService.LineSpec(product.getId(), 1))),
                customer.getAdminAccount(), OMS_OPERATOR);
        outboundService.cancelDraft(TENANT, draft.getId(), OMS_OPERATOR);
        assertEquals(OutboundOrder.OmsStatus.CANCELLED, reload(draft.getId()).getOmsStatus());
        // 未提交单发起截单被指引直接取消（入口口径）
        OutboundOrder draft2 = outboundService.createOrder(TENANT, new OutboundService.CreateOutboundCommand(
                customer.getId(), fx.warehouse().getId(), "USPS",
                OutboundOrder.ChannelType.WAREHOUSE_LABEL, "Tom", "US", "CA", "Los Angeles",
                "1 Main St", "90210", "USD", null,
                List.of(new OutboundService.LineSpec(product.getId(), 1))),
                customer.getAdminAccount(), OMS_OPERATOR);
        BizException guide = assertThrows(BizException.class,
                () -> interceptionService.requestInterception(TENANT, draft2.getId(), null, OMS_OPERATOR));
        assertTrue(guide.getMessage().contains("直接取消"));

        // 已提交单：无直接取消，只能截单
        OutboundOrder submitted = submittedOrder(customer, fx, product, 1);
        BizException ex = assertThrows(BizException.class,
                () -> outboundService.cancelDraft(TENANT, submitted.getId(), OMS_OPERATOR));
        assertTrue(ex.getMessage().contains("截单"));
    }

    @Test
    void shippedOrder_interceptionRejectedWithExplicitReason() {
        WarehouseFixture fx = newWarehouseFixture("W608");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU608-A", "BC608A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 2);
        newCoverage("USPS", "90000", "99999", "70");
        OutboundOrder order = submittedOrder(customer, fx, product, 1);
        reviewService.inspectOrder(TENANT, order.getId(), OPERATOR);
        outboundService.quickOutbound(TENANT, order.getId(), OPERATOR);
        assertEquals(OutboundOrder.OmsStatus.SHIPPED, reload(order.getId()).getOmsStatus());

        BizException ex = assertThrows(BizException.class,
                () -> interceptionService.requestInterception(TENANT, order.getId(), null, OMS_OPERATOR));
        assertEquals(ErrorCode.ILLEGAL_STATE_TRANSITION, ex.errorCode());
        assertTrue(ex.getMessage().contains("已出库"));
        assertTrue(interceptionService.requestsOfOrder(TENANT, order.getId()).isEmpty());
    }

    @Test
    void duplicateInterceptionRequest_rejectedWhileOpen() {
        WarehouseFixture fx = newWarehouseFixture("W609");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU609-A", "BC609A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 2);
        newCoverage("USPS", "90000", "99999", "70");
        OutboundOrder order = submittedOrder(customer, fx, product, 1);
        interceptionService.requestInterception(TENANT, order.getId(), null, OMS_OPERATOR);
        BizException ex = assertThrows(BizException.class,
                () -> interceptionService.requestInterception(TENANT, order.getId(), null, OMS_OPERATOR));
        assertTrue(ex.getMessage().contains("重复"));
        assertEquals(1, interceptionService.wmsInterceptionQueue(TENANT, fx.warehouse().getId()).size());
    }

    // ---------------------------------------------------------------- QA 第12轮 S3-1 补强：completePicking 截单不推进守卫

    /**
     * 第五路防御守卫的时点对齐断言：截单是在订单入波之后才打开的，
     * 此后调用 completePicking 不得推进截单单（仍停 PICKING），同波正常单照常转待复核；
     * 截单单的波次归属与锁定不得被该调用触动。
     */
    @Test
    void completePicking_doesNotAdvanceInterceptingOrder_normalOrderInSameWaveAdvances() {
        WarehouseFixture fx = newWarehouseFixture("W610");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU610-A", "BC610A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 10);
        newCoverage("USPS", "90000", "99999", "70");
        OutboundOrder intercepted = submittedOrder(customer, fx, product, 1);
        OutboundOrder normal = submittedOrder(customer, fx, product, 1);
        WaveOrder wave = waveService.createManualWave(
                TENANT, List.of(intercepted.getId(), normal.getId()), OPERATOR);
        assertEquals(OutboundOrder.WmsStatus.PICKING, reload(intercepted.getId()).getWmsStatus());
        assertEquals(OutboundOrder.WmsStatus.PICKING, reload(normal.getId()).getWmsStatus());

        // 截单在入波之后打开（状态位非 NONE）
        InterceptionRequest request = interceptionService.requestInterception(
                TENANT, intercepted.getId(), null, OMS_OPERATOR);
        assertEquals(InterceptionRequest.Stage.IN_WAVE, request.getStage());
        assertEquals(OutboundOrder.InterceptionStatus.REQUESTED,
                reload(intercepted.getId()).getInterceptionStatus());
        // 调用前快照：截单单的 ACTIVE 锁定（数量与总件数）与库存锁定总量
        List<InventoryLock> locksBefore = lockRepository.findByTenantIdAndDocNoAndStatus(
                TENANT, intercepted.getDocNo(), InventoryLock.Status.ACTIVE);
        assertEquals(1, locksBefore.size());
        assertEquals(1, locksBefore.get(0).getQty());
        assertEquals(2, positiveRow(customer, fx, product).getQtyLocked());

        waveService.completePicking(TENANT, wave.getId(), OPERATOR);

        // 截单单不被推进：仍 PICKING、仍属原波次、截单状态位不变
        OutboundOrder afterIntercepted = reload(intercepted.getId());
        assertEquals(OutboundOrder.WmsStatus.PICKING, afterIntercepted.getWmsStatus());
        assertEquals(wave.getId(), afterIntercepted.getWaveId());
        assertEquals(OutboundOrder.InterceptionStatus.REQUESTED,
                afterIntercepted.getInterceptionStatus());
        // 锁定未被触动：ACTIVE 锁定行与数量逐项不变、库存锁定总量不变
        List<InventoryLock> locksAfter = lockRepository.findByTenantIdAndDocNoAndStatus(
                TENANT, intercepted.getDocNo(), InventoryLock.Status.ACTIVE);
        assertEquals(locksBefore.size(), locksAfter.size());
        assertEquals(locksBefore.get(0).getId(), locksAfter.get(0).getId());
        assertEquals(locksBefore.get(0).getQty(), locksAfter.get(0).getQty());
        assertEquals(2, positiveRow(customer, fx, product).getQtyLocked());
        // 同波正常单照常推进、波次本身完成拣货
        assertEquals(OutboundOrder.WmsStatus.PENDING_REVIEW, reload(normal.getId()).getWmsStatus());
        assertEquals(WaveOrder.Status.PICKING_DONE,
                waveService.getWave(TENANT, wave.getId()).getStatus());
    }

    // ---------------------------------------------------------------- QA 第12轮备注：截单队列 FIFO 顺序

    @Test
    void wmsInterceptionQueue_returnsRequestsInFifoOrder() {
        WarehouseFixture fx = newWarehouseFixture("W611");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU611-A", "BC611A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 10);
        newCoverage("USPS", "90000", "99999", "70");
        OutboundOrder first = submittedOrder(customer, fx, product, 1);
        OutboundOrder second = submittedOrder(customer, fx, product, 1);
        OutboundOrder third = submittedOrder(customer, fx, product, 1);
        InterceptionRequest r1 = interceptionService.requestInterception(
                TENANT, first.getId(), null, OMS_OPERATOR);
        InterceptionRequest r2 = interceptionService.requestInterception(
                TENANT, second.getId(), null, OMS_OPERATOR);
        InterceptionRequest r3 = interceptionService.requestInterception(
                TENANT, third.getId(), null, OMS_OPERATOR);

        List<InterceptionRequest> queue = interceptionService.wmsInterceptionQueue(
                TENANT, fx.warehouse().getId());
        assertEquals(3, queue.size());
        assertEquals(List.of(r1.getId(), r2.getId(), r3.getId()),
                queue.stream().map(InterceptionRequest::getId).toList());
    }
}
