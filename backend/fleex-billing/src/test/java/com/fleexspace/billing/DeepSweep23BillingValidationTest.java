package com.fleexspace.billing;

import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.PlanFeeItem;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.freight.domain.Freight;
import com.fleexspace.billing.freight.domain.FreightBand;
import com.fleexspace.billing.freight.domain.FreightMethod;
import com.fleexspace.billing.freight.domain.FreightSurcharge;
import com.fleexspace.billing.freight.domain.FreightZoneParam;
import com.fleexspace.billing.freight.domain.WeightUnit;
import com.fleexspace.billing.freight.service.BandImportService;
import com.fleexspace.billing.freight.service.FreightService;
import com.fleexspace.billing.freight.service.FreightTemplateService;
import com.fleexspace.billing.freight.service.FuelRateTableService;
import com.fleexspace.billing.service.FeeItemService;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.Customer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 深挖二十三轮·计费配置数值校验面（backend/README §147，§145 登记）：
 * 模板/直建物流费/段表/分区参数/附加费/外挂燃油/方案燃油与调整/费项分档
 * 此前负值与必填缺失全放行——体积重静默归 0、负运费行倒贴、PER_WEIGHT
 * amount=null 计费 NPE、保险基数死规则试算有钱实扣恒 0。保存期统一
 * 400 明示；合法 0 值放行防误杀；比例上限待裁定不碰。TDD 先红后绿。
 */
class DeepSweep23BillingValidationTest extends AbstractWp09Test {

    @Autowired FreightTemplateService templateService;
    @Autowired FreightService freightService;
    @Autowired BandImportService bandImportService;
    @Autowired FuelRateTableService fuelRateTableService;

    private void assertValidation(Runnable r, String what) {
        BizException e = assertThrows(BizException.class, r::run, what);
        assertEquals(ErrorCode.VALIDATION_FAILED, e.errorCode(), what + ": " + e.getMessage());
    }

    private Freight freight(String channel) {
        Freight f = new Freight();
        f.setName("D23-" + channel);
        f.setChannelCode(channel);
        f.setMethod(FreightMethod.BAND_TOTAL);
        f.setUnitSystem(WeightUnit.KG);
        f.setDivisor(5000);
        return freightService.createDirect(TENANT, f, OPERATOR);
    }

    private FreightSurcharge surcharge(Freight f, FreightSurcharge.Category category,
                                       FreightSurcharge.CalcType calcType) {
        FreightSurcharge s = new FreightSurcharge();
        s.setFreightId(f.getId());
        s.setName("D23附加费");
        s.setCategory(category);
        s.setCalcType(calcType);
        s.setEnabled(true);
        return s;
    }

    @Test
    void freightParams_negativeOrZeroDivisor_rejected_zeroValuesAllowed() {
        // 模板 divisor 省略（null）保留缺省 5000；显式 0/负拒绝
        var saved = templateService.save(TENANT, null,
                new FreightTemplateService.TemplateInput("D23模板", FreightMethod.BAND_TOTAL,
                        WeightUnit.KG, null, false, null, null, null), OPERATOR);
        assertEquals(5000, saved.getDivisor(), "省略 divisor 保留缺省");
        assertValidation(() -> templateService.save(TENANT, null,
                new FreightTemplateService.TemplateInput("D23模板0", FreightMethod.BAND_TOTAL,
                        WeightUnit.KG, 0, false, null, null, null), OPERATOR), "模板 divisor=0");
        assertValidation(() -> templateService.save(TENANT, null,
                new FreightTemplateService.TemplateInput("D23模板负最低重", FreightMethod.BAND_TOTAL,
                        WeightUnit.KG, 5000, false, null, null, null,
                        null, null, null, null, null, bd("-1")), OPERATOR), "模板最低计费重为负");
        // 直建物流费 divisor≤0 / 负超段价拒绝
        Freight bad = new Freight();
        bad.setName("D23坏物流费");
        bad.setChannelCode("D23BAD");
        bad.setDivisor(0);
        assertValidation(() -> freightService.createDirect(TENANT, bad, OPERATOR), "直建 divisor=0");
        Freight bad2 = new Freight();
        bad2.setName("D23坏物流费2");
        bad2.setChannelCode("D23BAD2");
        bad2.setOverageUnitPrice(bd("-1"));
        assertValidation(() -> freightService.createDirect(TENANT, bad2, OPERATOR), "直建超段价为负");
        // 分区参数负值拒绝、0 放行
        Freight f = freight("D23ZP");
        FreightZoneParam param = new FreightZoneParam();
        param.setZoneCode("Z1");
        param.setBaseFee(bd("-1"));
        assertValidation(() -> freightService.saveZoneParam(TENANT,
                FreightBand.OwnerType.FREIGHT, f.getId(), param, OPERATOR), "分区参数 baseFee 为负");
        param.setBaseFee(bd("0"));
        param.setUnitPrice(bd("0"));
        freightService.saveZoneParam(TENANT, FreightBand.OwnerType.FREIGHT, f.getId(), param, OPERATOR);
        // 段表负价整批失败
        assertValidation(() -> bandImportService.importBands(TENANT, FreightBand.OwnerType.FREIGHT,
                f.getId(), WeightUnit.KG,
                List.of(new BandImportService.ImportRow(1, bd("1"), BandImportService.RowUnit.KG,
                        Map.of("Z1", bd("-5")))), false, OPERATOR), "段表负价");
    }

    @Test
    void surchargeMatrix_missingOrNegative_rejected_insuredBaseDeadRuleBlocked() {
        Freight f = freight("D23SUR");
        // PER_WEIGHT amount=null 此前保存成功、计费 NPE
        assertValidation(() -> freightService.saveSurcharge(TENANT,
                surcharge(f, FreightSurcharge.Category.GENERAL, FreightSurcharge.CalcType.PER_WEIGHT),
                List.of(), List.of(), OPERATOR), "PER_WEIGHT amount 缺失");
        var negative = surcharge(f, FreightSurcharge.Category.GENERAL, FreightSurcharge.CalcType.FIXED);
        negative.setAmount(bd("-1"));
        assertValidation(() -> freightService.saveSurcharge(TENANT, negative,
                List.of(), List.of(), OPERATOR), "FIXED amount 为负");
        // ADDRESS_TYPE 住宅/商业额均须填（显式 0 合法）
        var addr = surcharge(f, FreightSurcharge.Category.GENERAL, FreightSurcharge.CalcType.FIXED);
        addr.setConditionType(FreightSurcharge.ConditionType.ADDRESS_TYPE);
        addr.setResidentialAmount(bd("3"));
        assertValidation(() -> freightService.saveSurcharge(TENANT, addr,
                List.of(), List.of(), OPERATOR), "ADDRESS_TYPE 商业额缺失");
        addr.setCommercialAmount(bd("0"));
        freightService.saveSurcharge(TENANT, addr, List.of(), List.of(), OPERATOR);
        // FUEL EXTERNAL 无 rateTableId 此前静默 0 且抑制方案级燃油
        var extFuel = surcharge(f, FreightSurcharge.Category.FUEL, FreightSurcharge.CalcType.PERCENT);
        extFuel.setRateSource(FreightSurcharge.RateSource.EXTERNAL);
        assertValidation(() -> freightService.saveSurcharge(TENANT, extFuel,
                List.of(), List.of(), OPERATOR), "EXTERNAL 燃油无费率表");
        extFuel.setRateTableId(999_999L);
        assertValidation(() -> freightService.saveSurcharge(TENANT, extFuel,
                List.of(), List.of(), OPERATOR), "EXTERNAL 燃油费率表不存在");
        // TAX ratePct 缺失此前静默按 0 落行
        assertValidation(() -> freightService.saveSurcharge(TENANT,
                surcharge(f, FreightSurcharge.Category.TAX, FreightSurcharge.CalcType.PERCENT),
                List.of(), List.of(), OPERATOR), "TAX ratePct 缺失");
        // 保险基数死规则：启用保存拒绝，停用保存放行（存量可编辑关闭）
        var insured = surcharge(f, FreightSurcharge.Category.TAX, FreightSurcharge.CalcType.PERCENT);
        insured.setRatePct(bd("10"));
        insured.setPctBase(FreightSurcharge.PercentBase.INSURED_AMOUNT);
        assertValidation(() -> freightService.saveSurcharge(TENANT, insured,
                List.of(), List.of(), OPERATOR), "INSURED_AMOUNT 启用保存");
        insured.setEnabled(false);
        freightService.saveSurcharge(TENANT, insured, List.of(), List.of(), OPERATOR);
        // pctBase 类目越界拒绝不静默改义
        var wrongBase = surcharge(f, FreightSurcharge.Category.TAX, FreightSurcharge.CalcType.PERCENT);
        wrongBase.setRatePct(bd("10"));
        wrongBase.setPctBase(FreightSurcharge.PercentBase.FREIGHT_INCL_SURCHARGES);
        assertValidation(() -> freightService.saveSurcharge(TENANT, wrongBase,
                List.of(), List.of(), OPERATOR), "TAX 基数越界");
        // 合法 0 值放行
        var zero = surcharge(f, FreightSurcharge.Category.GENERAL, FreightSurcharge.CalcType.FIXED);
        zero.setAmount(bd("0"));
        freightService.saveSurcharge(TENANT, zero, List.of(), List.of(), OPERATOR);
    }

    @Test
    void fuelRowPlanAndAdjustment_negativeOrMissing_rejected() {
        var table = fuelRateTableService.createTable(TENANT, "D23FUEL", "D23燃油表", OPERATOR);
        assertValidation(() -> fuelRateTableService.appendRow(TENANT, table.getId(),
                LocalDate.of(2026, 1, 1), null, null, OPERATOR), "燃油行 ratePct 缺失");
        assertValidation(() -> fuelRateTableService.appendRow(TENANT, table.getId(),
                LocalDate.of(2026, 1, 1), null, bd("-1"), OPERATOR), "燃油行 ratePct 为负");
        fuelRateTableService.appendRow(TENANT, table.getId(),
                LocalDate.of(2026, 1, 1), null, bd("0"), OPERATOR);

        var fx = newWarehouseFixture("D23V");
        Customer c = newCustomer();
        PricingPlan plan = new PricingPlan();
        plan.setCode("QS-D23V");
        plan.setName("D23V方案");
        plan.setType(PricingPlan.Type.RECEIVABLE);
        plan.setCustomerId(c.getId());
        plan.setWarehouseId(fx.warehouse().getId());
        plan.setCurrency("USD");
        plan.setValidFrom(LocalDate.of(2026, 1, 1));
        plan.setValidTo(LocalDate.of(2027, 12, 31));
        plan.setFuelPct(bd("-5"));
        PricingPlan negPlan = plan;
        assertValidation(() -> planService.createPlan(TENANT, negPlan, OPERATOR), "方案 fuelPct 为负");
        plan.setFuelPct(bd("10"));
        plan = planService.createPlan(TENANT, plan, OPERATOR);

        FeeItem item = feeItem("D23操作费", FeeItem.Category.OUTBOUND_OPERATION,
                FeeItem.CalcVariable.QTY);
        item = feeItemService.createFeeItem(TENANT, item,
                List.of(rule(List.of(tier(null, null, "1")))), OPERATOR);
        long planId = plan.getId();
        long itemId = item.getId();
        // 调整 type≠NONE value 缺失/为负拒绝（此前 MULTIPLY+PERCENT+null NPE）
        assertValidation(() -> planService.attachFeeItem(TENANT, planId, itemId,
                PlanFeeItem.AdjustmentType.MULTIPLY, null,
                PlanFeeItem.AdjustmentInput.PERCENT, false, OPERATOR), "调整 value 缺失");
        assertValidation(() -> planService.attachFeeItem(TENANT, planId, itemId,
                PlanFeeItem.AdjustmentType.ADD, bd("-1"),
                PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR), "调整 value 为负");
        // MULTIPLY 0 合法
        planService.attachFeeItem(TENANT, planId, itemId,
                PlanFeeItem.AdjustmentType.MULTIPLY, bd("0"),
                PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);
        // 费项分档 rangeTo 负值（rangeFrom=null 时倒置检查不触发）拒绝
        FeeItem badTier = feeItem("D23坏分档", FeeItem.Category.OUTBOUND_OPERATION,
                FeeItem.CalcVariable.QTY);
        assertValidation(() -> feeItemService.createFeeItem(TENANT, badTier,
                List.of(rule(List.of(new FeeItemService.TierDraft(null, bd("-1"), bd("1"))))),
                OPERATOR), "分档 rangeTo 为负");
    }
}
