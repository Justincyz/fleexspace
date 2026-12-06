package com.fleexspace.billing;

import com.fleexspace.billing.service.BillingSettingsService;
import com.fleexspace.masterdata.domain.Customer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TC-WP07-025（设置侧）：入库前置计费开关的全局值与按客户启用判定可在费用构成前核验；
 * 预扣/轧差的执行编排属 WP-09（一单到底），仓租按实际操作批次计由 RentService 逐批次口径承载（见 RentTest）。
 */
class BillingSettingsTest extends AbstractBillingTest {

    @Autowired
    private BillingSettingsService settingsService;

    @Test
    void tc025_preChargeSetting_globalSwitchAndPerCustomerScope() {
        Customer a = newCustomer();
        Customer b = newCustomer();
        // 默认关：任何客户不启用
        assertFalse(settingsService.preChargeAppliesTo(TENANT, a.getId()));
        // 开启并指定客户：仅名单内客户启用
        settingsService.updatePreCharge(TENANT, true, Set.of(a.getId()), OPERATOR);
        assertTrue(settingsService.preChargeAppliesTo(TENANT, a.getId()));
        assertFalse(settingsService.preChargeAppliesTo(TENANT, b.getId()));
        // 开启且名单为空：全客户启用
        settingsService.updatePreCharge(TENANT, true, Set.of(), OPERATOR);
        assertTrue(settingsService.preChargeAppliesTo(TENANT, b.getId()));
        // 关闭：全不启用
        settingsService.updatePreCharge(TENANT, false, Set.of(), OPERATOR);
        assertFalse(settingsService.preChargeAppliesTo(TENANT, a.getId()));
    }
}
