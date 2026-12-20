import { expect, test, type Page } from '@playwright/test';
import { OMS_CUSTOMER } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';
import { fillByTestId } from '../lib/ui';

/**
 * 第 88 轮 · 深挖二轮前端腿（frontend/README §92）：
 * ① 重复提交防护：新建入库预报双击提交只发一次 POST、
 *    只落一单（api 客户端在途相同变更合并）；
 * ② 403 文案：列表供数 403 时错误区明示「无权限」且保留
 *    [FORBIDDEN] 错误码与原文（pageErrorText 收口）。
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

test.describe('第 88 轮 · 重复提交与 403 文案', () => {
  test('双击提交预报只发一次请求、只落一单', async ({ page }) => {
    const trackingNo = `R88-DBL-${Date.now().toString(36).toUpperCase()}`;
    let createPosts = 0;
    page.on('request', (req) => {
      if (req.method() === 'POST' && /\/api\/oms\/inbound-orders(\?|$)/.test(req.url())) {
        createPosts += 1;
      }
    });
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await dismissPopups(page);
    await page.goto('/#/service/inbound');
    await page.getByTestId('oms-inbound-create').click();
    await expect(page.getByTestId('oms-inbound-dialog')).toBeVisible();
    await fillByTestId(page, 'oms-inbound-tracking-input', trackingNo);
    await page.getByTestId('oms-inbound-product-select').click();
    await page.locator('.el-select-dropdown__item:visible').first().click();
    // 双击提交：两次 click 同帧触发，在途合并应只发一次
    await page.getByTestId('oms-inbound-dialog-confirm').dblclick();
    await expect(page.getByTestId('oms-inbound-dialog')).toBeHidden();
    await expect(page.getByTestId('oms-inbound-table')).toContainText(trackingNo);
    expect(createPosts, '双击建单 POST 应恰为 1 次').toBe(1);
    const rows = page
      .getByTestId('oms-inbound-table')
      .locator('tbody tr', { hasText: trackingNo });
    await expect(rows, '同跟踪号应只落一单').toHaveCount(1);
  });

  test('列表 403 明示无权限并保留错误码原文', async ({ page }) => {
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await dismissPopups(page);
    await page.route('**/api/oms/inbound-orders**', (route) => {
      if (route.request().method() !== 'GET') return route.continue();
      return route.fulfill({
        status: 403,
        contentType: 'application/json',
        body: JSON.stringify({ code: 'FORBIDDEN', message: 'R88无入库预报权限', data: null }),
      });
    });
    await page.goto('/#/service/inbound');
    const error = page.getByTestId('oms-inbound-list-error');
    await expect(error).toBeVisible();
    await expect(error).toContainText('无权限');
    await expect(error).toContainText('[FORBIDDEN]');
    await expect(error).toContainText('R88无入库预报权限');
    await page.unroute('**/api/oms/inbound-orders**');
  });
});
