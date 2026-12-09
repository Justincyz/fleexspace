package com.fleexspace.inbound;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.DispositionState;
import com.fleexspace.inbound.domain.ExceptionParcel;
import com.fleexspace.inbound.service.DispositionStateService;
import com.fleexspace.inbound.service.ExceptionParcelService;
import com.fleexspace.inbound.service.ReturnService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 异常件处置数据驱动化（D0010 同一模型）：处置状态配置集扩 EXCEPTION_PARCEL 适用面——
 * ① 异常件面内置四态懒种子（承接原写死枚举，落点动作/计费标识逐项等价）；
 * ② 建态适配校验（RESTORE 仅异常件面 / PUTAWAY_POSITIVE 仅退货面 / 异常件面固定次品部分）；
 * ③ 两面互不串扰（退货面状态用于异常件被拦、异常件面状态用于退货行被拦）；
 * ④ 自定义状态可经确认处置选用并落点（去向必填拦截 + 去向留痕）、停用状态不可选。
 * 计费事实发射的端到端在计费模块 ExceptionParcelDispositionBillingTest（需方案装配）。
 */
class ExceptionParcelDispositionDataTest extends AbstractInboundTest {

    @Autowired
    private DispositionStateService stateService;
    @Autowired
    private ExceptionParcelService exceptionService;
    @Autowired
    private ReturnService returnService;

    private ExceptionParcel registerDamaged(WarehouseFixture fx, Customer customer, Product product,
                                            int qty, String trackingNo) {
        return exceptionService.register(TENANT, new ExceptionParcelService.RegisterCommand(
                fx.warehouse().getId(), ExceptionParcel.Type.DAMAGED, trackingNo,
                customer == null ? null : customer.getId(), product == null ? null : product.getId(),
                qty, fx.positiveLocation().getId(), null, "外箱破损"), OPERATOR);
    }

    // ---------------------------------------------------------------- 内置四态等价

    @Test
    void exceptionBuiltIns_seededWithLegacyEquivalentBindings() {
        List<DispositionState> builtIns = stateService.list(TENANT, DispositionState.Scope.EXCEPTION_PARCEL)
                .stream().filter(DispositionState::isBuiltIn).toList();
        assertEquals(4, builtIns.size());
        DispositionState toDefective = builtIns.stream()
                .filter(s -> s.getCode().equals("EXC_TO_DEFECTIVE")).findFirst().orElseThrow();
        assertEquals(DispositionState.ActionType.PUTAWAY_DEFECTIVE, toDefective.getActionType());
        assertNull(toDefective.getBillingAction(), "旧 TO_DEFECTIVE 不发计费事实，内置态计费标识须为空");
        DispositionState returned = builtIns.stream()
                .filter(s -> s.getCode().equals("EXC_RETURNED")).findFirst().orElseThrow();
        assertEquals(DispositionState.ActionType.RETURN_TO_MERCHANT, returned.getActionType());
        assertNull(returned.getBillingAction());
        DispositionState dispose = builtIns.stream()
                .filter(s -> s.getCode().equals("EXC_DISPOSE")).findFirst().orElseThrow();
        assertEquals(DispositionState.ActionType.DISPOSE, dispose.getActionType());
        assertNull(dispose.getBillingAction(), "旧 DESTRUCTION 不发计费事实，内置态计费标识须为空");
        DispositionState restored = builtIns.stream()
                .filter(s -> s.getCode().equals("EXC_RESTORED")).findFirst().orElseThrow();
        assertEquals(DispositionState.ActionType.RESTORE, restored.getActionType());
        assertNull(restored.getBillingAction());
        // 异常件面状态 targetPart 固定次品部分
        assertTrue(builtIns.stream().allMatch(
                s -> s.getTargetPart() == DispositionState.TargetPart.DEFECTIVE));
    }

    // ---------------------------------------------------------------- 建态适配校验

    @Test
    void createScopeActionMatrix_enforced() {
        // RESTORE 用于退货面被拦
        BizException restoreOnReturn = assertThrows(BizException.class, () -> stateService.create(TENANT,
                "RESTORE_ON_RETURN", "恢复", DispositionState.ActionType.RESTORE,
                DispositionState.TargetPart.DEFECTIVE, DispositionState.Scope.RETURN_LINE,
                null, false, 20, OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, restoreOnReturn.errorCode());
        // PUTAWAY_POSITIVE 用于异常件面被拦
        BizException positiveOnException = assertThrows(BizException.class, () -> stateService.create(TENANT,
                "POSITIVE_ON_EXC", "正品上架", DispositionState.ActionType.PUTAWAY_POSITIVE,
                DispositionState.TargetPart.DEFECTIVE, DispositionState.Scope.EXCEPTION_PARCEL,
                null, false, 21, OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, positiveOnException.errorCode());
        // 异常件面 targetPart 非 DEFECTIVE 被拦
        BizException goodOnException = assertThrows(BizException.class, () -> stateService.create(TENANT,
                "GOOD_ON_EXC", "正品部分", DispositionState.ActionType.RESTORE,
                DispositionState.TargetPart.GOOD, DispositionState.Scope.EXCEPTION_PARCEL,
                null, false, 22, OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, goodOnException.errorCode());
    }

    // ---------------------------------------------------------------- 两面互不串扰

    @Test
    void returnScopeState_rejectedOnExceptionParcel() {
        WarehouseFixture fx = newWarehouseFixture("WX01");
        ExceptionParcel parcel = registerDamaged(fx, null, null, 1, "T-XSCOPE-01");
        // REPAIR_RETURN 是退货面状态（计费标识 REPAIR_QTY），用于异常件须被拦
        BizException ex = assertThrows(BizException.class, () ->
                exceptionService.confirmDisposition(TENANT, parcel.getId(),
                        "REPAIR_RETURN", null, "商家售后仓", null, OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
        assertTrue(ex.getMessage().contains("不适用于异常件"));
    }

    @Test
    void exceptionScopeState_rejectedOnReturnLine() {
        WarehouseFixture fx = newWarehouseFixture("WX02");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-XSCOPE-02");
        var order = returnService.createReturn(TENANT, new ReturnService.CreateReturnCommand(
                com.fleexspace.inbound.domain.ReturnOrder.Type.BUYER, customer.getId(),
                fx.warehouse().getId(), "RT-XSCOPE-02", null, false,
                List.of(new ReturnService.LineSpec(product.getId(), 2))), OMS_OPERATOR);
        returnService.registerArrival(TENANT, order.getId(), OPERATOR);
        Long lineId = returnService.listLines(TENANT, order.getId()).get(0).getId();
        returnService.count(TENANT, order.getId(), lineId, 0, 2, OPERATOR);
        returnService.closeCounting(TENANT, order.getId(), true, OPERATOR);
        // EXC_TO_DEFECTIVE 的 targetPart 同为 DEFECTIVE——仅靠适用部分检查会误放行，须由 scope 守卫拦截
        BizException ex = assertThrows(BizException.class, () -> returnService.processDefectivePart(
                TENANT, order.getId(), lineId, "EXC_TO_DEFECTIVE",
                fx.defectiveLocation().getId(), null, OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
        assertTrue(ex.getMessage().contains("不适用于次品部分"));
    }

    // ---------------------------------------------------------------- 自定义状态选用与停用

    @Test
    void customExceptionState_confirmWithDestination_andDisabledRejected() {
        WarehouseFixture fx = newWarehouseFixture("WX03");
        DispositionState custom = stateService.create(TENANT, "EXC_SEND_BACK_VENDOR", "退回供应商处理",
                DispositionState.ActionType.RETURN_TO_MERCHANT, DispositionState.TargetPart.DEFECTIVE,
                DispositionState.Scope.EXCEPTION_PARCEL, "EXC_VENDOR_QTY", true, 30, OPERATOR);
        assertEquals(DispositionState.Scope.EXCEPTION_PARCEL, custom.getScope());

        ExceptionParcel parcel = registerDamaged(fx, null, null, 2, "T-CUSTOM-03");
        // 状态要求去向而未提供 → 原文拦截（异常必有落点）
        BizException noDest = assertThrows(BizException.class, () ->
                exceptionService.confirmDisposition(TENANT, parcel.getId(),
                        "EXC_SEND_BACK_VENDOR", null, null, null, OPERATOR));
        assertTrue(noDest.getMessage().contains("必须指定去向"));

        ExceptionParcel closed = exceptionService.confirmDisposition(TENANT, parcel.getId(),
                "EXC_SEND_BACK_VENDOR", null, "供应商售后中心（东莞）", "协商退回", OPERATOR);
        assertEquals(ExceptionParcel.Status.CLOSED, closed.getStatus());
        assertEquals("EXC_SEND_BACK_VENDOR", closed.getDispositionCode());
        assertEquals("供应商售后中心（东莞）", closed.getDispositionDestination());

        // 停用后不可再选
        stateService.update(TENANT, custom.getId(), null, null, null, null, false, OPERATOR);
        ExceptionParcel parcel2 = registerDamaged(fx, null, null, 1, "T-CUSTOM-03B");
        BizException disabled = assertThrows(BizException.class, () ->
                exceptionService.confirmDisposition(TENANT, parcel2.getId(),
                        "EXC_SEND_BACK_VENDOR", null, "供应商售后中心（东莞）", null, OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, disabled.errorCode());
        assertTrue(disabled.getMessage().contains("已停用"));
    }
}
