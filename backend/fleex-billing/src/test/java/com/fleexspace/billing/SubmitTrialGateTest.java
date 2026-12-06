package com.fleexspace.billing;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.outbound.domain.OutboundException;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.service.OutboundService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D0007 提交校验升级（WP-09 核心）：TC-WP06-003 ★（H02 反例）+ TC-WP06-004（限制下单金额
 * 提交拦截 / 扣费复核 / 保存口径）。WP-05 的 H02 过渡门槛（仅可下单 ≤ 0 拦截）至此退役——
 * 本类全部断言按规格口径（提交按试算校验、扣负必落异常单 + 预警，不得静默穿透）。
 */
class SubmitTrialGateTest extends AbstractWp09Test {

    /** TC-WP06-003 ★ H02 反例：余额 31.6、信用 0，试算 112 的单（HEAVY×2）提交即拦截明示，不锁定不出库。 */
    @Test
    void h02CounterExample_trial112_balance316_blockedAtSubmit() {
        var fx = newWarehouseFixture("W911");
        Customer c = customerWithBalance("31.6");
        qsPlan(c, fx, "QS-911");
        Product heavy = newProduct(c, "HEAVY-911", "35", "50", "40", "30");
        stockUp(fx, c, heavy, 10, "SEED-911");

        OutboundOrder order = newOrder(fx, c, heavy, 2, "90210");
        BizException e = assertThrows(BizException.class,
                () -> outboundService.submit(TENANT, order.getId(), OMS_OPERATOR));
        assertEquals(ErrorCode.ORDERABLE_INSUFFICIENT, e.errorCode());
        // 明示：试算 112 与可下单 31.6 都写在拦截原因里（试算 = 续重封顶 100 + 燃油 10 + 操作费 2）
        assertTrue(e.getMessage().contains("112"), e.getMessage());
        assertTrue(e.getMessage().contains("31.6"), e.getMessage());
        // 未成单、未锁定：订单仍待提交，可用量分毫未动，无异常单（拦截不是异常落点）
        assertEquals(OutboundOrder.OmsStatus.PENDING_SUBMIT,
                outboundService.getOrder(TENANT, order.getId()).getOmsStatus());
        var selectable = outboundService.listSelectableProducts(TENANT, c.getId(), fx.warehouse().getId());
        assertEquals(10, selectable.stream().filter(s -> s.productId().equals(heavy.getId()))
                .findFirst().orElseThrow().availableQty());
        assertTrue(exceptionRepository.findByTenantIdAndOutboundOrderId(TENANT, order.getId()).isEmpty());
        assertAmount("31.6", balance(c));
    }

    /** TC-WP06-003 后段：提交时试算可覆盖、实扣（拆包各计一段）超试算致余额为负 → 异常单 + 预警落点，绝不静默。 */
    @Test
    void deductionBeyondTrial_negativeBalance_landsExceptionAndWarning() {
        var fx = newWarehouseFixture("W912");
        Customer c = customerWithBalance("7.5");
        c.setWarningBalance(bd("0"));
        customerRepository.save(c);
        qsPlan(c, fx, "QS-912");
        Product p = newProduct(c, "SKU-912", "0.5", "10", "8", "5");
        stockUp(fx, c, p, 10, "SEED-912");

        // 试算（合成单包裹 1kg）= 5 + 0.5 + 2 = 7.5，可下单恰好覆盖 → 提交通过
        OutboundOrder order = newOrder(fx, c, p, 2, "90210");
        var submit = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.SUBMITTED, submit.outcome(), submit.message());
        // 拆 2 包出库：实扣 = 2 包各一段 5×2 + 燃油 1 + 操作费 2 = 13.0000 → 余额 −5.5
        var wave = waveService.createManualWave(TENANT, List.of(order.getId()), OPERATOR);
        waveService.completePicking(TENANT, wave.getId(), OPERATOR);
        reviewService.inspectOrder(TENANT, order.getId(), OPERATOR);
        outboundService.pack(TENANT, order.getId(), List.of(
                new OutboundService.ParcelSpec(bd("0.5"), bd("10"), bd("8"), bd("5"), null),
                new OutboundService.ParcelSpec(bd("0.5"), bd("10"), bd("8"), bd("5"), null)), OPERATOR);
        outboundService.completeOutbound(TENANT, order.getId(), OPERATOR);

        FeeDocument doc = feeDocOf(order);
        assertAmount("13.0000", doc.getTotalAmount());
        assertAmount("-5.5000", balance(c));
        // 落点 1：OMS 可见异常单（BALANCE_NEGATIVE，OPEN）
        List<OutboundException> exceptions = exceptionRepository
                .findByTenantIdAndOutboundOrderId(TENANT, order.getId());
        assertTrue(exceptions.stream().anyMatch(x -> x.getType() == OutboundException.Type.BALANCE_NEGATIVE
                && x.getStatus() == OutboundException.Status.OPEN && x.isOmsVisible()), exceptions.toString());
        assertTrue(outboundService.omsExceptionQueue(TENANT, c.getId()).stream()
                .anyMatch(x -> x.getType() == OutboundException.Type.BALANCE_NEGATIVE));
        // 落点 2：余额预警事件（OMP 预警列表同源）
        assertTrue(warningEventService.listByCustomer(TENANT, c.getId()).stream()
                .anyMatch(w -> "BALANCE".equals(w.getWarningType())));
    }

    /** TC-WP06-004 提交侧：限制下单金额 5.00 < 试算 6.5000 → 拦截；空确认不保存、显式 0 才清除。 */
    @Test
    void orderLimit_blocksAtSubmit_andClearingRequiresExplicitZero() {
        var fx = newWarehouseFixture("W913");
        Customer c = customerWithBalance("1000");
        qsPlan(c, fx, "QS-913");
        Product p = newProduct(c, "SKU-913", "0.5", "10", "8", "5");
        stockUp(fx, c, p, 10, "SEED-913");
        customerService.updateOrderLimitAmount(TENANT, c.getId(), bd("5.00"), OPERATOR);

        OutboundOrder order = newOrder(fx, c, p, 1, "90210");
        BizException e = assertThrows(BizException.class,
                () -> outboundService.submit(TENANT, order.getId(), OMS_OPERATOR));
        assertEquals(ErrorCode.ORDER_LIMIT_EXCEEDED, e.errorCode());
        assertTrue(e.getMessage().contains("6.5"), e.getMessage());
        // 空确认（null）不保存：限制仍在，再次提交仍被拦
        customerService.updateOrderLimitAmount(TENANT, c.getId(), null, OPERATOR);
        assertThrows(BizException.class, () -> outboundService.submit(TENANT, order.getId(), OMS_OPERATOR));
        // 显式填 0 才清除限制 → 提交通过
        customerService.updateOrderLimitAmount(TENANT, c.getId(), bd("0"), OPERATOR);
        var submit = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.SUBMITTED, submit.outcome(), submit.message());
    }

    /** TC-WP06-004 扣费侧：提交后才设限制（试算未覆盖）→ 实扣 6.5000 > 5.00 在扣费环节二次复核落异常单。 */
    @Test
    void orderLimit_recheckedAtDeduction_landsException() {
        var fx = newWarehouseFixture("W914");
        Customer c = customerWithBalance("1000");
        qsPlan(c, fx, "QS-914");
        Product p = newProduct(c, "SKU-914", "0.5", "10", "8", "5");
        stockUp(fx, c, p, 10, "SEED-914");

        OutboundOrder order = newOrder(fx, c, p, 1, "90210");
        var submit = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.SUBMITTED, submit.outcome(), submit.message());
        customerService.updateOrderLimitAmount(TENANT, c.getId(), bd("5.00"), OPERATOR);
        reviewService.inspectOrder(TENANT, order.getId(), OPERATOR);
        outboundService.quickOutbound(TENANT, order.getId(), OPERATOR);

        assertAmount("6.5000", feeDocOf(order).getTotalAmount());
        assertTrue(exceptionRepository.findByTenantIdAndOutboundOrderId(TENANT, order.getId()).stream()
                .anyMatch(x -> x.getType() == OutboundException.Type.ORDER_LIMIT_EXCEEDED
                        && x.getStatus() == OutboundException.Status.OPEN && x.isOmsVisible()));
        // 货已出、费已扣（不回滚），余额正常扣减——异常单是落点不是回滚
        assertAmount("993.5000", balance(c));
    }
}
