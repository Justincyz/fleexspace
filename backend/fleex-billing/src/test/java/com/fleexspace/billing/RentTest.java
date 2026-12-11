package com.fleexspace.billing;

import com.fleexspace.billing.domain.PlanRentTable;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.service.RentService;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WP-07 仓租结构与日结：TC-WP07-018（缺月报警 + 出单标注）/ 019（缩比仓租逐日锚点）/
 * 020（免费期 0 元单照常生成）/ 021（明细四要素与实计体积一致）。
 * 仓租引擎本包落「仓租表结构 + 保存校验 + 日结出单」全链（判断详见交付单）。
 */
class RentTest extends AbstractBillingTest {

    @Autowired
    private RentService rentService;
    @Autowired
    private InventoryService inventoryService;
    @Autowired
    private FeeDocumentRepository feeDocumentRepository;

    private static Map<Integer, java.math.BigDecimal> allMonths(String rate) {
        Map<Integer, java.math.BigDecimal> map = new HashMap<>();
        for (int m = 1; m <= 12; m++) {
            map.put(m, bd(rate));
        }
        return map;
    }

    private FeeDocument rentDoc(Customer c, WarehouseFixture fx, LocalDate rentDate) {
        return feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceIdAndSourceRef(
                        TENANT, FeeDocument.SourceType.RENT, c.getId(),
                        fx.warehouse().getId() + "@" + rentDate + "#PRODUCT")
                .orElseThrow(() -> new AssertionError("仓租单未生成: " + rentDate));
    }

    private void stockBatch(WarehouseFixture fx, Customer c, Product p, LocalDate batchDate, int qty) {
        inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                c.getId(), fx.warehouse().getId(), p.getId(), fx.positiveLocation().getId(),
                batchDate, null, Inventory.Quality.POSITIVE, qty, "TEST", "RENT-" + p.getSku()), OPERATOR);
    }

    @Test
    void tc019_scaledRentDailyAmountsByAgeTier() {
        var fx = newWarehouseFixture("W719R");
        Customer c = newCustomer();
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-719R-A");
        // 缩比仓租（批次 S/J11 锚点）：0.01 CBM，档费率 第1天 0 / 第2天 0.5 / 第3天 0.65 / 第4天 0.75 / 第5–8天 1.0 / 第9天+ 1.5
        rentService.saveRentTable(TENANT, plan.getId(), PlanRentTable.InventoryType.PRODUCT, null, List.of(
                new RentService.TierInput(1, 1, allMonths("0")),
                new RentService.TierInput(2, 2, allMonths("0.5")),
                new RentService.TierInput(3, 3, allMonths("0.65")),
                new RentService.TierInput(4, 4, allMonths("0.75")),
                new RentService.TierInput(5, 8, allMonths("1.0")),
                new RentService.TierInput(9, null, allMonths("1.5"))), OPERATOR);
        // 产品 10×10×10cm = 0.001 CBM/件 × 10 件 = 0.01 CBM
        Product p = newProduct(c, "SKU-719R", "0.1", "10", "10", "10");
        LocalDate putawayDay = LocalDate.of(2026, 6, 10);
        stockBatch(fx, c, p, putawayDay, 10);

        String[] expected = {"0.0000", "0.0050", "0.0065", "0.0075", "0.0100", "0.0100"};
        for (int i = 0; i < expected.length; i++) {
            LocalDate rentDate = putawayDay.plusDays(i);
            rentService.generateDailyRent(TENANT, rentDate, OPERATOR);
            FeeDocument doc = rentDoc(c, fx, rentDate);
            assertEquals(0, bd(expected[i]).compareTo(doc.getTotalAmount()), "第 " + (i + 1) + " 天仓租");
        }
    }

    /**
     * 仓租日结幂等补强（QA 第 10 轮 S3-2）：同一业务日连续两次 generateDailyRent，
     * 第二次不得新增任何单据，本客户单据数与金额逐值不变（此前实现以 sourceRef 查重，
     * 但无双调用断言）。金额取非零值（0.0100），使「总额不变」断言有实际约束力。
     */
    @Test
    void tc019_dailyRentSecondCallSameDateCreatesNoDuplicateDoc() {
        var fx = newWarehouseFixture("W721R");
        Customer c = newCustomer();
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-721R-A");
        rentService.saveRentTable(TENANT, plan.getId(), PlanRentTable.InventoryType.PRODUCT, null,
                List.of(new RentService.TierInput(1, null, allMonths("1.0"))), OPERATOR);
        // 10×10×10cm × 10 件 = 0.01 CBM，费率 1.0 → 0.0100
        Product p = newProduct(c, "SKU-721R", "0.1", "10", "10", "10");
        LocalDate rentDate = LocalDate.of(2026, 8, 20);
        stockBatch(fx, c, p, rentDate.minusDays(2), 10);

        int firstCreated = rentService.generateDailyRent(TENANT, rentDate, OPERATOR);
        assertTrue(firstCreated >= 1, "首次日结应至少为本客户生成 1 张仓租单，实际: " + firstCreated);
        var afterFirst = feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.RENT, c.getId());
        assertEquals(1, afterFirst.size());
        assertEquals(0, bd("0.0100").compareTo(afterFirst.get(0).getTotalAmount()));

        int secondCreated = rentService.generateDailyRent(TENANT, rentDate, OPERATOR);
        assertEquals(0, secondCreated, "同业务日重复日结不得新增任何单据");
        var afterSecond = feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.RENT, c.getId());
        assertEquals(afterFirst.size(), afterSecond.size(), "单据数不得变化");
        assertEquals(afterFirst.get(0).getId(), afterSecond.get(0).getId(), "须仍是同一张单据");
        assertEquals(0, afterFirst.get(0).getTotalAmount().compareTo(afterSecond.get(0).getTotalAmount()),
                "单据金额不得变化");
    }

    @Test
    void tc018_missingMonthRatesWarnAtSave_andRentDocAnnotatesZeroReason() {
        var fx = newWarehouseFixture("W718R");
        Customer c = newCustomer();
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-718R-A");
        // 只给 1 月费率（复刻领星测试方案形态：十一月列无费率曾静默 0 元）
        var result = rentService.saveRentTable(TENANT, plan.getId(), PlanRentTable.InventoryType.PRODUCT, null,
                List.of(new RentService.TierInput(1, null, Map.of(1, bd("0.1")))), OPERATOR);
        assertTrue(result.missingMonthWarnings().stream().anyMatch(w -> w.contains("6 月")),
                "保存时必须对缺月费率报警: " + result.missingMonthWarnings());

        Product p = newProduct(c, "SKU-718R", "0.1", "10", "10", "10");
        LocalDate rentDate = LocalDate.of(2026, 6, 15);
        stockBatch(fx, c, p, rentDate.minusDays(2), 10);
        rentService.generateDailyRent(TENANT, rentDate, OPERATOR);
        FeeDocument doc = rentDoc(c, fx, rentDate);
        // 6 月无费率 → 金额 0，但原因必须落在单据留痕上，禁止静默 0
        assertEquals(0, doc.getTotalAmount().signum());
        assertTrue(doc.getLines().get(0).getCalcTrace().contains("无费率"),
                doc.getLines().get(0).getCalcTrace());
    }

    @Test
    void tc020_freePeriodGeneratesZeroDoc_tc021_detailCarriesFourElements() {
        var fx = newWarehouseFixture("W720R");
        Customer c = newCustomer();
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-720R-A");
        // 代发免费期 45 天以「1–45 天档费率 0」表达，46 天起 1.0/CBM/天
        rentService.saveRentTable(TENANT, plan.getId(), PlanRentTable.InventoryType.PRODUCT, null, List.of(
                new RentService.TierInput(1, 45, allMonths("0")),
                new RentService.TierInput(46, null, allMonths("1.0"))), OPERATOR);
        // 0.5743 m³（100×100×57.43cm × 1 件，批次 T 实测体积）
        Product p = newProduct(c, "SKU-720R", "5", "100", "100", "57.43");
        LocalDate rentDate = LocalDate.of(2026, 6, 15);
        stockBatch(fx, c, p, rentDate.minusDays(9), 1); // 库龄 10 天，免费期内
        rentService.generateDailyRent(TENANT, rentDate, OPERATOR);

        FeeDocument doc = rentDoc(c, fx, rentDate);
        // 免费期内：单照常生成、金额 0.0000（已计费未出账口径由 WP-09 账单层承接）
        assertEquals(0, bd("0.0000").compareTo(doc.getTotalAmount()));
        // TC-WP07-021：明细四要素齐全且计费体积与实计一致（不得重演领星「详情体积 0.0000」缺陷）
        String trace = doc.getLines().get(0).getCalcTrace();
        assertTrue(trace.contains("仓租日期 " + rentDate), trace);
        assertTrue(trace.contains("库存类型 PRODUCT"), trace);
        assertTrue(trace.contains("计算单位 CBM·天"), trace);
        assertTrue(trace.contains("计费体积合计 0.5743 CBM"), trace);
    }

    /**
     * 仓租档起始日请求内重复前置拦截（第十九支完整性兜底服务层配合）：
     * 同起始日两档保存前回 400 VALIDATION_FAILED 明示，不许落库撞 DB 唯一约束回 500；
     * 起始日互异可正常保存。
     */
    @Test
    void rentTableDuplicateTierStartRejected() {
        var fx = newWarehouseFixture("W7IGR");
        Customer c = newCustomer();
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-IGR-01");

        BizException ex = assertThrows(BizException.class, () -> rentService.saveRentTable(
                TENANT, plan.getId(), PlanRentTable.InventoryType.PRODUCT, null,
                List.of(new RentService.TierInput(1, 45, allMonths("0")),
                        new RentService.TierInput(1, 90, allMonths("0.5"))), OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
        assertTrue(ex.getMessage().contains("起始天数重复"), ex.getMessage());

        var result = rentService.saveRentTable(TENANT, plan.getId(), PlanRentTable.InventoryType.PRODUCT, null,
                List.of(new RentService.TierInput(1, 45, allMonths("0")),
                        new RentService.TierInput(46, null, allMonths("0.5"))), OPERATOR);
        assertEquals(plan.getId(), result.table().getPlanId());
    }
}
