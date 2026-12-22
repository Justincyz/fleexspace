import { expect, test, type Page } from '@playwright/test';
import { OMS_CUSTOMER } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';

/**
 * 第 104 轮 · mock-only 页黑盒（frontend/README §103）：
 * OMS 两页 real 回读——异常订单队列（仅 OPEN）呈现无错误、
 * 产品库存汇总+可选产品表回读、逐产品全量行无面登记明示。
 */

async function dismissOmsPopups(page: Page): Promise<void> {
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
}

test.describe('第 104 轮 · mock-only OMS 两页 real', () => {
  test('异常订单队列与产品库存 real 回读无错误', async ({ page }) => {
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await dismissOmsPopups(page);

    await page.goto('/#/service/exceptions');
    await expect(page.getByTestId('oms-outbound-exceptions-table')).toBeVisible();
    await expect(page.getByTestId('oms-outbound-exceptions-error')).toHaveCount(0);

    await page.goto('/#/inventory/products');
    await expect(page.getByTestId('oms-product-stock-summary')).toBeVisible();
    await expect(page.getByTestId('oms-product-stock-selectable-table')).toBeVisible();
    await expect(page.getByTestId('oms-product-stock-error')).toHaveCount(0);
  });
});
