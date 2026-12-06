package com.fleexspace.billing;

import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.FeeItemCondition;
import com.fleexspace.billing.domain.PlanFeeItem;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.service.FeeCalculationService;
import com.fleexspace.billing.service.FeeItemService;
import com.fleexspace.billing.service.FeeFacts;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.Customer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WP-07 操作费引擎：TC-WP07-004/005（调整字面执行与防呆）/006/007/008（鲸达通处理费三锚，含 TC-WP08-026 对账口径）/
 * 009 ★（体积重取大）/011 ★（整柜卸货费八规则 + 死字段拦截）/012/013 ★（换标触发凭证）/014（渠道绑定）/
 * 015（散货卸货费确定性触发）/022（包材费无费率入口、增值服务不自动计费）。
 */
class OperationFeeCalculationTest extends AbstractBillingTest {

    @Autowired
    private FeeCalculationService calculationService;

    private static final LocalDate BIZ_DATE = LocalDate.of(2026, 6, 15);

    private List<FeeCalculationService.CalculatedLine> calc(PricingPlan plan, FeeFacts facts, FeeItem.Category cat) {
        return calculationService.calculate(TENANT, plan, facts, Set.of(cat));
    }

    private FeeFacts.Builder baseFacts(Customer c, WarehouseFixture fx) {
        return FeeFacts.builder().customerId(c.getId()).warehouseId(fx.warehouse().getId()).businessDate(BIZ_DATE);
    }

    @Test
    void tc004_adjustmentsAddSubtractExecutePerPieceLiterally() {
        var fx = newWarehouseFixture("W704");
        Customer c = newCustomer();
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-704-A");
        FeeItem item = feeItemService.createFeeItem(TENANT,
                feeItem("出库操作费", FeeItem.Category.OUTBOUND_OPERATION, FeeItem.CalcVariable.QTY),
                List.of(rule(List.of(tier(null, null, "1")))), OPERATOR);
        // 加 0.5/件：基础 $1 × 10 件 → (1+0.5)×10 = 15.0000
        planService.attachFeeItem(TENANT, plan.getId(), item.getId(),
                PlanFeeItem.AdjustmentType.ADD, bd("0.5"), PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);
        var lines = calc(plan, baseFacts(c, fx).qty(10).build(), FeeItem.Category.OUTBOUND_OPERATION);
        assertEquals(1, lines.size());
        assertEquals(0, bd("15.0000").compareTo(lines.get(0).amount()));

        // 减 0.2/件（更新挂载）：(1−0.2)×10 = 8.0000；两口径合计锚点 23.0000 由两次实算分别成立
        planService.attachFeeItem(TENANT, plan.getId(), item.getId(),
                PlanFeeItem.AdjustmentType.SUBTRACT, bd("0.2"), PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);
        lines = calc(plan, baseFacts(c, fx).qty(10).build(), FeeItem.Category.OUTBOUND_OPERATION);
        assertEquals(0, bd("8.0000").compareTo(lines.get(0).amount()));
    }

    @Test
    void tc005_multiplyPercentExecutesLiterally_andConfigTimeConfirmationShowsConversion() {
        var fx = newWarehouseFixture("W705");
        Customer c = newCustomer();
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-705-A");
        FeeItem item = feeItemService.createFeeItem(TENANT,
                feeItem("出库操作费", FeeItem.Category.OUTBOUND_OPERATION, FeeItem.CalcVariable.QTY),
                List.of(rule(List.of(tier(null, null, "1")))), OPERATOR);

        // 未确认拦截：消息必须明示换算结果 ×0.012
        BizException ex = assertThrows(BizException.class, () -> planService.attachFeeItem(TENANT, plan.getId(),
                item.getId(), PlanFeeItem.AdjustmentType.MULTIPLY, bd("1.20"),
                PlanFeeItem.AdjustmentInput.PERCENT, false, OPERATOR));
        assertEquals(ErrorCode.CONFIRMATION_REQUIRED, ex.errorCode());
        assertTrue(ex.getMessage().contains("×0.012"), ex.getMessage());

        // 预览口径：$10 基础 → $0.12（字面执行，不「纠正」为 ×1.2）
        var preview = planService.previewAdjustment(bd("10"), PlanFeeItem.AdjustmentType.MULTIPLY,
                bd("1.20"), PlanFeeItem.AdjustmentInput.PERCENT, 1);
        assertEquals(0, bd("0.012").compareTo(preview.effectiveMultiplier()));
        assertEquals(0, bd("0.1200").compareTo(preview.sampleAmount()));

        // 确认后按字面执行：基础 $1 × 10 件 × 0.012 = 0.1200
        planService.attachFeeItem(TENANT, plan.getId(), item.getId(),
                PlanFeeItem.AdjustmentType.MULTIPLY, bd("1.20"), PlanFeeItem.AdjustmentInput.PERCENT, true, OPERATOR);
        var lines = calc(plan, baseFacts(c, fx).qty(10).build(), FeeItem.Category.OUTBOUND_OPERATION);
        assertEquals(0, bd("0.1200").compareTo(lines.get(0).amount()));
    }

    /** 鲸达通 JDT-订单处理费夹具：按票总重（lb）分档的每票固定额，绑定指定渠道。 */
    private FeeItem jdtProcessingFee(Set<String> channels) {
        FeeItem item = feeItem("JDT-订单处理费", FeeItem.Category.OUTBOUND_OPERATION, FeeItem.CalcVariable.TICKET_WEIGHT);
        item.setPricingMode(FeeItem.PricingMode.FLAT_PER_TICKET);
        item.setWeightUnit(FeeItem.WeightUnit.LB);
        item.setApplicableChannels(channels);
        return feeItemService.createFeeItem(TENANT, item, List.of(rule(List.of(
                tier("0", "2.2", "0.5"), tier("2.2", "5", "0.65"), tier("5", "10", "0.8"),
                tier("10", "30", "2.5"), tier("30", "60", "3"), tier("60", "120", "5")))), OPERATOR);
    }

    @Test
    void tc006_jdtProcessingFeeTiersByTicketWeight_noFreightBoundStillCharged() {
        var fx = newWarehouseFixture("W706");
        Customer c = newCustomer();
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-706-A");
        FeeItem item = jdtProcessingFee(Set.of(FeeItem.ALL_CHANNELS));
        planService.attachFeeItem(TENANT, plan.getId(), item.getId(),
                PlanFeeItem.AdjustmentType.NONE, null, PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);

        // 费用项独立于物流费：本事实不带任何物流费构成，处理费照收（引擎只算操作费分类）
        String[][] anchors = {{"1", "0.5000"}, {"4", "0.6500"}, {"10", "0.8000"},
                {"30", "2.5000"}, {"60", "3.0000"}, {"120", "5.0000"}};
        for (String[] anchor : anchors) {
            BigDecimal lb = bd(anchor[0]);
            var lines = calc(plan, baseFacts(c, fx).qty(1)
                    .actualWeightKg(lb.multiply(FeeFacts.KG_PER_LB)).build(), FeeItem.Category.OUTBOUND_OPERATION);
            assertEquals(1, lines.size(), "lb=" + anchor[0]);
            assertEquals(0, bd(anchor[1]).compareTo(lines.get(0).amount()), "lb=" + anchor[0]);
        }
    }

    @Test
    void tc007_heaviestSkuOver50lbAddsSurcharge_stackedWithProcessingFee() {
        var fx = newWarehouseFixture("W707");
        Customer c = newCustomer();
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-707-A");
        planService.attachFeeItem(TENANT, plan.getId(), jdtProcessingFee(Set.of(FeeItem.ALL_CHANNELS)).getId(),
                PlanFeeItem.AdjustmentType.NONE, null, PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);
        FeeItem heavy = feeItem("超重附加费", FeeItem.Category.OUTBOUND_OPERATION, FeeItem.CalcVariable.MAX_SKU_WEIGHT);
        heavy.setPricingMode(FeeItem.PricingMode.FLAT_PER_TICKET);
        heavy.setWeightUnit(FeeItem.WeightUnit.LB);
        FeeItem heavySaved = feeItemService.createFeeItem(TENANT, heavy, List.of(rule(List.of(
                tier("50", null, "0.6")))), OPERATOR);
        planService.attachFeeItem(TENANT, plan.getId(), heavySaved.getId(),
                PlanFeeItem.AdjustmentType.NONE, null, PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);

        // 60lb 票、最重单件 60lb：处理费 3 + 超重 0.6 = 3.6000（多费用项叠加）
        var lines = calc(plan, baseFacts(c, fx).qty(1)
                .actualWeightKg(bd("60").multiply(FeeFacts.KG_PER_LB))
                .maxSkuWeightKg(bd("60").multiply(FeeFacts.KG_PER_LB)).build(), FeeItem.Category.OUTBOUND_OPERATION);
        BigDecimal total = lines.stream().map(FeeCalculationService.CalculatedLine::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertEquals(0, bd("3.6000").compareTo(total));

        // 120lb 票：5 + 0.6 = 5.6000
        lines = calc(plan, baseFacts(c, fx).qty(1)
                .actualWeightKg(bd("120").multiply(FeeFacts.KG_PER_LB))
                .maxSkuWeightKg(bd("60").multiply(FeeFacts.KG_PER_LB)).build(), FeeItem.Category.OUTBOUND_OPERATION);
        total = lines.stream().map(FeeCalculationService.CalculatedLine::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertEquals(0, bd("5.6000").compareTo(total));
    }

    @Test
    void tc008_uploadLabelChannel_processingFeePlusChannelSurcharge() {
        var fx = newWarehouseFixture("W708");
        Customer c = newCustomer();
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-708-A");
        planService.attachFeeItem(TENANT, plan.getId(), jdtProcessingFee(Set.of(FeeItem.ALL_CHANNELS)).getId(),
                PlanFeeItem.AdjustmentType.NONE, null, PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);
        // 渠道附加：仅 UPLOAD_LABEL 渠道类型命中（条件变量 CHANNEL_TYPE）
        FeeItem surcharge = feeItem("自有运单渠道附加", FeeItem.Category.OUTBOUND_OPERATION, FeeItem.CalcVariable.TICKET);
        surcharge.setPricingMode(FeeItem.PricingMode.FLAT_PER_TICKET);
        FeeItem surchargeSaved = feeItemService.createFeeItem(TENANT, surcharge, List.of(rule(
                List.of(new FeeItemService.ConditionDraft(FeeItemCondition.Field.CHANNEL_TYPE,
                        FeeItemCondition.Operator.EQ, "UPLOAD_LABEL")),
                List.of(tier(null, null, "0.5")))), OPERATOR);
        planService.attachFeeItem(TENANT, plan.getId(), surchargeSaved.getId(),
                PlanFeeItem.AdjustmentType.NONE, null, PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);

        // UPLOAD_LABEL、1lb：处理费 0.5 + 渠道附加 0.5 = 1.0000
        var lines = calc(plan, baseFacts(c, fx).qty(1).channelType("UPLOAD_LABEL").channelCode("CH-UPLOAD")
                .actualWeightKg(bd("1").multiply(FeeFacts.KG_PER_LB)).build(), FeeItem.Category.OUTBOUND_OPERATION);
        BigDecimal total = lines.stream().map(FeeCalculationService.CalculatedLine::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertEquals(0, bd("1.0000").compareTo(total));
    }

    @Test
    void tc009_volumetricWeightBasisHonoredForOperationFeeTiering() {
        var fx = newWarehouseFixture("W709");
        Customer c = newCustomer();
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-709-A");
        FeeItem item = feeItem("JDT-订单处理费", FeeItem.Category.OUTBOUND_OPERATION, FeeItem.CalcVariable.TICKET_WEIGHT);
        item.setPricingMode(FeeItem.PricingMode.FLAT_PER_TICKET);
        item.setWeightUnit(FeeItem.WeightUnit.LB);
        item.setWeightBasis(FeeItem.WeightBasis.MAX_ACTUAL_VOLUMETRIC);
        item.setDimDivisor(bd("5000"));
        FeeItem saved = feeItemService.createFeeItem(TENANT, item, List.of(rule(List.of(
                tier("0", "2.2", "0.5"), tier("50", "70", "3")))), OPERATOR);
        planService.attachFeeItem(TENANT, plan.getId(), saved.getId(),
                PlanFeeItem.AdjustmentType.NONE, null, PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);

        // 探针：50×50×50cm、实重 1lb → 体积重 25kg ≈ 55.1lb → 必须落 (50,70] 档收 $3（领星按实重收 0.5 为缺陷）
        var lines = calc(plan, baseFacts(c, fx).qty(1)
                .actualWeightKg(bd("1").multiply(FeeFacts.KG_PER_LB))
                .totalVolumeCm3(bd("125000")).build(), FeeItem.Category.OUTBOUND_OPERATION);
        assertEquals(1, lines.size());
        assertEquals(0, bd("3.0000").compareTo(lines.get(0).amount()));
        assertTrue(lines.get(0).calcTrace().contains("体积重"), lines.get(0).calcTrace());
    }

    @Test
    void tc011_fclUnloadingEightRules_andDeadFieldRejectedAtConfigTime() {
        var fx = newWarehouseFixture("W711");
        Customer c = newCustomer();
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-711-A");
        FeeItem item = feeItem("整柜卸货费", FeeItem.Category.INBOUND_OPERATION, FeeItem.CalcVariable.TICKET);
        item.setPricingMode(FeeItem.PricingMode.FLAT_PER_TICKET);
        // 八规则：到仓方式（柜型）× 装柜方式（打板/地堆），条件 AND
        String[][] table = {
                {"FCL_20GP", "PALLETIZED", "150"}, {"FCL_20GP", "FLOOR_LOADED", "280"},
                {"FCL_40GP", "PALLETIZED", "200"}, {"FCL_40GP", "FLOOR_LOADED", "380"},
                {"FCL_40HQ", "PALLETIZED", "200"}, {"FCL_40HQ", "FLOOR_LOADED", "400"},
                {"FCL_45HQ", "PALLETIZED", "250"}, {"FCL_45HQ", "FLOOR_LOADED", "450"}};
        List<FeeItemService.RuleDraft> rules = new java.util.ArrayList<>();
        for (String[] row : table) {
            rules.add(rule(List.of(
                    new FeeItemService.ConditionDraft(FeeItemCondition.Field.ARRIVAL_TYPE,
                            FeeItemCondition.Operator.EQ, row[0]),
                    new FeeItemService.ConditionDraft(FeeItemCondition.Field.LOADING_TYPE,
                            FeeItemCondition.Operator.EQ, row[1])),
                    List.of(tier(null, null, row[2]))));
        }
        FeeItem saved = feeItemService.createFeeItem(TENANT, item, rules, OPERATOR);
        planService.attachFeeItem(TENANT, plan.getId(), saved.getId(),
                PlanFeeItem.AdjustmentType.NONE, null, PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);

        // 三张探针票实扣：20GP 打板 150 / 20GP 地堆 280 / 40GP 打板 200
        String[][] probes = {{"FCL_20GP", "PALLETIZED", "150.0000"},
                {"FCL_20GP", "FLOOR_LOADED", "280.0000"}, {"FCL_40GP", "PALLETIZED", "200.0000"}};
        for (String[] probe : probes) {
            var lines = calc(plan, baseFacts(c, fx).arrivalType(probe[0]).loadingType(probe[1]).build(),
                    FeeItem.Category.INBOUND_OPERATION);
            assertEquals(1, lines.size(), probe[0] + "/" + probe[1]);
            assertEquals(0, bd(probe[2]).compareTo(lines.get(0).amount()), probe[0] + "/" + probe[1]);
        }

        // 死字段拦截：条件引用单据无录入字段的「柜号」→ 保存被拒并指明字段（领星死规则的复刻修正）
        FeeItem dead = feeItem("柜号卸货费", FeeItem.Category.INBOUND_OPERATION, FeeItem.CalcVariable.TICKET);
        BizException ex = assertThrows(BizException.class, () -> feeItemService.createFeeItem(TENANT, dead,
                List.of(rule(List.of(new FeeItemService.ConditionDraft(FeeItemCondition.Field.CONTAINER_NO,
                        FeeItemCondition.Operator.EQ, "MSKU123")), List.of(tier(null, null, "100")))), OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
        assertTrue(ex.getMessage().contains("柜号"), ex.getMessage());
    }

    @Test
    void tc012_relabelFeeChargedOnActualRelabeledQtyOnly() {
        var fx = newWarehouseFixture("W712");
        Customer c = newCustomer();
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-712-A");
        FeeItem item = feeItemService.createFeeItem(TENANT,
                feeItem("转运贴换标费", FeeItem.Category.RETURN_OPERATION, FeeItem.CalcVariable.RELABEL_QTY),
                List.of(rule(List.of(tier(null, null, "0.5")))), OPERATOR);
        planService.attachFeeItem(TENANT, plan.getId(), item.getId(),
                PlanFeeItem.AdjustmentType.NONE, null, PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);

        // 实际换标 4 件（单据共 6 件）→ 4 × 0.5 = 2.0000（领星按全部 6 件收 3 元为缺陷）
        var lines = calc(plan, baseFacts(c, fx).qty(6).relabelQty(4).hasRelabelWork(true).build(),
                FeeItem.Category.RETURN_OPERATION);
        assertEquals(1, lines.size());
        assertEquals(4, lines.get(0).qty());
        assertEquals(0, bd("2.0000").compareTo(lines.get(0).amount()));
    }

    @Test
    void tc013_conditionalFeeWithoutTriggerEvidenceNotCharged() {
        var fx = newWarehouseFixture("W713");
        Customer c = newCustomer();
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-713-A");
        // 二次换标费：条件 = 有换标作业记录（HAS_RELABEL_WORK EQ true），单价 0.5/件（按清点件数）
        FeeItem item = feeItem("退件二次换标费", FeeItem.Category.RETURN_OPERATION, FeeItem.CalcVariable.COUNTED_QTY);
        FeeItem saved = feeItemService.createFeeItem(TENANT, item, List.of(rule(
                List.of(new FeeItemService.ConditionDraft(FeeItemCondition.Field.HAS_RELABEL_WORK,
                        FeeItemCondition.Operator.EQ, "true")),
                List.of(tier(null, null, "0.5")))), OPERATOR);
        planService.attachFeeItem(TENANT, plan.getId(), saved.getId(),
                PlanFeeItem.AdjustmentType.NONE, null, PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);

        // 两张退件单均无换标作业 → 不得计收（领星无条件双收为缺陷）
        for (int counted : new int[]{2, 3}) {
            var lines = calc(plan, baseFacts(c, fx).qty(counted).countedQty(counted)
                    .relabelQty(0).hasRelabelWork(false).build(), FeeItem.Category.RETURN_OPERATION);
            assertTrue(lines.isEmpty(), "无换标作业记录时二次换标费必须不计，counted=" + counted);
        }
        // 有作业记录时正常计：2 件 × 0.5 = 1.0000
        var lines = calc(plan, baseFacts(c, fx).qty(2).countedQty(2).relabelQty(2).hasRelabelWork(true).build(),
                FeeItem.Category.RETURN_OPERATION);
        assertEquals(0, bd("1.0000").compareTo(lines.get(0).amount()));
    }

    @Test
    void tc014_channelBindingDecidesProcessingFee_tcWp08_026_reconciliation() {
        // TC-WP08-026 对账结论（批次 U/V 实测，开发文档 §52/§53）：QS26112400 的 JDT-订单处理费在批次 V 前
        // 已补勾 FedEx/FedExEconomy 渠道（适用渠道共 6 个），四张 FedEx 票费用单均含处理费行
        // （0.5 / 0.65 / 0.5 / 0.65，总价 13.6129 / 13.7629 / 10.0441 / 10.1941 与原表基准一致）——
        // 实测「计收」，绑定口径与实扣口径一致；前端第 2 波试算计收 $0.5 的口径正确，差 0.5 系其比对基线
        // 未含处理费行（基线取错）。本包按实测口径实现：绑定命中即计、未绑不计。
        var fx = newWarehouseFixture("W714");
        Customer c = newCustomer();
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-714-A");
        FeeItem item = jdtProcessingFee(Set.of("FEDEX-GROUND", "FEDEX-ECONOMY"));
        planService.attachFeeItem(TENANT, plan.getId(), item.getId(),
                PlanFeeItem.AdjustmentType.NONE, null, PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);

        // 绑定渠道（FedEx）1lb 票 → 计收 0.5000
        var lines = calc(plan, baseFacts(c, fx).qty(1).channelCode("FEDEX-GROUND")
                .actualWeightKg(bd("1").multiply(FeeFacts.KG_PER_LB)).build(), FeeItem.Category.OUTBOUND_OPERATION);
        assertEquals(1, lines.size());
        assertEquals(0, bd("0.5000").compareTo(lines.get(0).amount()));
        // 未绑定渠道（USPS）同票 → 不计
        lines = calc(plan, baseFacts(c, fx).qty(1).channelCode("USPS")
                .actualWeightKg(bd("1").multiply(FeeFacts.KG_PER_LB)).build(), FeeItem.Category.OUTBOUND_OPERATION);
        assertTrue(lines.isEmpty());

        // F14：渠道绑定必填非空——空集合保存被拒，「全部渠道」只能用显式值
        FeeItem bad = feeItem("坏费用项", FeeItem.Category.OUTBOUND_OPERATION, FeeItem.CalcVariable.QTY);
        bad.setApplicableChannels(Set.of());
        BizException ex = assertThrows(BizException.class, () -> feeItemService.createFeeItem(TENANT, bad,
                List.of(rule(List.of(tier(null, null, "1")))), OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
    }

    @Test
    void tc015_bulkUnloadingFeeDeterministicTrigger_eligibleBoxesOnly() {
        var fx = newWarehouseFixture("W715");
        Customer c = newCustomer();
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-715-A");
        // 散货卸货费：$2/箱，触发口径显式化为「单箱重量 ≤50lb 的合格箱数」（批次 I-02 / 批次 T-U 归因）
        FeeItem item = feeItem("散货卸货费", FeeItem.Category.INBOUND_OPERATION, FeeItem.CalcVariable.ELIGIBLE_BOX_QTY);
        item.setBoxWeightLimitLb(bd("50"));
        FeeItem saved = feeItemService.createFeeItem(TENANT, item,
                List.of(rule(List.of(tier(null, null, "2")))), OPERATOR);
        planService.attachFeeItem(TENANT, plan.getId(), saved.getId(),
                PlanFeeItem.AdjustmentType.NONE, null, PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);

        // 16 箱中 12 箱 ≤50lb、4 箱超限 → 12 × 2 = 24.0000，确定性可断言（同 TC-WP04-008 构成）
        List<BigDecimal> boxWeights = new java.util.ArrayList<>();
        for (int i = 0; i < 12; i++) {
            boxWeights.add(bd("10"));
        }
        for (int i = 0; i < 4; i++) {
            boxWeights.add(bd("80"));
        }
        var lines = calc(plan, baseFacts(c, fx).boxQty(16).boxWeightsLb(boxWeights)
                .arrivalType("CARTON").build(), FeeItem.Category.INBOUND_OPERATION);
        assertEquals(1, lines.size());
        assertEquals(12, lines.get(0).qty());
        assertEquals(0, bd("24.0000").compareTo(lines.get(0).amount()));
    }

    @Test
    void tc022_noPackagingRateEntry_valueAddedNeverAutoCharged() {
        // F2 定论：费用项分类中不存在包材类目——包材绑定只做耗材管理、不产生费用，方案配置无包材费率入口即正确
        assertTrue(java.util.Arrays.stream(FeeItem.Category.values()).map(Enum::name)
                .noneMatch(n -> n.contains("PACKAGING") || n.contains("MATERIAL")));

        var fx = newWarehouseFixture("W722");
        Customer c = newCustomer();
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-722-A");
        FeeItem va = feeItemService.createFeeItem(TENANT,
                feeItem("增值服务-拍照", FeeItem.Category.VALUE_ADDED, FeeItem.CalcVariable.QTY),
                List.of(rule(List.of(tier(null, null, "1")))), OPERATOR);
        planService.attachFeeItem(TENANT, plan.getId(), va.getId(),
                PlanFeeItem.AdjustmentType.NONE, null, PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);
        // 增值服务类即使挂在方案上也不自动计费（仅费用单手动调整勾选，属 WP-09）
        var lines = calculationService.calculate(TENANT, plan, baseFacts(c, fx).qty(5).build(),
                Set.of(FeeItem.Category.VALUE_ADDED, FeeItem.Category.OUTBOUND_OPERATION));
        assertTrue(lines.isEmpty());
    }
}
