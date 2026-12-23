package com.fleexspace.billing;

import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.freight.domain.Freight;
import com.fleexspace.billing.freight.domain.FreightBand;
import com.fleexspace.billing.freight.domain.FreightMethod;
import com.fleexspace.billing.freight.domain.FreightSurcharge;
import com.fleexspace.billing.freight.domain.FreightZoneRow;
import com.fleexspace.billing.freight.domain.PlanFreight;
import com.fleexspace.billing.freight.domain.SurchargeWindow;
import com.fleexspace.billing.freight.domain.WeightUnit;
import com.fleexspace.billing.freight.repo.FreightBandRepository;
import com.fleexspace.billing.freight.repo.FreightRepository;
import com.fleexspace.billing.freight.repo.FreightSurchargeRepository;
import com.fleexspace.billing.freight.repo.FreightZoneRowRepository;
import com.fleexspace.billing.freight.repo.PlanFreightRepository;
import com.fleexspace.billing.freight.repo.SurchargeWindowRepository;
import com.fleexspace.billing.freight.service.FreightCalculationService;
import com.fleexspace.billing.freight.service.FreightFacts;
import com.fleexspace.billing.freight.service.FreightService;
import com.fleexspace.billing.repo.PricingPlanRepository;
import com.fleexspace.billing.service.CustomerCreditService;
import com.fleexspace.common.error.BizException;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.CustomerCreditLimit;
import com.fleexspace.masterdata.repo.CustomerCreditLimitRepository;
import com.fleexspace.platform.repo.WarningEventRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖十四轮·后端（backend/README §140）：计费剩余登记项评估（空包裹固定附加费/
 * 互斥组模式不一致/燃油出窗留痕）+ 调度到期任务并发幂等（方案到期/授信到期
 * 双跑不双落预警/双清零计数）。TDD 先红后绿。
 */
class DeepSweep14BillingTest extends AbstractBillingTest {

    private static final LocalDate BIZ = LocalDate.of(2026, 6, 15);

    @Autowired
    private FreightCalculationService engine;
    @Autowired
    private FreightService freightService;
    @Autowired
    private FreightRepository freightRepository;
    @Autowired
    private FreightZoneRowRepository zoneRowRepository;
    @Autowired
    private FreightBandRepository bandRepository;
    @Autowired
    private FreightSurchargeRepository surchargeRepository;
    @Autowired
    private SurchargeWindowRepository windowRepository;
    @Autowired
    private PlanFreightRepository planFreightRepository;
    @Autowired
    private PricingPlanRepository planRepository;
    @Autowired
    private WarningEventRepository warningEventRepository;
    @Autowired
    private CustomerCreditLimitRepository creditLimitRepository;
    @Autowired
    private CustomerCreditService customerCreditService;

    private Freight freight(PricingPlan plan, String channel) {
        Freight f = new Freight();
        f.setTenantId(TENANT);
        f.setName(channel);
        f.setChannelCode(channel);
        f.setMethod(FreightMethod.BAND_TOTAL);
        f.setUnitSystem(WeightUnit.KG);
        f.setDivisor(5000);
        f.setCreatedBy(OPERATOR);
        f.setUpdatedBy(OPERATOR);
        f = freightRepository.save(f);
        PlanFreight link = new PlanFreight();
        link.setTenantId(TENANT);
        link.setPlanId(plan.getId());
        link.setFreightId(f.getId());
        link.setCreatedBy(OPERATOR);
        link.setUpdatedBy(OPERATOR);
        planFreightRepository.save(link);
        FreightZoneRow row = new FreightZoneRow();
        row.setTenantId(TENANT);
        row.setFreightId(f.getId());
        row.setZoneCode("Z2");
        row.setZipFrom("90000");
        row.setZipTo("99999");
        row.setCreatedBy(OPERATOR);
        row.setUpdatedBy(OPERATOR);
        zoneRowRepository.save(row);
        FreightBand band = new FreightBand();
        band.setTenantId(TENANT);
        band.setOwnerType(FreightBand.OwnerType.FREIGHT);
        band.setOwnerId(f.getId());
        band.setZoneCode("Z2");
        band.setEndWeight(bd("10"));
        band.setPrice(bd("20"));
        band.setCreatedBy(OPERATOR);
        band.setUpdatedBy(OPERATOR);
        bandRepository.save(band);
        return f;
    }

    private FreightSurcharge surcharge(Freight f, String name, FreightSurcharge.Category category,
                                       FreightSurcharge.CalcType calcType, int sort) {
        FreightSurcharge s = new FreightSurcharge();
        s.setTenantId(TENANT);
        s.setFreightId(f.getId());
        s.setName(name);
        s.setCategory(category);
        s.setCalcType(calcType);
        s.setSortOrder(sort);
        s.setEnabled(true);
        s.setCreatedBy(OPERATOR);
        s.setUpdatedBy(OPERATOR);
        return s;
    }

    /** 空包裹：固定附加费不得凭空计收，总额 0 + warnings 明示。 */
    @Test
    void emptyParcels_fixedSurchargeNotCharged() {
        var fx = newWarehouseFixture("D1401");
        PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-D1401");
        Freight f = freight(plan, "D14-EMPTY");
        FreightSurcharge fixed = surcharge(f, "固定附加费", FreightSurcharge.Category.GENERAL,
                FreightSurcharge.CalcType.FIXED, 0);
        fixed.setAmount(bd("5"));
        surchargeRepository.save(fixed);

        var r = engine.calculate(TENANT, plan, FreightFacts.builder()
                .channelCode("D14-EMPTY").destinationZip("90210").businessDate(BIZ)
                .parcels(List.of()).build());
        assertEquals(0, BigDecimal.ZERO.compareTo(r.total()), "空包裹总额应为 0，实际 " + r.total());
        assertTrue(r.lines().isEmpty(), "空包裹不应产出计费行: " + r.lines());
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("无包裹")),
                "warnings 应明示无包裹: " + r.warnings());
    }

    /** 互斥组模式不一致：同物流费同组已存 MAX_AMOUNT，再存 PRIORITY 保存期明示拦截。 */
    @Test
    void mutexGroupModeMismatch_rejectedOnSave() {
        var fx = newWarehouseFixture("D1402");
        PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-D1402");
        Freight f = freight(plan, "D14-MUTEX");
        FreightSurcharge first = surcharge(f, "互斥甲", FreightSurcharge.Category.GENERAL,
                FreightSurcharge.CalcType.FIXED, 0);
        first.setAmount(bd("5"));
        first.setMutexGroup("G1");
        first.setMutexMode(FreightSurcharge.MutexMode.MAX_AMOUNT);
        freightService.saveSurcharge(TENANT, first, List.of(), List.of(), OPERATOR);

        FreightSurcharge second = surcharge(f, "互斥乙", FreightSurcharge.Category.GENERAL,
                FreightSurcharge.CalcType.FIXED, 1);
        second.setAmount(bd("3"));
        second.setMutexGroup("G1");
        second.setMutexMode(FreightSurcharge.MutexMode.PRIORITY);
        BizException ex = assertThrows(BizException.class,
                () -> freightService.saveSurcharge(TENANT, second, List.of(), List.of(), OPERATOR));
        assertTrue(ex.getMessage().contains("互斥组"), ex.getMessage());
    }

    /** 燃油附加费全出窗：方案级燃油维持不计（防双收口径），但 trace 须明示未实际计收。 */
    @Test
    void fuelOutOfWindow_traceStatesNotActuallyCharged() {
        var fx = newWarehouseFixture("D1403");
        PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-D1403");
        plan.setFuelPct(bd("10"));
        planRepository.save(plan);
        Freight f = freight(plan, "D14-FUEL");
        FreightSurcharge fuel = surcharge(f, "旺季燃油", FreightSurcharge.Category.FUEL,
                FreightSurcharge.CalcType.PERCENT, 0);
        fuel.setRatePct(bd("20"));
        fuel = surchargeRepository.save(fuel);
        SurchargeWindow window = new SurchargeWindow();
        window.setTenantId(TENANT);
        window.setSurchargeId(fuel.getId());
        window.setFromDate(LocalDate.of(2026, 1, 1));
        window.setToDate(LocalDate.of(2026, 1, 31));
        window.setCreatedBy(OPERATOR);
        window.setUpdatedBy(OPERATOR);
        windowRepository.save(window);

        var r = engine.calculate(TENANT, plan, FreightFacts.builder()
                .channelCode("D14-FUEL").destinationZip("90210").businessDate(BIZ)
                .parcels(List.of(new FreightFacts.Parcel(bd("1"), BigDecimal.ZERO))).build());
        assertEquals(0, BigDecimal.ZERO.compareTo(r.fuelTotal()), "出窗燃油不计且方案级维持抑制");
        assertTrue(r.trace().contains("未实际计收"), "trace 应明示燃油未实际计收: " + r.trace());
    }

    /** 方案到期双跑并发：只流转一次、只落一条 PLAN_EXPIRED 预警。 */
    @Test
    void expirePlans_concurrentDoubleRun_singleTransitionAndWarning() throws Exception {
        var fx = newWarehouseFixture("D1404");
        Customer customer = newCustomer();
        approvedPlan(customer, fx.warehouse(), "QS-D1404", PricingPlan.Type.RECEIVABLE,
                LocalDate.of(2025, 1, 1), LocalDate.of(2025, 12, 31));

        int sum = runConcurrently(() -> planService.expirePlans(TENANT, BIZ, OPERATOR));
        assertEquals(1, sum, "双跑流转计数合计应为 1");
        long warnings = warningEventRepository
                .findByTenantIdAndCustomerIdOrderByCreatedAtAsc(TENANT, customer.getId()).stream()
                .filter(e -> "PLAN_EXPIRED".equals(e.getWarningType())).count();
        assertEquals(1, warnings, "PLAN_EXPIRED 预警应恰一条");
    }

    /** 授信到期双跑并发：只清零计数一次。 */
    @Test
    void expireCreditLimits_concurrentDoubleRun_singleClear() throws Exception {
        Customer customer = newCustomer();
        CustomerCreditLimit line = new CustomerCreditLimit();
        line.setTenantId(TENANT);
        line.setCustomerId(customer.getId());
        line.setCurrency("USD");
        line.setLimitAmount(bd("100"));
        line.setExpiryDate(LocalDate.of(2026, 6, 1));
        line.setCreatedBy(OPERATOR);
        line.setUpdatedBy(OPERATOR);
        creditLimitRepository.save(line);

        int sum = runConcurrently(() -> customerCreditService.expireCreditLimits(TENANT, BIZ, OPERATOR));
        assertEquals(1, sum, "双跑清零计数合计应为 1");
        assertEquals(0, BigDecimal.ZERO.compareTo(
                creditLimitRepository.findById(line.getId()).orElseThrow().getLimitAmount()));
    }

    private interface IntCall {
        int call();
    }

    private int runConcurrently(IntCall call) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch go = new CountDownLatch(1);
            java.util.function.Supplier<Integer> task = () -> {
                ready.countDown();
                try {
                    go.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
                return call.call();
            };
            Future<Integer> a = pool.submit(task::get);
            Future<Integer> b = pool.submit(task::get);
            ready.await(10, TimeUnit.SECONDS);
            go.countDown();
            return a.get(60, TimeUnit.SECONDS) + b.get(60, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
    }
}
