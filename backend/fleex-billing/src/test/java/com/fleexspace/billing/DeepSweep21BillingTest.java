package com.fleexspace.billing;

import com.fleexspace.billing.domain.PlanRentTable;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.repo.PricingPlanRepository;
import com.fleexspace.billing.service.RentService;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖二十一轮·计费（backend/README §146）：① 方案重叠校验共同锁——创建/改期
 * 并发双过落出重叠方案（§144/§145 登记）；② 仓租日结分段事务——单户毒丸
 * 不再整租户回滚，失败落预警队列（异常必有落点）。TDD 先红后绿。
 */
class DeepSweep21BillingTest extends AbstractWp09Test {

    @Autowired
    private PricingPlanRepository planRepository;
    @Autowired
    private InventoryRepository inventoryRepository;

    private PricingPlan planDraft(Customer c, WarehouseFixture fx, String code,
                                  LocalDate from, LocalDate to) {
        PricingPlan plan = new PricingPlan();
        plan.setCode(code);
        plan.setName(code + "方案");
        plan.setType(PricingPlan.Type.RECEIVABLE);
        plan.setCustomerId(c.getId());
        plan.setWarehouseId(fx.warehouse().getId());
        plan.setCurrency("USD");
        plan.setValidFrom(from);
        plan.setValidTo(to);
        return plan;
    }

    /** 两路并发执行，返回 [成功数, PLAN_OVERLAP 拒绝数]；其他异常直接抛。 */
    private int[] race(Callable<?> a, Callable<?> b) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<String> fa = pool.submit(() -> {
                start.await();
                try {
                    a.call();
                    return "OK";
                } catch (BizException e) {
                    return e.errorCode().name();
                }
            });
            Future<String> fb = pool.submit(() -> {
                start.await();
                try {
                    b.call();
                    return "OK";
                } catch (BizException e) {
                    return e.errorCode().name();
                }
            });
            start.countDown();
            int ok = 0;
            int overlap = 0;
            for (Future<String> f : List.of(fa, fb)) {
                String r = f.get(60, TimeUnit.SECONDS);
                if ("OK".equals(r)) {
                    ok++;
                } else if (ErrorCode.PLAN_OVERLAP.name().equals(r)) {
                    overlap++;
                } else {
                    throw new AssertionError("并发结果非预期: " + r);
                }
            }
            return new int[]{ok, overlap};
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentCreateOverlappingPlans_exactlyOneSucceeds() throws Exception {
        var fx = newWarehouseFixture("W211C");
        for (int round = 0; round < 6; round++) {
            Customer c = newCustomer();
            String codeA = "QS-211C-A" + round;
            String codeB = "QS-211C-B" + round;
            int[] r = race(
                    () -> planService.createPlan(TENANT, planDraft(c, fx, codeA,
                            LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31)), OPERATOR),
                    () -> planService.createPlan(TENANT, planDraft(c, fx, codeB,
                            LocalDate.of(2026, 6, 1), LocalDate.of(2027, 5, 31)), OPERATOR));
            assertEquals(1, r[0], "第 " + round + " 轮并发创建重叠方案恰一成");
            assertEquals(1, r[1], "第 " + round + " 轮败者须 PLAN_OVERLAP 明示拒绝");
        }
    }

    @Test
    void concurrentValidityExpansionIntoSameSlot_exactlyOneSucceeds() throws Exception {
        var fx = newWarehouseFixture("W211V");
        Customer c = newCustomer();
        PricingPlan p = planService.createPlan(TENANT, planDraft(c, fx, "QS-211V-P",
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 3, 31)), OPERATOR);
        PricingPlan q = planService.createPlan(TENANT, planDraft(c, fx, "QS-211V-Q",
                LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31)), OPERATOR);
        // 各自单独扩入空档均合法（P→6月、Q 自6月起），同时扩则 6 月重叠
        int[] r = race(
                () -> planService.updateValidity(TENANT, p.getId(),
                        LocalDate.of(2026, 1, 1), LocalDate.of(2026, 6, 30), true, OPERATOR),
                () -> planService.updateValidity(TENANT, q.getId(),
                        LocalDate.of(2026, 6, 1), LocalDate.of(2026, 12, 31), true, OPERATOR));
        assertEquals(1, r[0], "并发改期扩入同一空档恰一成");
        assertEquals(1, r[1], "败者须 PLAN_OVERLAP 明示拒绝，不得落出重叠区间");
    }

    @Test
    void concurrentCreateVsValidityExpansion_exactlyOneSucceeds() throws Exception {
        var fx = newWarehouseFixture("W211X");
        Customer c = newCustomer();
        PricingPlan p = planService.createPlan(TENANT, planDraft(c, fx, "QS-211X-P",
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 3, 31)), OPERATOR);
        planService.approvePlan(TENANT, p.getId(), OPERATOR);
        // 改期把 P 扩到 6 月 vs 在 4–6 月新建：单独均合法，同时则重叠
        int[] r = race(
                () -> planService.updateValidity(TENANT, p.getId(),
                        LocalDate.of(2026, 1, 1), LocalDate.of(2026, 6, 30), true, OPERATOR),
                () -> planService.createPlan(TENANT, planDraft(c, fx, "QS-211X-N",
                        LocalDate.of(2026, 4, 1), LocalDate.of(2026, 6, 30)), OPERATOR));
        assertEquals(1, r[0], "创建×改期并发恰一成");
        assertEquals(1, r[1], "败者须 PLAN_OVERLAP 明示拒绝，不得落出两份重叠方案");
    }

    private static Map<Integer, java.math.BigDecimal> allMonths(String rate) {
        Map<Integer, java.math.BigDecimal> map = new HashMap<>();
        for (int m = 1; m <= 12; m++) {
            map.put(m, bd(rate));
        }
        return map;
    }

    @Test
    void dailyRent_poisonCustomerIsolated_goodCustomerStillBilled() {
        var fx = newWarehouseFixture("W211R");
        LocalDate rentDate = LocalDate.of(2026, 9, 15);

        // 正常户：方案 + 仓租表 + 在库批次
        Customer good = customerWithBalance("100");
        PricingPlan goodPlan = approvedPlan(good, fx.warehouse(), "QS-211R-G");
        rentService.saveRentTable(TENANT, goodPlan.getId(), PlanRentTable.InventoryType.PRODUCT,
                null, List.of(new RentService.TierInput(1, null, allMonths("1.0"))), OPERATOR);
        Product p = newProduct(good, "SKU-211R", "0.1", "10", "10", "10");
        inventoryService.putaway(TENANT, new com.fleexspace.inventory.service.InventoryService.PutawayCommand(
                good.getId(), fx.warehouse().getId(), p.getId(), fx.positiveLocation().getId(),
                rentDate.minusDays(2), null, Inventory.Quality.POSITIVE, 10, "TEST", "RENT-211R"), OPERATOR);

        // 毒丸户：方案客户不存在（存量坏数据），过账必失败
        long ghostCustomerId = 999_211_001L;
        PricingPlan ghostPlan = new PricingPlan();
        ghostPlan.setTenantId(TENANT);
        ghostPlan.setCode("QS-211R-GHOST");
        ghostPlan.setName("毒丸方案");
        ghostPlan.setType(PricingPlan.Type.RECEIVABLE);
        ghostPlan.setCustomerId(ghostCustomerId);
        ghostPlan.setWarehouseId(fx.warehouse().getId());
        ghostPlan.setCurrency("USD");
        ghostPlan.setValidFrom(LocalDate.of(2026, 1, 1));
        ghostPlan.setValidTo(LocalDate.of(2026, 12, 31));
        ghostPlan.setStatus(PricingPlan.Status.APPROVED);
        ghostPlan.setCreatedBy(OPERATOR);
        ghostPlan.setUpdatedBy(OPERATOR);
        ghostPlan = planRepository.save(ghostPlan);
        rentService.saveRentTable(TENANT, ghostPlan.getId(), PlanRentTable.InventoryType.PRODUCT,
                null, List.of(new RentService.TierInput(1, null, allMonths("1.0"))), OPERATOR);
        Inventory ghostRow = new Inventory();
        ghostRow.setTenantId(TENANT);
        ghostRow.setCustomerId(ghostCustomerId);
        ghostRow.setWarehouseId(fx.warehouse().getId());
        ghostRow.setProductId(p.getId());
        ghostRow.setLocationId(fx.positiveLocation().getId());
        ghostRow.setBatchNo(rentDate.minusDays(2));
        ghostRow.setQuality(Inventory.Quality.POSITIVE);
        ghostRow.setQtyTotal(10);
        ghostRow.setQtyAvailable(10);
        ghostRow.setCreatedBy(OPERATOR);
        ghostRow.setUpdatedBy(OPERATOR);
        inventoryRepository.save(ghostRow);

        // 日结不得因毒丸户整批回滚：正常户照常出单过账
        rentService.generateDailyRent(TENANT, rentDate, OPERATOR);
        var goodDocs = feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.RENT, good.getId());
        assertEquals(1, goodDocs.size(), "毒丸户不得阻断正常户仓租出单");
        assertAmount("99.99", balance(good));
        assertTrue(feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.RENT, ghostCustomerId).isEmpty(),
                "毒丸户不得落半成品费用单");

        // 失败必有落点：未处理预警恰一条（含仓租日与来源引用）
        var warnings = warningEventService.listByCustomer(TENANT, ghostCustomerId).stream()
                .filter(w -> "RENT_DAILY_FAILED".equals(w.getWarningType()) && !w.isHandled())
                .toList();
        assertEquals(1, warnings.size(), "仓租日结失败须落预警队列");
        assertTrue(warnings.get(0).getMessage().contains(String.valueOf(rentDate)),
                warnings.get(0).getMessage());

        // 重跑：正常户不重复出单/扣款，毒丸户预警不刷屏
        rentService.generateDailyRent(TENANT, rentDate, OPERATOR);
        assertEquals(1, feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.RENT, good.getId()).size());
        assertAmount("99.99", balance(good));
        assertEquals(1, warningEventService.listByCustomer(TENANT, ghostCustomerId).stream()
                .filter(w -> "RENT_DAILY_FAILED".equals(w.getWarningType()) && !w.isHandled())
                .count(), "同日重跑失败预警须去重，不得刷屏");
    }
}
