package com.fleexspace.billing;

import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.PlanFeeItem;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.repo.PricingPlanRepository;
import com.fleexspace.billing.service.PricingPlanService;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.platform.service.WarningEventService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WP-07 方案生命周期：TC-WP07-001（同客户同仓同时段唯一）/ 002（无删除停用、更新路径、客户下拉口径）/
 * 003（调整仅加减乘）/ 016 ★（到期状态与计费一致 + 预警）/ 017（缩短有效期须确认）。
 */
class PlanLifecycleTest extends AbstractBillingTest {

    @Autowired
    private WarningEventService warningEventService;
    @Autowired
    private PricingPlanRepository planRepository;

    private PricingPlan draft(Customer c, WarehouseFixture fx, String code, LocalDate from, LocalDate to) {
        PricingPlan plan = new PricingPlan();
        plan.setCode(code);
        plan.setName(code + "方案");
        plan.setType(PricingPlan.Type.RECEIVABLE);
        plan.setCustomerId(c.getId());
        plan.setWarehouseId(fx.warehouse().getId());
        plan.setCurrency("USD");
        plan.setValidFrom(from);
        plan.setValidTo(to);
        return planService.createPlan(TENANT, plan, OPERATOR);
    }

    @Test
    void tc001_overlappingPlanRejectedAtCreateAndApprove() {
        var fx = newWarehouseFixture("W701");
        Customer c = newCustomer();
        approvedPlan(c, fx.warehouse(), "QS-701-A");

        // 创建期即拦截：同客户同仓时段重叠
        // 相对日期窗口（深挖九十轮附带修复跨年夹具腐烂：默认方案改相对有效期后
        // 写死 2027 窗口与默认方案重叠，断言不弱化）
        BizException ex = assertThrows(BizException.class, () -> draft(c, fx, "QS-701-B",
                LocalDate.now(), LocalDate.now().plusDays(30)));
        assertEquals(ErrorCode.PLAN_OVERLAP, ex.errorCode());

        // 不重叠时段可建
        PricingPlan ok = draft(c, fx, "QS-701-C",
                LocalDate.now().plusYears(6), LocalDate.now().plusYears(7));
        planService.approvePlan(TENANT, ok.getId(), OPERATOR);

        // 不同客户同仓同时段不受影响
        Customer other = newCustomer();
        approvedPlan(other, fx.warehouse(), "QS-701-D");
    }

    /**
     * TC-WP07-001 补强（QA 第 10 轮 S3-1）：审核与改期两条路径的重叠拒绝独立断言
     * （此前仅创建路径有断言；实现三处 assertNoOverlap 调用经 QA 读源码属实）。
     */
    @Test
    void tc001_overlapRejectedAtApproveAndUpdateValidityPaths() {
        var fx = newWarehouseFixture("W703");
        Customer c = newCustomer();

        // —— 审核路径：草稿建置时无任何方案（不重叠）；其后直存一份已生效的重叠方案
        // （模拟存量/导入数据绕过创建守卫的情形），审核时必须与创建路径同口径拒绝。
        PricingPlan draftPlan = draft(c, fx, "QS-703-A",
                LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 31));
        PricingPlan legacy = new PricingPlan();
        legacy.setTenantId(TENANT);
        legacy.setCode("QS-703-LEGACY");
        legacy.setName("QS-703-LEGACY方案");
        legacy.setType(PricingPlan.Type.RECEIVABLE);
        legacy.setCustomerId(c.getId());
        legacy.setWarehouseId(fx.warehouse().getId());
        legacy.setCurrency("USD");
        legacy.setValidFrom(LocalDate.of(2026, 3, 15));
        legacy.setValidTo(LocalDate.of(2026, 4, 15));
        legacy.setStatus(PricingPlan.Status.APPROVED);
        legacy.setCreatedBy(OPERATOR);
        legacy.setUpdatedBy(OPERATOR);
        planRepository.save(legacy);

        BizException approveEx = assertThrows(BizException.class,
                () -> planService.approvePlan(TENANT, draftPlan.getId(), OPERATOR));
        assertEquals(ErrorCode.PLAN_OVERLAP, approveEx.errorCode(),
                "审核路径错误码须与创建路径一致");
        // 拒绝后状态未变：草稿仍为草稿
        assertEquals(PricingPlan.Status.DRAFT, planService.getPlan(TENANT, draftPlan.getId()).getStatus());

        // —— 改期路径：已生效方案 C 改期改入与已生效方案 B 重叠的时段 → 同码拒绝，
        // 且 C 的有效期与状态、B 的状态均未变。
        PricingPlan planB = approvedPlan(c, fx.warehouse(), "QS-703-B", PricingPlan.Type.RECEIVABLE,
                LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 30));
        PricingPlan planC = approvedPlan(c, fx.warehouse(), "QS-703-C", PricingPlan.Type.RECEIVABLE,
                LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30));
        BizException validityEx = assertThrows(BizException.class, () -> planService.updateValidity(
                TENANT, planC.getId(), LocalDate.of(2026, 6, 15), LocalDate.of(2026, 9, 30),
                true, OPERATOR));
        assertEquals(ErrorCode.PLAN_OVERLAP, validityEx.errorCode(),
                "改期路径错误码须与创建路径一致");
        PricingPlan after = planService.getPlan(TENANT, planC.getId());
        assertEquals(LocalDate.of(2026, 9, 1), after.getValidFrom());
        assertEquals(LocalDate.of(2026, 9, 30), after.getValidTo());
        assertEquals(PricingPlan.Status.APPROVED, after.getStatus());
        assertEquals(PricingPlan.Status.APPROVED, planService.getPlan(TENANT, planB.getId()).getStatus());
    }

    @Test
    void tc002_noDeleteOrDeactivate_updateKeepsApproved_discardNeedsConfirmation() {
        var fx = newWarehouseFixture("W702");
        Customer c = newCustomer();
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-702-A");

        // 已审核方案挂载新费用项 = 更新路径：内容可改、状态保持已审核（批次 V 挂 FedEx 两线同口径）
        FeeItem item = feeItemService.createFeeItem(TENANT,
                feeItem("出库操作费", FeeItem.Category.OUTBOUND_OPERATION, FeeItem.CalcVariable.QTY),
                List.of(rule(List.of(tier(null, null, "1")))), OPERATOR);
        planService.attachFeeItem(TENANT, plan.getId(), item.getId(),
                PlanFeeItem.AdjustmentType.NONE, null, PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);
        assertEquals(PricingPlan.Status.APPROVED, planService.getPlan(TENANT, plan.getId()).getStatus());

        // 废弃须确认：未确认拦截并给出计费影响提示
        BizException ex = assertThrows(BizException.class,
                () -> planService.discardPlan(TENANT, plan.getId(), false, OPERATOR));
        assertEquals(ErrorCode.CONFIRMATION_REQUIRED, ex.errorCode());
        assertTrue(ex.getMessage().contains("未计费业务费用将按最新内容计费"));
        planService.discardPlan(TENANT, plan.getId(), true, OPERATOR);
        assertEquals(PricingPlan.Status.DISCARDED, planService.getPlan(TENANT, plan.getId()).getStatus());

        // 客户下拉口径：已有生效方案的客户不再出现在新建可选列表；废弃后重新可选
        Customer c2 = newCustomer();
        approvedPlan(c2, fx.warehouse(), "QS-702-B");
        var available = planService.customersWithoutActivePlan(TENANT, fx.warehouse().getId(), LocalDate.of(2026, 6, 1));
        assertTrue(available.stream().noneMatch(x -> x.getId().equals(c2.getId())));
        assertTrue(available.stream().anyMatch(x -> x.getId().equals(c.getId())));
    }

    @Test
    void tc003_adjustmentsAreAddSubtractMultiplyOnly() {
        // 枚举即口径：调整类型只有 NONE/ADD/SUBTRACT/MULTIPLY，无其他改价通道
        assertEquals(List.of("NONE", "ADD", "SUBTRACT", "MULTIPLY"),
                java.util.Arrays.stream(PlanFeeItem.AdjustmentType.values()).map(Enum::name).toList());
    }

    @Test
    void tc016_expiredPlanFlipsStatusAndWarns_noDisplayBillingSplit() {
        var fx = newWarehouseFixture("W716");
        Customer c = newCustomer();
        // 仅一天有效（2026-01-01），复刻批次 K2/J11 的单日方案形态
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-716-A", PricingPlan.Type.RECEIVABLE,
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 1));

        // 次日解析：状态自动流转为已过期（不出现「显示已审核却不计费」的分裂），并落预警
        var resolution = planService.resolvePlan(TENANT, c.getId(), fx.warehouse().getId(),
                PricingPlan.Type.RECEIVABLE, LocalDate.of(2026, 1, 2));
        assertEquals(PricingPlanService.ResolutionKind.EXPIRED, resolution.kind());
        assertEquals(PricingPlan.Status.EXPIRED, planService.getPlan(TENANT, plan.getId()).getStatus());
        var events = warningEventService.listByCustomer(TENANT, c.getId());
        assertTrue(events.stream().anyMatch(e -> "PLAN_EXPIRED".equals(e.getWarningType())));

        // 批量到期流转幂等：已流转的不重复计数
        assertEquals(0, planService.expirePlans(TENANT, LocalDate.of(2026, 1, 2), OPERATOR));
    }

    @Test
    void tc017_shorteningValidityNeedsImpactConfirmation() {
        var fx = newWarehouseFixture("W717");
        Customer c = newCustomer();
        // 深挖七十六轮附带修复：默认方案 validTo=2026-12-31 与
        // LocalDate.now() 重合后「缩短到今天」成无操作不触发确认
        // （日期边界缺陷）；改相对日期保证真缩短，断言不弱化。
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-717-A",
                PricingPlan.Type.RECEIVABLE,
                LocalDate.of(2026, 1, 1), LocalDate.now().plusYears(1));

        BizException ex = assertThrows(BizException.class, () -> planService.updateValidity(
                TENANT, plan.getId(), LocalDate.of(2026, 1, 1), LocalDate.now(), false, OPERATOR));
        assertEquals(ErrorCode.CONFIRMATION_REQUIRED, ex.errorCode());
        assertTrue(ex.getMessage().contains("未计费业务费用将按最新内容计费"));

        planService.updateValidity(TENANT, plan.getId(), LocalDate.of(2026, 1, 1), LocalDate.now(), true, OPERATOR);
        assertEquals(LocalDate.now(), planService.getPlan(TENANT, plan.getId()).getValidTo());
    }

    /**
     * 方案编码租户内唯一（第十九支完整性兜底服务层配合）：创建前置查重回 409 DUPLICATE_CODE，
     * 不许落库撞 DB 唯一约束回 500；口径与 DB 约束一致——不分状态（含已废弃）一律占用编码。
     */
    @Test
    void planCodeDuplicateWithinTenantRejected() {
        var fx = newWarehouseFixture("W7IG1");
        Customer c = newCustomer();
        draft(c, fx, "QS-IG-01", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31));

        // 异客户异仓、时段不构成重叠拦截——命中的只能是编码查重
        var fx2 = newWarehouseFixture("W7IG2");
        Customer other = newCustomer();
        BizException ex = assertThrows(BizException.class, () -> draft(other, fx2, "QS-IG-01",
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31)));
        assertEquals(ErrorCode.DUPLICATE_CODE, ex.errorCode());
        assertTrue(ex.getMessage().contains("QS-IG-01"), ex.getMessage());

        // 已废弃方案的编码仍被占用（编码不复用，与 uq_bl_pricing_plan_code 口径一致）
        PricingPlan first = planRepository.findByTenantId(TENANT).stream()
                .filter(p -> "QS-IG-01".equals(p.getCode())).findFirst().orElseThrow();
        planService.discardPlan(TENANT, first.getId(), true, OPERATOR);
        BizException ex2 = assertThrows(BizException.class, () -> draft(other, fx2, "QS-IG-01",
                LocalDate.of(2027, 1, 1), LocalDate.of(2027, 12, 31)));
        assertEquals(ErrorCode.DUPLICATE_CODE, ex2.errorCode());
    }

    /** 编码查重的未命中面：同租户异编码可建、异租户同编码可建（查重按租户定界）。 */
    @Test
    void planCodeDistinctOrOtherTenantPasses() {
        var fx = newWarehouseFixture("W7IG3");
        Customer c = newCustomer();
        draft(c, fx, "QS-IG-02", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31));

        Customer other = newCustomer();
        draft(other, fx, "QS-IG-03", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31));

        // 深挖二十一轮造景适配：方案创建现要求客户在租户内存在（共同锁），
        // 异租户须有自己的客户行；断言口径不变（编码查重按租户定界）。
        Customer tenant2Customer = new Customer();
        tenant2Customer.setTenantId(2L);
        tenant2Customer.setCode("5PAE-IG-T2");
        tenant2Customer.setName("异租户客户");
        tenant2Customer.setAdminAccount("ig-t2");
        tenant2Customer.setStatus(Customer.Status.ACTIVE);
        tenant2Customer = customerRepository.save(tenant2Customer);
        PricingPlan crossTenant = new PricingPlan();
        crossTenant.setCode("QS-IG-02");
        crossTenant.setName("QS-IG-02方案");
        crossTenant.setType(PricingPlan.Type.RECEIVABLE);
        crossTenant.setCustomerId(tenant2Customer.getId());
        crossTenant.setWarehouseId(fx.warehouse().getId());
        crossTenant.setCurrency("USD");
        crossTenant.setValidFrom(LocalDate.of(2026, 1, 1));
        crossTenant.setValidTo(LocalDate.of(2026, 12, 31));
        planService.createPlan(2L, crossTenant, OPERATOR);
    }
}
