package com.fleexspace.billing;

import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.PlanFeeItem;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.service.FeeItemService;
import com.fleexspace.inbound.domain.DispositionState;
import com.fleexspace.inbound.domain.ExceptionParcel;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.domain.FeeDocumentLine;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.inbound.service.DispositionStateService;
import com.fleexspace.inbound.service.ExceptionParcelService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 异常件处置数据驱动化的计费端到端（D0010 同一机制）：
 * ① 自定义异常件面状态（自有计费标识）→ 确认处置 → 计费事实按标识发出 →
 * 费用单（来源 EXCEPTION_PARCEL）按 DISPOSITION_QTY 命中计价；
 * ② 内置四态计费标识为空——转次品入账与销毁三段链均不生成费用单（与数据化前零计费等价）。
 */
class ExceptionParcelDispositionBillingTest extends AbstractBillingTest {

    @Autowired
    private ExceptionParcelService exceptionService;
    @Autowired
    private DispositionStateService dispositionStateService;
    @Autowired
    private FeeDocumentRepository feeDocumentRepository;

    private void attach(PricingPlan plan, FeeItem item, List<FeeItemService.RuleDraft> rules) {
        FeeItem saved = feeItemService.createFeeItem(TENANT, item, rules, OPERATOR);
        planService.attachFeeItem(TENANT, plan.getId(), saved.getId(),
                PlanFeeItem.AdjustmentType.NONE, null, PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);
    }

    private ExceptionParcel register(WarehouseFixture fx, Customer customer, Product product,
                                     int qty, String trackingNo) {
        return exceptionService.register(TENANT, new ExceptionParcelService.RegisterCommand(
                fx.warehouse().getId(), ExceptionParcel.Type.DAMAGED, trackingNo,
                customer.getId(), product.getId(), qty, fx.positiveLocation().getId(), null, "外箱破损"),
                OPERATOR);
    }

    private Map<String, FeeDocumentLine> linesByName(FeeDocument doc) {
        return feeDocumentRepository.findByTenantIdAndId(TENANT, doc.getId()).orElseThrow()
                .getLines().stream().collect(Collectors.toMap(FeeDocumentLine::getFeeItemName, l -> l));
    }

    /** 自定义状态全链：新增状态（退回动作 + 自有计费标识）→ 处置执行 → 计费事实按其标识命中。 */
    @Test
    void customExceptionState_dispositionAndBilling() {
        WarehouseFixture fx = newWarehouseFixture("WE51");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-EXCB-1", null, null, null, null);
        dispositionStateService.create(TENANT, "EXC_VENDOR_BACK", "退回供应商处理",
                DispositionState.ActionType.RETURN_TO_MERCHANT, DispositionState.TargetPart.DEFECTIVE,
                DispositionState.Scope.EXCEPTION_PARCEL, "EXC_VENDOR_QTY", true, 30, OPERATOR);
        PricingPlan plan = approvedPlan(customer, fx.warehouse(), "QS-EXCB-1");
        FeeItem vendorFee = feeItem("异常件退供应商处理费", FeeItem.Category.RETURN_OPERATION,
                FeeItem.CalcVariable.DISPOSITION_QTY);
        vendorFee.setDispositionAction("EXC_VENDOR_QTY");
        attach(plan, vendorFee, List.of(rule(List.of(tier(null, null, "1.50")))));

        ExceptionParcel parcel = register(fx, customer, product, 2, "T-EXCB-1");
        ExceptionParcel closed = exceptionService.confirmDisposition(TENANT, parcel.getId(),
                "EXC_VENDOR_BACK", null, "供应商售后中心（东莞）", "协商退回", OPERATOR);
        assertEquals("EXC_VENDOR_BACK", closed.getDispositionCode());

        List<FeeDocument> docs = feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.EXCEPTION_PARCEL, parcel.getId());
        assertEquals(1, docs.size(), "带计费标识的处置关闭须生成一张异常件处置费用单");
        FeeDocument doc = docs.get(0);
        Map<String, FeeDocumentLine> byName = linesByName(doc);
        assertEquals(1, byName.size());
        assertEquals(0, new BigDecimal("3.0000").compareTo(byName.get("异常件退供应商处理费").getAmount()),
                "处理费 = 2 件 × 1.50（事实按状态计费标识 EXC_VENDOR_QTY 发出）");
        assertEquals(0, new BigDecimal("3.0000").compareTo(doc.getTotalAmount()));
    }

    /** 内置态等价：转次品（EXC_TO_DEFECTIVE）与销毁（EXC_DISPOSE）计费标识为空 → 不生成费用单。 */
    @Test
    void builtInStates_noFeeDocumentEmitted() {
        WarehouseFixture fx = newWarehouseFixture("WE52");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-EXCB-2", null, null, null, null);
        // 方案配了弃置与处置量费用项——内置态无计费标识，仍不得命中生成
        PricingPlan plan = approvedPlan(customer, fx.warehouse(), "QS-EXCB-2");
        attach(plan, feeItem("弃置处理费", FeeItem.Category.RETURN_OPERATION, FeeItem.CalcVariable.DISPOSED_QTY),
                List.of(rule(List.of(tier(null, null, "2.50")))));

        ExceptionParcel toDefective = register(fx, customer, product, 3, "T-EXCB-2A");
        exceptionService.confirmDisposition(TENANT, toDefective.getId(),
                "EXC_TO_DEFECTIVE", fx.defectiveLocation().getId(), null, "转次品", OPERATOR);
        assertTrue(feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.EXCEPTION_PARCEL, toDefective.getId()).isEmpty(),
                "内置转次品态不发计费事实（与数据化前一致）");

        ExceptionParcel toDestroy = register(fx, customer, product, 1, "T-EXCB-2B");
        exceptionService.requestDestruction(TENANT, toDestroy.getId(), true, "申请销毁", OPERATOR);
        ExceptionParcel destroyed = exceptionService.approveDestruction(TENANT, toDestroy.getId(),
                "同意销毁", OPERATOR);
        assertEquals("EXC_DISPOSE", destroyed.getDispositionCode());
        assertTrue(feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.EXCEPTION_PARCEL, toDestroy.getId()).isEmpty(),
                "内置销毁态不发计费事实（与数据化前一致）");
    }
}
