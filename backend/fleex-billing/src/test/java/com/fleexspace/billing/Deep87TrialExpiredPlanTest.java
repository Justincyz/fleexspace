// 文件说明：深挖八十七轮回归测试，验证 QA176 缺陷 D-176-02 修复——
// 报价方案已到期（状态仍已审核）时运费试算不得回 500，须明示
// 方案已到期、试算金额为 0（与实扣同口径）；到期流转+预警落点
// 不丢（写路径/调度仍流转）。
// 来源：qa/reports/QA核验报告-第176轮-深挖八十六轮黑盒.md。
package com.fleexspace.billing;

import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.freight.service.BillingTrialService;
import com.fleexspace.billing.freight.service.FreightFacts;
import com.fleexspace.billing.service.FeeFacts;
import com.fleexspace.billing.service.PricingPlanService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.platform.service.WarningEventService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖八十七轮：QA176 缺陷 D-176-02 修复（跨年实证）。
 * 演示种子方案 DEV-QS-001 有效期止 2026-12-31，2027-01-01 起
 * 试算业务日已过止日、方案状态仍 APPROVED 时，
 * BillingTrialService 只读事务内 resolvePlan 尝试 markExpired
 * 写流转（行锁+落预警），只读事务写失败 → HTTP 500，Cucumber
 * 12 例试算步全红。
 * 裁定口径：只读事务内不做到期写流转（流转留给写路径/到期
 * 调度，异常落点不丢），解析仍回 EXPIRED；试算明示「方案已
 * 到期」并按实扣同口径降级 0 元，不回 500、不静默当无方案。
 */
class Deep87TrialExpiredPlanTest extends AbstractBillingTest {

    @Autowired
    private BillingTrialService trialService;
    @Autowired
    private WarningEventService warningEventService;

    @Test
    void trialOutboundWithExpiredApprovedPlanExplicitZeroNot500() {
        var fx = newWarehouseFixture("W871");
        Customer c = newCustomer();
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-871-A",
                PricingPlan.Type.RECEIVABLE,
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31));

        var trial = trialService.trialOutbound(TENANT,
                FeeFacts.builder().customerId(c.getId())
                        .warehouseId(fx.warehouse().getId())
                        .businessDate(LocalDate.of(2027, 1, 1))
                        .channelCode("USPS").qty(1).build(),
                FreightFacts.builder().customerId(c.getId())
                        .warehouseId(fx.warehouse().getId())
                        .businessDate(LocalDate.of(2027, 1, 1))
                        .channelCode("USPS").destinationZip("90210")
                        .parcels(List.of(new FreightFacts.Parcel(
                                new BigDecimal("0.5"), BigDecimal.ZERO)))
                        .pieceQty(1).build());

        assertEquals(0, trial.total().compareTo(BigDecimal.ZERO),
                "无生效方案试算金额为 0（与实扣同口径）");
        assertTrue(trial.warnings().stream().anyMatch(w ->
                        w.contains("QS-871-A") && w.contains("到期")),
                "试算须明示方案已到期，不得静默当无方案：" + trial.warnings());

        // 只读试算不做写流转；到期流转+预警落点由调度/写路径补齐
        assertEquals(PricingPlan.Status.APPROVED,
                planService.getPlan(TENANT, plan.getId()).getStatus());
        assertTrue(planService.expirePlans(TENANT,
                LocalDate.of(2027, 1, 1), OPERATOR) >= 1,
                "到期调度补齐流转（租户级批量，同库其他到期方案一并计）");
        assertEquals(PricingPlan.Status.EXPIRED,
                planService.getPlan(TENANT, plan.getId()).getStatus());
        assertTrue(warningEventService.listByCustomer(TENANT, c.getId())
                .stream().anyMatch(e -> "PLAN_EXPIRED".equals(e.getWarningType())),
                "到期预警落点不丢");
    }

    @Test
    void trialInboundWithExpiredApprovedPlanExplicitZeroNot500() {
        var fx = newWarehouseFixture("W872");
        Customer c = newCustomer();
        approvedPlan(c, fx.warehouse(), "QS-872-A",
                PricingPlan.Type.RECEIVABLE,
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31));

        var trial = trialService.trialInbound(TENANT,
                FeeFacts.builder().customerId(c.getId())
                        .warehouseId(fx.warehouse().getId())
                        .businessDate(LocalDate.of(2027, 1, 1))
                        .qty(1).build());

        assertEquals(0, trial.total().compareTo(BigDecimal.ZERO));
        assertTrue(trial.warnings().stream().anyMatch(w ->
                        w.contains("QS-872-A") && w.contains("到期")),
                "入库试算须明示方案已到期：" + trial.warnings());
    }

    @Test
    void resolvePlanInWritePathStillFlipsExpiredAndWarns() {
        // 写路径解析口径不变（TC-WP07-016）：状态自动流转+预警，
        // 不出现「显示已审核却不计费」分裂。
        var fx = newWarehouseFixture("W873");
        Customer c = newCustomer();
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-873-A",
                PricingPlan.Type.RECEIVABLE,
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31));

        var resolution = planService.resolvePlan(TENANT, c.getId(),
                fx.warehouse().getId(), PricingPlan.Type.RECEIVABLE,
                LocalDate.of(2027, 1, 1));
        assertEquals(PricingPlanService.ResolutionKind.EXPIRED, resolution.kind());
        assertEquals(PricingPlan.Status.EXPIRED,
                planService.getPlan(TENANT, plan.getId()).getStatus());
    }
}
