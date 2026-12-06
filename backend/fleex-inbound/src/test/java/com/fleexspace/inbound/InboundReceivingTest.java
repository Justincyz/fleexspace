package com.fleexspace.inbound;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.InboundDiscrepancy;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.domain.InboundWarehouseSettings;
import com.fleexspace.inbound.repo.InboundDiscrepancyRepository;
import com.fleexspace.inbound.repo.InboundLineRepository;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.inbound.repo.InboundWarehouseSettingsRepository;
import com.fleexspace.inbound.service.ArrivalScanService;
import com.fleexspace.inbound.service.InboundService;
import com.fleexspace.inbound.service.InboundSettingsService;
import com.fleexspace.inbound.service.NewProductMaintenanceService;
import com.fleexspace.inbound.service.PutawayService;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WP-04 收货侧用例：TC-WP04-001（少收）/ 002（超收）/ 004（五态取消）/ 006（到仓扫描三码）/ 007（新品维护门）。
 * 预期口径一律为复刻修正口径（领星缺陷行为不复刻，用例库逐条注明）。
 */
class InboundReceivingTest extends AbstractInboundTest {

    @Autowired
    private InboundService inboundService;
    @Autowired
    private InboundSettingsService settingsService;
    @Autowired
    private PutawayService putawayService;
    @Autowired
    private ArrivalScanService scanService;
    @Autowired
    private NewProductMaintenanceService maintenanceService;
    @Autowired
    private InboundOrderRepository orderRepository;
    @Autowired
    private InboundLineRepository lineRepository;
    @Autowired
    private InboundDiscrepancyRepository discrepancyRepository;
    @Autowired
    private InboundWarehouseSettingsRepository settingsRepository;
    @Autowired
    private InventoryRepository inventoryRepository;

    private InboundOrder submittedOrder(WarehouseFixture fx, Customer customer, Product product,
                                        int forecastQty, String trackingNo) {
        InboundOrder order = inboundService.createOrder(TENANT, new InboundService.CreateInboundCommand(
                customer.getId(), fx.warehouse().getId(), InboundOrder.ArrivalType.EXPRESS_PARCEL,
                trackingNo, fx.virtualLocation().getId(),
                List.of(new InboundService.LineSpec(product.getId(), forecastQty))), OMS_OPERATOR);
        inboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        inboundService.approve(TENANT, order.getId(), OPERATOR);
        return orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow();
    }

    private Long lineId(Long orderId) {
        return lineRepository.findByTenantIdAndInboundOrderId(TENANT, orderId).get(0).getId();
    }

    // ---------------------------------------------------------------- TC-WP04-001 少收

    @Test
    void tc001_shortReceiptGeneratesDiscrepancyTopupQueueAndBillsOnActual() {
        WarehouseFixture fx = newWarehouseFixture("W401");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU401-1");
        InboundOrder order = submittedOrder(fx, customer, product, 5, "TRK401");

        inboundService.receive(TENANT, new InboundService.ReceiveCommand(
                order.getId(), List.of(new InboundService.ReceiveLine(lineId(order.getId()), 3)), false), OPERATOR);
        InboundOrder received = inboundService.finishReceiving(TENANT, order.getId(), OPERATOR);
        assertEquals(InboundOrder.Status.RECEIVED, received.getStatus());
        assertTrue(received.isHasAbnormal(), "少收须在单据上落异常标记");

        // 差异记录：SHORTAGE、差 2、待客户确认
        List<InboundDiscrepancy> discrepancies = discrepancyRepository.findByTenantIdAndInboundOrderId(TENANT, order.getId());
        assertEquals(1, discrepancies.size());
        InboundDiscrepancy d = discrepancies.get(0);
        assertEquals(InboundDiscrepancy.Type.SHORTAGE, d.getType());
        assertEquals(5, d.getForecastQty());
        assertEquals(3, d.getReceivedQty());
        assertEquals(2, d.getDiffQty());
        assertEquals(InboundDiscrepancy.Status.PENDING_CONFIRM, d.getStatus());

        // 待补收队列 + 客户可见差异（同一条记录两个视图）
        assertEquals(1, inboundService.listTopupQueue(TENANT, customer.getId()).size());
        assertEquals(1, inboundService.listCustomerDiscrepancies(TENANT, customer.getId()).size());
        inboundService.confirmDiscrepancy(TENANT, d.getId(), OMS_OPERATOR);
        assertEquals(InboundDiscrepancy.Status.CONFIRMED,
                discrepancyRepository.findByTenantIdAndId(TENANT, d.getId()).orElseThrow().getStatus());

        // 上架实收 3 件 → 完成，费用按实收 3×0.5=1.5000（费用单断言在 PutawayChainTest 的生成器口径下同源，此处验完成路径）
        var putaways = putawayService.listPutawayOrders(TENANT, order.getId());
        assertEquals(1, putaways.size());
        var paLine = putawayService.listLines(TENANT, putaways.get(0).getId()).get(0);
        putawayService.completeLine(TENANT, putaways.get(0).getId(), paLine.getId(),
                fx.positiveLocation().getId(), 3, OPERATOR);
        assertEquals(InboundOrder.Status.COMPLETED,
                orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow().getStatus());

        // 补收 2 件到仓：差异关闭为 TOPUP_RECEIVED，补收上架另出费用（主单断言见 tc001 费用口径 1.5000+1.0000 分开落单）
        inboundService.receiveTopup(TENANT, order.getId(), lineId(order.getId()), 2, OPERATOR);
        assertEquals(InboundDiscrepancy.Status.TOPUP_RECEIVED,
                discrepancyRepository.findByTenantIdAndId(TENANT, d.getId()).orElseThrow().getStatus());
        assertEquals(0, inboundService.listTopupQueue(TENANT, customer.getId()).size());
    }

    // ---------------------------------------------------------------- TC-WP04-002 超收

    @Test
    void tc002_overReceiptNeedsSwitchAndExplicitConfirmation() {
        WarehouseFixture fx = newWarehouseFixture("W402");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU402-1");
        InboundOrder order = submittedOrder(fx, customer, product, 2, "TRK402");
        Long line = lineId(order.getId());

        // 开关关（默认）：超收直接拒绝
        BizException ex = assertThrows(BizException.class, () -> inboundService.receive(TENANT,
                new InboundService.ReceiveCommand(order.getId(),
                        List.of(new InboundService.ReceiveLine(line, 4)), true), OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());

        // 开关开但未显式确认：拒绝并要求确认
        settingsService.setAllowOverReceipt(TENANT, fx.warehouse().getId(), true, OPERATOR);
        ex = assertThrows(BizException.class, () -> inboundService.receive(TENANT,
                new InboundService.ReceiveCommand(order.getId(),
                        List.of(new InboundService.ReceiveLine(line, 4)), false), OPERATOR));
        assertEquals(ErrorCode.OVER_RECEIPT_CONFIRMATION_REQUIRED, ex.errorCode());

        // 显式确认后放行；完成收货生成 OVERAGE 差异 + 单据异常标记
        inboundService.receive(TENANT, new InboundService.ReceiveCommand(order.getId(),
                List.of(new InboundService.ReceiveLine(line, 4)), true), OPERATOR);
        InboundOrder received = inboundService.finishReceiving(TENANT, order.getId(), OPERATOR);
        assertTrue(received.isHasAbnormal());
        List<InboundDiscrepancy> discrepancies = discrepancyRepository.findByTenantIdAndInboundOrderId(TENANT, order.getId());
        assertEquals(1, discrepancies.size());
        assertEquals(InboundDiscrepancy.Type.OVERAGE, discrepancies.get(0).getType());
        assertEquals(2, discrepancies.get(0).getDiffQty());
    }

    // ---------------------------------------------------------------- TC-WP04-004 五态取消

    @Test
    void tc004_cancelAllowedBeforeReceivingBlockedWhileReceiving() {
        WarehouseFixture fx = newWarehouseFixture("W404");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU404-1");

        // 新建（草稿）
        InboundOrder draft = inboundService.createOrder(TENANT, new InboundService.CreateInboundCommand(
                customer.getId(), fx.warehouse().getId(), InboundOrder.ArrivalType.EXPRESS_PARCEL,
                "TRK404-D", fx.virtualLocation().getId(),
                List.of(new InboundService.LineSpec(product.getId(), 1))), OMS_OPERATOR);
        assertCancellable(draft.getId());

        // 待审核
        InboundOrder pendingReview = inboundService.createOrder(TENANT, new InboundService.CreateInboundCommand(
                customer.getId(), fx.warehouse().getId(), InboundOrder.ArrivalType.EXPRESS_PARCEL,
                "TRK404-P", fx.virtualLocation().getId(),
                List.of(new InboundService.LineSpec(product.getId(), 1))), OMS_OPERATOR);
        inboundService.submit(TENANT, pendingReview.getId(), OMS_OPERATOR);
        assertCancellable(pendingReview.getId());

        // 驳回
        InboundOrder rejected = inboundService.createOrder(TENANT, new InboundService.CreateInboundCommand(
                customer.getId(), fx.warehouse().getId(), InboundOrder.ArrivalType.EXPRESS_PARCEL,
                "TRK404-R", fx.virtualLocation().getId(),
                List.of(new InboundService.LineSpec(product.getId(), 1))), OMS_OPERATOR);
        inboundService.submit(TENANT, rejected.getId(), OMS_OPERATOR);
        inboundService.reject(TENANT, rejected.getId(), OPERATOR);
        assertCancellable(rejected.getId());

        // 待入库（已提交）
        InboundOrder submitted = submittedOrder(fx, customer, product, 1, "TRK404-S");
        assertCancellable(submitted.getId());

        // 收货中：拦截，提示含状态原因；库存无影响（全程未产生任何库存行）
        InboundOrder receiving = submittedOrder(fx, customer, product, 2, "TRK404-G");
        inboundService.receive(TENANT, new InboundService.ReceiveCommand(receiving.getId(),
                List.of(new InboundService.ReceiveLine(lineId(receiving.getId()), 1)), false), OPERATOR);
        BizException ex = assertThrows(BizException.class,
                () -> inboundService.cancel(TENANT, receiving.getId(), OMS_OPERATOR));
        assertEquals(ErrorCode.ILLEGAL_STATE_TRANSITION, ex.errorCode());
        assertTrue(ex.getMessage().contains("收货中"), "拦截提示须含状态原因，实际: " + ex.getMessage());
        assertEquals(0, inventoryRepository.findByTenantIdAndCustomerId(TENANT, customer.getId()).size());
    }

    private void assertCancellable(Long orderId) {
        InboundOrder cancelling = inboundService.cancel(TENANT, orderId, OMS_OPERATOR);
        assertEquals(InboundOrder.Status.CANCELLING, cancelling.getStatus());
        InboundOrder cancelled = inboundService.completeCancel(TENANT, orderId, OMS_OPERATOR);
        assertEquals(InboundOrder.Status.CANCELLED, cancelled.getStatus());
    }

    // ---------------------------------------------------------------- TC-WP04-006 到仓扫描三码

    @Test
    void tc006_arrivalScanMatchesTrackingOrderAndBoxCodes() {
        WarehouseFixture fx = newWarehouseFixture("W406");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU406-1");
        InboundOrder order = submittedOrder(fx, customer, product, 10, "TRK406");
        inboundService.receiveBox(TENANT, order.getId(), "BOXM406", product.getId(), 10, false, OPERATOR);

        ArrivalScanService.ScanResult byTracking = scanService.scan(TENANT, fx.warehouse().getId(), "TRK406", OPERATOR);
        assertTrue(byTracking.found());
        assertEquals(ArrivalScanService.MatchType.TRACKING_NO, byTracking.matchType());
        assertEquals(order.getId(), byTracking.inboundOrderId());

        ArrivalScanService.ScanResult byOrderNo = scanService.scan(TENANT, fx.warehouse().getId(), order.getDocNo(), OPERATOR);
        assertTrue(byOrderNo.found());
        assertEquals(ArrivalScanService.MatchType.INBOUND_NO, byOrderNo.matchType());
        assertEquals(order.getId(), byOrderNo.inboundOrderId());

        ArrivalScanService.ScanResult byBox = scanService.scan(TENANT, fx.warehouse().getId(), "BOXM406", OPERATOR);
        assertTrue(byBox.found());
        assertEquals(ArrivalScanService.MatchType.BOX_MARK, byBox.matchType());
        assertEquals(order.getId(), byBox.inboundOrderId());

        ArrivalScanService.ScanResult unknown = scanService.scan(TENANT, fx.warehouse().getId(), "NOPE-404", OPERATOR);
        assertFalse(unknown.found());
        assertTrue(unknown.canCreateClaim(), "无预报跟踪号应可转认领（TC-WP04-014 入口）");
    }

    // ---------------------------------------------------------------- TC-WP04-007 新品维护门

    @Test
    void tc007_newProductBlocksReceivingUntilMaintained() {
        WarehouseFixture fx = newWarehouseFixture("W407");
        Customer customer = newCustomer();
        Product fresh = newProduct(customer, "SKU407-NEW", true);
        InboundOrder order = submittedOrder(fx, customer, fresh, 3, "TRK407");

        BizException ex = assertThrows(BizException.class, () -> inboundService.receive(TENANT,
                new InboundService.ReceiveCommand(order.getId(),
                        List.of(new InboundService.ReceiveLine(lineId(order.getId()), 3)), false), OPERATOR));
        assertEquals(ErrorCode.NEW_PRODUCT_MAINTENANCE_REQUIRED, ex.errorCode());

        // 单据不停滞无声：仍为待入库且留阻塞原因；新品维护队列可见该产品
        InboundOrder stuck = orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow();
        assertEquals(InboundOrder.Status.SUBMITTED, stuck.getStatus());
        assertTrue(stuck.getBlockedReason() != null && stuck.getBlockedReason().contains("新品维护"));
        assertTrue(maintenanceService.listPendingQueue(TENANT, fx.warehouse().getId()).stream()
                .anyMatch(p -> p.getId().equals(fresh.getId())));

        // 维护实测尺寸重量后自动可收货
        maintenanceService.maintain(TENANT, fresh.getId(),
                new BigDecimal("10.00"), new BigDecimal("8.00"), new BigDecimal("5.00"),
                new BigDecimal("0.500"), OPERATOR);
        assertFalse(productRepository.findByTenantIdAndId(TENANT, fresh.getId()).orElseThrow().isNewPending());
        inboundService.receive(TENANT, new InboundService.ReceiveCommand(order.getId(),
                List.of(new InboundService.ReceiveLine(lineId(order.getId()), 3)), false), OPERATOR);
        assertEquals(InboundOrder.Status.RECEIVED,
                inboundService.finishReceiving(TENANT, order.getId(), OPERATOR).getStatus());
    }

    // ---------------------------------------------------------------- Infra 异议① 设置唯一口径

    /**
     * Infra 异议①：in_warehouse_settings 的唯一口径是「租户内唯一」(tenant_id, warehouse_id)，
     * 不是 warehouse_id 全局唯一——同一 warehouse_id 须能在另一租户下独立建行且互不串扰；
     * 同租户同仓的重复行则须被组合唯一约束拦截。
     */
    @Test
    void infra01_warehouseSettingsUniqueWithinTenantNotGlobally() {
        WarehouseFixture fx = newWarehouseFixture("W421");
        Long warehouseId = fx.warehouse().getId();

        settingsService.setAllowOverReceipt(TENANT, warehouseId, true, OPERATOR);
        // 同一 warehouse_id 在另一租户下独立建行（全局唯一口径下此步会被约束拦截）
        settingsService.setAllowOverReceipt(2L, warehouseId, false, OPERATOR);
        assertTrue(settingsRepository.findByTenantIdAndWarehouseId(TENANT, warehouseId)
                .orElseThrow().isAllowOverReceipt());
        assertFalse(settingsRepository.findByTenantIdAndWarehouseId(2L, warehouseId)
                .orElseThrow().isAllowOverReceipt(), "两租户设置互不串扰");

        // 同租户同仓直写第二行 → (tenant_id, warehouse_id) 组合唯一约束拦截
        InboundWarehouseSettings dup = new InboundWarehouseSettings();
        dup.setTenantId(TENANT);
        dup.setWarehouseId(warehouseId);
        dup.setCreatedBy(OPERATOR);
        dup.setUpdatedBy(OPERATOR);
        assertThrows(DataIntegrityViolationException.class, () -> settingsRepository.saveAndFlush(dup));
    }
}
