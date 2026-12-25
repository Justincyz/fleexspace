package com.fleexspace.billing;

import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.FeeItemCondition;
import com.fleexspace.billing.freight.domain.Freight;
import com.fleexspace.billing.freight.domain.FreightBand;
import com.fleexspace.billing.freight.domain.FreightMethod;
import com.fleexspace.billing.freight.domain.FreightSurcharge;
import com.fleexspace.billing.freight.domain.WeightUnit;
import com.fleexspace.billing.freight.service.BandImportService;
import com.fleexspace.billing.freight.service.FreightService;
import com.fleexspace.billing.service.FeeItemService;
import com.fleexspace.common.error.BizException;
import com.fleexspace.inbound.domain.FeeDocumentLine;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖二十七轮·计费面（backend/README §149）：费用单行列长溢出整单回滚、
 * 段表空导入清表/孤儿 owner、FUEL/TAX+ADDRESS_TYPE 死配置、费用项条件
 * 值类型未校验计费崩。TDD 先红后绿。
 */
class DeepSweep27BillingTest extends AbstractWp09Test {

    @Autowired FreightService freightService;
    @Autowired BandImportService bandImportService;
    @Autowired FeeItemService feeItemService;

    @Test
    void feeDocumentLine_longNameAndTrace_truncatedToColumnLength() {
        FeeDocumentLine line = new FeeDocumentLine();
        line.setFeeItemName("费".repeat(100));
        line.setCalcTrace("x".repeat(5000));
        assertEquals(64, line.getFeeItemName().length(), "fee_item_name 列长 64 须截断");
        assertTrue(line.getCalcTrace().length() <= 2048, "calc_trace 列长 2048 须截断");
        line.setFeeItemName(null);
        line.setCalcTrace(null);
        assertEquals(null, line.getFeeItemName());
        assertEquals(null, line.getCalcTrace());
    }

    @Test
    void bandImport_emptyRowsOrGhostOwner_rejected_existingBandsKept() {
        Freight f = new Freight();
        f.setName("D27段表");
        f.setChannelCode("D27BAND");
        f.setMethod(FreightMethod.BAND_TOTAL);
        f.setUnitSystem(WeightUnit.KG);
        f.setDivisor(5000);
        Freight saved = freightService.createDirect(TENANT, f, OPERATOR);
        var row = new BandImportService.ImportRow(1, bd("1"), BandImportService.RowUnit.KG,
                Map.of("Z1", bd("10")));
        bandImportService.importBands(TENANT, FreightBand.OwnerType.FREIGHT, saved.getId(),
                WeightUnit.KG, List.of(row), true, OPERATOR);
        assertThrows(BizException.class, () -> bandImportService.importBands(TENANT,
                FreightBand.OwnerType.FREIGHT, saved.getId(), WeightUnit.KG, List.of(), true, OPERATOR),
                "空 rows 不得清空整张段表");
        assertThrows(BizException.class, () -> bandImportService.importBands(TENANT,
                FreightBand.OwnerType.FREIGHT, 99999999L, WeightUnit.KG, List.of(row), true, OPERATOR),
                "不存在的 owner 不得落孤儿段行");
    }

    @Test
    void surcharge_fuelOrTaxWithAddressType_rejected() {
        Freight f = new Freight();
        f.setName("D27附加费");
        f.setChannelCode("D27SUR");
        f.setMethod(FreightMethod.BAND_TOTAL);
        f.setUnitSystem(WeightUnit.KG);
        f.setDivisor(5000);
        Freight saved = freightService.createDirect(TENANT, f, OPERATOR);
        for (FreightSurcharge.Category cat : List.of(FreightSurcharge.Category.FUEL,
                FreightSurcharge.Category.TAX)) {
            FreightSurcharge s = new FreightSurcharge();
            s.setFreightId(saved.getId());
            s.setName("D27-" + cat);
            s.setCategory(cat);
            s.setCalcType(FreightSurcharge.CalcType.PERCENT);
            s.setConditionType(FreightSurcharge.ConditionType.ADDRESS_TYPE);
            s.setResidentialAmount(bd("5"));
            s.setCommercialAmount(bd("3"));
            s.setEnabled(true);
            assertThrows(BizException.class,
                    () -> freightService.saveSurcharge(TENANT, s, List.of(), List.of(), OPERATOR),
                    cat + "+ADDRESS_TYPE 为死配置须拒绝");
        }
    }

    @Test
    void feeItemCondition_nonNumericValueOrBadBoolean_rejectedAtSave() {
        assertThrows(BizException.class, () -> feeItemService.createFeeItem(TENANT, item("D27数值条件"),
                List.of(new FeeItemService.RuleDraft(
                        List.of(new FeeItemService.ConditionDraft(
                                FeeItemCondition.Field.MAX_SKU_WEIGHT_KG,
                                FeeItemCondition.Operator.GT, "abc")),
                        List.of(new FeeItemService.TierDraft(null, null, bd("1"))))), OPERATOR),
                "数值条件值非数字须保存期拒绝");
        assertThrows(BizException.class, () -> feeItemService.createFeeItem(TENANT, item("D27布尔条件"),
                List.of(new FeeItemService.RuleDraft(
                        List.of(new FeeItemService.ConditionDraft(
                                FeeItemCondition.Field.HAS_RELABEL_WORK,
                                FeeItemCondition.Operator.EQ, "yes")),
                        List.of(new FeeItemService.TierDraft(null, null, bd("1"))))), OPERATOR),
                "布尔条件值非 true/false 须保存期拒绝");
        assertThrows(BizException.class, () -> feeItemService.createFeeItem(TENANT, item("D27字符串算子"),
                List.of(new FeeItemService.RuleDraft(
                        List.of(new FeeItemService.ConditionDraft(
                                FeeItemCondition.Field.CHANNEL_CODE,
                                FeeItemCondition.Operator.GT, "UPS")),
                        List.of(new FeeItemService.TierDraft(null, null, bd("1"))))), OPERATOR),
                "字符串字段 GT 算子永假须保存期拒绝");
    }

    private FeeItem item(String name) {
        FeeItem item = new FeeItem();
        item.setName(name);
        item.setCategory(FeeItem.Category.OUTBOUND_OPERATION);
        item.setCalcVariable(FeeItem.CalcVariable.QTY);
        item.setApplicableChannels(java.util.Set.of(FeeItem.ALL_CHANNELS));
        return item;
    }
}
