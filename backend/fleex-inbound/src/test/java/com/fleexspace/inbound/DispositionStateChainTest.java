package com.fleexspace.inbound;

import com.fleexspace.common.error.BizException;
import com.fleexspace.inbound.domain.DispositionState;
import com.fleexspace.inbound.domain.ReturnLine;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.repo.ReturnLineRepository;
import com.fleexspace.inbound.repo.ReturnOrderRepository;
import com.fleexspace.inbound.service.DispositionStateService;
import com.fleexspace.inbound.service.ReturnService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D0010 处置状态数据化（用户 2026-12-08 定案）：状态集为可配置数据、不写死枚举——
 * ① 首访懒种子三内置态（全新入库/返修商家/弃置，动作与计费标识绑定正确）；
 * ② 自定义状态可新增（代码唯一/格式校验），停用后解析拦截；
 * ③ 返修商家全链：清点次品 → REPAIR_RETURN 处置 → RPR 单号 + 去向留痕 + 单据完成；
 * ④ 弃置不可直接处置（指向销毁三段）；未知状态代码原文拦截。
 */
class DispositionStateChainTest extends AbstractInboundTest {

    @Autowired
    private DispositionStateService stateService;
    @Autowired
    private ReturnService returnService;
    @Autowired
    private ReturnLineRepository returnLineRepository;
    @Autowired
    private ReturnOrderRepository returnOrderRepository;

    @Test
    void seeds_threeBuiltIns_withActionsAndBillingBindings() {
        // 模块测试共用租户、其他用例可能已建自定义状态——只断言退货面三内置态本身（按 code 取）；
        // 异常件面另有内置四态（scope 分子集，见 ExceptionParcelDispositionDataTest），此处按面过滤
        List<DispositionState> builtIns = stateService.list(TENANT).stream()
                .filter(DispositionState::isBuiltIn)
                .filter(s -> s.getScope() == DispositionState.Scope.RETURN_LINE).toList();
        assertEquals(3, builtIns.size());
        DispositionState brandNew = builtIns.stream().filter(s -> s.getCode().equals("BRAND_NEW"))
                .findFirst().orElseThrow();
        assertEquals(DispositionState.ActionType.PUTAWAY_POSITIVE, brandNew.getActionType());
        assertEquals(DispositionState.TargetPart.GOOD, brandNew.getTargetPart());
        assertEquals(null, brandNew.getBillingAction());
        DispositionState repair = builtIns.stream().filter(s -> s.getCode().equals("REPAIR_RETURN"))
                .findFirst().orElseThrow();
        assertEquals(DispositionState.ActionType.RETURN_TO_MERCHANT, repair.getActionType());
        assertEquals("REPAIR_QTY", repair.getBillingAction());
        assertTrue(repair.isDestinationRequired());
        DispositionState dispose = builtIns.stream().filter(s -> s.getCode().equals("DISPOSE"))
                .findFirst().orElseThrow();
        assertEquals(DispositionState.ActionType.DISPOSE, dispose.getActionType());
        assertEquals("DISPOSED_QTY", dispose.getBillingAction());
        assertTrue(dispose.isBuiltIn());
    }

    @Test
    void customState_createDuplicateAndDisable() {
        DispositionState created = stateService.create(TENANT, "GRADE_B_STOCK", "B 级品入库",
                DispositionState.ActionType.PUTAWAY_DEFECTIVE, DispositionState.TargetPart.DEFECTIVE,
                "GRADE_B_QTY", false, 10, OPERATOR);
        assertTrue(!created.isBuiltIn());
        assertEquals("GRADE_B_QTY", created.getBillingAction());

        BizException dup = assertThrows(BizException.class, () -> stateService.create(TENANT,
                "GRADE_B_STOCK", "重复", DispositionState.ActionType.PUTAWAY_DEFECTIVE,
                DispositionState.TargetPart.DEFECTIVE, null, false, 11, OPERATOR));
        assertTrue(dup.getMessage().contains("已存在"));

        BizException badCode = assertThrows(BizException.class, () -> stateService.create(TENANT,
                "bad-code", "坏代码", DispositionState.ActionType.PUTAWAY_DEFECTIVE,
                DispositionState.TargetPart.DEFECTIVE, null, false, 11, OPERATOR));
        assertTrue(badCode.getMessage().contains("大写蛇形"));

        stateService.update(TENANT, created.getId(), null, null, null, null, false, OPERATOR);
        BizException disabled = assertThrows(BizException.class,
                () -> stateService.resolve(TENANT, "GRADE_B_STOCK"));
        assertTrue(disabled.getMessage().contains("已停用"));
    }

    private ReturnOrder countedReturn(WarehouseFixture fx, Customer customer, Product product,
                                      String trackingNo, int good, int defective) {
        ReturnOrder order = returnService.createReturn(TENANT, new ReturnService.CreateReturnCommand(
                ReturnOrder.Type.BUYER, customer.getId(), fx.warehouse().getId(), trackingNo,
                null, false, List.of(new ReturnService.LineSpec(product.getId(), good + defective))), OMS_OPERATOR);
        returnService.registerArrival(TENANT, order.getId(), OPERATOR);
        Long lineId = returnService.listLines(TENANT, order.getId()).get(0).getId();
        returnService.count(TENANT, order.getId(), lineId, good, defective, OPERATOR);
        returnService.closeCounting(TENANT, order.getId(), true, OPERATOR);
        return order;
    }

    @Test
    void repairReturn_fullChain_traceAndCompletion() {
        WarehouseFixture fx = newWarehouseFixture("WR01");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-RPR-1");
        ReturnOrder order = countedReturn(fx, customer, product, "RT-RPR-1", 1, 3);
        Long lineId = returnService.listLines(TENANT, order.getId()).get(0).getId();
        returnService.processGoodPart(TENANT, order.getId(), lineId, fx.positiveLocation().getId(), OPERATOR);

        // 去向缺失先行拦截（返修必有落点）
        BizException noDest = assertThrows(BizException.class, () -> returnService.processDefectivePart(
                TENANT, order.getId(), lineId, "REPAIR_RETURN", null, null, OPERATOR));
        assertTrue(noDest.getMessage().contains("去向") || noDest.getMessage().contains("落点"));

        returnService.processDefectivePart(TENANT, order.getId(), lineId, "REPAIR_RETURN", null,
                "商家售后仓（深圳）", OPERATOR);
        ReturnLine line = returnLineRepository.findByTenantIdAndId(TENANT, lineId).orElseThrow();
        assertEquals("REPAIR_RETURN", line.getDefectiveDispositionCode());
        assertTrue(line.getDispositionDocNo().startsWith("RPR"), "返修出仓须生成 RPR 单号留痕");
        assertEquals("商家售后仓（深圳）", line.getDispositionDestination());
        assertTrue(line.isDefectiveProcessed());
        assertEquals(ReturnOrder.Status.PROCESSED,
                returnOrderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow().getStatus());
    }

    @Test
    void disposeDirectAndUnknownCode_blocked() {
        WarehouseFixture fx = newWarehouseFixture("WR02");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-RPR-2");
        ReturnOrder order = countedReturn(fx, customer, product, "RT-RPR-2", 0, 2);
        Long lineId = returnService.listLines(TENANT, order.getId()).get(0).getId();

        BizException dispose = assertThrows(BizException.class, () -> returnService.processDefectivePart(
                TENANT, order.getId(), lineId, "DISPOSE", fx.defectiveLocation().getId(), "废弃物处理", OPERATOR));
        assertTrue(dispose.getMessage().contains("requestDestruction"), "弃置须指向销毁三段链");

        BizException unknown = assertThrows(BizException.class, () -> returnService.processDefectivePart(
                TENANT, order.getId(), lineId, "NO_SUCH_STATE", null, null, OPERATOR));
        assertTrue(unknown.getMessage().contains("处置状态不存在"));
    }
}
