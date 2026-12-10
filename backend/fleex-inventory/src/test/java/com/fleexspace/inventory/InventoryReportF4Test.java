package com.fleexspace.inventory;

import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.domain.InventoryTransaction;
import com.fleexspace.inventory.domain.StocktakeOrder;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.inventory.repo.InventoryTransactionRepository;
import com.fleexspace.inventory.service.InventoryQueryService;
import com.fleexspace.inventory.service.InventoryReportService;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 报表 F4 口径补全（TC-WP10-005 ★，规格 §12 / §6.1，证据 开发文档 §34-10/11 + 批次 G）：
 * 库存分析（期间统计）与库龄分析两张报表此前无后端落点，本类钉 F4 三条口径——
 * ① 次品单独列行（质量分行，正品可用/统计不被次品污染）；
 * ② 合计行恒等于明细行之和（逐列勾稽）；
 * ③ 统计值（期初/期末）为负即数据异常：行级标记 + 异常清单呈现，绝不静默。
 * 统计与账本同源（同一流水表）：期末与库存汇总 stockOf 交叉勾稽。
 */
class InventoryReportF4Test extends AbstractInventoryTest {

    @Autowired
    private InventoryService inventoryService;
    @Autowired
    private InventoryQueryService queryService;
    @Autowired
    private InventoryReportService reportService;
    @Autowired
    private InventoryRepository inventoryRepository;
    @Autowired
    private InventoryTransactionRepository txRepository;

    private record Fixture(Warehouse wh, Location posLoc, Location defLoc, Customer customer, Product product) {
    }

    private Fixture fixture(String whCode) {
        Warehouse wh = newWarehouse(whCode);
        Zone posZone = newZone(wh, whCode + "-PQ01", Zone.ZoneType.POSITIVE);
        Zone defZone = newZone(wh, whCode + "-DQ01", Zone.ZoneType.DEFECTIVE);
        Location posLoc = newLocation(posZone, whCode + "-KW01");
        Location defLoc = newLocation(defZone, whCode + "-KW02");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-" + whCode);
        product.setWeightKg(new BigDecimal("0.5"));
        product.setLengthCm(new BigDecimal("10"));
        product.setWidthCm(new BigDecimal("10"));
        product.setHeightCm(new BigDecimal("10"));
        product.setDeclaredPrice(new BigDecimal("10"));
        product = productRepository.save(product);
        return new Fixture(wh, posLoc, defLoc, customer, product);
    }

    private Inventory putaway(Fixture f, Location loc, Inventory.Quality quality, int qty,
                              LocalDate batch, String docType, String docNo) {
        return inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                f.customer().getId(), f.wh().getId(), f.product().getId(), loc.getId(),
                batch, null, quality, qty, docType, docNo), OPERATOR);
    }

    /**
     * 全链造景（正品/次品两行 + 七类流水）：
     * 正品 入库20 + 退件3 − 移库4 − 出库6 − 调整1 − 盘点2 = 期末10；
     * 次品 退件5 + 移库入4 − 销毁2 = 期末7。
     */
    private void buildFullChain(Fixture f) {
        LocalDate batchOld = LocalDate.now().minusDays(40);
        LocalDate batchNew = LocalDate.now().minusDays(10);
        Inventory good = putaway(f, f.posLoc(), Inventory.Quality.POSITIVE, 20, batchOld, "INBOUND_ORDER", "IB-F4-1");
        putaway(f, f.posLoc(), Inventory.Quality.POSITIVE, 3, batchOld, "RETURN", "RI-F4-1");
        Inventory defReturn = putaway(f, f.defLoc(), Inventory.Quality.DEFECTIVE, 5, batchNew, "RETURN", "RI-F4-1");
        // 移库正品区 → 次品区 = 属性转换（正品 −4 / 次品 +4，批次随货走）
        var transfer = inventoryService.createTransfer(TENANT, good.getId(), f.defLoc().getId(), 4, "TR-F4-1", OPERATOR);
        inventoryService.completeTransfer(TENANT, transfer.getId(), OPERATOR);
        // 出库：锁定 6 → 扣减
        inventoryService.lockForOrder(TENANT, new InventoryService.LockCommand(
                "OB-F4-1", "OUTBOUND_ORDER", f.customer().getId(), f.wh().getId(), f.product().getId(), 6), OPERATOR);
        inventoryService.deductForOutbound(TENANT, "OB-F4-1", OPERATOR);
        // 调整 −1
        inventoryService.adjust(TENANT, good.getId(), -1, "ADJ-F4-1", OPERATOR);
        // 盘点：正品行实盘 = 账面 −2，其余行按账面
        List<Inventory> rows = inventoryRepository.findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(
                TENANT, f.customer().getId(), f.wh().getId(), f.product().getId());
        assertEquals(3, rows.size());
        StocktakeOrder order = inventoryService.startStocktake(TENANT, f.customer().getId(), f.wh().getId(),
                StocktakeOrder.ScopeType.PRODUCT, f.product().getId(), null, OPERATOR);
        Map<Long, Integer> counted = new java.util.HashMap<>();
        for (Inventory row : rows) {
            counted.put(row.getId(), row.getQtyTotal() - (row.getId().equals(good.getId()) ? 2 : 0));
        }
        inventoryService.submitStocktake(TENANT, order.getId(), counted, OPERATOR);
        // 次品销毁 2（退件次品行）
        inventoryService.destroyDefective(TENANT, defReturn.getId(), 2, "DES-F4-1", OPERATOR);
    }

    @Test
    void periodAnalysis_qualityRowsTotalsAndCrossCheck() {
        Fixture f = fixture("F4P1");
        Instant from = Instant.now().minus(1, ChronoUnit.HOURS);
        buildFullChain(f);
        Instant to = Instant.now().plus(1, ChronoUnit.HOURS);

        InventoryReportService.PeriodAnalysis result = reportService.periodAnalysis(
                TENANT, f.customer().getId(), f.wh().getId(), f.product().getId(), from, to);

        assertEquals(2, result.rows().size(), "正品/次品必须分行，不得合并");
        InventoryReportService.PeriodRow good = result.rows().stream()
                .filter(r -> r.quality() == Inventory.Quality.POSITIVE).findFirst().orElseThrow();
        InventoryReportService.PeriodRow def = result.rows().stream()
                .filter(r -> r.quality() == Inventory.Quality.DEFECTIVE).findFirst().orElseThrow();

        assertEquals(0, good.openingQty());
        assertEquals(20, good.inboundQty());
        assertEquals(3, good.returnQty());
        assertEquals(-4, good.transferQty());
        assertEquals(-6, good.outboundQty());
        assertEquals(-1, good.adjustQty());
        assertEquals(-2, good.stocktakeQty());
        assertEquals(0, good.disposalQty());
        assertEquals(10, good.closingQty());
        assertFalse(good.anomaly());

        assertEquals(0, def.openingQty());
        assertEquals(0, def.inboundQty());
        assertEquals(5, def.returnQty());
        assertEquals(4, def.transferQty());
        assertEquals(0, def.outboundQty());
        assertEquals(-2, def.disposalQty());
        assertEquals(7, def.closingQty());
        assertFalse(def.anomaly());

        // ② 合计 = 明细逐行之和（逐列勾稽）
        var t = result.totals();
        assertEquals(good.openingQty() + def.openingQty(), t.openingQty());
        assertEquals(good.inboundQty() + def.inboundQty(), t.inboundQty());
        assertEquals(good.returnQty() + def.returnQty(), t.returnQty());
        assertEquals(good.transferQty() + def.transferQty(), t.transferQty());
        assertEquals(good.outboundQty() + def.outboundQty(), t.outboundQty());
        assertEquals(good.adjustQty() + def.adjustQty(), t.adjustQty());
        assertEquals(good.stocktakeQty() + def.stocktakeQty(), t.stocktakeQty());
        assertEquals(good.disposalQty() + def.disposalQty(), t.disposalQty());
        assertEquals(good.closingQty() + def.closingQty(), t.closingQty());
        assertEquals(17, t.closingQty());
        assertTrue(result.anomalies().isEmpty(), "正常账本不得报异常");

        // 同源勾稽：报表期末（分质量）== 库存汇总 stockOf（同为账本口径）
        InventoryQueryService.StockSummary summary = queryService.stockOf(
                TENANT, f.customer().getId(), f.wh().getId(), f.product().getId());
        assertEquals(summary.positiveTotal(), good.closingQty());
        assertEquals(summary.defectiveTotal(), def.closingQty());
        assertEquals(summary.total(), t.closingQty());

        // 期初承接：下一窗期初 = 本窗期末，各分类流水为 0
        InventoryReportService.PeriodAnalysis next = reportService.periodAnalysis(
                TENANT, f.customer().getId(), f.wh().getId(), f.product().getId(),
                to, to.plus(1, ChronoUnit.HOURS));
        InventoryReportService.PeriodRow nextGood = next.rows().stream()
                .filter(r -> r.quality() == Inventory.Quality.POSITIVE).findFirst().orElseThrow();
        assertEquals(10, nextGood.openingQty());
        assertEquals(0, nextGood.inboundQty());
        assertEquals(10, nextGood.closingQty());
    }

    @Test
    void periodAnalysis_negativeClosingIsFlaggedNotSilenced() {
        Fixture f = fixture("F4P2");
        // 造脏账：绕过服务守卫直接落一笔无来源的出库流水（模拟账本损坏），
        // 报表必须标记异常并照实呈现负期末——不得静默、不得修正、不得漏计合计。
        Inventory bare = new Inventory();
        bare.setTenantId(TENANT);
        bare.setCustomerId(f.customer().getId());
        bare.setWarehouseId(f.wh().getId());
        bare.setProductId(f.product().getId());
        bare.setLocationId(f.posLoc().getId());
        bare.setBatchNo(LocalDate.now());
        bare.setQuality(Inventory.Quality.POSITIVE);
        bare.setCreatedBy(OPERATOR);
        bare = inventoryRepository.save(bare);

        InventoryTransaction tx = new InventoryTransaction();
        tx.setTenantId(TENANT);
        tx.setInventoryId(bare.getId());
        tx.setCustomerId(f.customer().getId());
        tx.setWarehouseId(f.wh().getId());
        tx.setProductId(f.product().getId());
        tx.setType(InventoryTransaction.TxType.DEDUCT_OUT);
        tx.setDocType("OUTBOUND_ORDER");
        tx.setDocNo("CORRUPT-F4-1");
        tx.setDeltaTotal(-5);
        tx.setDeltaAvailable(-5);
        tx.setDeltaLocked(0);
        tx.setBeforeTotal(0);
        tx.setBeforeAvailable(0);
        tx.setBeforeLocked(0);
        tx.setAfterTotal(-5);
        tx.setAfterAvailable(-5);
        tx.setAfterLocked(0);
        tx.setOperator(OPERATOR);
        tx.setOccurredAt(Instant.now());
        txRepository.save(tx);

        InventoryReportService.PeriodAnalysis result = reportService.periodAnalysis(
                TENANT, f.customer().getId(), f.wh().getId(), f.product().getId(),
                Instant.now().minus(1, ChronoUnit.HOURS), Instant.now().plus(1, ChronoUnit.HOURS));

        assertEquals(1, result.rows().size());
        InventoryReportService.PeriodRow row = result.rows().get(0);
        assertEquals(-5, row.closingQty(), "负期末照实呈现，不修正不隐藏");
        assertTrue(row.anomaly(), "统计值为负必须标记异常");
        assertFalse(row.anomalyReasons().isEmpty());
        assertEquals(1, result.anomalies().size(), "异常行须进响应异常清单（页面标记的后端落点）");
        assertEquals(-5, result.totals().closingQty(), "异常行照常计入合计，合计仍 = 明细之和");
    }

    @Test
    void ageAnalysis_qualityRowsBucketsAndTotals() {
        Fixture f = fixture("F4A1");
        buildFullChain(f);
        LocalDate asOf = LocalDate.now();

        InventoryReportService.AgeAnalysis result = reportService.ageAnalysis(
                TENANT, f.customer().getId(), f.wh().getId(), f.product().getId(), asOf);

        assertEquals(2, result.rows().size(), "库龄分析次品单独列行，不得只计入合计");
        InventoryReportService.AgeRow good = result.rows().stream()
                .filter(r -> r.quality() == Inventory.Quality.POSITIVE).findFirst().orElseThrow();
        InventoryReportService.AgeRow def = result.rows().stream()
                .filter(r -> r.quality() == Inventory.Quality.DEFECTIVE).findFirst().orElseThrow();

        // 正品：批次 = 40 天前 → 库龄 41 天 → 31~60 段，10 件
        assertEquals(0, good.bucket0To30());
        assertEquals(10, good.bucket31To60());
        assertEquals(0, good.bucket61To90());
        assertEquals(10, good.totalQty());
        assertEquals(0, new BigDecimal("5.0").compareTo(good.totalWeightKg())); // 10 × 0.5kg
        assertEquals(0, new BigDecimal("0.010").compareTo(good.totalVolumeCbm())); // 10 × 0.001m³
        assertEquals(0, new BigDecimal("100").compareTo(good.totalDeclaredAmount())); // 10 × 10
        assertEquals(0, new BigDecimal("41").compareTo(good.averageAgeDays()));

        // 次品：退件行批次 10 天前 → 库龄 11 天（0~30 段）3 件（5 − 销毁 2）；
        // 移库入行批次随货 = 40 天前 → 库龄 41 天（31~60 段）4 件
        assertEquals(3, def.bucket0To30());
        assertEquals(4, def.bucket31To60());
        assertEquals(7, def.totalQty());
        // 平均库龄 = (3×11 + 4×41) / 7 = 28.14（2 位）
        assertEquals(0, new BigDecimal("28.14").compareTo(def.averageAgeDays()));

        // ② 合计 = 明细逐行之和（逐段 + 逐指标勾稽）
        var t = result.totals();
        assertEquals(good.bucket0To30() + def.bucket0To30(), t.bucket0To30());
        assertEquals(good.bucket31To60() + def.bucket31To60(), t.bucket31To60());
        assertEquals(good.bucket61To90() + def.bucket61To90(), t.bucket61To90());
        assertEquals(good.bucket91To180() + def.bucket91To180(), t.bucket91To180());
        assertEquals(good.bucketOver180() + def.bucketOver180(), t.bucketOver180());
        assertEquals(17, t.totalQty());
        assertEquals(0, good.totalWeightKg().add(def.totalWeightKg()).compareTo(t.totalWeightKg()));
        assertEquals(0, good.totalVolumeCbm().add(def.totalVolumeCbm()).compareTo(t.totalVolumeCbm()));
        assertEquals(0, good.totalDeclaredAmount().add(def.totalDeclaredAmount()).compareTo(t.totalDeclaredAmount()));

        // 同源勾稽：库龄合计件数 == 库存汇总总量
        InventoryQueryService.StockSummary summary = queryService.stockOf(
                TENANT, f.customer().getId(), f.wh().getId(), f.product().getId());
        assertEquals(summary.total(), t.totalQty());
        assertFalse(good.anomaly());
        assertFalse(def.anomaly());
    }
}
