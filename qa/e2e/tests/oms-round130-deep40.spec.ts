import { expect, test, type Page } from '@playwright/test';
import { OMS_CUSTOMER } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';
import { fillByTestId } from '../lib/ui';

/**
 * 第 130 轮 · 深挖四十轮前端 OMS 页面腿（frontend §133）：
 * 充值凭证弹窗 summary 真实呈现（空集 0/5、还可上传 5 份），
 * 上传一份后回读递减（1/5、还可上传 4 份）。REST 定界腿见
 * Cucumber R130-01。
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

test.describe('第 130 轮 · 深挖四十轮前端 OMS', () => {
  test('OMS充值凭证summary呈现与上传后剩余递减', async ({ page }) => {
    const run = Date.now().toString(36).toUpperCase();
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await dismissPopups(page);
    await page.goto('/#/account/recharge');
    await expect(page.getByTestId('oms-recharge-table')).toBeVisible();

    await page.getByTestId('oms-recharge-currency-select').click();
    await page.locator('.el-select-dropdown__item:visible', { hasText: 'USD' }).first().click();
    await fillByTestId(page, 'oms-recharge-amount-input', '0.01');
    await fillByTestId(page, 'oms-recharge-serial-input', `R130-E2E-${run}`);
    const rows = page.getByTestId('oms-recharge-table').locator('tbody tr');
    const before = await rows.count();
    await page.getByTestId('oms-recharge-submit').click();
    await expect(rows).toHaveCount(before + 1);

    const docNo = (await rows.first().locator('td').first().innerText()).trim();
    await page.getByTestId(`oms-recharge-row-voucher-${docNo}`).click();
    await expect(page.getByTestId('oms-recharge-voucher-dialog')).toBeVisible();
    const summary = page.getByTestId('oms-recharge-voucher-summary');
    await expect(summary).toBeVisible();
    await expect(summary).toContainText('0/5');
    await expect(summary).toContainText('还可上传 5 份');

    await page.getByTestId('oms-recharge-voucher-file-input').setInputFiles({
      name: 'r130-e2e-voucher.pdf',
      mimeType: 'application/pdf',
      buffer: Buffer.from('%PDF-1.7\n%fleex-qa-r130-e2e\n', 'utf8'),
    });
    await page.getByTestId('oms-recharge-voucher-upload').click();
    await expect(page.getByTestId('oms-recharge-voucher-table')).toContainText(
      'r130-e2e-voucher.pdf',
    );
    await expect(summary).toContainText('1/5');
    await expect(summary).toContainText('还可上传 4 份');
    await expect(page.getByTestId('oms-recharge-voucher-error')).toHaveCount(0);

    await page.getByTestId('oms-recharge-voucher-dialog-close').click();
    await expect(page.getByTestId('oms-recharge-voucher-dialog')).toBeHidden();
  });
});
