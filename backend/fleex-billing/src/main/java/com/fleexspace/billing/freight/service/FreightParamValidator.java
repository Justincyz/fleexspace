package com.fleexspace.billing.freight.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;

import java.math.BigDecimal;

/**
 * 计费配置数值校验（深挖二十三轮，§145 登记「费项/运费配置数值校验面」）：
 * 此前模板/直建物流费/分区参数等写入面负值与必填缺失全放行——divisor≤0
 * 体积重静默归 0 少收、负最低计费重/负超段价改写计费重与金额、负金额行
 * 冲减应收。保存期统一 400 明示；合法 0 值放行；比例/倍率上限待总控
 * 裁定，本校验不碰上限。存量负值只在下次保存时拦截，引擎不改义。
 */
final class FreightParamValidator {

    private FreightParamValidator() {
    }

    /** 模板/物流费共用管线参数：divisor 非空须为正，其余非空须非负（步长/超段上限须为正）。 */
    static void validatePipelineParams(String owner, Integer divisor,
                                       BigDecimal overageUnitPrice, BigDecimal overageMaxWeight,
                                       BigDecimal volumetricVolumeThreshold,
                                       BigDecimal volumetricMultipleThreshold,
                                       BigDecimal volumetricActualThreshold,
                                       BigDecimal carryStep, BigDecimal minBillingWeight) {
        if (divisor != null && divisor <= 0) {
            throw invalid(owner + "体积重除数必须为正数: " + divisor);
        }
        requireNonNegative(owner, "超段单价", overageUnitPrice);
        requirePositive(owner, "超段重量上限", overageMaxWeight);
        requireNonNegative(owner, "体积触发体积阈值", volumetricVolumeThreshold);
        requireNonNegative(owner, "体积触发倍数阈值", volumetricMultipleThreshold);
        requireNonNegative(owner, "体积触发实重阈值", volumetricActualThreshold);
        requirePositive(owner, "进位步长", carryStep);
        requireNonNegative(owner, "最低计费重", minBillingWeight);
    }

    static void requireNonNegative(String owner, String field, BigDecimal value) {
        if (value != null && value.signum() < 0) {
            throw invalid(owner + field + "不得为负: " + value.toPlainString());
        }
    }

    static void requirePositive(String owner, String field, BigDecimal value) {
        if (value != null && value.signum() <= 0) {
            throw invalid(owner + field + "必须为正数: " + value.toPlainString());
        }
    }

    static BigDecimal requirePresentNonNegative(String owner, String field, BigDecimal value) {
        if (value == null) {
            throw invalid(owner + field + "不能为空");
        }
        requireNonNegative(owner, field, value);
        return value;
    }

    static BizException invalid(String message) {
        return new BizException(ErrorCode.VALIDATION_FAILED, message);
    }
}
