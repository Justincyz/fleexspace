package com.fleexspace.billing;

import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.PlanRentTable;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.freight.domain.Freight;
import com.fleexspace.billing.freight.domain.FreightBand;
import com.fleexspace.billing.freight.domain.FreightMethod;
import com.fleexspace.billing.freight.domain.FreightSurcharge;
import com.fleexspace.billing.freight.domain.FreightZoneParam;
import com.fleexspace.billing.freight.domain.WeightUnit;
import com.fleexspace.billing.freight.repo.FreightSurchargeRepository;
import com.fleexspace.billing.freight.repo.FreightZoneParamRepository;
import com.fleexspace.billing.freight.repo.ZoneRowRepository;
import com.fleexspace.billing.freight.service.BandImportService;
import com.fleexspace.billing.freight.service.FreightService;
import com.fleexspace.billing.freight.service.FuelRateTableService;
import com.fleexspace.billing.freight.service.ZoneSchemeService;
import com.fleexspace.billing.repo.PlanRentTableRepository;
import com.fleexspace.billing.repo.PlanRentTierRepository;
import com.fleexspace.billing.service.FeeItemService;
import com.fleexspace.billing.service.RentService;
import com.fleexspace.common.error.BizException;
import com.fleexspace.masterdata.domain.Customer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖二十九轮·计费并发锁残面：整表替换 / check-then-act 此前无父行锁，
 * 两路并发各删旧集（或各查空）再各写新集，终态成并集双收 / 双落。
 * 修复口径：一切整表替换与存在性校验先锁父行（方案/费用项/分区方案/
 * 物流费/模板/燃油表）串行化。整表类断言终态恰为 A 集或恰为 B 集；
 * 校验类断言恰一成、败者明示拒绝。TDD 先红后绿。
 */
class DeepSweep29BillingConcurrencyTest extends AbstractWp09Test {

    @Autowired
    private FreightService freightService;
    @Autowired
    private FuelRateTableService fuelRateTableService;
    @Autowired
    private ZoneSchemeService zoneSchemeService;
    @Autowired
    private BandImportService bandImportService;
    @Autowired
    private FreightSurchargeRepository surchargeRepository;
    @Autowired
    private FreightZoneParamRepository paramRepository;
    @Autowired
    private ZoneRowRepository schemeRowRepository;
    @Autowired
    private PlanRentTableRepository rentTableRepository;
    @Autowired
    private PlanRentTierRepository rentTierRepository;

    /** 两路并发，返回每路结果串：OK / BIZ:<code> / ERR:<异常>。 */
    private List<String> race(Callable<?> a, Callable<?> b) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<String>> futures = new ArrayList<>();
            for (Callable<?> task : List.of(a, b)) {
                futures.add(pool.submit(() -> {
                    start.await();
                    try {
                        task.call();
                        return "OK";
                    } catch (BizException e) {
                        return "BIZ:" + e.errorCode().name();
                    } catch (Exception e) {
                        return "ERR:" + e.getClass().getSimpleName() + ":" + e.getMessage();
                    }
                }));
            }
            start.countDown();
            List<String> results = new ArrayList<>();
            for (Future<String> f : futures) {
                results.add(f.get(120, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    private void assertExactlyOneOk(List<String> results, String what) {
        List<String> sorted = results.stream().sorted().toList();
        assertEquals(List.of("BIZ:VALIDATION_FAILED", "OK"), sorted,
                what + " 并发恰一成、败者明示拒绝，实际 " + results);
    }

    private void assertBothOk(List<String> results, String what) {
        assertEquals(List.of("OK", "OK"), results, what + " 整表替换两路均应成功串行落定，实际 " + results);
    }

    // ---------- ① 费用项规则整表替换 ----------

    private List<FeeItemService.RuleDraft> feeRules(int basePrice, int count) {
        List<FeeItemService.RuleDraft> rules = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            rules.add(rule(List.of(tier(null, null, String.valueOf(basePrice + i)))));
        }
        return rules;
    }

    /** 更新草稿：渠道集合须可变（ElementCollection 托管后 Hibernate 会原地增删）。 */
    private FeeItem feeItemDraft(String name) {
        FeeItem draft = feeItem(name, FeeItem.Category.OUTBOUND_OPERATION, FeeItem.CalcVariable.QTY);
        draft.setApplicableChannels(new HashSet<>(Set.of(FeeItem.ALL_CHANNELS)));
        return draft;
    }

    private Set<String> feeRulePrices(long feeItemId) {
        Set<String> prices = new HashSet<>();
        for (FeeItemService.RuleDraft r : feeItemService.loadRules(TENANT, feeItemId)) {
            for (FeeItemService.TierDraft t : r.tiers()) {
                prices.add(t.unitPrice().stripTrailingZeros().toPlainString());
            }
        }
        return prices;
    }

    private static Set<String> priceSet(int basePrice, int count) {
        Set<String> set = new HashSet<>();
        for (int i = 0; i < count; i++) {
            set.add(String.valueOf(basePrice + i));
        }
        return set;
    }

    @Test
    void concurrentUpdateFeeItem_rulesExactlyAOrB_notUnion() throws Exception {
        int count = 20;
        for (int round = 0; round < 4; round++) {
            FeeItem item = feeItemService.createFeeItem(TENANT,
                    feeItem("D29费用项" + round, FeeItem.Category.OUTBOUND_OPERATION, FeeItem.CalcVariable.QTY),
                    feeRules(1, count), OPERATOR);
            long id = item.getId();
            List<String> results = race(
                    () -> feeItemService.updateFeeItem(TENANT, id, feeItemDraft("D29费用项A"),
                            feeRules(100, count), OPERATOR),
                    () -> feeItemService.updateFeeItem(TENANT, id, feeItemDraft("D29费用项B"),
                            feeRules(200, count), OPERATOR));
            assertBothOk(results, "费用项规则替换第 " + round + " 轮");
            Set<String> prices = feeRulePrices(id);
            assertTrue(prices.equals(priceSet(100, count)) || prices.equals(priceSet(200, count)),
                    "第 " + round + " 轮规则终态须恰 A 或恰 B（并集双收即双计费），实际 " + prices);
        }
    }

    // ---------- ② 仓租表首建 / 整表替换 ----------

    private List<RentService.TierInput> rentTiers(int firstFrom, int count) {
        List<RentService.TierInput> tiers = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int from = firstFrom + i * 10;
            Integer to = i == count - 1 ? null : from + 9;
            Map<Integer, BigDecimal> rates = new HashMap<>();
            for (int m = 1; m <= 12; m++) {
                rates.put(m, bd("1.0"));
            }
            tiers.add(new RentService.TierInput(from, to, rates));
        }
        return tiers;
    }

    private static Set<Integer> fromSet(int firstFrom, int count) {
        Set<Integer> set = new HashSet<>();
        for (int i = 0; i < count; i++) {
            set.add(firstFrom + i * 10);
        }
        return set;
    }

    private void assertRentExactlyAOrB(long planId, int count, String what) {
        List<PlanRentTable> tables = rentTableRepository.findByTenantIdAndPlanId(TENANT, planId);
        assertEquals(1, tables.size(), what + " 仓租表须恰一张（首建双落即双表双收），实际 " + tables.size());
        Set<Integer> froms = new HashSet<>();
        rentTierRepository.findByTenantIdAndRentTableId(TENANT, tables.get(0).getId())
                .forEach(t -> froms.add(t.getAgeFromDay()));
        assertTrue(froms.equals(fromSet(1, count)) || froms.equals(fromSet(2, count)),
                what + " 档终态须恰 A 或恰 B，实际 " + froms);
    }

    @Test
    void concurrentSaveRentTable_firstCreateAndReplace_exactlyAOrB() throws Exception {
        var fx = newWarehouseFixture("W29RENT");
        int count = 15;
        // 首建：两路同时对无表方案保存，不得双建两张表
        for (int round = 0; round < 4; round++) {
            Customer c = newCustomer();
            PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-29RENT-C" + round);
            long planId = plan.getId();
            List<String> results = race(
                    () -> rentService.saveRentTable(TENANT, planId, PlanRentTable.InventoryType.PRODUCT,
                            null, rentTiers(1, count), OPERATOR),
                    () -> rentService.saveRentTable(TENANT, planId, PlanRentTable.InventoryType.PRODUCT,
                            null, rentTiers(2, count), OPERATOR));
            assertBothOk(results, "仓租首建第 " + round + " 轮");
            assertRentExactlyAOrB(planId, count, "仓租首建第 " + round + " 轮");
        }
        // 整表替换：已有表两路同时全量替换，档集不得并集
        for (int round = 0; round < 4; round++) {
            Customer c = newCustomer();
            PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-29RENT-R" + round);
            long planId = plan.getId();
            rentService.saveRentTable(TENANT, planId, PlanRentTable.InventoryType.PRODUCT,
                    null, rentTiers(3, count), OPERATOR);
            List<String> results = race(
                    () -> rentService.saveRentTable(TENANT, planId, PlanRentTable.InventoryType.PRODUCT,
                            null, rentTiers(1, count), OPERATOR),
                    () -> rentService.saveRentTable(TENANT, planId, PlanRentTable.InventoryType.PRODUCT,
                            null, rentTiers(2, count), OPERATOR));
            assertBothOk(results, "仓租替换第 " + round + " 轮");
            assertRentExactlyAOrB(planId, count, "仓租替换第 " + round + " 轮");
        }
    }

    // ---------- ⑤ 方案挂物流费同渠道 ----------

    private Freight freight(String channel, String name) {
        Freight f = new Freight();
        f.setName(name);
        f.setChannelCode(channel);
        f.setMethod(FreightMethod.BAND_TOTAL);
        f.setUnitSystem(WeightUnit.KG);
        f.setDivisor(5000);
        return freightService.createDirect(TENANT, f, OPERATOR);
    }

    @Test
    void concurrentAttachToPlan_sameChannel_exactlyOneSucceeds() throws Exception {
        var fx = newWarehouseFixture("W29ATT");
        for (int round = 0; round < 8; round++) {
            PricingPlan plan = approvedPlan(newCustomer(), fx.warehouse(), "QS-29ATT-" + round);
            Freight a = freight("D29CH", "D29物流费A" + round);
            Freight b = freight("D29CH", "D29物流费B" + round);
            long planId = plan.getId();
            List<String> results = race(
                    () -> freightService.attachToPlan(TENANT, planId, a.getId(), OPERATOR),
                    () -> freightService.attachToPlan(TENANT, planId, b.getId(), OPERATOR));
            assertExactlyOneOk(results, "同渠道挂方案第 " + round + " 轮");
            assertEquals(1, planFreightRepository.findByTenantIdAndPlanId(TENANT, planId).size(),
                    "第 " + round + " 轮方案同渠道挂载须恰一条（一渠道一条）");
        }
    }

    // ---------- ⑥ 燃油费率行重叠 ----------

    @Test
    void concurrentAppendFuelRow_overlapping_exactlyOneSucceeds() throws Exception {
        for (int round = 0; round < 8; round++) {
            var table = fuelRateTableService.createTable(TENANT, "D29FUEL" + round, "D29燃油表" + round, OPERATOR);
            // 预置历史行拉长重叠扫描窗（与竞速区间不重叠）
            for (int y = 2000; y < 2050; y++) {
                fuelRateTableService.appendRow(TENANT, table.getId(),
                        LocalDate.of(y, 1, 1), LocalDate.of(y, 12, 31), bd("10"), OPERATOR);
            }
            long tableId = table.getId();
            List<String> results = race(
                    () -> fuelRateTableService.appendRow(TENANT, tableId,
                            LocalDate.of(2100, 1, 1), LocalDate.of(2100, 12, 31), bd("20"), OPERATOR),
                    () -> fuelRateTableService.appendRow(TENANT, tableId,
                            LocalDate.of(2100, 6, 1), LocalDate.of(2101, 5, 31), bd("30"), OPERATOR));
            assertExactlyOneOk(results, "燃油行重叠第 " + round + " 轮");
            long raced = fuelRateTableService.rows(TENANT, tableId).stream()
                    .filter(r -> !r.getPeriodFrom().isBefore(LocalDate.of(2100, 1, 1))).count();
            assertEquals(1, raced, "第 " + round + " 轮重叠区间费率行须恰一行（同日双费率歧义）");
        }
    }

    // ---------- ④ 附加费互斥组模式 ----------

    private FreightSurcharge surchargeDraft(Freight f, String name, FreightSurcharge.MutexMode mode) {
        FreightSurcharge s = new FreightSurcharge();
        s.setFreightId(f.getId());
        s.setName(name);
        s.setCategory(FreightSurcharge.Category.GENERAL);
        s.setCalcType(FreightSurcharge.CalcType.FIXED);
        s.setAmount(bd("5"));
        s.setMutexGroup("G29");
        s.setMutexMode(mode);
        s.setEnabled(true);
        return s;
    }

    @Test
    void concurrentSaveSurcharge_mutexModeConflict_exactlyOneSucceeds() throws Exception {
        for (int round = 0; round < 6; round++) {
            Freight f = freight("D29SUR" + round, "D29附加费物流费" + round);
            // 预置存量附加费拉长互斥扫描窗
            for (int i = 0; i < 50; i++) {
                FreightSurcharge dummy = new FreightSurcharge();
                dummy.setTenantId(TENANT);
                dummy.setFreightId(f.getId());
                dummy.setName("D29存量" + i);
                dummy.setCategory(FreightSurcharge.Category.GENERAL);
                dummy.setCalcType(FreightSurcharge.CalcType.FIXED);
                dummy.setAmount(bd("1"));
                dummy.setSortOrder(i);
                dummy.setEnabled(true);
                dummy.setCreatedBy(OPERATOR);
                dummy.setUpdatedBy(OPERATOR);
                surchargeRepository.save(dummy);
            }
            List<String> results = race(
                    () -> freightService.saveSurcharge(TENANT,
                            surchargeDraft(f, "D29互斥甲", FreightSurcharge.MutexMode.MAX_AMOUNT),
                            List.of(), List.of(), OPERATOR),
                    () -> freightService.saveSurcharge(TENANT,
                            surchargeDraft(f, "D29互斥乙", FreightSurcharge.MutexMode.PRIORITY),
                            List.of(), List.of(), OPERATOR));
            assertExactlyOneOk(results, "附加费互斥组第 " + round + " 轮");
            long inGroup = surchargeRepository
                    .findByTenantIdAndFreightIdOrderBySortOrderAsc(TENANT, f.getId()).stream()
                    .filter(s -> "G29".equals(s.getMutexGroup())).count();
            assertEquals(1, inGroup, "第 " + round + " 轮互斥组内模式冲突两路须恰落一行");
        }
    }

    // ---------- ③ 分区方案整表替换 / ④ 物流费分区行替换、段表导入、分区参数 upsert ----------

    private List<ZoneSchemeService.RowInput> zoneRows(String prefix, int count) {
        List<ZoneSchemeService.RowInput> rows = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            rows.add(new ZoneSchemeService.RowInput(prefix + i,
                    String.format("%05d", i * 100), String.format("%05d", i * 100 + 99)));
        }
        return rows;
    }

    private static Set<String> zoneCodeSet(String prefix, int count) {
        Set<String> set = new HashSet<>();
        for (int i = 0; i < count; i++) {
            set.add(prefix + i);
        }
        return set;
    }

    @Test
    void concurrentSaveSchemeAndReplaceZoneRows_exactlyAOrB() throws Exception {
        int count = 30;
        for (int round = 0; round < 3; round++) {
            var created = zoneSchemeService.saveScheme(TENANT, null, "D29分区方案" + round, "US",
                    zoneRows("Z0-", count), OPERATOR);
            long schemeId = created.scheme().getId();
            List<String> results = race(
                    () -> zoneSchemeService.saveScheme(TENANT, schemeId, "D29分区方案A", "US",
                            zoneRows("ZA-", count), OPERATOR),
                    () -> zoneSchemeService.saveScheme(TENANT, schemeId, "D29分区方案B", "US",
                            zoneRows("ZB-", count), OPERATOR));
            assertBothOk(results, "分区方案替换第 " + round + " 轮");
            Set<String> codes = new HashSet<>();
            schemeRowRepository.findByTenantIdAndSchemeIdOrderBySortOrderAsc(TENANT, schemeId)
                    .forEach(r -> codes.add(r.getZoneCode()));
            assertTrue(codes.equals(zoneCodeSet("ZA-", count)) || codes.equals(zoneCodeSet("ZB-", count)),
                    "第 " + round + " 轮分区行终态须恰 A 或恰 B，实际 " + codes);
        }
        for (int round = 0; round < 3; round++) {
            Freight f = freight("D29ZR" + round, "D29分区行物流费" + round);
            freightService.replaceZoneRows(TENANT, f.getId(), zoneRows("Z0-", count), OPERATOR);
            List<String> results = race(
                    () -> freightService.replaceZoneRows(TENANT, f.getId(), zoneRows("ZA-", count), OPERATOR),
                    () -> freightService.replaceZoneRows(TENANT, f.getId(), zoneRows("ZB-", count), OPERATOR));
            assertBothOk(results, "物流费分区行替换第 " + round + " 轮");
            Set<String> codes = new HashSet<>();
            zoneRowRepository.findByTenantIdAndFreightIdOrderBySortOrderAsc(TENANT, f.getId())
                    .forEach(r -> codes.add(r.getZoneCode()));
            assertTrue(codes.equals(zoneCodeSet("ZA-", count)) || codes.equals(zoneCodeSet("ZB-", count)),
                    "第 " + round + " 轮物流费分区行终态须恰 A 或恰 B，实际 " + codes);
        }
    }

    @Test
    void concurrentImportBandsAndSaveZoneParam_exactlyAOrBAndSingleRow() throws Exception {
        int count = 20;
        for (int round = 0; round < 3; round++) {
            Freight f = freight("D29BAND" + round, "D29段表物流费" + round);
            List<BandImportService.ImportRow> rowsA = new ArrayList<>();
            List<BandImportService.ImportRow> rowsB = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                rowsA.add(new BandImportService.ImportRow(i + 1, bd(String.valueOf(i + 1)),
                        BandImportService.RowUnit.KG, Map.of("Z1", bd(String.valueOf(100 + i)))));
                rowsB.add(new BandImportService.ImportRow(i + 1, bd(String.valueOf(i + 1)),
                        BandImportService.RowUnit.KG, Map.of("Z1", bd(String.valueOf(200 + i)))));
            }
            bandImportService.importBands(TENANT, FreightBand.OwnerType.FREIGHT, f.getId(),
                    WeightUnit.KG, rowsA, false, OPERATOR);
            List<String> results = race(
                    () -> bandImportService.importBands(TENANT, FreightBand.OwnerType.FREIGHT, f.getId(),
                            WeightUnit.KG, rowsA, true, OPERATOR),
                    () -> bandImportService.importBands(TENANT, FreightBand.OwnerType.FREIGHT, f.getId(),
                            WeightUnit.KG, rowsB, true, OPERATOR));
            assertBothOk(results, "段表导入第 " + round + " 轮");
            Set<String> prices = new HashSet<>();
            bandRepository.findByTenantIdAndOwnerTypeAndOwnerId(TENANT, FreightBand.OwnerType.FREIGHT, f.getId())
                    .forEach(b -> prices.add(b.getPrice().stripTrailingZeros().toPlainString()));
            assertTrue(prices.equals(priceSet(100, count)) || prices.equals(priceSet(200, count)),
                    "第 " + round + " 轮段表终态须恰 A 或恰 B，实际 " + prices);
        }
        for (int round = 0; round < 6; round++) {
            Freight f = freight("D29ZP" + round, "D29分区参数物流费" + round);
            List<String> results = race(
                    () -> {
                        FreightZoneParam p = new FreightZoneParam();
                        p.setZoneCode("Z1");
                        p.setBaseFee(bd("10"));
                        return freightService.saveZoneParam(TENANT, FreightBand.OwnerType.FREIGHT,
                                f.getId(), p, OPERATOR);
                    },
                    () -> {
                        FreightZoneParam p = new FreightZoneParam();
                        p.setZoneCode("Z1");
                        p.setBaseFee(bd("20"));
                        return freightService.saveZoneParam(TENANT, FreightBand.OwnerType.FREIGHT,
                                f.getId(), p, OPERATOR);
                    });
            assertBothOk(results, "分区参数 upsert 第 " + round + " 轮");
            long rows = paramRepository
                    .findByTenantIdAndOwnerTypeAndOwnerId(TENANT, FreightBand.OwnerType.FREIGHT, f.getId())
                    .stream().filter(p -> "Z1".equals(p.getZoneCode())).count();
            assertEquals(1, rows, "第 " + round + " 轮同分区参数须恰一行（find-or-create 双落即双行）");
        }
    }
}
