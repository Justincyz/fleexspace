import { expect, test, type Page } from '@playwright/test';
import { seedRechargeFlowFixture } from '../lib/api';
import { OMS_CUSTOMER } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';

/**
 * 第 86 轮 · 流水分页页面腿（frontend/README §91）：
 * OMS 账户资产页业务流水分页控件呈现（total/每页条数），
 * 无流水加载错误。分页钳制/total/双端一致 REST 面归
 * Cucumber wp10-round86 卷。
 */

async function dismissPopups(page: Page): Promise<void> {
  const popup = page.getByTestId('oms-announcement-popup');
  try {
    await popup.waitFor({ state: 'visible', timeout: 5000 });
    const close = page.getByTestId('oms-announcement-popup-close');
    if (await close.isVisible().catch(() => false)) await close.click();
    await expect(popup).toBeHidden();
  } catch {
    // 无公告弹窗直行
  }
  const warnConfirm = page.getByTestId('oms-home-balance-warning-confirm');
  try {
    await warnConfirm.waitFor({ state: 'visible', timeout: 5000 });
    await warnConfirm.click();
    await expect(page.getByTestId('oms-home-balance-warning-dialog')).toBeHidden();
  } catch {
    // 无预警弹窗直行
  }
  await expect(page.locator('.el-overlay:visible')).toHaveCount(0);
}

test.describe('第 86 轮 · 流水分页呈现', () => {
  test('账户资产页流水分页控件与 total 呈现', async ({ page }) => {
    const serialNo = `R86-PAGE-${Date.now().toString(36).toUpperCase()}`;
    await seedRechargeFlowFixture(serialNo);
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await dismissPopups(page);
    await page.goto('/#/account/assets');

    const pagination = page.getByTestId('oms-account-flows-pagination');
    await expect(pagination).toBeVisible();
    // total 布局段呈现「共 N 条」且夹具流水计入（N≥1）
    await expect(pagination).toContainText(/共\s*[1-9]\d*\s*条/);
    // 每页条数选择器在场（默认 20/页，§91）
    await expect(pagination.locator('.el-select')).toBeVisible();
    // 流水表回显真实夹具流水且无加载错误区
    await expect(page.getByTestId('oms-account-table')).toContainText(serialNo);
    await expect(page.getByTestId('oms-account-flows-error')).toHaveCount(0);
  });
});
