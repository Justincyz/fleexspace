import { test } from '@playwright/test';
import { OMS_CUSTOMER } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';
import { OmsAccountAssetsPage, OmsOutboundPage } from '../lib/pages';

/**
 * OMS 冒烟（B10 基建验证）：客户主账号真实登录（种子受信任设备直达）→
 * 出库单列表面渲染 + 账户资产页种子 USD 余额行真实数据回显。
 * 子账号下单守卫的 UI 腿（TC-WP01-006）属 B10 转化包，本冒烟只打通主链。
 */
test.describe('OMS 冒烟', () => {
  test.beforeEach(async ({ page }) => {
    await prepareOmsTrustedDevice(page);
  });

  test('客户登录 → 出库单列表渲染 + 资产页 USD 余额回显', async ({ page }) => {
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await new OmsOutboundPage(page).goto();
    const assets = new OmsAccountAssetsPage(page);
    await assets.goto();
    await assets.expectCurrencyRow('USD');
  });
});
