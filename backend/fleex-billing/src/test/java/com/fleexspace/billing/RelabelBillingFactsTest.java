package com.fleexspace.billing;

import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.PlanFeeItem;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.service.FeeItemService;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.domain.FeeDocumentLine;
import com.fleexspace.inbound.domain.RelabelWorkRecord;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.inbound.service.RelabelWorkService;
import com.fleexspace.inbound.service.ReturnService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TC-WP07-013 ★ / TC-WP07-012（换标触发凭证，端到端）：退件费用单的换标类费用项
 * 只认换标作业记录（RelabelWorkRecord）这一触发凭证——事实层
 * BillingFactsFactory.forReturn 自作业记录回填 relabelQty / hasRelabelWork。
 * 领星原行为（批次 J §J2）：两单未做换标动作仍各收二次换标费 $0.5/件、与处理费
 * $1/件叠加成 $1.5/件，属重复收费（缺陷），复刻禁止重蹈。
 */
class RelabelBillingFactsTest extends AbstractBillingTest {

    @Autowired
    private ReturnService returnService;
    @Autowired
    private RelabelWorkService relabelWorkService;
    @Autowired
    private FeeDocumentRepository feeDocumentRepository;

    private void attach(PricingPlan plan, FeeItem item, List<FeeItemService.RuleDraft> rules) {
        FeeItem saved = feeItemService.createFeeItem(TENANT, item, rules, OPERATOR);
        planService.attachFeeItem(TENANT, plan.getId(), saved.getId(),
                PlanFeeItem.AdjustmentType.NONE, null, PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);
    }

    /** 方案三费用项：处理费 $1/件（清点件数）+ 二次换标费 $0.5/件（条件：有换标作业记录）+ 贴换标费 $0.5/实际换标件。 */
    private PricingPlan planWithRelabelFees(Customer customer, WarehouseFixture fx, String code) {
        PricingPlan plan = approvedPlan(customer, fx.warehouse(), code);
        attach(plan, feeItem("退件处理费", FeeItem.Category.RETURN_OPERATION, FeeItem.CalcVariable.COUNTED_QTY),
                List.of(rule(List.of(tier(null, null, "1")))));
        FeeItem conditional = feeItem("退件二次换标费", FeeItem.Category.RETURN_OPERATION,
                FeeItem.CalcVariable.COUNTED_QTY);
        attach(plan, conditional, List.of(rule(
                List.of(new FeeItemService.ConditionDraft(
                        com.fleexspace.billing.domain.FeeItemCondition.Field.HAS_RELABEL_WORK,
                        com.fleexspace.billing.domain.FeeItemCondition.Operator.EQ, "true")),
                List.of(tier(null, null, "0.5")))));
        attach(plan, feeItem("贴换标费", FeeItem.Category.RETURN_OPERATION, FeeItem.CalcVariable.RELABEL_QTY),
                List.of(rule(List.of(tier(null, null, "0.5")))));
        return plan;
    }

    private ReturnOrder countedReturn(WarehouseFixture fx, Customer customer, Product product,
                                      String trackingNo, int goodQty) {
        ReturnOrder order = returnService.createReturn(TENANT, new ReturnService.CreateReturnCommand(
                ReturnOrder.Type.PLATFORM, customer.getId(), fx.warehouse().getId(), trackingNo,
                "RM-" + trackingNo, true,
                List.of(new ReturnService.LineSpec(product.getId(), goodQty))), OMS_OPERATOR);
        returnService.registerArrival(TENANT, order.getId(), OPERATOR);
        var line = returnService.listLines(TENANT, order.getId()).get(0);
        returnService.count(TENANT, order.getId(), line.getId(), goodQty, 0, OPERATOR);
        returnService.closeCounting(TENANT, order.getId(), true, OPERATOR);
        return order;
    }

    private Map<String, FeeDocumentLine> feeLines(ReturnOrder order) {
        FeeDocument doc = feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.RETURN, order.getId()).get(0);
        return doc.getLines().stream().collect(Collectors.toMap(FeeDocumentLine::getFeeItemName, l -> l));
    }

    private BigDecimal feeTotal(ReturnOrder order) {
        return feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.RETURN, order.getId()).get(0).getTotalAmount();
    }

    /** TC-WP07-013 原场景：两张退件单均未做任何换标动作（仅清点上架）→ 只收处理费 $1/件，二次换标费不得出现。 */
    @Test
    void tc013_noRelabelWork_noRelabelFeesOnTwoOrders() {
        WarehouseFixture fx = newWarehouseFixture("WB13");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-RLB-B13", null, null, null, null);
        planWithRelabelFees(customer, fx, "QS-RLB-13");

        for (int[] counted : new int[][]{{2}, {3}}) {
            ReturnOrder order = countedReturn(fx, customer, product, "RT-RLB-13-" + counted[0], counted[0]);
            var line = returnService.listLines(TENANT, order.getId()).get(0);
            returnService.processGoodPart(TENANT, order.getId(), line.getId(),
                    fx.positiveLocation().getId(), OPERATOR);

            Map<String, FeeDocumentLine> lines = feeLines(order);
            assertTrue(lines.containsKey("退件处理费"));
            assertEquals(0, new BigDecimal(counted[0] + ".0000").compareTo(lines.get("退件处理费").getAmount()));
            assertFalse(lines.containsKey("退件二次换标费"), "无换标作业记录时二次换标费不得计收（领星双收为缺陷）");
            assertFalse(lines.containsKey("贴换标费"), "无实际换标件数时贴换标费不得计收");
            assertEquals(0, new BigDecimal(counted[0] + ".0000").compareTo(feeTotal(order)));
        }
    }

    /** 有作业记录且实际换标 4/6 件：二次换标费被凭证触发（按清点件数 6 × 0.5）、贴换标费按实际 4 件计（TC-WP07-012）。 */
    @Test
    void tc012_013_completedWorkRecord_triggersConditionalFee_andActualQtyFee() {
        WarehouseFixture fx = newWarehouseFixture("WB12");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-RLB-B12", null, null, null, null);
        planWithRelabelFees(customer, fx, "QS-RLB-12");

        ReturnOrder order = countedReturn(fx, customer, product, "RT-RLB-12", 6);
        var line = returnService.listLines(TENANT, order.getId()).get(0);
        RelabelWorkRecord record = relabelWorkService.create(TENANT, new RelabelWorkService.CreateCommand(
                order.getId(), line.getId(), 6, "B0-NEW", "B0-NEW-BC"), OPERATOR);
        relabelWorkService.start(TENANT, record.getId(), OPERATOR);
        relabelWorkService.pick(TENANT, record.getId(), OPERATOR);
        relabelWorkService.complete(TENANT, record.getId(), 4, OPERATOR);
        returnService.processGoodPart(TENANT, order.getId(), line.getId(),
                fx.positiveLocation().getId(), OPERATOR);

        Map<String, FeeDocumentLine> lines = feeLines(order);
        assertEquals(0, new BigDecimal("6.0000").compareTo(lines.get("退件处理费").getAmount()));
        assertEquals(0, new BigDecimal("3.0000").compareTo(lines.get("退件二次换标费").getAmount()),
                "二次换标费 = 清点 6 件 × 0.5（凭证触发后按其计费变量计）");
        assertEquals(0, new BigDecimal("2.0000").compareTo(lines.get("贴换标费").getAmount()),
                "贴换标费 = 实际换标 4 件 × 0.5（不得按整单 6 件计，领星多收为缺陷）");
        assertEquals(4, lines.get("贴换标费").getQty());
        assertEquals(0, new BigDecimal("11.0000").compareTo(feeTotal(order)));
    }

    /** 作业以 0 件核销完成：等同无实际换标——两项换标费均不得出现（防「建单即凭证」的变相无条件收费）。 */
    @Test
    void zeroCompletedWorkRecord_isNotBillingEvidence() {
        WarehouseFixture fx = newWarehouseFixture("WB10");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-RLB-B10", null, null, null, null);
        planWithRelabelFees(customer, fx, "QS-RLB-10");

        ReturnOrder order = countedReturn(fx, customer, product, "RT-RLB-10", 3);
        var line = returnService.listLines(TENANT, order.getId()).get(0);
        RelabelWorkRecord record = relabelWorkService.create(TENANT, new RelabelWorkService.CreateCommand(
                order.getId(), line.getId(), 3, null, null), OPERATOR);
        relabelWorkService.start(TENANT, record.getId(), OPERATOR);
        relabelWorkService.pick(TENANT, record.getId(), OPERATOR);
        relabelWorkService.complete(TENANT, record.getId(), 0, OPERATOR);
        returnService.processGoodPart(TENANT, order.getId(), line.getId(),
                fx.positiveLocation().getId(), OPERATOR);

        Map<String, FeeDocumentLine> lines = feeLines(order);
        assertFalse(lines.containsKey("退件二次换标费"));
        assertFalse(lines.containsKey("贴换标费"));
        assertEquals(0, new BigDecimal("3.0000").compareTo(feeTotal(order)));
    }
}
