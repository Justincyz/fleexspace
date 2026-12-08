package com.fleexspace.billing;

import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.PlanFeeItem;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.service.FeeItemService;
import com.fleexspace.inbound.domain.DefectiveDisposal;
import com.fleexspace.inbound.domain.DispositionState;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.domain.FeeDocumentLine;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.inbound.service.DefectiveDisposalService;
import com.fleexspace.inbound.service.DispositionStateService;
import com.fleexspace.inbound.service.ReturnService;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D0010 两场景计费动作落点（用户裁定：入库与弃置对应价格表不同动作）：
 * 退件费用单中弃置量以 DISPOSED_QTY 独立计价（与清点费 COUNTED_QTY 分行），
 * 弃置费用单（DEFECTIVE_DISPOSAL）只按弃置件数计价、不串扰入库路径变量。
 */
class DisposalBillingFactsTest extends AbstractBillingTest {

    @Autowired
    private ReturnService returnService;
    @Autowired
    private DispositionStateService dispositionStateService;
    @Autowired
    private DefectiveDisposalService disposalService;
    @Autowired
    private InventoryService inventoryService;
    @Autowired
    private FeeDocumentRepository feeDocumentRepository;

    private void attach(PricingPlan plan, FeeItem item, List<FeeItemService.RuleDraft> rules) {
        FeeItem saved = feeItemService.createFeeItem(TENANT, item, rules, OPERATOR);
        planService.attachFeeItem(TENANT, plan.getId(), saved.getId(),
                PlanFeeItem.AdjustmentType.NONE, null, PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);
    }

    private PricingPlan planWithCountingAndDisposalFees(Customer customer, WarehouseFixture fx, String code) {
        PricingPlan plan = approvedPlan(customer, fx.warehouse(), code);
        attach(plan, feeItem("退货清点费", FeeItem.Category.RETURN_OPERATION, FeeItem.CalcVariable.COUNTED_QTY),
                List.of(rule(List.of(tier(null, null, "1.00")))));
        attach(plan, feeItem("弃置处理费", FeeItem.Category.RETURN_OPERATION, FeeItem.CalcVariable.DISPOSED_QTY),
                List.of(rule(List.of(tier(null, null, "2.50")))));
        return plan;
    }

    private Map<String, FeeDocumentLine> linesByName(FeeDocument doc) {
        return feeDocumentRepository.findByTenantIdAndId(TENANT, doc.getId()).orElseThrow()
                .getLines().stream().collect(Collectors.toMap(FeeDocumentLine::getFeeItemName, l -> l));
    }

    /** 退件混合处置：清点 5（良 2 入库 + 次 3 销毁弃置）→ 费用单两行分开：清点费按 5、弃置费按 3。 */
    @Test
    void returnFeeDoc_disposalBilledSeparatelyFromCounting() {
        WarehouseFixture fx = newWarehouseFixture("WB01");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-BDSP-1", null, null, null, null);
        planWithCountingAndDisposalFees(customer, fx, "QS-DSP-1");

        ReturnOrder order = returnService.createReturn(TENANT, new ReturnService.CreateReturnCommand(
                ReturnOrder.Type.BUYER, customer.getId(), fx.warehouse().getId(), "RT-BDSP-1",
                null, false, List.of(new ReturnService.LineSpec(product.getId(), 5))), OMS_OPERATOR);
        returnService.registerArrival(TENANT, order.getId(), OPERATOR);
        var line = returnService.listLines(TENANT, order.getId()).get(0);
        returnService.count(TENANT, order.getId(), line.getId(), 2, 3, OPERATOR);
        returnService.closeCounting(TENANT, order.getId(), true, OPERATOR);
        returnService.processGoodPart(TENANT, order.getId(), line.getId(), fx.positiveLocation().getId(), OPERATOR);
        var audit = returnService.requestDestruction(TENANT, order.getId(), line.getId(),
                fx.defectiveLocation().getId(), true, OPERATOR);
        returnService.approveDestruction(TENANT, audit.getId(), "approver01");

        FeeDocument doc = feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.RETURN, order.getId()).get(0);
        Map<String, FeeDocumentLine> byName = linesByName(doc);
        assertTrue(byName.containsKey("退货清点费"), "入库/清点路径费用项应在场");
        assertEquals(0, new BigDecimal("5.0000").compareTo(byName.get("退货清点费").getAmount()));
        assertTrue(byName.containsKey("弃置处理费"), "弃置路径费用项应以 DISPOSED_QTY 独立在场");
        assertEquals(0, new BigDecimal("7.5000").compareTo(byName.get("弃置处理费").getAmount()),
                "弃置费 = 3 件 × 2.50（销毁链弃置量，不含已入库良品）");
        assertEquals(0, new BigDecimal("12.5000").compareTo(doc.getTotalAmount()));
    }

    private ReturnOrder countedReturn(WarehouseFixture fx, Customer customer, Product product,
                                      String trackingNo, int good, int defective) {
        ReturnOrder order = returnService.createReturn(TENANT, new ReturnService.CreateReturnCommand(
                ReturnOrder.Type.BUYER, customer.getId(), fx.warehouse().getId(), trackingNo,
                null, false, List.of(new ReturnService.LineSpec(product.getId(), good + defective))), OMS_OPERATOR);
        returnService.registerArrival(TENANT, order.getId(), OPERATOR);
        var line = returnService.listLines(TENANT, order.getId()).get(0);
        returnService.count(TENANT, order.getId(), line.getId(), good, defective, OPERATOR);
        returnService.closeCounting(TENANT, order.getId(), true, OPERATOR);
        return order;
    }

    /** 返修商家路径计费：REPAIR_QTY 经通用 DISPOSITION_QTY 变量按状态计费标识命中（3 件 × 1.20）。 */
    @Test
    void repairReturn_billedByDispositionQty() {
        WarehouseFixture fx = newWarehouseFixture("WB03");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-BDSP-3", null, null, null, null);
        PricingPlan plan = approvedPlan(customer, fx.warehouse(), "QS-DSP-3");
        FeeItem repairFee = feeItem("返修处理费", FeeItem.Category.RETURN_OPERATION, FeeItem.CalcVariable.DISPOSITION_QTY);
        repairFee.setDispositionAction("REPAIR_QTY");
        attach(plan, repairFee, List.of(rule(List.of(tier(null, null, "1.20")))));

        ReturnOrder order = countedReturn(fx, customer, product, "RT-BDSP-3", 1, 3);
        var line = returnService.listLines(TENANT, order.getId()).get(0);
        returnService.processGoodPart(TENANT, order.getId(), line.getId(), fx.positiveLocation().getId(), OPERATOR);
        returnService.processDefectivePart(TENANT, order.getId(), line.getId(), "REPAIR_RETURN", null,
                "商家售后仓（深圳）", OPERATOR);

        FeeDocument doc = feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.RETURN, order.getId()).get(0);
        Map<String, FeeDocumentLine> byName = linesByName(doc);
        assertEquals(1, byName.size());
        assertEquals(0, new BigDecimal("3.6000").compareTo(byName.get("返修处理费").getAmount()),
                "返修费 = 3 件 × 1.20（按 REPAIR_RETURN 状态的计费标识 REPAIR_QTY 发出事实）");
    }

    /** 自定义处置状态全链：新增状态（次品入库+自有计费标识）→ 处置执行 → 计费事实按其标识命中。 */
    @Test
    void customDispositionState_dispositionAndBilling() {
        WarehouseFixture fx = newWarehouseFixture("WB04");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-BDSP-4", null, null, null, null);
        dispositionStateService.create(TENANT, "GRADE_B_STOCK", "B 级品入库",
                DispositionState.ActionType.PUTAWAY_DEFECTIVE, DispositionState.TargetPart.DEFECTIVE,
                "GRADE_B_QTY", false, 10, OPERATOR);
        PricingPlan plan = approvedPlan(customer, fx.warehouse(), "QS-DSP-4");
        FeeItem gradeFee = feeItem("B 级品处理费", FeeItem.Category.RETURN_OPERATION, FeeItem.CalcVariable.DISPOSITION_QTY);
        gradeFee.setDispositionAction("GRADE_B_QTY");
        attach(plan, gradeFee, List.of(rule(List.of(tier(null, null, "0.80")))));

        ReturnOrder order = countedReturn(fx, customer, product, "RT-BDSP-4", 0, 4);
        var line = returnService.listLines(TENANT, order.getId()).get(0);
        returnService.processDefectivePart(TENANT, order.getId(), line.getId(), "GRADE_B_STOCK",
                fx.defectiveLocation().getId(), null, OPERATOR);

        FeeDocument doc = feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.RETURN, order.getId()).get(0);
        Map<String, FeeDocumentLine> byName = linesByName(doc);
        assertEquals(1, byName.size());
        assertEquals(0, new BigDecimal("3.2000").compareTo(byName.get("B 级品处理费").getAmount()),
                "自定义状态计费 = 4 件 × 0.80（事实按状态计费标识 GRADE_B_QTY 发出）");
    }

    /** 已入次品区弃置单：费用单来源 DEFECTIVE_DISPOSAL，只按弃置件数计价，清点费不串扰。 */
    @Test
    void defectiveDisposalFeeDoc_onlyDisposedQty() {
        WarehouseFixture fx = newWarehouseFixture("WB02");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-BDSP-2", null, null, null, null);
        planWithCountingAndDisposalFees(customer, fx, "QS-DSP-2");

        Inventory row = inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                customer.getId(), fx.warehouse().getId(), product.getId(), fx.defectiveLocation().getId(),
                LocalDate.of(2026, 12, 1), null, Inventory.Quality.DEFECTIVE, 4, "RETURN", "RT-BDSP-2"),
                OPERATOR);
        DefectiveDisposal disposal = disposalService.requestDisposal(TENANT, row.getId(), 4,
                "废弃物处理", null, true, OPERATOR);
        disposalService.approveDisposal(TENANT, disposal.getId(), "approver01");

        FeeDocument doc = feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.DEFECTIVE_DISPOSAL, disposal.getId()).get(0);
        Map<String, FeeDocumentLine> byName = linesByName(doc);
        assertEquals(1, byName.size(), "弃置费用单只含弃置路径费用行");
        assertTrue(byName.containsKey("弃置处理费"));
        assertEquals(0, new BigDecimal("10.0000").compareTo(byName.get("弃置处理费").getAmount()),
                "弃置费 = 4 件 × 2.50");
        assertFalse(byName.containsKey("退货清点费"), "清点变量在弃置单事实为 0，不得串扰出清点费");
    }
}
