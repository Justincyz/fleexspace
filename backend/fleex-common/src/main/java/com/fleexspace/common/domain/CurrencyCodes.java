package com.fleexspace.common.domain;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;

import java.util.Locale;

/**
 * 币种代码规范化单点（深挖十六轮，backend/README §142）：trim + 大写 +
 * 三位字母校验。此前仅通用费用一处规范化，方案/充值/授信/仓库原样落库，
 * usd 与 USD 在余额 Map、授信行、逐币种分组、账单汇集处拆行串账。
 * 写入入口与资金咽喉统一经此收口；存量数据迁移另行登记。
 */
public final class CurrencyCodes {

    private CurrencyCodes() {
    }

    public static String normalize(String currency) {
        if (currency == null || currency.isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "币种不能为空");
        }
        String normalized = currency.trim().toUpperCase(Locale.ROOT);
        if (!normalized.matches("[A-Z]{3}")) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "币种须为三位字母代码（如 USD/EUR/CNY），收到: " + currency);
        }
        return normalized;
    }

    /** 读侧防御：存量大小写混杂时以大写为键合并；null/空白回 null。 */
    public static String normalizeOrNull(String currency) {
        if (currency == null || currency.isBlank()) {
            return null;
        }
        return currency.trim().toUpperCase(Locale.ROOT);
    }
}
