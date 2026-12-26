import { expect, test, type Page } from '@playwright/test';
import { OMS_CUSTOMER } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';
import { fillByTestId } from '../lib/ui';

/**
 * 第 121 轮 · 深挖二十六轮前端页面腿（frontend §118）OMS 面：
 * 凭证容量拒收呈现——上传端点 route 注入共池容量拒收原文，
 * 错误区保留原文 + 共池出清提示，清单不变、文件保留可重试。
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

test.describe('第 121 轮 · OMS 凭证容量拒收', () => {
  test('容量拒收原文加共池出清提示清单不变', async ({ page }) => {
    const run = Date.now().toString(36).toUpperCase();
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await dismissPopups(page);
    await page.goto('/#/account/recharge');
    await expect(page.getByTestId('oms-recharge-table')).toBeVisible();

    await page.getByTestId('oms-recharge-currency-select').click();
    await page.locator('.el-select-dropdown__item:visible', { hasText: 'USD' }).first().click();
    await fillByTestId(page, 'oms-recharge-amount-input', '0.01');
    await fillByTestId(page, 'oms-recharge-serial-input', `R121-E2E-${run}`);
    const rows = page.getByTestId('oms-recharge-table').locator('tbody tr');
    const before = await rows.count();
    await page.getByTestId('oms-recharge-submit').click();
    await expect(rows).toHaveCount(before + 1);

    const docNo = (await rows.first().locator('td').first().innerText()).trim();
    await page.getByTestId(`oms-recharge-row-voucher-${docNo}`).click();
    await expect(page.getByTestId('oms-recharge-voucher-dialog')).toBeVisible();

    await page.route('**/api/oms/billing/recharges/*/voucher*', async (route) => {
      if (route.request().method() !== 'POST') return route.continue();
      await route.fulfill({
        status: 400,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 'VALIDATION_FAILED',
          message:
            '附件卷租户容量已达上限，拒绝新上传: usedBytes=4194304, incomingBytes=4096, limitBytes=4194304',
        }),
      });
    });
    await page.getByTestId('oms-recharge-voucher-file-input').setInputFiles({
      name: 'r121-e2e-voucher.pdf',
      mimeType: 'application/pdf',
      buffer: Buffer.from('%PDF-1.7\n%fleex-qa-r121-e2e\n', 'utf8'),
    });
    await page.getByTestId('oms-recharge-voucher-upload').click();

    const error = page.getByTestId('oms-recharge-voucher-error');
    await expect(error).toBeVisible();
    await expect(error).toContainText('附件卷租户容量已达上限');
    await expect(error).toContainText('公告附件与充值凭证共池计量');
    await expect(page.getByTestId('oms-recharge-voucher-table')).not.toContainText(
      'r121-e2e-voucher.pdf',
    );
    await expect(page.getByTestId('oms-recharge-voucher-dialog')).toBeVisible();
  });
});
