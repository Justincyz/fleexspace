package com.fleexspace.billing;

import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.freight.domain.Freight;
import com.fleexspace.billing.freight.domain.FreightBand;
import com.fleexspace.billing.freight.domain.FreightMethod;
import com.fleexspace.billing.freight.domain.FreightSurcharge;
import com.fleexspace.billing.freight.domain.FreightZoneParam;
import com.fleexspace.billing.freight.domain.FreightZoneRow;
import com.fleexspace.billing.freight.domain.FuelRateTable;
import com.fleexspace.billing.freight.domain.PlanFreight;
import com.fleexspace.billing.freight.domain.SurchargeProvinceRate;
import com.fleexspace.billing.freight.domain.SurchargeWindow;
import com.fleexspace.billing.freight.domain.WeightUnit;
import com.fleexspace.billing.freight.repo.FreightBandRepository;
import com.fleexspace.billing.freight.repo.FreightRepository;
import com.fleexspace.billing.freight.repo.FreightSurchargeRepository;
import com.fleexspace.billing.freight.repo.FreightZoneParamRepository;
import com.fleexspace.billing.freight.repo.FreightZoneRowRepository;
import com.fleexspace.billing.freight.repo.PlanFreightRepository;
import com.fleexspace.billing.freight.service.BandImportService;
import com.fleexspace.billing.freight.service.FreightCalculationService;
import com.fleexspace.billing.freight.service.FreightFacts;
import com.fleexspace.billing.freight.service.FreightService;
import com.fleexspace.billing.freight.service.FuelRateTableService;
import com.fleexspace.billing.freight.service.ZoneSchemeService;
import com.fleexspace.common.error.BizException;
import com.fleexspace.masterdata.domain.Customer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WP-08 物流费引擎锚点与机制测试（TC-WP08-*）：数值锚点全部来自领星实测/黄金集，偏差容忍 0。
 * 夹具经仓储层直建（引擎只读事实与配置），管理面行为（快照/导入/校验）走服务层。
 */
class FreightEngineTest extends AbstractBillingTest {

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
    private BandImportService bandImportService;
    @Autowired
    private ZoneSchemeService zoneSchemeService;
    @Autowired
    private FuelRateTableService fuelRateTableService;
    @Autowired
    private com.fleexspace.billing.freight.repo.FreightTemplateRepository templateRepository;
    @Autowired
    private com.fleexspace.billing.freight.repo.ZoneSchemeRepository schemeRepository;
    @Autowired
    private com.fleexspace.billing.freight.repo.ZoneRowRepository schemeRowRepository;

    // ---------- 夹具 ----------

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

    private void zone(Freight f, String zone, String from, String to, int sort) {
        FreightZoneRow row = new FreightZoneRow();
        row.setTenantId(TENANT);
        row.setFreightId(f.getId());
        row.setZoneCode(zone);
        row.setZipFrom(from);
        row.setZipTo(to);
        row.setSortOrder(sort);
        row.setCreatedBy(OPERATOR);
        row.setUpdatedBy(OPERATOR);
        zoneRowRepository.save(row);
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

    private void bands(Freight f, String zone, String[][] endPrice) {
        for (String[] ep : endPrice) {
            band(f, zone, ep[0], ep[1]);
        }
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
        return surchargeRepository.save(s);
    }

    private FreightFacts facts(String channel, String zip, FreightFacts.Parcel... parcels) {
        return FreightFacts.builder().channelCode(channel).destinationZip(zip)
                .businessDate(BIZ).parcels(List.of(parcels)).pieceQty(1).build();
    }

    private FreightFacts.Parcel parcelKg(String kg) {
        return new FreightFacts.Parcel(bd(kg), BigDecimal.ZERO);
    }

    private FreightFacts.Parcel parcelKgVol(String kg, String cm3) {
        return new FreightFacts.Parcel(bd(kg), bd(cm3));
    }

    private void assertAmount(String expected, BigDecimal actual) {
        assertEquals(0, bd(expected).compareTo(actual), "期望 " + expected + " 实际 " + actual);
    }

    // ---------- 辰狮 USPS 锚点（TC-WP08-001/002/015/016/017） ----------

    /** 辰狮 USPS 形式 A（整数 lb 段表）：Z2 段价取实测导入文件，Z8 4lb 取实测 14.1335。 */
    private Freight chenshiFormA(PricingPlan plan, boolean carry) {
        Freight f = freight(plan, "辰狮USPS-A", "CS-USPS-A", FreightMethod.BAND_TOTAL, WeightUnit.LB, 5000, carry);
        zone(f, "Z2", "90000", "99999", 0);
        zone(f, "Z8", "10000", "19999", 1);
        bands(f, "Z2", new String[][]{{"1", "5.9455"}, {"2", "6.1295"}, {"3", "6.5"}, {"4", "7"}});
        bands(f, "Z8", new String[][]{{"1", "9"}, {"2", "11"}, {"3", "13"}, {"4", "14.1335"}});
        return f;
    }

    @Test
    void tc001_chenshiAnchors_1lb90210_and_4lb10001() {
        var fx = newWarehouseFixture("F801");
        PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-801");
        chenshiFormA(plan, false);
        var r1 = engine.calculate(TENANT, plan, facts("CS-USPS-A", "90210", parcelKg("0.45359237")));
        assertEquals(FreightCalculationService.Status.OK, r1.status());
        assertAmount("5.9455", r1.total());
        var r2 = engine.calculate(TENANT, plan, facts("CS-USPS-A", "10001", parcelKg("1.81436948")));
        assertAmount("14.1335", r2.total());
        assertEquals("Z8", r2.zoneCode());
    }

    @Test
    void tc002_eightOz_carryOff_hitsHalfBand_carryOn_ceilsTo1lb() {
        var fx = newWarehouseFixture("F802");
        PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-802");
        // 形式 B（oz 段表）：0.5lb 段价 4.1745（实测）
        Freight f = freight(plan, "辰狮USPS-B", "CS-USPS-B", FreightMethod.BAND_TOTAL, WeightUnit.LB, 5000, false);
        zone(f, "Z2", "90000", "99999", 0);
        bands(f, "Z2", new String[][]{{"0.5", "4.1745"}, {"1", "5.9455"}, {"2", "6.1295"}});
        var off = engine.calculate(TENANT, plan, facts("CS-USPS-B", "90210", parcelKg("0.226796185")));
        assertAmount("4.1745", off.total());
        // 进位开：0.5lb → 1lb
        Freight f2 = freight(plan, "辰狮USPS-B2", "CS-USPS-B2", FreightMethod.BAND_TOTAL, WeightUnit.LB, 5000, true);
        zone(f2, "Z2", "90000", "99999", 0);
        bands(f2, "Z2", new String[][]{{"0.5", "4.1745"}, {"1", "5.9455"}, {"2", "6.1295"}});
        var on = engine.calculate(TENANT, plan, facts("CS-USPS-B2", "90210", parcelKg("0.226796185")));
        assertAmount("5.9455", on.total());
    }

    @Test
    void tc015_bandBoundaryPair_same454g_formA_vs_formB() {
        var fx = newWarehouseFixture("F815");
        PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-815");
        chenshiFormA(plan, false);
        Freight b = freight(plan, "辰狮USPS-B", "CS-USPS-B15", FreightMethod.BAND_TOTAL, WeightUnit.LB, 5000, false);
        zone(b, "Z2", "90000", "99999", 0);
        // 形式 B：oz 细段（1lb 段界 0.994）+ 1/2 整数段
        List<String[]> rows = new ArrayList<>();
        for (String end : new String[]{"0.063", "0.125", "0.188", "0.25", "0.313", "0.375", "0.438", "0.5",
                "0.563", "0.625", "0.688", "0.75", "0.813", "0.875", "0.938", "0.994"}) {
            rows.add(new String[]{end, end.equals("0.5") ? "4.1745" : "4.9000"});
        }
        rows.add(new String[]{"1", "5.9455"});
        rows.add(new String[]{"2", "6.1295"});
        bands(b, "Z2", rows.toArray(new String[0][]));
        // 同一 0.454kg（=1.0009lb）：A 落 1lb 段 5.9455；B 落 1–2lb 段 6.1295（段界表示敏感性回归对）
        var ra = engine.calculate(TENANT, plan, facts("CS-USPS-A", "90210", parcelKg("0.454")));
        assertAmount("5.9455", ra.total());
        var rb = engine.calculate(TENANT, plan, facts("CS-USPS-B15", "90210", parcelKg("0.454")));
        assertAmount("6.1295", rb.total());
    }

    @Test
    void tc017_subOneLb_fallsIntoFirstBand_withTraceNote() {
        var fx = newWarehouseFixture("F817");
        PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-817");
        chenshiFormA(plan, false);
        var r = engine.calculate(TENANT, plan, facts("CS-USPS-A", "90210", parcelKg("0.090718474")));
        assertAmount("5.9455", r.total());
        assertTrue(r.trace().contains("落入首段"), r.trace());
    }

    @Test
    void tc018_threeChannelTickets_onePlanMultiFreight() {
        var fx = newWarehouseFixture("F818");
        PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-818");
        Freight usps = freight(plan, "辰狮USPS", "USPS18", FreightMethod.BAND_TOTAL, WeightUnit.LB, 5000, false);
        zone(usps, "Z2", "90000", "99999", 0);
        // TC-018 的 USPS 票走 oz 形式段表（1lb 段界 0.994）：0.454kg 落 1–2lb 段 6.1295（与 TC-015 形式 B 同源）
        bands(usps, "Z2", new String[][]{{"0.994", "5.9455"}, {"1", "5.9455"}, {"2", "6.1295"}});
        Freight gofo = freight(plan, "辰狮GOFO", "GOFO18", FreightMethod.BAND_TOTAL, WeightUnit.LB, 5000, false);
        zone(gofo, "Z7", "60601", "60626", 0);
        zone(gofo, "Z4", "94110", "94110", 1);
        bands(gofo, "Z7", new String[][]{{"1", "6.3700"}, {"2", "7"}});
        bands(gofo, "Z4", new String[][]{{"1", "4.1860"}, {"2", "5"}});
        assertAmount("6.3700", engine.calculate(TENANT, plan,
                facts("GOFO18", "60601", parcelKg("0.45359237"))).total());
        assertAmount("4.1860", engine.calculate(TENANT, plan,
                facts("GOFO18", "94110", parcelKg("0.45359237"))).total());
        assertAmount("6.1295", engine.calculate(TENANT, plan,
                facts("USPS18", "90210", parcelKg("0.454"))).total());
    }

    // ---------- 分区口径（TC-WP08-006/007/008/013） ----------

    @Test
    void tc006_007_008_zoneSpecificity_noRangeRowNeverWildcards_sentinelLiteral() {
        var fx = newWarehouseFixture("F806");
        PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-806");
        Freight f = freight(plan, "分区口径", "ZONE06", FreightMethod.BAND_TOTAL, WeightUnit.KG, 5000, false);
        zone(f, "Z9", null, null, 0);            // 无范围行排首位（领星缺陷场景）
        zone(f, "Z8", "10000", "19999", 1);
        zone(f, "Z1", "00000", "00000", 2);      // 哨兵占位行
        bands(f, "Z8", new String[][]{{"1", "14.1335"}});
        bands(f, "Z1", new String[][]{{"1", "3"}});
        bands(f, "Z9", new String[][]{{"1", "7.3025"}});
        // 具体邮编不被无范围行吞掉：命中 Z8 而非 Z9 低价
        var r = engine.calculate(TENANT, plan, facts("ZONE06", "10001", parcelKg("0.5")));
        assertEquals("Z8", r.zoneCode());
        assertAmount("14.1335", r.total());
        // 哨兵段只命中字面 00000
        var sentinel = engine.calculate(TENANT, plan, facts("ZONE06", "00000", parcelKg("0.5")));
        assertEquals("Z1", sentinel.zoneCode());
        // 无范围行不通配：55555 无任何带范围行命中 → 未分区
        var miss = engine.calculate(TENANT, plan, facts("ZONE06", "55555", parcelKg("0.5")));
        assertEquals(FreightCalculationService.Status.UNZONED, miss.status());
    }

    @Test
    void tc013_unzoned_zeroWithWarning() {
        var fx = newWarehouseFixture("F813");
        PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-813");
        Freight f = freight(plan, "未分区", "ZONE13", FreightMethod.BAND_TOTAL, WeightUnit.KG, 5000, false);
        zone(f, "Z1", "90000", "99999", 0);
        bands(f, "Z1", new String[][]{{"1", "5"}});
        var r = engine.calculate(TENANT, plan, facts("ZONE13", "10001", parcelKg("0.5")));
        assertEquals(FreightCalculationService.Status.UNZONED, r.status());
        assertAmount("0", r.total());
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("未匹配到分区")), r.warnings().toString());
    }

    @Test
    void tc006b_zoneSchemeSave_warnsOnNoRangeRow() {
        var result = zoneSchemeService.saveScheme(TENANT, null, "方案06", "US",
                List.of(new ZoneSchemeService.RowInput("Z9", null, null),
                        new ZoneSchemeService.RowInput("Z2", "90000", "99999")), OPERATOR);
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("不参与匹配")), result.warnings().toString());
    }

    @Test
    void tc028_zoneQuickImport_parsesAndLocatesBadLine() {
        var ok = zoneSchemeService.quickImport(TENANT, null, "快速导入", "US",
                "Z2 90000 99999\nZ8,10000,19999\nZ7\t60601\t60626", OPERATOR);
        assertEquals(3, zoneSchemeService.rows(TENANT, ok.scheme().getId()).size());
        BizException ex = assertThrows(BizException.class, () -> zoneSchemeService.quickImport(
                TENANT, null, "坏行", "US", "Z2 90000 99999\nZ8 10000", OPERATOR));
        assertTrue(ex.getMessage().contains("第 2 行"), ex.getMessage());
    }

    // ---------- 计费重探针（TC-WP07-010 物流费侧 / TC-WP08-014） ----------

    @Test
    void tcWp07_010_billingWeightProbe_actualVsVolumetric_andBigOverweight() {
        var fx = newWarehouseFixture("F810");
        PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-810");
        Freight f = freight(plan, "探针", "PROBE10", FreightMethod.BAND_TOTAL, WeightUnit.KG, 5000, false);
        zone(f, "Z1", "90000", "99999", 0);
        bands(f, "Z1", new String[][]{{"1", "5"}, {"30", "20"}});
        // 实重 0.5kg vs 体积重 0.08kg（400cm³/5000）→ 计费重 0.5
        var r = engine.calculate(TENANT, plan, facts("PROBE10", "90210", parcelKgVol("0.5", "400")));
        assertAmount("0.5", r.parcelCalcs().get(0).billingWeight());
        // BIG 1m³/5kg → 体积重 200kg → 超段落点（无续重配置）
        var big = engine.calculate(TENANT, plan, facts("PROBE10", "90210", parcelKgVol("5", "1000000")));
        assertEquals(FreightCalculationService.Status.OVERWEIGHT, big.status());
        assertTrue(big.warnings().stream().anyMatch(w -> w.contains("200")), big.warnings().toString());
    }

    @Test
    void bandTotalWithoutBandTable_warnsMissingConfig_notOverweight() {
        // QA 第 27 轮实测注记①：挂载 BAND_TOTAL 物流费但分区无段表——试算须明示
        // 「未配置重量段表」警告留痕，不冒充超段；金额口径不变（运费 0、状态 OVERWEIGHT）。
        var fx = newWarehouseFixture("F811");
        PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-811");
        Freight f = freight(plan, "无段表", "NOBAND", FreightMethod.BAND_TOTAL, WeightUnit.KG, 5000, false);
        zone(f, "Z1", "90000", "99999", 0);
        var r = engine.calculate(TENANT, plan, facts("NOBAND", "90210", parcelKgVol("0.5", "400")));
        assertEquals(FreightCalculationService.Status.OVERWEIGHT, r.status());
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("未配置重量段表")),
                r.warnings().toString());
        assertTrue(r.warnings().stream().noneMatch(w -> w.contains("超出物流费重量段范围")),
                r.warnings().toString());
        assertTrue(r.trace().contains("未配置重量段表"), r.trace());
    }

    // ---------- QS26112100 自建方案锚点（TC-WP08-003/004/005 物流费侧） ----------

    private PricingPlan planWithFuel(Customer c, com.fleexspace.masterdata.domain.Warehouse w,
                                     String code, String fuelPct) {
        PricingPlan plan = new PricingPlan();
        plan.setCode(code);
        plan.setName(code + "方案");
        plan.setType(PricingPlan.Type.RECEIVABLE);
        plan.setCustomerId(c.getId());
        plan.setWarehouseId(w.getId());
        plan.setCurrency("USD");
        plan.setValidFrom(LocalDate.of(2026, 1, 1));
        plan.setValidTo(LocalDate.of(2026, 12, 31));
        plan.setFuelPct(bd(fuelPct));
        plan = planService.createPlan(TENANT, plan, OPERATOR);
        return planService.approvePlan(TENANT, plan.getId(), OPERATOR);
    }

    /** QS 式 kg 段表：(0,1]=5 (1,5]=8 (5,10]=12 (10,30]=20 + 续重 $2/kg 至 70kg；Z1=90000-99999。 */
    private Freight qsFreight(PricingPlan plan, String channel) {
        Freight f = freight(plan, "QS物流费-" + channel, channel, FreightMethod.BAND_TOTAL,
                WeightUnit.KG, 5000, false);
        f.setOverageUnitPrice(bd("2"));
        f.setOverageMaxWeight(bd("70"));
        freightRepository.save(f);
        zone(f, "Z1", "90000", "99999", 0);
        bands(f, "Z1", new String[][]{{"1", "5"}, {"5", "8"}, {"10", "12"}, {"30", "20"}});
        return f;
    }

    @Test
    void tc003_qsVolumetric_9p6kg_band12_plusPlanFuel() {
        var fx = newWarehouseFixture("F803");
        PricingPlan plan = planWithFuel(newCustomer(), fx.warehouse(), "QS-803", "10");
        qsFreight(plan, "QS03");
        // 120×20×20cm = 48000cm³ → 体积重 9.6kg → (5,10] 段 12 + 方案燃油 10% 1.2 = 13.2000（实扣总锚 14.2000 含操作费，集成测试验）
        var r = engine.calculate(TENANT, plan, facts("QS03", "90210", parcelKgVol("0.5", "48000")));
        assertAmount("9.6", r.parcelCalcs().get(0).billingWeight());
        assertAmount("12", r.baseFreight());
        assertAmount("13.2000", r.total());
    }

    @Test
    void tc003b_zeroPriceBand_stillEmitsZeroLine() {
        var fx = newWarehouseFixture("F803B");
        PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-803B");
        Freight f = freight(plan, "零价段", "QS03B", FreightMethod.BAND_TOTAL, WeightUnit.KG, 5000, false);
        zone(f, "Z1", "90000", "99999", 0);
        bands(f, "Z1", new String[][]{{"10", "0"}});
        var r = engine.calculate(TENANT, plan, facts("QS03B", "90210", parcelKgVol("0.5", "48000")));
        assertEquals(FreightCalculationService.Status.OK, r.status());
        assertEquals(1, r.lines().size());
        assertAmount("0.0000", r.lines().get(0).amount());
    }

    @Test
    void tc003c_heavyOverage_35kg_ceilingPlusContinued() {
        var fx = newWarehouseFixture("F803C");
        PricingPlan plan = planWithFuel(newCustomer(), fx.warehouse(), "QS-803C", "10");
        qsFreight(plan, "QS03C");
        // 35kg 超 30 段封顶：20 + 5×2 = 30 基础 + 燃油 3 = 33.0000（实扣总锚 34.0000 含操作费）
        var r = engine.calculate(TENANT, plan, facts("QS03C", "90210", parcelKg("35")));
        assertAmount("30", r.baseFreight());
        assertAmount("33.0000", r.total());
    }

    @Test
    void tc004_005_splitParcels_baseFreightPerParcel() {
        var fx = newWarehouseFixture("F804");
        PricingPlan plan = planWithFuel(newCustomer(), fx.warehouse(), "QS-804", "10");
        Freight f4 = freight(plan, "拆包-5", "QS04", FreightMethod.BAND_TOTAL, WeightUnit.KG, 5000, false);
        zone(f4, "Z1", "90000", "99999", 0);
        bands(f4, "Z1", new String[][]{{"1", "3"}, {"5", "5"}});
        // TC-004：2 包裹各落 (1,5] 段 5 → 基础 (5+0.5 燃油)×2 = 11.0000（总锚 15.0000 含操作费 4）
        var r4 = engine.calculate(TENANT, plan, facts("QS04", "90210", parcelKg("2"), parcelKg("2")));
        assertAmount("11.0000", r4.total());
        Freight f5 = freight(plan, "拆包-8", "QS05", FreightMethod.BAND_TOTAL, WeightUnit.KG, 5000, false);
        zone(f5, "Z1", "90000", "99999", 0);
        bands(f5, "Z1", new String[][]{{"1", "4"}, {"5", "8"}});
        // TC-005：2 箱各 3.5kg → 基础 16 + 燃油 1.6 = 17.6000（总锚 31.6000 含操作费 14）
        var r5 = engine.calculate(TENANT, plan, facts("QS05", "90210", parcelKg("3.5"), parcelKg("3.5")));
        assertAmount("17.6000", r5.total());
    }

    // ---------- 鲸达通 VIP 锚点（TC-WP08-022/023） ----------

    @Test
    void tc022_jdtVip_fourAnchors_divisor166() {
        var fx = newWarehouseFixture("F822");
        PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-822");
        Freight usps = freight(plan, "JDT-USPS", "JDTUSPS", FreightMethod.BAND_TOTAL, WeightUnit.LB, 166, false);
        zone(usps, "Z8", "10000", "21299", 0);
        zone(usps, "Z2", "90000", "99999", 1);
        bands(usps, "Z8", new String[][]{{"1", "8.988"}});
        bands(usps, "Z2", new String[][]{{"1", "5.7031"}});
        Freight gofo = freight(plan, "JDT-GOFO", "JDTGOFO", FreightMethod.BAND_TOTAL, WeightUnit.LB, 166, false);
        zone(gofo, "Z8", "10000", "21299", 0);
        bands(gofo, "Z8", new String[][]{{"1", "5.7459"}, {"2", "6.1"}, {"3", "6.5"}, {"4", "6.9978"}});
        assertAmount("8.988", engine.calculate(TENANT, plan,
                facts("JDTUSPS", "10001", parcelKg("0.45359237"))).total());
        assertAmount("5.7031", engine.calculate(TENANT, plan,
                facts("JDTUSPS", "90210", parcelKg("0.45359237"))).total());
        assertAmount("5.7459", engine.calculate(TENANT, plan,
                facts("JDTGOFO", "10001", parcelKg("0.45359237"))).total());
        assertAmount("6.9978", engine.calculate(TENANT, plan,
                facts("JDTGOFO", "10001", parcelKg("1.81436948"))).total());
    }

    @Test
    void tc023_gofoDeliveryAreaSurcharge_independentLine() {
        var fx = newWarehouseFixture("F823");
        PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-823");
        Freight gofo = freight(plan, "JDT-GOFO", "GOFO23", FreightMethod.BAND_TOTAL, WeightUnit.LB, 166, false);
        zone(gofo, "Z8", "10000", "21299", 0);
        bands(gofo, "Z8", new String[][]{{"1", "5.7459"}});
        FreightSurcharge s = surcharge(gofo, "派件区域附加费", FreightSurcharge.Category.GENERAL,
                FreightSurcharge.CalcType.FIXED, 1);
        s.setAmount(bd("0.5"));
        surchargeRepository.save(s);
        var r = engine.calculate(TENANT, plan, facts("GOFO23", "10001", parcelKg("0.45359237")));
        assertEquals(2, r.lines().size());
        assertTrue(r.lines().stream().anyMatch(l -> l.name().contains("派件区域附加费")
                && bd("0.5000").compareTo(l.amount()) == 0));
        assertAmount("6.2459", r.total());
    }

    // ---------- FedEx 锚点（TC-WP08-016 物流费侧） ----------

    @Test
    void tc016_fedexGroundAndEconomy_freightSide() {
        var fx = newWarehouseFixture("F816");
        PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-816");
        Freight ground = freight(plan, "FedEx Ground", "FDXG", FreightMethod.BAND_TOTAL, WeightUnit.LB, 250, false);
        zone(ground, "Z8", "10000", "21299", 0);
        zone(ground, "Z2", "90000", "99999", 1);
        List<String[]> z8 = new ArrayList<>();
        List<String[]> z2 = new ArrayList<>();
        for (int e = 1; e <= 20; e++) {
            z8.add(new String[]{String.valueOf(e), e == 1 ? "7.6719" : e == 20 ? "10.6572" : "8.5"});
            z2.add(new String[]{String.valueOf(e), e == 1 ? "7.0000" : e == 20 ? "7.3188" : "7.1"});
        }
        bands(ground, "Z8", z8.toArray(new String[0][]));
        bands(ground, "Z2", z2.toArray(new String[0][]));
        FreightSurcharge res = surcharge(ground, "住宅派送费", FreightSurcharge.Category.GENERAL,
                FreightSurcharge.CalcType.FIXED, 1);
        res.setAmount(bd("2.4931"));
        surchargeRepository.save(res);
        FreightSurcharge fuel = surcharge(ground, "燃油附加费", FreightSurcharge.Category.FUEL,
                FreightSurcharge.CalcType.PERCENT, 2);
        fuel.setRatePct(bd("29"));
        fuel.setPctBase(FreightSurcharge.PercentBase.FREIGHT_INCL_SURCHARGES);
        surchargeRepository.save(fuel);
        // 1lb→Z8：7.6719 + 2.4931 + 29%×(7.6719+2.4931)=2.9479 → 13.1129（+处理费 0.5 = 13.6129 集成验）
        var r = engine.calculate(TENANT, plan, facts("FDXG", "10001", parcelKg("0.45359237")));
        assertAmount("7.6719", r.baseFreight());
        assertAmount("2.9479", r.fuelTotal());
        assertAmount("13.1129", r.total());
        // 20lb→Z8：10.6572 + 2.4931 + 29%×13.1503=3.8136 → 16.9639
        var r20 = engine.calculate(TENANT, plan, facts("FDXG", "10001", parcelKg("9.0718474")));
        assertAmount("16.9639", r20.total());

        Freight eco = freight(plan, "FedEx Economy", "FDXE", FreightMethod.BAND_TOTAL, WeightUnit.LB, 250, false);
        zone(eco, "Z8", "10000", "21299", 0);
        bands(eco, "Z8", new String[][]{{"1", "7.7468"}, {"20", "8.9773"}});
        FreightSurcharge ecoFuel = surcharge(eco, "燃油附加费", FreightSurcharge.Category.FUEL,
                FreightSurcharge.CalcType.PERCENT, 1);
        ecoFuel.setRatePct(bd("23.2"));
        ecoFuel.setPctBase(FreightSurcharge.PercentBase.BASE_FREIGHT);
        surchargeRepository.save(ecoFuel);
        // 1lb：7.7468 + 23.2%×7.7468=1.7973 → 9.5441（+处理费 0.5 = 10.0441 集成验）
        var re = engine.calculate(TENANT, plan, facts("FDXE", "10001", parcelKg("0.45359237")));
        assertAmount("1.7973", re.fuelTotal());
        assertAmount("9.5441", re.total());
    }

    // ---------- 地址类型与 calcFuel 校验（TC-WP08-024/025） ----------

    @Test
    void tc024_addressTypeSurcharge_residentialCommercialMissing() {
        var fx = newWarehouseFixture("F824");
        PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-824");
        Freight f = freight(plan, "住宅费", "ADDR24", FreightMethod.BAND_TOTAL, WeightUnit.KG, 5000, false);
        zone(f, "Z1", "90000", "99999", 0);
        bands(f, "Z1", new String[][]{{"1", "5"}});
        FreightSurcharge s = surcharge(f, "住宅派送费", FreightSurcharge.Category.GENERAL,
                FreightSurcharge.CalcType.FIXED, 1);
        s.setConditionType(FreightSurcharge.ConditionType.ADDRESS_TYPE);
        s.setResidentialAmount(bd("2.4931"));
        s.setCommercialAmount(bd("0"));
        surchargeRepository.save(s);
        var res = engine.calculate(TENANT, plan, FreightFacts.builder().channelCode("ADDR24")
                .destinationZip("90210").businessDate(BIZ)
                .addressType(FreightFacts.AddressType.RESIDENTIAL)
                .parcels(List.of(parcelKg("0.5"))).build());
        assertAmount("7.4931", res.total());
        var com = engine.calculate(TENANT, plan, FreightFacts.builder().channelCode("ADDR24")
                .destinationZip("90210").businessDate(BIZ)
                .addressType(FreightFacts.AddressType.COMMERCIAL)
                .parcels(List.of(parcelKg("0.5"))).build());
        assertAmount("5.0000", com.total());
        assertTrue(com.lines().stream().anyMatch(l -> l.name().contains("住宅派送费")
                && l.amount().signum() == 0), "商业地址命中 0 元行须可见");
        var missing = engine.calculate(TENANT, plan, facts("ADDR24", "90210", parcelKg("0.5")));
        assertAmount("5.0000", missing.total());
        assertTrue(missing.trace().contains("无地址类型"), missing.trace());
    }

    @Test
    void tc025_calcFuelWithoutFuelRule_saveRejected() {
        var fx = newWarehouseFixture("F825");
        PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-825");
        Freight f = freight(plan, "无燃油", "FUEL25", FreightMethod.BAND_TOTAL, WeightUnit.KG, 5000, false);
        FreightSurcharge s = new FreightSurcharge();
        s.setTenantId(TENANT);
        s.setFreightId(f.getId());
        s.setName("偏远附加费");
        s.setCategory(FreightSurcharge.Category.GENERAL);
        s.setCalcType(FreightSurcharge.CalcType.FIXED);
        s.setAmount(bd("1"));
        s.setCalcFuel(true);
        BizException ex = assertThrows(BizException.class,
                () -> freightService.saveSurcharge(TENANT, s, List.of(), List.of(), OPERATOR));
        assertTrue(ex.getMessage().contains("计算燃油"), ex.getMessage());
        // 补燃油规则后可保存
        FreightSurcharge fuel = surcharge(f, "燃油附加费", FreightSurcharge.Category.FUEL,
                FreightSurcharge.CalcType.PERCENT, 9);
        fuel.setRatePct(bd("10"));
        fuel.setPctBase(FreightSurcharge.PercentBase.BASE_FREIGHT);
        surchargeRepository.save(fuel);
        freightService.saveSurcharge(TENANT, s, List.of(), List.of(), OPERATOR);
    }

    // ---------- 公式型 / 首续重（TC-WP08-029~033） ----------

    private Freight formulaFreight(PricingPlan plan, String channel, String base, String unit,
                                   String min, String firstW, String firstP, String continued) {
        FreightMethod method = firstP != null ? FreightMethod.FIRST_CONTINUED : FreightMethod.FORMULA;
        Freight f = freight(plan, "公式-" + channel, channel, method, WeightUnit.KG, 5000, false);
        zone(f, "Z1", "00000", "99999", 0);
        FreightZoneParam p = new FreightZoneParam();
        p.setTenantId(TENANT);
        p.setOwnerType(FreightBand.OwnerType.FREIGHT);
        p.setOwnerId(f.getId());
        p.setZoneCode("Z1");
        if (base != null) {
            p.setBaseFee(bd(base));
        }
        if (unit != null) {
            p.setUnitPrice(bd(unit));
        }
        if (min != null) {
            p.setMinCharge(bd(min));
        }
        if (firstW != null) {
            p.setFirstWeight(bd(firstW));
        }
        if (firstP != null) {
            p.setFirstPrice(bd(firstP));
        }
        if (continued != null) {
            p.setContinuedUnitPrice(bd(continued));
        }
        p.setCreatedBy(OPERATOR);
        p.setUpdatedBy(OPERATOR);
        paramRepository.save(p);
        return f;
    }

    @Test
    void tc029_030_031_formula_maxBranch_minChargeBranch_linearSpecialCase() {
        var fx = newWarehouseFixture("F829");
        PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-829");
        formulaFreight(plan, "FORM29", "17", "2", "30", null, null, null);
        // 公式支：17 + 2×10 = 37 > 30
        assertAmount("37.0000", engine.calculate(TENANT, plan,
                facts("FORM29", "10001", parcelKg("10"))).total());
        // 最低收费支：17 + 2×5 = 27 < 30 → 30
        assertAmount("30.0000", engine.calculate(TENANT, plan,
                facts("FORM29", "10001", parcelKg("5"))).total());
        // 临界点连续：17 + 2×6.5 = 30 两支相等
        assertAmount("30.0000", engine.calculate(TENANT, plan,
                facts("FORM29", "10001", parcelKg("6.5"))).total());
        // FORM-001 纯线性特例（无最低收费）：17 + 2×87 = 191.00
        formulaFreight(plan, "FORM31", "17", "2", null, null, null, null);
        assertAmount("191.0000", engine.calculate(TENANT, plan,
                facts("FORM31", "10001", parcelKg("87"))).total());
    }

    @Test
    void tc032_firstContinued_bothBranches() {
        var fx = newWarehouseFixture("F832");
        PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-832");
        formulaFreight(plan, "FIRST32", null, null, null, "1", "10", "3");
        // ≤首重：只付首重价 10
        assertAmount("10.0000", engine.calculate(TENANT, plan,
                facts("FIRST32", "10001", parcelKg("0.5"))).total());
        // 超首重：10 + (3−1)×3 = 16
        assertAmount("16.0000", engine.calculate(TENANT, plan,
                facts("FIRST32", "10001", parcelKg("3"))).total());
    }

    // ---------- 日期窗（TC-WP08-034/035） ----------

    private Freight kgFreightWithSurcharge(PricingPlan plan, String channel, String bandPrice) {
        Freight f = freight(plan, "窗测-" + channel, channel, FreightMethod.BAND_TOTAL,
                WeightUnit.KG, 5000, false);
        zone(f, "Z1", "90000", "99999", 0);
        bands(f, "Z1", new String[][]{{"1", bandPrice}});
        return f;
    }

    private FreightFacts factsOn(String channel, LocalDate date, FreightFacts.Parcel... parcels) {
        return FreightFacts.builder().channelCode(channel).destinationZip("90210")
                .businessDate(date).parcels(List.of(parcels)).pieceQty(1).build();
    }

    @Test
    void tc034_035_windows_crossYear_boundaries_disjoint_andUnwindowedUnaffected() {
        var fx = newWarehouseFixture("F834");
        PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-834");
        Freight f = kgFreightWithSurcharge(plan, "WIN34", "10");
        FreightSurcharge peak = surcharge(f, "旺季附加费", FreightSurcharge.Category.GENERAL,
                FreightSurcharge.CalcType.FIXED, 1);
        peak.setAmount(bd("0.5"));
        surchargeRepository.save(peak);
        // 跨年窗 11-15 → 次年 01-15（绝对日期存 2026-11-15~2027-01-15，contains 按跨年语义）
        freightService.saveSurcharge(TENANT, peak, List.of(window(peak,
                LocalDate.of(2026, 11, 15), LocalDate.of(2027, 1, 15))), List.of(), OPERATOR);
        FreightSurcharge always = surcharge(f, "常驻费", FreightSurcharge.Category.GENERAL,
                FreightSurcharge.CalcType.FIXED, 2);
        always.setAmount(bd("1"));
        surchargeRepository.save(always);
        // SUR-003：窗内 2026-12-01 → 0.5 命中
        var in = engine.calculate(TENANT, plan, factsOn("WIN34", LocalDate.of(2026, 12, 1), parcelKg("0.5")));
        assertAmount("11.5000", in.total());
        // SUR-004：窗外 2026-03-01 → 无旺季行、留痕；常驻费不受影响
        var out = engine.calculate(TENANT, plan, factsOn("WIN34", LocalDate.of(2026, 3, 1), parcelKg("0.5")));
        assertAmount("11.0000", out.total());
        assertTrue(out.trace().contains("不在生效窗"), out.trace());
        // 边界含首尾
        assertAmount("11.5000", engine.calculate(TENANT, plan,
                factsOn("WIN34", LocalDate.of(2026, 11, 15), parcelKg("0.5"))).total());
        assertAmount("11.5000", engine.calculate(TENANT, plan,
                factsOn("WIN34", LocalDate.of(2027, 1, 15), parcelKg("0.5"))).total());
        // TC-035：两不相交窗——第二窗命中、窗间不命中
        Freight f2 = kgFreightWithSurcharge(plan, "WIN35", "10");
        FreightSurcharge dual = surcharge(f2, "双窗费", FreightSurcharge.Category.GENERAL,
                FreightSurcharge.CalcType.FIXED, 1);
        dual.setAmount(bd("2"));
        surchargeRepository.save(dual);
        freightService.saveSurcharge(TENANT, dual, List.of(
                window(dual, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31)),
                window(dual, LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 30))), List.of(), OPERATOR);
        assertAmount("12.0000", engine.calculate(TENANT, plan,
                factsOn("WIN35", LocalDate.of(2026, 6, 15), parcelKg("0.5"))).total());
        assertAmount("10.0000", engine.calculate(TENANT, plan,
                factsOn("WIN35", LocalDate.of(2026, 3, 15), parcelKg("0.5"))).total());
    }

    private SurchargeWindow window(FreightSurcharge s, LocalDate from, LocalDate to) {
        SurchargeWindow w = new SurchargeWindow();
        w.setSurchargeId(s.getId());
        w.setFromDate(from);
        w.setToDate(to);
        return w;
    }

    // ---------- 互斥组（TC-WP08-036/037） ----------

    @Test
    void tc036_037_mutex_maxAmount_priority_andUngroupedStacks() {
        var fx = newWarehouseFixture("F836");
        PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-836");
        Freight f = kgFreightWithSurcharge(plan, "MUT36", "10");
        FreightSurcharge a = surcharge(f, "互斥A-3元", FreightSurcharge.Category.GENERAL,
                FreightSurcharge.CalcType.FIXED, 1);
        a.setAmount(bd("3"));
        a.setMutexGroup("G1");
        a.setMutexSeq(2);
        a.setMutexMode(FreightSurcharge.MutexMode.MAX_AMOUNT);
        surchargeRepository.save(a);
        FreightSurcharge b = surcharge(f, "互斥B-5元", FreightSurcharge.Category.GENERAL,
                FreightSurcharge.CalcType.FIXED, 2);
        b.setAmount(bd("5"));
        b.setMutexGroup("G1");
        b.setMutexSeq(1);
        b.setMutexMode(FreightSurcharge.MutexMode.MAX_AMOUNT);
        surchargeRepository.save(b);
        FreightSurcharge free = surcharge(f, "独立费", FreightSurcharge.Category.GENERAL,
                FreightSurcharge.CalcType.FIXED, 3);
        free.setAmount(bd("1"));
        surchargeRepository.save(free);
        // 取大：只留 5 元 + 独立费 1 → 10+5+1 = 16；被裁项留痕不成行
        var r = engine.calculate(TENANT, plan, facts("MUT36", "90210", parcelKg("0.5")));
        assertAmount("16.0000", r.total());
        assertTrue(r.lines().stream().noneMatch(l -> l.name().contains("互斥A")), r.trace());
        assertTrue(r.trace().contains("裁掉"), r.trace());

        Freight f2 = kgFreightWithSurcharge(plan, "MUT37", "10");
        FreightSurcharge p1 = surcharge(f2, "优先-小额", FreightSurcharge.Category.GENERAL,
                FreightSurcharge.CalcType.FIXED, 1);
        p1.setAmount(bd("3"));
        p1.setMutexGroup("G2");
        p1.setMutexSeq(1);
        p1.setMutexMode(FreightSurcharge.MutexMode.PRIORITY);
        surchargeRepository.save(p1);
        FreightSurcharge p2 = surcharge(f2, "优先-大额", FreightSurcharge.Category.GENERAL,
                FreightSurcharge.CalcType.FIXED, 2);
        p2.setAmount(bd("5"));
        p2.setMutexGroup("G2");
        p2.setMutexSeq(2);
        p2.setMutexMode(FreightSurcharge.MutexMode.PRIORITY);
        surchargeRepository.save(p2);
        // 优先级：序号小者胜出（3 元），即使金额更小
        var rp = engine.calculate(TENANT, plan, facts("MUT37", "90210", parcelKg("0.5")));
        assertAmount("13.0000", rp.total());
    }

    // ---------- 外挂燃油（TC-WP08-038/039） ----------

    @Test
    void tc038_039_externalFuelRate_discount_snapshot_appendOnlyNoDrift() {
        var fx = newWarehouseFixture("F838");
        PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-838");
        FuelRateTable table = fuelRateTableService.createTable(TENANT, "EXT-FUEL", "外挂燃油表", OPERATOR);
        fuelRateTableService.appendRow(TENANT, table.getId(),
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 6, 30), bd("29"), OPERATOR);
        fuelRateTableService.appendRow(TENANT, table.getId(),
                LocalDate.of(2026, 7, 1), LocalDate.of(2026, 12, 31), bd("30"), OPERATOR);
        Freight f = kgFreightWithSurcharge(plan, "EXT38", "100");
        FreightSurcharge fuel = surcharge(f, "外挂燃油", FreightSurcharge.Category.FUEL,
                FreightSurcharge.CalcType.PERCENT, 1);
        fuel.setRateSource(FreightSurcharge.RateSource.EXTERNAL);
        fuel.setRateTableId(table.getId());
        fuel.setDiscountFactor(bd("0.8"));
        fuel.setPctBase(FreightSurcharge.PercentBase.BASE_FREIGHT);
        surchargeRepository.save(fuel);
        // 2026-03-01：29 × 0.8 = 23.2% × 100 = 23.2000，trace 带快照
        var r = engine.calculate(TENANT, plan, factsOn("EXT38", LocalDate.of(2026, 3, 1), parcelKg("0.5")));
        assertAmount("23.2000", r.fuelTotal());
        assertTrue(r.trace().contains("快照"), r.trace());
        // 只追加不改：与已有行重叠的新行被拦截
        assertThrows(BizException.class, () -> fuelRateTableService.appendRow(TENANT, table.getId(),
                LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 31), bd("99"), OPERATOR));
        // 追加未来行后历史期重算不漂移
        fuelRateTableService.appendRow(TENANT, table.getId(),
                LocalDate.of(2027, 1, 1), LocalDate.of(2027, 12, 31), bd("50"), OPERATOR);
        var again = engine.calculate(TENANT, plan, factsOn("EXT38", LocalDate.of(2026, 3, 1), parcelKg("0.5")));
        assertAmount("23.2000", again.fuelTotal());
        // 当期行切换：2026-08-01 → 30 × 0.8 = 24%
        var aug = engine.calculate(TENANT, plan, factsOn("EXT38", LocalDate.of(2026, 8, 1), parcelKg("0.5")));
        assertAmount("24.0000", aug.fuelTotal());
    }

    // ---------- 税费类目（TC-WP08-040/041） ----------

    private FreightSurcharge taxOn(Freight f, String name, String pct,
                                   FreightSurcharge.PercentBase base, int sort) {
        FreightSurcharge t = surcharge(f, name, FreightSurcharge.Category.TAX,
                FreightSurcharge.CalcType.PERCENT, sort);
        t.setRatePct(bd(pct));
        t.setPctBase(base);
        return surchargeRepository.save(t);
    }

    @Test
    void tc040_tax_threeBases_independent() {
        var fx = newWarehouseFixture("F840");
        PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-840");
        // 基数一：基础运费 100 × 10% = 10
        Freight fa = kgFreightWithSurcharge(plan, "TAX40A", "100");
        taxOn(fa, "税A", "10", FreightSurcharge.PercentBase.BASE_FREIGHT, 1);
        assertAmount("110.0000", engine.calculate(TENANT, plan,
                facts("TAX40A", "90210", parcelKg("0.5"))).total());
        // 基数二：运费（含附加费+燃油）= 100 + 20 + 10 = 130 × 10% = 13
        Freight fb = kgFreightWithSurcharge(plan, "TAX40B", "100");
        FreightSurcharge gen = surcharge(fb, "一般费", FreightSurcharge.Category.GENERAL,
                FreightSurcharge.CalcType.FIXED, 1);
        gen.setAmount(bd("20"));
        surchargeRepository.save(gen);
        FreightSurcharge fuelB = surcharge(fb, "燃油B", FreightSurcharge.Category.FUEL,
                FreightSurcharge.CalcType.PERCENT, 2);
        fuelB.setRatePct(bd("10"));
        fuelB.setPctBase(FreightSurcharge.PercentBase.BASE_FREIGHT);
        surchargeRepository.save(fuelB);
        taxOn(fb, "税B", "10", FreightSurcharge.PercentBase.FREIGHT_INCL_SURCHARGES_AND_FUEL, 3);
        assertAmount("143.0000", engine.calculate(TENANT, plan,
                facts("TAX40B", "90210", parcelKg("0.5"))).total());
        // 基数三：保险金额 250 × 10% = 25（与运费无关）
        Freight fc = kgFreightWithSurcharge(plan, "TAX40C", "100");
        taxOn(fc, "税C", "10", FreightSurcharge.PercentBase.INSURED_AMOUNT, 1);
        var rc = engine.calculate(TENANT, plan, FreightFacts.builder().channelCode("TAX40C")
                .destinationZip("90210").businessDate(BIZ).insuredAmount(bd("250"))
                .parcels(List.of(parcelKg("0.5"))).build());
        assertAmount("125.0000", rc.total());
    }

    @Test
    void deep33_tax_insuredBaseZero_traceExplicitNotSilent() {
        // 深挖三十三轮保险 D0005 评估：真实单据无保险金额录入字段，
        // 存量启用 INSURED_AMOUNT 基数时基数恒 0——trace 须明示原因，
        // 不得静默按 0 计费（异常必有落点）。
        var fx = newWarehouseFixture("F843");
        PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-843");
        Freight f = kgFreightWithSurcharge(plan, "TAX43", "100");
        taxOn(f, "保险税", "10", FreightSurcharge.PercentBase.INSURED_AMOUNT, 1);
        var r = engine.calculate(TENANT, plan, facts("TAX43", "90210", parcelKg("0.5")));
        assertAmount("100.0000", r.total());
        assertTrue(r.trace().contains("保险金额为 0"), r.trace());
        assertTrue(r.trace().contains("无录入字段"), r.trace());
    }

    @Test
    void tc041_tax_provinceTable_hitAndFallbackWithTrace() {
        var fx = newWarehouseFixture("F841");
        PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-841");
        Freight f = kgFreightWithSurcharge(plan, "TAX41", "100");
        FreightSurcharge tax = taxOn(f, "省州税", "5", FreightSurcharge.PercentBase.BASE_FREIGHT, 1);
        SurchargeProvinceRate ca = new SurchargeProvinceRate();
        ca.setTenantId(TENANT);
        ca.setSurchargeId(tax.getId());
        ca.setProvince("CA");
        ca.setRatePct(bd("8"));
        ca.setCreatedBy(OPERATOR);
        ca.setUpdatedBy(OPERATOR);
        freightService.saveSurcharge(TENANT, tax, List.of(), List.of(ca), OPERATOR);
        // 命中 CA → 8%
        var hit = engine.calculate(TENANT, plan, FreightFacts.builder().channelCode("TAX41")
                .destinationZip("90210").destinationState("CA").businessDate(BIZ)
                .parcels(List.of(parcelKg("0.5"))).build());
        assertAmount("108.0000", hit.total());
        // 未命中 NV → 回退默认 5% 并留痕（不静默按 0/最高档）
        var miss = engine.calculate(TENANT, plan, FreightFacts.builder().channelCode("TAX41")
                .destinationZip("90210").destinationState("NV").businessDate(BIZ)
                .parcels(List.of(parcelKg("0.5"))).build());
        assertAmount("105.0000", miss.total());
        assertTrue(miss.trace().contains("回退默认比例"), miss.trace());
    }

    // ---------- 模板快照与同步（TC-WP08-009）/ 段表导入（010/011/012） ----------

    @Test
    void tc009_templateSnapshot_noPropagation_syncAligns() {
        var fx = newWarehouseFixture("F809");
        PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-809");
        var schemeResult = zoneSchemeService.saveScheme(TENANT, null, "快照分区", "US",
                List.of(new ZoneSchemeService.RowInput("Z2", "90000", "99999")), OPERATOR);
        com.fleexspace.billing.freight.domain.FreightTemplate template =
                new com.fleexspace.billing.freight.domain.FreightTemplate();
        template.setTenantId(TENANT);
        template.setName("快照模板");
        template.setMethod(FreightMethod.BAND_TOTAL);
        template.setUnitSystem(WeightUnit.KG);
        template.setDivisor(5000);
        template.setZoneSchemeId(schemeResult.scheme().getId());
        template.setCreatedBy(OPERATOR);
        template.setUpdatedBy(OPERATOR);
        template = templateRepository.save(template);
        bandImportService.importBands(TENANT, FreightBand.OwnerType.TEMPLATE, template.getId(),
                WeightUnit.KG, List.of(new BandImportService.ImportRow(1, bd("1"), BandImportService.RowUnit.KG,
                        Map.of("Z2", bd("5")))), false, OPERATOR);
        Freight f = freightService.createFromTemplate(TENANT, template.getId(), "快照物流费", "SNAP09", OPERATOR);
        freightService.attachToPlan(TENANT, plan.getId(), f.getId(), OPERATOR);
        assertAmount("5.0000", engine.calculate(TENANT, plan,
                facts("SNAP09", "90210", parcelKg("0.5"))).total());
        // 改模板段价 → 物流费不传播
        bandImportService.importBands(TENANT, FreightBand.OwnerType.TEMPLATE, template.getId(),
                WeightUnit.KG, List.of(new BandImportService.ImportRow(1, bd("1"), BandImportService.RowUnit.KG,
                        Map.of("Z2", bd("9")))), true, OPERATOR);
        assertAmount("5.0000", engine.calculate(TENANT, plan,
                facts("SNAP09", "90210", parcelKg("0.5"))).total());
        assertEquals(FreightService.SyncStatus.SYNCED, freightService.syncStatus(TENANT, f.getId()).status());
        // 改模板分区行数 → 未同步；一键同步后对齐（分区行与段表对称）
        zoneSchemeService.saveScheme(TENANT, schemeResult.scheme().getId(), "快照分区", "US",
                List.of(new ZoneSchemeService.RowInput("Z2", "90000", "99999"),
                        new ZoneSchemeService.RowInput("Z8", "10000", "19999")), OPERATOR);
        var report = freightService.syncStatus(TENANT, f.getId());
        assertEquals(FreightService.SyncStatus.OUT_OF_SYNC, report.status());
        var outcome = freightService.syncFromTemplate(TENANT, f.getId(), OPERATOR);
        assertTrue(outcome.affectedPlanCodes().contains("QS-809"), outcome.affectedPlanCodes().toString());
        assertEquals(FreightService.SyncStatus.SYNCED, freightService.syncStatus(TENANT, f.getId()).status());
        assertAmount("9.0000", engine.calculate(TENANT, plan,
                facts("SNAP09", "90210", parcelKg("0.5"))).total());
    }

    @Test
    void tc010_011_012_bandImport_atomic_scale3_duplicateBoundary_overwriteConfirm() {
        // 010：原始结束重量 0.0625（4 位小数）→ 整文件失败、0 条落库
        Freight f = freight(null, "导入校验", "IMP10", FreightMethod.BAND_TOTAL, WeightUnit.LB, 5000, false);
        List<BandImportService.ImportRow> bad = new ArrayList<>();
        bad.add(new BandImportService.ImportRow(1, bd("0.0625"), BandImportService.RowUnit.OZ, Map.of("Z2", bd("4"))));
        bad.add(new BandImportService.ImportRow(2, bd("1"), BandImportService.RowUnit.LB, Map.of("Z2", bd("5"))));
        BizException ex = assertThrows(BizException.class, () -> bandImportService.importBands(
                TENANT, FreightBand.OwnerType.FREIGHT, f.getId(), WeightUnit.LB, bad, false, OPERATOR));
        assertTrue(ex.getMessage().contains("3 位小数"), ex.getMessage());
        assertEquals(0, bandRepository.findByTenantIdAndOwnerTypeAndOwnerId(
                TENANT, FreightBand.OwnerType.FREIGHT, f.getId()).size());
        // 修正为 0.063 → 成功
        List<BandImportService.ImportRow> good = new ArrayList<>();
        good.add(new BandImportService.ImportRow(1, bd("0.063"), BandImportService.RowUnit.OZ, Map.of("Z2", bd("4"))));
        good.add(new BandImportService.ImportRow(2, bd("1"), BandImportService.RowUnit.LB, Map.of("Z2", bd("5"))));
        var result = bandImportService.importBands(TENANT, FreightBand.OwnerType.FREIGHT, f.getId(),
                WeightUnit.LB, good, false, OPERATOR);
        assertEquals(2, result.rowsWritten());
        // 012：已有段表未确认覆盖 → 拦截；确认后覆盖
        assertThrows(BizException.class, () -> bandImportService.importBands(
                TENANT, FreightBand.OwnerType.FREIGHT, f.getId(), WeightUnit.LB, good, false, OPERATOR));
        bandImportService.importBands(TENANT, FreightBand.OwnerType.FREIGHT, f.getId(),
                WeightUnit.LB, good, true, OPERATOR);
        // 011：15.999oz → 1.000 与 1LB 行撞界 → 「重量段不连续」定位行；改 0.999 等效（15.984oz）通过
        Freight f2 = freight(null, "撞界校验", "IMP11", FreightMethod.BAND_TOTAL, WeightUnit.LB, 5000, false);
        List<BandImportService.ImportRow> collide = List.of(
                new BandImportService.ImportRow(1, bd("15.999"), BandImportService.RowUnit.OZ, Map.of("Z2", bd("4"))),
                new BandImportService.ImportRow(2, bd("1"), BandImportService.RowUnit.LB, Map.of("Z2", bd("5"))));
        BizException ex2 = assertThrows(BizException.class, () -> bandImportService.importBands(
                TENANT, FreightBand.OwnerType.FREIGHT, f2.getId(), WeightUnit.LB, collide, false, OPERATOR));
        assertTrue(ex2.getMessage().contains("重量段不连续"), ex2.getMessage());
        List<BandImportService.ImportRow> fixed = List.of(
                new BandImportService.ImportRow(1, bd("15.984"), BandImportService.RowUnit.OZ, Map.of("Z2", bd("4"))),
                new BandImportService.ImportRow(2, bd("1"), BandImportService.RowUnit.LB, Map.of("Z2", bd("5"))));
        bandImportService.importBands(TENANT, FreightBand.OwnerType.FREIGHT, f2.getId(),
                WeightUnit.LB, fixed, false, OPERATOR);
    }

    @Test
    void tc020_planAttach_duplicateChannelRejected() {
        var fx = newWarehouseFixture("F820");
        PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-820");
        Freight a = freight(null, "渠道A", "DUP20", FreightMethod.BAND_TOTAL, WeightUnit.KG, 5000, false);
        Freight b = freight(null, "渠道B", "DUP20", FreightMethod.BAND_TOTAL, WeightUnit.KG, 5000, false);
        freightService.attachToPlan(TENANT, plan.getId(), a.getId(), OPERATOR);
        BizException ex = assertThrows(BizException.class,
                () -> freightService.attachToPlan(TENANT, plan.getId(), b.getId(), OPERATOR));
        assertTrue(ex.getMessage().contains("一渠道一条"), ex.getMessage());
    }

    // ---------- 费用试算（TC-WP08-027/033，与实扣同源） ----------

    @Autowired
    private com.fleexspace.billing.freight.service.BillingTrialService trialService;

    @Test
    void tc027_trial_equalsActualDeduction_65000() {
        var fx = newWarehouseFixture("F827");
        Customer c = newCustomer();
        PricingPlan plan = planWithFuel(c, fx.warehouse(), "QS-827", "10");
        qsFreight(plan, "QS27");
        // 出库操作费 $1/件（与 QS26112100 同口径）
        com.fleexspace.billing.domain.FeeItem item = feeItemService.createFeeItem(TENANT,
                feeItem("出库操作费", com.fleexspace.billing.domain.FeeItem.Category.OUTBOUND_OPERATION,
                        com.fleexspace.billing.domain.FeeItem.CalcVariable.QTY),
                List.of(rule(List.of(tier(null, null, "1")))), OPERATOR);
        planService.attachFeeItem(TENANT, plan.getId(), item.getId(),
                com.fleexspace.billing.domain.PlanFeeItem.AdjustmentType.NONE, null,
                com.fleexspace.billing.domain.PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);
        // 试算：0.5kg 单包裹 → 基础 5 + 方案燃油 0.5 + 操作费 1 = 6.5000（实扣同值在集成测试验）
        var trial = trialService.trialOutbound(TENANT,
                com.fleexspace.billing.service.FeeFacts.builder()
                        .customerId(c.getId()).warehouseId(fx.warehouse().getId()).businessDate(BIZ)
                        .channelCode("QS27").qty(1).build(),
                facts("QS27", "90210", parcelKg("0.5")));
        assertAmount("5.5000", trial.freightTotal());
        assertAmount("1.0000", trial.operationFeeTotal());
        assertAmount("6.5000", trial.total());
    }

    @Test
    void tc033_trial_formulaStepsVisible() {
        var fx = newWarehouseFixture("F833");
        Customer c = newCustomer();
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-833");
        formulaFreight(plan, "FORM33", "17", "2", "30", null, null, null);
        var trial = trialService.trialOutbound(TENANT,
                com.fleexspace.billing.service.FeeFacts.builder()
                        .customerId(c.getId()).warehouseId(fx.warehouse().getId()).businessDate(BIZ)
                        .channelCode("FORM33").qty(1).build(),
                facts("FORM33", "10001", parcelKg("10")));
        assertAmount("37.0000", trial.total());
        assertTrue(trial.trace().contains("公式型") && trial.trace().contains("基础费")
                && trial.trace().contains("计费重"), trial.trace());
    }
}
