package com.fleexspace.inbound;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.DestructionAudit;
import com.fleexspace.inbound.domain.DispositionState;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.repo.DestructionAuditRepository;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.inbound.repo.ReturnLineRepository;
import com.fleexspace.inbound.repo.ReturnOrderRepository;
import com.fleexspace.inbound.service.DispositionStateService;
import com.fleexspace.inbound.service.ReturnFeeItemRegistry;
import com.fleexspace.inbound.service.ReturnService;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.domain.InventoryTransaction;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.inventory.repo.InventoryTransactionRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WP-04 退件链用例：TC-WP04-009（清点）/ 010（处置）/ 011（销毁审批留痕）/ 012（建单入口）/
 * 013（F3 到仓状态）/ 018（费用按方案、无补记）。
 */
class ReturnChainTest extends AbstractInboundTest {

    @Autowired
    private ReturnService returnService;
    @Autowired
    private DispositionStateService dispositionStateService;
    @Autowired
    private ReturnFeeItemRegistry returnFeeItemRegistry;

    /** D0010 数据化口径：次品上架不再是写死枚举——测试以运营自定义状态承接（PUTAWAY_DEFECTIVE 动作）。 */
    private String defectiveStockState() {
        return dispositionStateService.list(TENANT).stream()
                .filter(s -> s.getCode().equals("DEFECTIVE_STOCK")).findFirst()
                .orElseGet(() -> dispositionStateService.create(TENANT, "DEFECTIVE_STOCK", "次品入库",
                        DispositionState.ActionType.PUTAWAY_DEFECTIVE, DispositionState.TargetPart.DEFECTIVE,
                        null, false, 10, OPERATOR)).getCode();
    }
    @Autowired
    private ReturnOrderRepository returnOrderRepository;
    @Autowired
    private ReturnLineRepository returnLineRepository;
    @Autowired
    private DestructionAuditRepository destructionAuditRepository;
    @Autowired
    private FeeDocumentRepository feeDocumentRepository;
    @Autowired
    private InventoryRepository inventoryRepository;
    @Autowired
    private InventoryTransactionRepository txRepository;

    private ReturnOrder newReturn(WarehouseFixture fx, Customer customer, Product product, int forecastQty,
                                  ReturnOrder.Type type, String trackingNo, boolean fba) {
        return returnService.createReturn(TENANT, new ReturnService.CreateReturnCommand(
                type, customer.getId(), fx.warehouse().getId(), trackingNo, null, fba,
                List.of(new ReturnService.LineSpec(product.getId(), forecastQty))), OMS_OPERATOR);
    }

    private Long lineId(Long returnId) {
        return returnLineRepository.findByTenantIdAndReturnOrderId(TENANT, returnId).get(0).getId();
    }

    private int inventoryTotal(Customer customer, WarehouseFixture fx, Product product, Inventory.Quality quality) {
        return inventoryRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(TENANT, customer.getId(),
                        fx.warehouse().getId(), product.getId()).stream()
                .filter(r -> r.getQuality() == quality)
                .mapToInt(Inventory::getQtyTotal).sum();
    }

    // ---------------------------------------------------------------- TC-WP04-009 清点

    @Test
    void tc009_countingSplitsGoodDefectiveLocksAtForecastAndNeedsConfirmation() {
        WarehouseFixture fx = newWarehouseFixture("W429");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU429-1");
        ReturnOrder order = newReturn(fx, customer, product, 3, ReturnOrder.Type.BUYER, "RTK429", false);
        returnService.registerArrival(TENANT, order.getId(), OPERATOR);
        Long line = lineId(order.getId());

        // 清点可改：先点 1 正品，再改点为 2 正品 / 1 次品（次品数可编辑）
        returnService.count(TENANT, order.getId(), line, 1, 0, OPERATOR);
        assertEquals(1, returnService.stagingQty(TENANT, order.getId()));
        returnService.count(TENANT, order.getId(), line, 2, 1, OPERATOR);
        assertEquals(3, returnService.stagingQty(TENANT, order.getId()), "退货库存=清点后处理前的暂存量");

        // 清点总数 ≥ 预报数后不可继续清点
        BizException ex = assertThrows(BizException.class,
                () -> returnService.count(TENANT, order.getId(), line, 3, 0, OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());

        // 结束清点须确认弹窗（confirm=true）
        assertThrows(BizException.class, () -> returnService.closeCounting(TENANT, order.getId(), false, OPERATOR));
        ReturnOrder counted = returnService.closeCounting(TENANT, order.getId(), true, OPERATOR);
        assertEquals(ReturnOrder.Status.COUNTED, counted.getStatus());
        assertEquals(3, returnService.stagingQty(TENANT, order.getId()), "处理前暂存不清零");
    }

    // ---------------------------------------------------------------- TC-WP04-010 处置

    @Test
    void tc010_dispositionGoodToPositiveZoneDefectiveToDefectiveZone() {
        WarehouseFixture fx = newWarehouseFixture("W430");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU430-1");
        ReturnOrder order = newReturn(fx, customer, product, 3, ReturnOrder.Type.BUYER, "RTK430", false);
        returnService.registerArrival(TENANT, order.getId(), OPERATOR);
        Long line = lineId(order.getId());
        returnService.count(TENANT, order.getId(), line, 2, 1, OPERATOR);
        returnService.closeCounting(TENANT, order.getId(), true, OPERATOR);

        returnService.processGoodPart(TENANT, order.getId(), line, fx.positiveLocation().getId(), OPERATOR);
        assertEquals(2, inventoryTotal(customer, fx, product, Inventory.Quality.POSITIVE));
        assertEquals(1, returnService.stagingQty(TENANT, order.getId()));

        returnService.processDefectivePart(TENANT, order.getId(), line,
                defectiveStockState(), fx.defectiveLocation().getId(), null, OPERATOR);
        assertEquals(1, inventoryTotal(customer, fx, product, Inventory.Quality.DEFECTIVE));
        assertEquals(0, returnService.stagingQty(TENANT, order.getId()), "处理完暂存清零");
        assertEquals(ReturnOrder.Status.PROCESSED,
                returnOrderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow().getStatus());
    }

    // ---------------------------------------------------------------- TC-WP04-011 销毁

    @Test
    void tc011_destructionRequiresConfirmationApprovalAndLeavesAuditTrail() {
        WarehouseFixture fx = newWarehouseFixture("W431");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU431-1");
        ReturnOrder order = newReturn(fx, customer, product, 2, ReturnOrder.Type.BUYER, "RTK431", false);
        returnService.registerArrival(TENANT, order.getId(), OPERATOR);
        Long line = lineId(order.getId());
        returnService.count(TENANT, order.getId(), line, 0, 2, OPERATOR);
        returnService.closeCounting(TENANT, order.getId(), true, OPERATOR);

        // 无二次确认 → 拒绝
        BizException ex = assertThrows(BizException.class, () -> returnService.requestDestruction(
                TENANT, order.getId(), line, fx.virtualLocation().getId(), false, OPERATOR));
        assertEquals(ErrorCode.DESTRUCTION_APPROVAL_REQUIRED, ex.errorCode());

        // 有确认、未审批 → 只落待审批记录，库存不动
        DestructionAudit audit = returnService.requestDestruction(
                TENANT, order.getId(), line, fx.virtualLocation().getId(), true, OPERATOR);
        assertEquals(DestructionAudit.Status.PENDING_APPROVAL, audit.getStatus());
        assertEquals(0, inventoryTotal(customer, fx, product, Inventory.Quality.DEFECTIVE));

        // 审批通过 → 同事务执行：次品入账流水 + 销毁流水 + 审计留痕（落点/数量/操作人/审批人/时间）
        DestructionAudit executed = returnService.approveDestruction(TENANT, audit.getId(), "omp-approver");
        assertEquals(DestructionAudit.Status.EXECUTED, executed.getStatus());
        assertEquals(2, executed.getQty());
        assertEquals(fx.virtualLocation().getId(), executed.getLocationId());
        assertEquals(OPERATOR, executed.getOperator());
        assertEquals("omp-approver", executed.getApprover());
        assertNotNull(executed.getExecutedAt());
        assertEquals(0, inventoryTotal(customer, fx, product, Inventory.Quality.DEFECTIVE),
                "销毁后次品库存净额为 0（入账与扣减同事务）");
        List<InventoryTransaction> txs = txRepository.findByTenantIdAndDocNo(TENANT, order.getDocNo());
        assertTrue(txs.stream().anyMatch(t -> t.getType() == InventoryTransaction.TxType.DEFECTIVE_IN));
        assertTrue(txs.stream().anyMatch(t -> t.getType() == InventoryTransaction.TxType.DEFECTIVE_DESTROY));
        assertEquals(ReturnOrder.Status.PROCESSED,
                returnOrderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow().getStatus());
    }

    // ---------------------------------------------------------------- TC-WP04-012 建单入口

    @Test
    void tc012_returnCreationEntriesByType() {
        WarehouseFixture fx = newWarehouseFixture("W432");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU432-1");

        // 服务商退件：无人工建单入口
        BizException ex = assertThrows(BizException.class, () -> newReturn(fx, customer, product, 1,
                ReturnOrder.Type.PROVIDER, "RTK432-P", false));
        assertEquals(ErrorCode.MANUAL_CREATE_FORBIDDEN, ex.errorCode());

        // 买家退件 / 平台退件可建（平台退件的移除单号非必填）
        ReturnOrder buyer = newReturn(fx, customer, product, 1, ReturnOrder.Type.BUYER, "RTK432-B", false);
        assertEquals(ReturnOrder.Status.FORECAST, buyer.getStatus());
        ReturnOrder platform = returnService.createReturn(TENANT, new ReturnService.CreateReturnCommand(
                ReturnOrder.Type.PLATFORM, customer.getId(), fx.warehouse().getId(), "RTK432-PL", null, false,
                List.of(new ReturnService.LineSpec(product.getId(), 1))), OMS_OPERATOR);
        assertEquals(ReturnOrder.Type.PLATFORM, platform.getType());

        // 服务商退件只能由系统自动归类产生（原路退回、跟踪号不变）
        ReturnOrder provider = returnService.classifyProviderReturn(TENANT, customer.getId(), fx.warehouse().getId(),
                "RTK432-AUTO", List.of(new ReturnService.LineSpec(product.getId(), 1)), "system");
        assertEquals(ReturnOrder.Type.PROVIDER, provider.getType());

        // 退货出库入口仅 FBA 适用
        assertThrows(BizException.class, () -> returnService.requestReturnOutbound(TENANT, buyer.getId(), OPERATOR));
        ReturnOrder fba = newReturn(fx, customer, product, 1, ReturnOrder.Type.BUYER, "RTK432-F", true);
        returnService.requestReturnOutbound(TENANT, fba.getId(), OPERATOR);
        assertTrue(returnOrderRepository.findByTenantIdAndId(TENANT, fba.getId()).orElseThrow()
                .isReturnOutboundRequested());
    }

    // ---------------------------------------------------------------- TC-WP04-013 F3 到仓状态

    @Test
    void tc013_arrivalStatusDrivenByReceivingEventAcrossWholeFlow() {
        WarehouseFixture fx = newWarehouseFixture("W433");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU433-1");
        ReturnOrder order = newReturn(fx, customer, product, 1, ReturnOrder.Type.BUYER, "RTK433", false);
        assertEquals(ReturnOrder.ArrivalStatus.NOT_ARRIVED,
                returnOrderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow().getArrivalStatus());

        // 收货登记事件即置已到仓（不是处理完成时才补）
        returnService.registerArrival(TENANT, order.getId(), OPERATOR);
        assertEquals(ReturnOrder.ArrivalStatus.ARRIVED,
                returnOrderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow().getArrivalStatus());

        Long line = lineId(order.getId());
        returnService.count(TENANT, order.getId(), line, 1, 0, OPERATOR);
        returnService.closeCounting(TENANT, order.getId(), true, OPERATOR);
        returnService.processGoodPart(TENANT, order.getId(), line, fx.positiveLocation().getId(), OPERATOR);

        // 处理完成后一致性校验通过：仍为已到仓（领星「已处理仍显示未到仓」为缺陷，不复刻）
        ReturnOrder done = returnOrderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow();
        assertEquals(ReturnOrder.Status.PROCESSED, done.getStatus());
        assertEquals(ReturnOrder.ArrivalStatus.ARRIVED, done.getArrivalStatus());
    }

    // ---------------------------------------------------------------- TC-WP04-018 费用按方案

    @Test
    void tc018_returnFeesStrictlyFromPlanItemsNoSupplementaryCharges() {
        WarehouseFixture fx = newWarehouseFixture("W438");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU438-1");

        // 方案无「退件接收费」计费项 → 处理完成后只有一条 0 元占位费用单、无任何费用行补记
        ReturnOrder order = newReturn(fx, customer, product, 1, ReturnOrder.Type.BUYER, "RTK438", false);
        returnService.registerArrival(TENANT, order.getId(), OPERATOR);
        Long line = lineId(order.getId());
        returnService.count(TENANT, order.getId(), line, 1, 0, OPERATOR);
        returnService.closeCounting(TENANT, order.getId(), true, OPERATOR);
        returnService.processGoodPart(TENANT, order.getId(), line, fx.positiveLocation().getId(), OPERATOR);

        List<FeeDocument> docs = feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.RETURN, order.getId());
        assertEquals(1, docs.size());
        assertEquals(0, new BigDecimal("0.0000").compareTo(docs.get(0).getTotalAmount()));
        assertEquals(0, docs.get(0).getLines().size(), "方案外不得补记费用行");

        // 方案有计费项时，严格按项生成（不多不少）
        returnFeeItemRegistry.setItems(TENANT, customer.getId(),
                List.of(new ReturnFeeItemRegistry.FeeItemDef("退件接收费", new BigDecimal("5.0000"))));
        ReturnOrder order2 = newReturn(fx, customer, product, 1, ReturnOrder.Type.BUYER, "RTK438-2", false);
        returnService.registerArrival(TENANT, order2.getId(), OPERATOR);
        Long line2 = lineId(order2.getId());
        returnService.count(TENANT, order2.getId(), line2, 1, 0, OPERATOR);
        returnService.closeCounting(TENANT, order2.getId(), true, OPERATOR);
        returnService.processGoodPart(TENANT, order2.getId(), line2, fx.positiveLocation().getId(), OPERATOR);
        List<FeeDocument> docs2 = feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.RETURN, order2.getId());
        assertEquals(1, docs2.size());
        assertEquals(0, new BigDecimal("5.0000").compareTo(docs2.get(0).getTotalAmount()));
        assertEquals(1, docs2.get(0).getLines().size());
        returnFeeItemRegistry.clear(TENANT, customer.getId());
    }
}
