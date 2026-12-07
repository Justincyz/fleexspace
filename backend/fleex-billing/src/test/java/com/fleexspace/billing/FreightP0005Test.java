package com.fleexspace.billing;

import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.freight.domain.Freight;
import com.fleexspace.billing.freight.domain.FreightBand;
import com.fleexspace.billing.freight.domain.FreightMethod;
import com.fleexspace.billing.freight.domain.FreightSurcharge;
import com.fleexspace.billing.freight.domain.FreightTemplate;
import com.fleexspace.billing.freight.domain.FreightZoneParam;
import com.fleexspace.billing.freight.domain.FreightZoneRow;
import com.fleexspace.billing.freight.domain.PlanFreight;
import com.fleexspace.billing.freight.domain.VolumetricTriggerMode;
import com.fleexspace.billing.freight.domain.WeightUnit;
import com.fleexspace.billing.freight.domain.ZoneMatchType;
import com.fleexspace.billing.freight.repo.FreightBandRepository;
import com.fleexspace.billing.freight.repo.FreightRepository;
import com.fleexspace.billing.freight.repo.FreightSurchargeRepository;
import com.fleexspace.billing.freight.repo.FreightZoneParamRepository;
import com.fleexspace.billing.freight.repo.FreightZoneRowRepository;
import com.fleexspace.billing.freight.repo.PlanFreightRepository;
import com.fleexspace.billing.freight.service.BillingWeights;
import com.fleexspace.billing.freight.service.FreightCalculationService;
import com.fleexspace.billing.freight.service.FreightFacts;
import com.fleexspace.billing.freight.service.FreightService;
import com.fleexspace.billing.freight.service.FreightTemplateService;
import com.fleexspace.billing.freight.service.ZoneMatcher;
import com.fleexspace.billing.freight.service.ZoneSchemeService;
import com.fleexspace.masterdata.domain.Customer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P0005 实现轮机制测试（规格 §7.4/§7.6）：计费重管线（触发四选一/进位步长/最低计费重两承载）
 * 与分区三方式匹配。只验机制灵活性，不钉单一供应商价格为标准（补丁单批准后接续口径）；
 * 供应商口径仅作机制参数来源注记（云途新西兰倍数触发、USPS 体积阈值、澳华实重阈值、美系 AHS 最低计费重）。
 */
class FreightP0005Test extends AbstractBillingTest {

    private static final LocalDate BIZ = LocalDate.of(2026, 6, 15);

    @Autowired
    private FreightCalculationService engine;
    @Autowired
    private FreightRepository freightRepository;
    @Autowired
    private FreightZoneRowRepository zoneRowRepository;
    @Autowired
    private FreightBandRepository bandRepository;
    @Autowired
    private FreightZoneParamRepository paramRepository;
    @Autowired
    private FreightSurchargeRepository surchargeRepository;
    @Autowired
    private PlanFreightRepository planFreightRepository;
    @Autowired
    private FreightService freightService;
    @Autowired
    private FreightTemplateService templateService;
    @Autowired
    private ZoneSchemeService zoneSchemeService;
    @Autowired
    private com.fleexspace.billing.freight.service.BillingTrialService trialService;

    // ---------- 夹具（与 FreightEngineTest 同风格：仓储层直建） ----------

    private Freight freight(PricingPlan plan, String name, String channel, FreightMethod method,
                            WeightUnit unit, int divisor, boolean carry) {
        Freight f = new Freight();
        f.setTenantId(TENANT);
        f.setName(name);
        f.setChannelCode(channel);
        f.setMethod(method);
        f.setUnitSystem(unit);
        f.setDivisor(divisor);
        f.setWeightCarry(carry);
        f.setCreatedBy(OPERATOR);
        f.setUpdatedBy(OPERATOR);
        f = freightRepository.save(f);
        if (plan != null) {
            PlanFreight link = new PlanFreight();
            link.setTenantId(TENANT);
            link.setPlanId(plan.getId());
            link.setFreightId(f.getId());
            link.setCreatedBy(OPERATOR);
            link.setUpdatedBy(OPERATOR);
            planFreightRepository.save(link);
        }
        return f;
    }

    private void zoneRow(Freight f, String zone, ZoneMatchType type, String from, String to,
                         List<String> values, int sort) {
        FreightZoneRow row = new FreightZoneRow();
        row.setTenantId(TENANT);
        row.setFreightId(f.getId());
        row.setZoneCode(zone);
        row.setMatchType(type);
        row.setZipFrom(from);
        row.setZipTo(to);
        if (values != null) {
            row.setListValues(values);
        }
        row.setSortOrder(sort);
        row.setCreatedBy(OPERATOR);
        row.setUpdatedBy(OPERATOR);
        zoneRowRepository.save(row);
    }

    private void zone(Freight f, String zone, String from, String to, int sort) {
        zoneRow(f, zone, ZoneMatchType.RANGE, from, to, null, sort);
    }

    private void band(Freight f, String zone, String end, String price) {
        FreightBand b = new FreightBand();
        b.setTenantId(TENANT);
        b.setOwnerType(FreightBand.OwnerType.FREIGHT);
        b.setOwnerId(f.getId());
        b.setZoneCode(zone);
        b.setEndWeight(bd(end));
        b.setPrice(bd(price));
        b.setCreatedBy(OPERATOR);
        b.setUpdatedBy(OPERATOR);
        bandRepository.save(b);
    }

    private void formulaParam(Freight f, String zone, String baseFee, String unitPrice) {
        FreightZoneParam p = new FreightZoneParam();
        p.setTenantId(TENANT);
        p.setOwnerType(FreightBand.OwnerType.FREIGHT);
        p.setOwnerId(f.getId());
        p.setZoneCode(zone);
        if (baseFee != null) {
            p.setBaseFee(bd(baseFee));
        }
        if (unitPrice != null) {
            p.setUnitPrice(bd(unitPrice));
        }
        p.setCreatedBy(OPERATOR);
        p.setUpdatedBy(OPERATOR);
        paramRepository.save(p);
    }

    private FreightSurcharge surcharge(Freight f, String name, String fixedAmount, int sort) {
        FreightSurcharge s = new FreightSurcharge();
        s.setTenantId(TENANT);
        s.setFreightId(f.getId());
        s.setName(name);
        s.setCategory(FreightSurcharge.Category.GENERAL);
        s.setCalcType(FreightSurcharge.CalcType.FIXED);
        s.setAmount(bd(fixedAmount));
        s.setSortOrder(sort);
        s.setEnabled(true);
        s.setCreatedBy(OPERATOR);
        s.setUpdatedBy(OPERATOR);
        return surchargeRepository.save(s);
    }

    private FreightFacts facts(String channel, String zip, FreightFacts.Parcel... parcels) {
        return FreightFacts.builder().channelCode(channel).destinationZip(zip)
                .businessDate(BIZ).parcels(List.of(parcels)).pieceQty(1).build();
    }

    private FreightFacts.Parcel parcel(String kg, String cm3) {
        return new FreightFacts.Parcel(bd(kg), bd(cm3));
    }

    private void assertAmount(String expected, BigDecimal actual) {
        assertEquals(0, bd(expected).compareTo(actual), "期望 " + expected + " 实际 " + actual);
    }

    private Freight formulaFreight(String channel, int divisor, String unitPrice) {
        Freight f = freight(null, "P5-" + channel, channel, FreightMethod.FORMULA, WeightUnit.KG, divisor, false);
        zone(f, "Z1", "00000", "99999", 0);
        formulaParam(f, "Z1", "0", unitPrice);
        return f;
    }

    // ---------- P5-01 倍数阈值（云途新西兰式：体积重 ≥ 实重 2 倍才按体积重，除数 6000） ----------

    @Test
    void p5_01_multipleThreshold_boundary_exactly2x_applies_belowDoesNot() {
        Freight f = formulaFreight("P5NZ", 6000, "10");
        f.setVolumetricTriggerMode(VolumetricTriggerMode.MULTIPLE_THRESHOLD);
        f.setVolumetricMultipleThreshold(bd("2.0"));
        freightRepository.save(f);
        PricingPlan plan = planAttached(f);

        // 体积重 1.999 < 实重 1 × 2 → 按实重 1 → 10 × 1
        var below = engine.calculate(TENANT, plan, facts("P5NZ", "90210", parcel("1", "11994")));
        assertAmount("10.0000", below.total());
        assertAmount("1", below.parcelCalcs().get(0).billingWeight());
        // 体积重恰 2.000 = 实重 × 2.0（临界含等号）→ 按体积重 2 → 10 × 2
        var exact = engine.calculate(TENANT, plan, facts("P5NZ", "90210", parcel("1", "12000")));
        assertAmount("20.0000", exact.total());
        assertAmount("2", exact.parcelCalcs().get(0).billingWeight());
        assertTrue(exact.trace().contains("倍数阈值"), exact.trace());
        // 体积重 6 < 实重 5 × 2 = 10 → 按实重 5（泡货未达倍数线不被体积重抬价）
        var heavy = engine.calculate(TENANT, plan, facts("P5NZ", "90210", parcel("5", "36000")));
        assertAmount("50.0000", heavy.total());
        assertAmount("5", heavy.parcelCalcs().get(0).billingWeight());
    }

    // ---------- P5-02 体积阈值（KG 制 cm³ 口径 + LB 制 1728in³ 口径） ----------

    @Test
    void p5_02_volumeThreshold_kgCm3_and_lbIn3() {
        Freight f = formulaFreight("P5VOL", 5000, "2");
        f.setVolumetricTriggerMode(VolumetricTriggerMode.VOLUME_THRESHOLD);
        f.setVolumetricVolumeThreshold(bd("100000"));
        freightRepository.save(f);
        PricingPlan plan = planAttached(f);

        // 体积 99999 ≤ 阈值 100000 → 不触发：体积重 19.9998 不参与，计费重 = 实重 1
        var under = engine.calculate(TENANT, plan, facts("P5VOL", "90210", parcel("1", "99999")));
        assertAmount("2.0000", under.total());
        // 体积 100001 > 阈值 → 触发取大：计费重 = 20.0002 → 2 × 20.0002
        var over = engine.calculate(TENANT, plan, facts("P5VOL", "90210", parcel("1", "100001")));
        assertAmount("40.0004", over.total());
        assertTrue(over.trace().contains("体积阈值"), over.trace());

        // LB 制体积阈值按 in³ 比较（USPS 式 1728in³）：28300cm³ ≈ 1726.97in³ 不触发；28333cm³ ≈ 1728.99in³ 触发
        var underLb = BillingWeights.pipeline(bd("0.45359237"), bd("28300"), WeightUnit.LB, 166,
                VolumetricTriggerMode.VOLUME_THRESHOLD, bd("1728"), null, null, null, false, null);
        assertFalse(underLb.triggerApplied(), underLb.triggerDesc());
        var overLb = BillingWeights.pipeline(bd("0.45359237"), bd("28333"), WeightUnit.LB, 166,
                VolumetricTriggerMode.VOLUME_THRESHOLD, bd("1728"), null, null, null, false, null);
        assertTrue(overLb.triggerApplied(), overLb.triggerDesc());
    }

    // ---------- P5-03 实重阈值（澳华式：实重 > 3kg 才取大） ----------

    @Test
    void p5_03_actualWeightThreshold_aboveOnly() {
        Freight f = formulaFreight("P5ACT", 5000, "1");
        f.setVolumetricTriggerMode(VolumetricTriggerMode.ACTUAL_WEIGHT_THRESHOLD);
        f.setVolumetricActualThreshold(bd("3"));
        freightRepository.save(f);
        PricingPlan plan = planAttached(f);

        // 实重恰 3（不 > 3）→ 不触发：体积重 10 不参与，计费重 = 3
        var atLine = engine.calculate(TENANT, plan, facts("P5ACT", "90210", parcel("3", "50000")));
        assertAmount("3.0000", atLine.total());
        // 实重 3.5 > 3 → 触发取大：计费重 = max(3.5, 10) = 10
        var over = engine.calculate(TENANT, plan, facts("P5ACT", "90210", parcel("3.5", "50000")));
        assertAmount("10.0000", over.total());
        assertTrue(over.trace().contains("实重阈值"), over.trace());
    }

    // ---------- P5-04 进位步长四档 + 步长覆盖二值开关 + 旧口径不迁移 ----------

    @Test
    void p5_04_carrySteps_half_tenth_gram_integer_andLegacy() {
        assertStep("P5S05", "0.5", "1.2", "1.5000");
        assertStep("P5S01", "0.1", "1.23", "1.3000");
        assertStep("P5S0001", "0.001", "1.2345", "1.2350");
        // 步长 = 1 且二值开关关：以步长为准（覆盖开关），1.2 → 2
        assertStep("P5S1", "1", "1.2", "2.0000");
        // 旧口径：无步长 + 开关关 → 不进位，逐值与 WP-08 一致
        Freight legacy = formulaFreight("P5LEG", 5000, "1");
        PricingPlan plan = planAttached(legacy);
        var r = engine.calculate(TENANT, plan, facts("P5LEG", "90210", parcel("1.2", "0")));
        assertAmount("1.2000", r.total());
    }

    private void assertStep(String channel, String step, String actualKg, String expectedTotal) {
        Freight f = formulaFreight(channel, 5000, "1");
        f.setCarryStep(bd(step));
        freightRepository.save(f);
        PricingPlan plan = planAttached(f);
        var r = engine.calculate(TENANT, plan, facts(channel, "90210", parcel(actualKg, "0")));
        assertAmount(expectedTotal, r.total());
        assertTrue(r.trace().contains("进位步长 " + new BigDecimal(step).toPlainString()), r.trace());
    }

    // ---------- P5-05 物流费级最低计费重 ----------

    @Test
    void p5_05_freightLevelMinBillingWeight_raisesBand() {
        Freight f = freight(null, "P5-MIN", "P5MIN", FreightMethod.BAND_TOTAL, WeightUnit.KG, 5000, false);
        zone(f, "Z1", "00000", "99999", 0);
        band(f, "Z1", "1", "5");
        band(f, "Z1", "50", "20");
        f.setMinBillingWeight(bd("40"));
        freightRepository.save(f);
        PricingPlan plan = planAttached(f);

        var r = engine.calculate(TENANT, plan, facts("P5MIN", "90210", parcel("10", "0")));
        assertAmount("40", r.parcelCalcs().get(0).billingWeight());
        assertAmount("20.0000", r.total());
        assertTrue(r.trace().contains("物流费级最低计费重=40"), r.trace());
    }

    // ---------- P5-06 附加费携带最低计费重（美系 AHS 式） ----------

    @Test
    void p5_06_surchargeCarriedMinBillingWeight_rewritesPipeline() {
        Freight f = freight(null, "P5-AHS", "P5AHS", FreightMethod.BAND_TOTAL, WeightUnit.LB, 166, false);
        zone(f, "Z1", "00000", "99999", 0);
        band(f, "Z1", "10", "8");
        band(f, "Z1", "40", "25");
        FreightSurcharge ahs = surcharge(f, "AHS超大处理费", "4.25", 0);
        ahs.setMinBillingWeight(bd("40"));
        surchargeRepository.save(ahs);
        PricingPlan plan = planAttached(f);

        // 实重 10lb：无携带最低时落 (0,10] 段 8；附加费命中携带 40 → 管线②改写 → 落 (10,40] 段 25
        var r = engine.calculate(TENANT, plan, facts("P5AHS", "90210", parcel("4.5359237", "0")));
        assertAmount("40", r.parcelCalcs().get(0).billingWeight());
        assertAmount("29.2500", r.total());
        assertTrue(r.trace().contains("最低计费重改写") && r.trace().contains("AHS超大处理费"), r.trace());
    }

    // ---------- P5-07 互斥组：胜出项携带生效、被裁项不生效 ----------

    @Test
    void p5_07_mutexWinnerCarriesMin_loserDoesNot() {
        // 取大裁决：$10 项胜出携带 40 → 计费重 40（不是被裁 $6 项的 90）
        Freight fa = freight(null, "P5-MUXA", "P5MUXA", FreightMethod.BAND_TOTAL, WeightUnit.LB, 166, false);
        zone(fa, "Z1", "00000", "99999", 0);
        band(fa, "Z1", "10", "8");
        band(fa, "Z1", "40", "25");
        band(fa, "Z1", "100", "60");
        FreightSurcharge win = surcharge(fa, "AHS-重量级", "10", 0);
        win.setMutexGroup("AHS");
        win.setMutexMode(FreightSurcharge.MutexMode.MAX_AMOUNT);
        win.setMutexSeq(1);
        win.setMinBillingWeight(bd("40"));
        surchargeRepository.save(win);
        FreightSurcharge lose = surcharge(fa, "AHS-尺寸级", "6", 1);
        lose.setMutexGroup("AHS");
        lose.setMutexMode(FreightSurcharge.MutexMode.MAX_AMOUNT);
        lose.setMutexSeq(2);
        lose.setMinBillingWeight(bd("90"));
        surchargeRepository.save(lose);
        PricingPlan planA = planAttached(fa);

        var ra = engine.calculate(TENANT, planA, facts("P5MUXA", "90210", parcel("4.5359237", "0")));
        assertAmount("40", ra.parcelCalcs().get(0).billingWeight());
        assertAmount("35.0000", ra.total()); // 段价 25 + 胜出项 10
        assertTrue(ra.trace().contains("裁掉") && ra.trace().contains("AHS-尺寸级"), ra.trace());

        // 优先级裁决：序号 1 的 $6 项胜出携带 90 → 计费重 90
        Freight fb = freight(null, "P5-MUXB", "P5MUXB", FreightMethod.BAND_TOTAL, WeightUnit.LB, 166, false);
        zone(fb, "Z1", "00000", "99999", 0);
        band(fb, "Z1", "10", "8");
        band(fb, "Z1", "40", "25");
        band(fb, "Z1", "100", "60");
        FreightSurcharge first = surcharge(fb, "AHS-尺寸级", "6", 0);
        first.setMutexGroup("AHS");
        first.setMutexMode(FreightSurcharge.MutexMode.PRIORITY);
        first.setMutexSeq(1);
        first.setMinBillingWeight(bd("90"));
        surchargeRepository.save(first);
        FreightSurcharge second = surcharge(fb, "AHS-重量级", "10", 1);
        second.setMutexGroup("AHS");
        second.setMutexMode(FreightSurcharge.MutexMode.PRIORITY);
        second.setMutexSeq(2);
        second.setMinBillingWeight(bd("40"));
        surchargeRepository.save(second);
        PricingPlan planB = planAttached(fb);

        var rb = engine.calculate(TENANT, planB, facts("P5MUXB", "90210", parcel("4.5359237", "0")));
        assertAmount("90", rb.parcelCalcs().get(0).billingWeight());
        assertAmount("66.0000", rb.total()); // 段价 60 + 胜出项 6
    }

    // ---------- P5-08 分区前缀：前缀 > 区间、长前缀优先、字母前缀 ----------

    @Test
    void p5_08_zonePrefix_beatsRange_longerFirst_letterPrefix() {
        Freight f = freight(null, "P5-PFX", "P5PFX", FreightMethod.BAND_TOTAL, WeightUnit.KG, 5000, false);
        zone(f, "Z1", "90000", "99999", 0);
        zoneRow(f, "ZP", ZoneMatchType.PREFIX, "902", null, null, 1);
        zoneRow(f, "ZA", ZoneMatchType.PREFIX, "90", null, null, 2);
        zoneRow(f, "ZUK", ZoneMatchType.PREFIX, "IV", null, null, 3);
        band(f, "Z1", "5", "100");
        band(f, "ZP", "5", "30");
        band(f, "ZA", "5", "40");
        band(f, "ZUK", "5", "50");
        PricingPlan plan = planAttached(f);

        var r1 = engine.calculate(TENANT, plan, facts("P5PFX", "90210", parcel("1", "0")));
        assertEquals("ZP", r1.zoneCode());
        assertAmount("30.0000", r1.total());
        assertTrue(r1.trace().contains("匹配方式=PREFIX"), r1.trace());
        // 仅短前缀与区间同时命中 → 前缀优先于区间
        var r2 = engine.calculate(TENANT, plan, facts("P5PFX", "90310", parcel("1", "0")));
        assertEquals("ZA", r2.zoneCode());
        assertAmount("40.0000", r2.total());
        // 无前缀命中 → 回落区间
        var r3 = engine.calculate(TENANT, plan, facts("P5PFX", "91000", parcel("1", "0")));
        assertEquals("Z1", r3.zoneCode());
        assertAmount("100.0000", r3.total());
        // 英邮编字母前缀
        var r4 = engine.calculate(TENANT, plan, facts("P5PFX", "IV27", parcel("1", "0")));
        assertEquals("ZUK", r4.zoneCode());
        assertAmount("50.0000", r4.total());
    }

    // ---------- P5-09 分区清单：清单精确 > 前缀 > 区间 ----------

    @Test
    void p5_09_zoneList_beatsPrefixAndRange() {
        Freight f = freight(null, "P5-LIST", "P5LIST", FreightMethod.BAND_TOTAL, WeightUnit.KG, 5000, false);
        zone(f, "ZR", "60000", "60999", 0);
        zoneRow(f, "ZP", ZoneMatchType.PREFIX, "606", null, null, 1);
        zoneRow(f, "ZL", ZoneMatchType.LIST, null, null, List.of("60601", "60602"), 2);
        band(f, "ZR", "5", "100");
        band(f, "ZP", "5", "40");
        band(f, "ZL", "5", "20");
        PricingPlan plan = planAttached(f);

        var r1 = engine.calculate(TENANT, plan, facts("P5LIST", "60601", parcel("1", "0")));
        assertEquals("ZL", r1.zoneCode());
        assertAmount("20.0000", r1.total());
        assertTrue(r1.trace().contains("匹配方式=LIST") && r1.trace().contains("命中值 60601"), r1.trace());
        var r2 = engine.calculate(TENANT, plan, facts("P5LIST", "60603", parcel("1", "0")));
        assertEquals("ZP", r2.zoneCode());
        assertAmount("40.0000", r2.total());
        var r3 = engine.calculate(TENANT, plan, facts("P5LIST", "60700", parcel("1", "0")));
        assertEquals("ZR", r3.zoneCode());
        assertAmount("100.0000", r3.total());
    }

    // ---------- P5-10 试算同源：管线逐步展示 + 分区命中方式（规格 §7.6） ----------

    @Test
    void p5_10_trial_sharesPipeline_stepsVisible() {
        var fx = newWarehouseFixture("F8TRIAL");
        Customer c = newCustomer();
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-P510");
        Freight f = freight(plan, "P5-TRIAL", "P5TRIAL", FreightMethod.FORMULA, WeightUnit.KG, 6000, false);
        zone(f, "Z1", "00000", "99999", 0);
        formulaParam(f, "Z1", "0", "10");
        f.setVolumetricTriggerMode(VolumetricTriggerMode.MULTIPLE_THRESHOLD);
        f.setVolumetricMultipleThreshold(bd("2.0"));
        freightRepository.save(f);

        var trial = trialService.trialOutbound(TENANT,
                com.fleexspace.billing.service.FeeFacts.builder()
                        .customerId(c.getId()).warehouseId(fx.warehouse().getId()).businessDate(BIZ)
                        .channelCode("P5TRIAL").qty(1).build(),
                facts("P5TRIAL", "90210", parcel("1", "12000")));
        assertAmount("20.0000", trial.freightTotal());
        assertTrue(trial.trace().contains("触发模式=MULTIPLE_THRESHOLD"), trial.trace());
        assertTrue(trial.trace().contains("管线：实重"), trial.trace());
        assertTrue(trial.trace().contains("匹配方式=RANGE"), trial.trace());
        // 与实扣同源同值
        var actual = engine.calculate(TENANT, plan, facts("P5TRIAL", "90210", parcel("1", "12000")));
        assertAmount("20.0000", actual.total());
    }

    // ---------- P5-11 管理面：分区方案三方式保存/报警 + 清单批量导入 ----------

    @Test
    void p5_11_scheme_threeTypes_warnings_andListImport() {
        var saved = zoneSchemeService.saveScheme(TENANT, null, "P5方案", "US", List.of(
                new ZoneSchemeService.RowInput("Z1", "90000", "99999"),
                ZoneSchemeService.RowInput.prefix("ZP", "902"),
                ZoneSchemeService.RowInput.list("ZL", List.of("60601", "60602"))), OPERATOR);
        assertTrue(saved.warnings().isEmpty(), saved.warnings().toString());
        var rows = zoneSchemeService.rows(TENANT, saved.scheme().getId());
        assertEquals(3, rows.size());
        assertEquals(ZoneMatchType.PREFIX, rows.get(1).getMatchType());
        assertEquals(List.of("60601", "60602"), rows.get(2).listValues());

        // 前缀/清单配置不全 → 保存报警（不参与匹配须当场知晓）
        var warned = zoneSchemeService.saveScheme(TENANT, null, "P5空行方案", "US", List.of(
                ZoneSchemeService.RowInput.prefix("ZE", " "),
                ZoneSchemeService.RowInput.list("ZN", List.of())), OPERATOR);
        assertEquals(2, warned.warnings().size(), warned.warnings().toString());
        assertTrue(warned.warnings().get(0).contains("前缀为空"), warned.warnings().toString());
        assertTrue(warned.warnings().get(1).contains("清单为空"), warned.warnings().toString());

        // 清单批量导入：整体替换该分区清单行、其余行保留；再导一次覆盖
        var imported = zoneSchemeService.importListValues(TENANT, saved.scheme().getId(), "ZL",
                "60601, 60602\n60603", OPERATOR);
        var afterRows = zoneSchemeService.rows(TENANT, imported.scheme().getId());
        assertEquals(3, afterRows.size());
        assertEquals(List.of("60601", "60602", "60603"), afterRows.get(2).listValues());
        var reimported = zoneSchemeService.importListValues(TENANT, saved.scheme().getId(), "ZL",
                "60609", OPERATOR);
        assertEquals(List.of("60609"),
                zoneSchemeService.rows(TENANT, reimported.scheme().getId()).get(2).listValues());
    }

    // ---------- P5-12 管理面：模板快照携带管线参数与行型、同步状态检出差异 ----------

    @Test
    void p5_12_templateSnapshot_carriesPipelineParamsAndRowTypes() {
        var scheme = zoneSchemeService.saveScheme(TENANT, null, "P5模板方案", "US", List.of(
                new ZoneSchemeService.RowInput("Z1", "90000", "99999"),
                ZoneSchemeService.RowInput.prefix("ZP", "902")), OPERATOR).scheme();
        FreightTemplate template = templateService.save(TENANT, null,
                new FreightTemplateService.TemplateInput("P5模板", FreightMethod.BAND_TOTAL, WeightUnit.KG,
                        6000, false, scheme.getId(), null, null,
                        VolumetricTriggerMode.MULTIPLE_THRESHOLD, null, bd("2.0"), null, bd("0.5"), bd("40")),
                OPERATOR);

        Freight f = freightService.createFromTemplate(TENANT, template.getId(), "P5快照物流费", "P5SNAP", OPERATOR);
        assertEquals(VolumetricTriggerMode.MULTIPLE_THRESHOLD, f.getVolumetricTriggerMode());
        assertAmount("2.0", f.getVolumetricMultipleThreshold());
        assertAmount("0.5", f.getCarryStep());
        assertAmount("40", f.getMinBillingWeight());
        assertEquals(FreightService.SyncStatus.SYNCED, freightService.syncStatus(TENANT, f.getId()).status());
        // 快照行携带行型（前缀行随引入分区规则深拷贝）
        var snapRows = zoneRowRepository.findByTenantIdAndFreightIdOrderBySortOrderAsc(TENANT, f.getId());
        assertEquals(ZoneMatchType.PREFIX, snapRows.get(1).getMatchType());

        // 模板改触发参数 → 未同步且点名差异；一键同步后对齐
        templateService.save(TENANT, template.getId(),
                new FreightTemplateService.TemplateInput("P5模板", FreightMethod.BAND_TOTAL, WeightUnit.KG,
                        6000, false, scheme.getId(), null, null,
                        VolumetricTriggerMode.MULTIPLE_THRESHOLD, null, bd("3.0"), null, bd("0.5"), bd("40")),
                OPERATOR);
        var diff = freightService.syncStatus(TENANT, f.getId());
        assertEquals(FreightService.SyncStatus.OUT_OF_SYNC, diff.status());
        assertTrue(diff.summary().contains("体积重触发模式"), diff.summary());
        freightService.syncFromTemplate(TENANT, f.getId(), OPERATOR);
        assertEquals(FreightService.SyncStatus.SYNCED, freightService.syncStatus(TENANT, f.getId()).status());
        assertAmount("3.0", freightService.get(TENANT, f.getId()).getVolumetricMultipleThreshold());
    }

    // ---------- P5-13 纯单元：ZoneMatcher 优先级全序 + 管线克级进位 ----------

    @Test
    void p5_13_unit_matcherPriorityAndGramStep() {
        var rows = List.of(
                ZoneMatcher.RowView.range("ZWIDE", "90000", "99999", 0),
                ZoneMatcher.RowView.range("ZNARROW", "90200", "90299", 1),
                ZoneMatcher.RowView.prefix("ZP", "902", 2),
                ZoneMatcher.RowView.list("ZL", List.of("90210"), 3),
                ZoneMatcher.RowView.range("ZSENT", "00000", "00000", 4),
                new ZoneMatcher.RowView("ZNONE", null, null, 5));
        // 清单精确 > 前缀 > 区间窄 > 区间宽
        assertEquals("ZL", ZoneMatcher.match(rows, "90210").orElseThrow().zoneCode());
        assertEquals("ZP", ZoneMatcher.match(rows, "90211").orElseThrow().zoneCode());
        // 哨兵段只命中字面 00000；无范围行永不命中（99999 落宽区间行而非无范围行）
        assertEquals("ZSENT", ZoneMatcher.match(rows, "00000").orElseThrow().zoneCode());
        assertEquals("ZWIDE", ZoneMatcher.match(rows, "99999").orElseThrow().zoneCode());
        assertTrue(ZoneMatcher.match(rows, "12345").isEmpty());

        // 克级进位：1.2345 → 1.235；0.5 步长：1.2 → 1.5（管线直测）
        var gram = BillingWeights.pipeline(bd("1.2345"), BigDecimal.ZERO, WeightUnit.KG, 5000,
                VolumetricTriggerMode.ALWAYS, null, null, null, null, false, bd("0.001"));
        assertAmount("1.235", gram.billingWeight());
        var half = BillingWeights.pipeline(bd("1.2"), BigDecimal.ZERO, WeightUnit.KG, 5000,
                VolumetricTriggerMode.ALWAYS, null, null, null, null, false, bd("0.5"));
        assertAmount("1.5", half.billingWeight());
    }

    // ---------- P5-13 补强（QA 第 17 轮 S3-1）：双区间竞争无前缀/清单遮蔽时窄区间胜出 ----------

    @Test
    void p5_13b_zoneNarrowRange_beatsWideRange_noPrefixOrListShadowing() {
        // 纯单元：只有宽/窄两条区间行（宽行行序更小——若按行序定胜负应宽行赢，
        // 窄行胜出只能来自段宽比较器）；邮编 90210 同时落入两行
        var rows = List.of(
                ZoneMatcher.RowView.range("ZW", "90000", "99999", 0),
                ZoneMatcher.RowView.range("ZN", "90200", "90299", 1));
        var m = ZoneMatcher.matchDetail(rows, "90210").orElseThrow();
        assertEquals("ZN", m.row().zoneCode());
        assertEquals(ZoneMatchType.RANGE, m.row().matchType());
        assertEquals("90210", m.matchedValue());
        // 对照：仅落宽行范围的邮编仍命中宽行
        assertEquals("ZW", ZoneMatcher.match(rows, "90500").orElseThrow().zoneCode());

        // 引擎层：同邮编按窄行分区计费逐值成立，trace 命中方式=RANGE 且命中行为窄行
        Freight f = freight(null, "P5-NARROW", "P5NAR", FreightMethod.BAND_TOTAL, WeightUnit.KG, 5000, false);
        zone(f, "ZW", "90000", "99999", 0);
        zone(f, "ZN", "90200", "90299", 1);
        band(f, "ZW", "5", "100");
        band(f, "ZN", "5", "25");
        PricingPlan plan = planAttached(f);

        var r = engine.calculate(TENANT, plan, facts("P5NAR", "90210", parcel("1", "0")));
        assertEquals("ZN", r.zoneCode());
        assertAmount("25.0000", r.total());
        assertTrue(r.trace().contains("命中分区 ZN"), r.trace());
        assertTrue(r.trace().contains("匹配方式=RANGE"), r.trace());
        assertTrue(r.trace().contains("段 90200-90299"), r.trace());
        // 对照：仅宽行命中的邮编按宽行价计费
        var rw = engine.calculate(TENANT, plan, facts("P5NAR", "90500", parcel("1", "0")));
        assertEquals("ZW", rw.zoneCode());
        assertAmount("100.0000", rw.total());
    }

    /** 把直建物流费挂到一个已审核方案上（引擎按方案找物流费；夹具与 FreightEngineTest 同路）。 */
    private PricingPlan planAttached(Freight f) {
        PricingPlan plan = approvedPlan(newCustomer(), newWarehouseFixture("F8P" + f.getId()).warehouse(),
                "QS-P5-" + f.getId());
        PlanFreight link = new PlanFreight();
        link.setTenantId(TENANT);
        link.setPlanId(plan.getId());
        link.setFreightId(f.getId());
        link.setCreatedBy(OPERATOR);
        link.setUpdatedBy(OPERATOR);
        planFreightRepository.save(link);
        return plan;
    }
}
