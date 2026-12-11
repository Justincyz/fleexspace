package com.fleexspace.billing;

import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.FeeItemCondition;
import com.fleexspace.billing.freight.domain.Freight;
import com.fleexspace.billing.freight.domain.FreightBand;
import com.fleexspace.billing.freight.domain.FreightMethod;
import com.fleexspace.billing.freight.domain.FreightSurcharge;
import com.fleexspace.billing.freight.domain.FreightTemplate;
import com.fleexspace.billing.freight.domain.FuelRateRow;
import com.fleexspace.billing.freight.domain.FuelRateTable;
import com.fleexspace.billing.freight.domain.SurchargeProvinceRate;
import com.fleexspace.billing.freight.domain.SurchargeWindow;
import com.fleexspace.billing.freight.domain.WeightUnit;
import com.fleexspace.billing.freight.repo.FreightRepository;
import com.fleexspace.billing.freight.service.BandImportService;
import com.fleexspace.billing.freight.service.FreightService;
import com.fleexspace.billing.freight.service.FreightTemplateService;
import com.fleexspace.billing.freight.service.FuelRateTableService;
import com.fleexspace.billing.freight.service.ZoneSchemeService;
import com.fleexspace.billing.service.FeeItemService;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D-20-01 同类排查修复项（QA 第 20 轮退回 Backend）：全端点请求 DTO 中
 * 「契约可省略 × DB NOT NULL 无默认」组合逐一处置后的回归断言——
 * 有自然缺省的服务层设默认（运费模板 method/unitSystem 保实体缺省、燃油费率行
 * periodTo 落 9999-12-31 哨兵），无自然缺省的一律明示 400（VALIDATION_FAILED），
 * 不许直传 null 落库回 500 或在校验链中 NPE。
 */
class NullableDefaultsBillingTest extends AbstractBillingTest {

    @Autowired
    private FreightTemplateService templateService;
    @Autowired
    private ZoneSchemeService zoneSchemeService;
    @Autowired
    private FuelRateTableService fuelRateTableService;
    @Autowired
    private FreightService freightService;
    @Autowired
    private FreightRepository freightRepository;
    @Autowired
    private BandImportService bandImportService;

    // ---------------------------------------------------------------- 费用项

    @Test
    void feeItemOmittingCalcVariableRejectedWithClearMessage() {
        FeeItem item = feeItem("D2001-无计费变量", FeeItem.Category.INBOUND_OPERATION, null);
        BizException ex = assertThrows(BizException.class, () -> feeItemService.createFeeItem(
                TENANT, item, List.of(rule(List.of(tier("0", "10", "1")))), OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
        assertTrue(ex.getMessage().contains("计费变量不能为空"), ex.getMessage());
    }

    @Test
    void feeItemConditionOmittingFieldOrValueRejectedNotNpe() {
        FeeItem item = feeItem("D2001-条件缺字段", FeeItem.Category.INBOUND_OPERATION, FeeItem.CalcVariable.QTY);
        BizException noField = assertThrows(BizException.class, () -> feeItemService.createFeeItem(
                TENANT, item, List.of(rule(
                        List.of(new FeeItemService.ConditionDraft(null, FeeItemCondition.Operator.EQ, "CARTON")),
                        List.of(tier("0", "10", "1")))), OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, noField.errorCode());

        FeeItem item2 = feeItem("D2001-条件缺值", FeeItem.Category.INBOUND_OPERATION, FeeItem.CalcVariable.QTY);
        BizException noValue = assertThrows(BizException.class, () -> feeItemService.createFeeItem(
                TENANT, item2, List.of(rule(
                        List.of(new FeeItemService.ConditionDraft(
                                FeeItemCondition.Field.ARRIVAL_TYPE, FeeItemCondition.Operator.EQ, null)),
                        List.of(tier("0", "10", "1")))), OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, noValue.errorCode());
        assertTrue(noValue.getMessage().contains("条件值不能为空"), noValue.getMessage());
    }

    @Test
    void feeItemTierOmittingUnitPriceRejectedWithClearMessage() {
        FeeItem item = feeItem("D2001-分档无单价", FeeItem.Category.INBOUND_OPERATION, FeeItem.CalcVariable.QTY);
        BizException ex = assertThrows(BizException.class, () -> feeItemService.createFeeItem(
                TENANT, item, List.of(rule(List.of(
                        new FeeItemService.TierDraft(bd("0"), bd("10"), null)))), OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
        assertTrue(ex.getMessage().contains("分档单价不能为空"), ex.getMessage());
    }

    // ---------------------------------------------------------------- 运费模板

    @Test
    void freightTemplateOmittingMethodAndUnitSystemKeepsEntityDefaults() {
        FreightTemplate saved = templateService.save(TENANT, null,
                new FreightTemplateService.TemplateInput("D2001-模板缺省", null, null,
                        5000, false, null, null, null), OPERATOR);
        assertEquals(FreightMethod.BAND_TOTAL, saved.getMethod());
        assertEquals(WeightUnit.KG, saved.getUnitSystem());
    }

    // ---------------------------------------------------------------- 分区方案

    @Test
    void zoneSchemeOmittingCountryOrZoneCodeRejectedWithClearMessage() {
        BizException noCountry = assertThrows(BizException.class, () -> zoneSchemeService.saveScheme(
                TENANT, null, "D2001-无国家", null,
                List.of(new ZoneSchemeService.RowInput("Z1", "90000", "99999")), OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, noCountry.errorCode());
        assertTrue(noCountry.getMessage().contains("国家不能为空"), noCountry.getMessage());

        BizException noCode = assertThrows(BizException.class, () -> zoneSchemeService.saveScheme(
                TENANT, null, "D2001-无分区码", "US",
                List.of(new ZoneSchemeService.RowInput(null, "90000", "99999")), OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, noCode.errorCode());
        assertTrue(noCode.getMessage().contains("分区编码不能为空"), noCode.getMessage());
    }

    // ---------------------------------------------------------------- 燃油费率行

    @Test
    void fuelRateRowOmittingPeriodToLandsOnOpenEndedSentinel() {
        FuelRateTable table = fuelRateTableService.createTable(TENANT, "D2001-FUEL", "D2001 外挂表", OPERATOR);
        FuelRateRow row = fuelRateTableService.appendRow(TENANT, table.getId(),
                LocalDate.of(2026, 1, 1), null, bd("29"), OPERATOR);
        assertEquals(FuelRateTableService.OPEN_ENDED_SENTINEL, row.getPeriodTo());
        assertEquals(LocalDate.of(9999, 12, 31), row.getPeriodTo());
        assertTrue(row.covers(LocalDate.of(2027, 5, 1)), "开放区间行应覆盖任意未来日期");
    }

    // ---------------------------------------------------------------- 附加费窗口/省州费率

    private Freight newFreight(String channel) {
        Freight f = new Freight();
        f.setTenantId(TENANT);
        f.setName("D2001-" + channel);
        f.setChannelCode(channel);
        f.setCreatedBy(OPERATOR);
        f.setUpdatedBy(OPERATOR);
        return freightRepository.save(f);
    }

    private FreightSurcharge newSurcharge(Freight freight) {
        FreightSurcharge s = new FreightSurcharge();
        s.setTenantId(TENANT);
        s.setFreightId(freight.getId());
        s.setName("D2001-附加费");
        s.setCategory(FreightSurcharge.Category.GENERAL);
        s.setCalcType(FreightSurcharge.CalcType.FIXED);
        s.setAmount(bd("1"));
        return s;
    }

    @Test
    void surchargeWindowOmittingDateRejectedWithClearMessage() {
        Freight freight = newFreight("D2001-WIN");
        SurchargeWindow window = new SurchargeWindow();
        window.setFromDate(LocalDate.of(2026, 11, 15));
        window.setToDate(null);
        BizException ex = assertThrows(BizException.class, () -> freightService.saveSurcharge(
                TENANT, newSurcharge(freight), List.of(window), List.of(), OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
        assertTrue(ex.getMessage().contains("生效窗口起止日期不能为空"), ex.getMessage());
    }

    @Test
    void surchargeProvinceRateOmittingRateRejectedWithClearMessage() {
        Freight freight = newFreight("D2001-TAX");
        SurchargeProvinceRate rate = new SurchargeProvinceRate();
        rate.setProvince("CA");
        rate.setRatePct(null);
        BizException ex = assertThrows(BizException.class, () -> freightService.saveSurcharge(
                TENANT, newSurcharge(freight), List.of(), List.of(rate), OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
        assertTrue(ex.getMessage().contains("省州费率的省份与费率不能为空"), ex.getMessage());
    }

    /**
     * 省州费率请求内省份重复前置拦截（第十九支完整性兜底服务层配合）：
     * 同省两行保存前回 400 VALIDATION_FAILED 明示，不许落库撞 DB 唯一约束回 500；
     * 省份互异可正常保存。
     */
    @Test
    void surchargeDuplicateProvinceRejectedWithClearMessage() {
        Freight freight = newFreight("D2001-DUP");
        SurchargeProvinceRate ca1 = new SurchargeProvinceRate();
        ca1.setProvince("CA");
        ca1.setRatePct(bd("8"));
        SurchargeProvinceRate ca2 = new SurchargeProvinceRate();
        ca2.setProvince("CA");
        ca2.setRatePct(bd("9"));
        BizException ex = assertThrows(BizException.class, () -> freightService.saveSurcharge(
                TENANT, newSurcharge(freight), List.of(), List.of(ca1, ca2), OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
        assertTrue(ex.getMessage().contains("省州费率省份重复"), ex.getMessage());

        SurchargeProvinceRate ny = new SurchargeProvinceRate();
        ny.setProvince("NY");
        ny.setRatePct(bd("9"));
        freightService.saveSurcharge(TENANT, newSurcharge(freight), List.of(), List.of(ca1, ny), OPERATOR);
    }

    // ---------------------------------------------------------------- 段表导入

    @Test
    void bandImportOmittingUnitOrPriceFailsWholeBatchWithClearMessage() {
        FreightTemplate template = templateService.save(TENANT, null,
                new FreightTemplateService.TemplateInput("D2001-段表模板", FreightMethod.BAND_TOTAL,
                        WeightUnit.KG, 5000, false, null, null, null), OPERATOR);
        BizException noUnit = assertThrows(BizException.class, () -> bandImportService.importBands(
                TENANT, FreightBand.OwnerType.TEMPLATE, template.getId(), WeightUnit.KG,
                List.of(new BandImportService.ImportRow(1, bd("1"), null, Map.of("Z1", bd("5")))),
                false, OPERATOR));
        assertTrue(noUnit.getMessage().contains("重量单位不能为空"), noUnit.getMessage());

        java.util.Map<String, java.math.BigDecimal> pricesWithNull = new java.util.HashMap<>();
        pricesWithNull.put("Z1", bd("5"));
        pricesWithNull.put("Z2", null);
        BizException noPrice = assertThrows(BizException.class, () -> bandImportService.importBands(
                TENANT, FreightBand.OwnerType.TEMPLATE, template.getId(), WeightUnit.KG,
                List.of(new BandImportService.ImportRow(1, bd("1"), BandImportService.RowUnit.LB,
                        pricesWithNull)),
                false, OPERATOR));
        assertTrue(noPrice.getMessage().contains("分区价格不能为空"), noPrice.getMessage());
    }
}
