package com.fleexspace.billing;

import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.PlanFeeItem;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.freight.domain.Freight;
import com.fleexspace.billing.freight.domain.FreightBand;
import com.fleexspace.billing.freight.domain.FreightMethod;
import com.fleexspace.billing.freight.domain.FreightSurcharge;
import com.fleexspace.billing.freight.domain.FreightZoneRow;
import com.fleexspace.billing.freight.domain.PlanFreight;
import com.fleexspace.billing.freight.domain.WeightUnit;
import com.fleexspace.billing.freight.repo.FreightBandRepository;
import com.fleexspace.billing.freight.repo.FreightRepository;
import com.fleexspace.billing.freight.repo.FreightSurchargeRepository;
import com.fleexspace.billing.freight.repo.FreightZoneRowRepository;
import com.fleexspace.billing.freight.repo.PlanFreightRepository;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.service.OutboundService;
import com.fleexspace.outbound.service.ReviewService;
import com.fleexspace.platform.service.OmsAccountService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WP-08 端到端集成：出库完成 → 操作费 + 物流费同单实扣（TC-WP08-027 实扣侧 / 003/004/005 总锚 /
 * TC-WP08-016 四票总额 / TC-WP05-009 跨档剩余）。校验数据源已由物流费分区派生（并集），
 * 本类不再种 ChannelCoverage 过渡行——提交校验命中真实分区即是数据源替换的证据。
 */
class FreightIntegrationTest extends AbstractBillingTest {

    @Autowired
    private FeeDocumentRepository feeDocumentRepository;
    @Autowired
    private InventoryService inventoryService;
    @Autowired
    private OutboundService outboundService;
    @Autowired
    private ReviewService reviewService;
    @Autowired
    private com.fleexspace.outbound.service.WaveService waveService;
    @Autowired
    private OmsAccountService omsAccountService;
    @Autowired
    private FreightRepository freightRepository;
    @Autowired
    private FreightZoneRowRepository zoneRowRepository;
    @Autowired
    private FreightBandRepository bandRepository;
    @Autowired
    private FreightSurchargeRepository surchargeRepository;
    @Autowired
    private PlanFreightRepository planFreightRepository;

    // ---------- 夹具 ----------

    private Customer customerWithAccount() {
        Customer c = newCustomer();
        c.getBalances().put("USD", bd("1000"));
        c = customerRepository.save(c);
        omsAccountService.createAdminAccount(TENANT, c.getId(), c.getAdminAccount(),
                "Wp08Init!234", "wp08@example.com", "18900000002");
        return c;
    }

    private PricingPlan plan(Customer c, WarehouseFixture fx, String code, String fuelPct) {
        PricingPlan plan = new PricingPlan();
        plan.setCode(code);
        plan.setName(code + "方案");
        plan.setType(PricingPlan.Type.RECEIVABLE);
        plan.setCustomerId(c.getId());
        plan.setWarehouseId(fx.warehouse().getId());
        plan.setCurrency("USD");
        // 相对日期有效期（深挖九十轮附带修复跨年夹具腐烂）
        plan.setValidFrom(LocalDate.now().minusYears(1));
        plan.setValidTo(LocalDate.now().plusYears(5));
        if (fuelPct != null) {
            plan.setFuelPct(bd(fuelPct));
        }
        plan = planService.createPlan(TENANT, plan, OPERATOR);
        return planService.approvePlan(TENANT, plan.getId(), OPERATOR);
    }

    private void opfee(PricingPlan plan, String pricePerPiece) {
        FeeItem item = feeItemService.createFeeItem(TENANT,
                feeItem("出库操作费", FeeItem.Category.OUTBOUND_OPERATION, FeeItem.CalcVariable.QTY),
                List.of(rule(List.of(tier(null, null, pricePerPiece)))), OPERATOR);
        planService.attachFeeItem(TENANT, plan.getId(), item.getId(),
                PlanFeeItem.AdjustmentType.NONE, null, PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);
    }

    private Freight freight(PricingPlan plan, String name, String channel, WeightUnit unit, int divisor) {
        Freight f = new Freight();
        f.setTenantId(TENANT);
        f.setName(name);
        f.setChannelCode(channel);
        f.setMethod(FreightMethod.BAND_TOTAL);
        f.setUnitSystem(unit);
        f.setDivisor(divisor);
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
        return f;
    }

    private void zone(Freight f, String zone, String from, String to) {
        FreightZoneRow row = new FreightZoneRow();
        row.setTenantId(TENANT);
        row.setFreightId(f.getId());
        row.setZoneCode(zone);
        row.setZipFrom(from);
        row.setZipTo(to);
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

    /** QS 式 kg 物流费（Z1=90000-99999，段 5/8/12/20 + 续重 2/kg 至 70）。 */
    private Freight qsFreight(PricingPlan plan, String channel) {
        Freight f = freight(plan, "QS物流费", channel, WeightUnit.KG, 5000);
        f.setOverageUnitPrice(bd("2"));
        f.setOverageMaxWeight(bd("70"));
        freightRepository.save(f);
        zone(f, "Z1", "90000", "99999");
        band(f, "Z1", "1", "5");
        band(f, "Z1", "5", "8");
        band(f, "Z1", "10", "12");
        band(f, "Z1", "30", "20");
        return f;
    }

    private FeeDocument runOutbound(WarehouseFixture fx, Customer c, Product p, int qty,
                                    String channel, String zip,
                                    List<OutboundService.ParcelSpec> parcels) {
        inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                c.getId(), fx.warehouse().getId(), p.getId(), fx.positiveLocation().getId(),
                LocalDate.now(), null, Inventory.Quality.POSITIVE, Math.max(qty, 10), "TEST", "SEED-08"),
                OPERATOR);
        OutboundOrder order = outboundService.createOrder(TENANT, new OutboundService.CreateOutboundCommand(
                c.getId(), fx.warehouse().getId(), channel,
                OutboundOrder.ChannelType.WAREHOUSE_LABEL, "Tom", "US", "CA", "Los Angeles",
                "1 Main St", zip, "USD", null,
                List.of(new OutboundService.LineSpec(p.getId(), qty))),
                c.getAdminAccount(), OMS_OPERATOR);
        var submit = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.SUBMITTED, submit.outcome(), submit.message());
        if (parcels != null) {
            // 正常路径：波次拣货 → 待复核 → 复核 → 打包 → 出库完成
            var wave = waveService.createManualWave(TENANT, List.of(order.getId()), OPERATOR);
            waveService.completePicking(TENANT, wave.getId(), OPERATOR);
            reviewService.inspectOrder(TENANT, order.getId(), OPERATOR);
            outboundService.pack(TENANT, order.getId(), parcels, OPERATOR);
            outboundService.completeOutbound(TENANT, order.getId(), OPERATOR);
        } else {
            reviewService.inspectOrder(TENANT, order.getId(), OPERATOR);
            outboundService.quickOutbound(TENANT, order.getId(), OPERATOR);
        }
        List<FeeDocument> docs = feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.OUTBOUND, order.getId());
        assertEquals(1, docs.size());
        return docs.get(0);
    }

    private void assertTotal(String expected, FeeDocument doc) {
        assertEquals(0, bd(expected).compareTo(doc.getTotalAmount()),
                "费用单总额期望 " + expected + " 实际 " + doc.getTotalAmount());
    }

    // ---------- 锚点 ----------

    @Test
    void tc027_actualDeduction_equalsTrial_65000() {
        var fx = newWarehouseFixture("I827");
        Customer c = customerWithAccount();
        PricingPlan plan = plan(c, fx, "QS-I827", "10");
        opfee(plan, "1");
        qsFreight(plan, "QSI27");
        Product p = newProduct(c, "SKU-I827", "0.5", "10", "8", "5");
        FeeDocument doc = runOutbound(fx, c, p, 1, "QSI27", "90210", null);
        // 基础 5 + 方案燃油 0.5 + 操作费 1 = 6.5000（与试算同值，试算侧在 FreightEngineTest.tc027）
        assertTotal("6.5000", doc);
        assertTrue(doc.getLines().stream().anyMatch(l -> l.getFeeItemName().contains("QS物流费")
                && bd("5.0000").compareTo(l.getAmount()) == 0));
    }

    @Test
    void tc003_actual_longProduct_volumetricBand_142000() {
        var fx = newWarehouseFixture("I803");
        Customer c = customerWithAccount();
        PricingPlan plan = plan(c, fx, "QS-I803", "10");
        opfee(plan, "1");
        qsFreight(plan, "QSI03");
        Product p = newProduct(c, "SKU-I803-LONG", "0.5", "120", "20", "20");
        FeeDocument doc = runOutbound(fx, c, p, 1, "QSI03", "90210", null);
        // 体积重 9.6kg → 段 12 + 燃油 1.2 + 操作费 1 = 14.2000
        assertTotal("14.2000", doc);
    }

    @Test
    void tc003c_actual_heavyOverage_340000() {
        var fx = newWarehouseFixture("I803C");
        Customer c = customerWithAccount();
        PricingPlan plan = plan(c, fx, "QS-I803C", "10");
        opfee(plan, "1");
        qsFreight(plan, "QSI03C");
        Product p = newProduct(c, "SKU-I803-HEAVY", "35", "10", "8", "5");
        FeeDocument doc = runOutbound(fx, c, p, 1, "QSI03C", "90210", null);
        // 续重封顶 20 + 超段 5×2 = 30 + 燃油 3 + 操作费 1 = 34.0000
        assertTotal("34.0000", doc);
    }

    @Test
    void tc004_actual_splitTwoParcels_150000() {
        var fx = newWarehouseFixture("I804");
        Customer c = customerWithAccount();
        PricingPlan plan = plan(c, fx, "QS-I804", "10");
        opfee(plan, "2");
        Freight f = freight(plan, "拆包物流费", "QSI04", WeightUnit.KG, 5000);
        zone(f, "Z1", "90000", "99999");
        band(f, "Z1", "1", "3");
        band(f, "Z1", "5", "5");
        Product p = newProduct(c, "SKU-I804", "0.5", "10", "8", "5");
        FeeDocument doc = runOutbound(fx, c, p, 2, "QSI04", "90210", List.of(
                new OutboundService.ParcelSpec(bd("2"), bd("10"), bd("8"), bd("5"), null),
                new OutboundService.ParcelSpec(bd("2"), bd("10"), bd("8"), bd("5"), null)));
        // 基础运费按包裹各计一段 (5+燃油0.5)×2 = 11 + 操作费 2×2 = 15.0000
        assertTotal("15.0000", doc);
    }

    @Test
    void tc005_actual_twoBoxes_316000() {
        var fx = newWarehouseFixture("I805");
        Customer c = customerWithAccount();
        PricingPlan plan = plan(c, fx, "QS-I805", "10");
        opfee(plan, "7");
        Freight f = freight(plan, "双箱物流费", "QSI05", WeightUnit.KG, 5000);
        zone(f, "Z1", "90000", "99999");
        band(f, "Z1", "1", "4");
        band(f, "Z1", "5", "8");
        Product p = newProduct(c, "SKU-I805", "0.5", "10", "8", "5");
        FeeDocument doc = runOutbound(fx, c, p, 2, "QSI05", "90210", List.of(
                new OutboundService.ParcelSpec(bd("3.5"), bd("10"), bd("8"), bd("5"), null),
                new OutboundService.ParcelSpec(bd("3.5"), bd("10"), bd("8"), bd("5"), null)));
        // 操作费 7×2=14 + 基础 8×2=16 + 燃油 1.6 = 31.6000
        assertTotal("31.6000", doc);
    }

    @Test
    void tc016_actual_fedexFourTickets_withProcessingFee() {
        var fx = newWarehouseFixture("I816");
        Customer c = customerWithAccount();
        PricingPlan plan = plan(c, fx, "QS-I816", null);
        // JDT-订单处理费（按票重 lb 阶梯，与 WP-07 同口径）
        FeeItem processing = feeItem("JDT-订单处理费", FeeItem.Category.OUTBOUND_OPERATION,
                FeeItem.CalcVariable.TICKET_WEIGHT);
        processing.setPricingMode(FeeItem.PricingMode.FLAT_PER_TICKET);
        processing.setWeightUnit(FeeItem.WeightUnit.LB);
        processing = feeItemService.createFeeItem(TENANT, processing, List.of(rule(List.of(
                tier("0", "2.2", "0.5"), tier("2.2", "5", "0.65"), tier("5", "10", "0.8")))), OPERATOR);
        planService.attachFeeItem(TENANT, plan.getId(), processing.getId(),
                PlanFeeItem.AdjustmentType.NONE, null, PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);

        Freight ground = freight(plan, "FedEx Ground", "FDXGI", WeightUnit.LB, 250);
        zone(ground, "Z8", "10000", "21299");
        band(ground, "Z8", "1", "7.6719");
        band(ground, "Z8", "4", "7.6719");
        band(ground, "Z8", "20", "10.6572");
        FreightSurcharge res = new FreightSurcharge();
        res.setTenantId(TENANT);
        res.setFreightId(ground.getId());
        res.setName("住宅派送费");
        res.setCategory(FreightSurcharge.Category.GENERAL);
        res.setCalcType(FreightSurcharge.CalcType.FIXED);
        res.setAmount(bd("2.4931"));
        res.setSortOrder(1);
        res.setCreatedBy(OPERATOR);
        res.setUpdatedBy(OPERATOR);
        surchargeRepository.save(res);
        FreightSurcharge gFuel = new FreightSurcharge();
        gFuel.setTenantId(TENANT);
        gFuel.setFreightId(ground.getId());
        gFuel.setName("燃油附加费");
        gFuel.setCategory(FreightSurcharge.Category.FUEL);
        gFuel.setCalcType(FreightSurcharge.CalcType.PERCENT);
        gFuel.setRatePct(bd("29"));
        gFuel.setPctBase(FreightSurcharge.PercentBase.FREIGHT_INCL_SURCHARGES);
        gFuel.setSortOrder(2);
        gFuel.setCreatedBy(OPERATOR);
        gFuel.setUpdatedBy(OPERATOR);
        surchargeRepository.save(gFuel);

        Freight eco = freight(plan, "FedEx Economy", "FDXEI", WeightUnit.LB, 250);
        zone(eco, "Z8", "10000", "21299");
        band(eco, "Z8", "1", "7.7468");
        band(eco, "Z8", "4", "7.7468");
        band(eco, "Z8", "20", "8.9773");
        FreightSurcharge eFuel = new FreightSurcharge();
        eFuel.setTenantId(TENANT);
        eFuel.setFreightId(eco.getId());
        eFuel.setName("燃油附加费");
        eFuel.setCategory(FreightSurcharge.Category.FUEL);
        eFuel.setCalcType(FreightSurcharge.CalcType.PERCENT);
        eFuel.setRatePct(bd("23.2"));
        eFuel.setPctBase(FreightSurcharge.PercentBase.BASE_FREIGHT);
        eFuel.setSortOrder(1);
        eFuel.setCreatedBy(OPERATOR);
        eFuel.setUpdatedBy(OPERATOR);
        surchargeRepository.save(eFuel);

        Product p1 = newProduct(c, "SKU-I816-1LB", "0.45359237", "1", "1", "1");
        Product p4 = newProduct(c, "SKU-I816-4LB", "1.81436948", "1", "1", "1");
        // Ground 1lb：7.6719+2.4931+2.9479+0.5 = 13.6129；4lb：同基础段价 + 处理费 0.65 档 = 13.7629
        assertTotal("13.6129", runOutbound(fx, c, p1, 1, "FDXGI", "10001", null));
        assertTotal("13.7629", runOutbound(fx, c, p4, 1, "FDXGI", "10001", null));
        // Economy 1lb：7.7468+1.7973+0.5 = 10.0441；4lb：+0.65 档 = 10.1941
        assertTotal("10.0441", runOutbound(fx, c, p1, 1, "FDXEI", "10001", null));
        assertTotal("10.1941", runOutbound(fx, c, p4, 1, "FDXEI", "10001", null));
    }

    @Test
    void tcWp05_009_weighingMovesBillingWeightAcrossBand_feeChanges() {
        var fx = newWarehouseFixture("I809");
        Customer c = customerWithAccount();
        PricingPlan plan = plan(c, fx, "QS-I809", null);
        opfee(plan, "1");
        qsFreight(plan, "QSI09");
        Product p = newProduct(c, "SKU-I809", "0.5", "10", "8", "5");
        // 未称重（产品重 0.5kg）：段 (0,1] 5 + 操作费 1 = 6.0000
        FeeDocument light = runOutbound(fx, c, p, 1, "QSI09", "90210", null);
        assertTotal("6.0000", light);
        // 称重/打包后包裹实重 6kg：计费重跨入 (5,10] 段 12 + 操作费 1 = 13.0000（费用随档变化）
        FeeDocument heavy = runOutbound(fx, c, p, 1, "QSI09", "90210", List.of(
                new OutboundService.ParcelSpec(bd("6"), bd("10"), bd("8"), bd("5"), null)));
        assertTotal("13.0000", heavy);
    }

    @Test
    void validation_usesFreightZones_unzonedZipFallsToException() {
        var fx = newWarehouseFixture("I813");
        Customer c = customerWithAccount();
        PricingPlan plan = plan(c, fx, "QS-I813", null);
        opfee(plan, "1");
        qsFreight(plan, "QSI13");
        Product p = newProduct(c, "SKU-I813", "0.5", "10", "8", "5");
        inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                c.getId(), fx.warehouse().getId(), p.getId(), fx.positiveLocation().getId(),
                LocalDate.now(), null, Inventory.Quality.POSITIVE, 10, "TEST", "SEED-13"), OPERATOR);
        OutboundOrder order = outboundService.createOrder(TENANT, new OutboundService.CreateOutboundCommand(
                c.getId(), fx.warehouse().getId(), "QSI13",
                OutboundOrder.ChannelType.WAREHOUSE_LABEL, "Tom", "US", "NY", "New York",
                "1 Main St", "10001", "USD", null,
                List.of(new OutboundService.LineSpec(p.getId(), 1))),
                c.getAdminAccount(), OMS_OPERATOR);
        // 邮编 10001 不在物流费分区（90000-99999）内 → 提交落分区称重校验异常、不锁库存（WP-05 衔接）
        var submit = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.VALIDATION_FAILED_ABNORMAL, submit.outcome());
        assertTrue(submit.message().contains("分区称重校验"), submit.message());
    }
}
