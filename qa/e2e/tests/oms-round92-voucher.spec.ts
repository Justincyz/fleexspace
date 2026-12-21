import { expect, test, type Page } from '@playwright/test';
import { OMS_CUSTOMER } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';
import { fillByTestId } from '../lib/ui';

/**
 * 第 92 轮 · 充值凭证文件体页面腿（frontend/README §96/§97）：
 * OMS 提交待审充值后打开凭证弹窗，上传 PDF 凭证，清单回显
 * 文件名与可下载按钮（READY）；REST 定界/上限/隔离腿见
 * Cucumber wp10-round92-voucher。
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

test.describe('第 92 轮 · 充值凭证文件体', () => {
  test('待审充值上传凭证清单回显且可下载', async ({ page }) => {
    const run = Date.now().toString(36).toUpperCase();
    const serialNo = `R92-E2E-${run}`;
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await dismissPopups(page);
    await page.goto('/#/account/recharge');
    await expect(page.getByTestId('oms-recharge-table')).toBeVisible();

    await page.getByTestId('oms-recharge-currency-select').click();
    await page.locator('.el-select-dropdown__item:visible', { hasText: 'USD' }).first().click();
    await fillByTestId(page, 'oms-recharge-amount-input', '0.01');
    await fillByTestId(page, 'oms-recharge-serial-input', serialNo);
    const rows = page.getByTestId('oms-recharge-table').locator('tbody tr');
    const before = await rows.count();
    await page.getByTestId('oms-recharge-submit').click();
    await expect(rows).toHaveCount(before + 1);

    // 新单行（首行最新）打开凭证弹窗
    const firstRow = rows.first();
    const docNo = (await firstRow.locator('td').first().innerText()).trim();
    expect(docNo.length).toBeGreaterThan(0);
    await page.getByTestId(`oms-recharge-row-voucher-${docNo}`).click();
    await expect(page.getByTestId('oms-recharge-voucher-dialog')).toBeVisible();
    await expect(page.getByTestId('oms-recharge-voucher-table')).toBeVisible();

    // 上传 PDF 凭证（文件头合法，扫描通过 READY）
    await page.getByTestId('oms-recharge-voucher-file-input').setInputFiles({
      name: 'r92-e2e-voucher.pdf',
      mimeType: 'application/pdf',
      buffer: Buffer.from('%PDF-1.7\n%fleex-qa-r92-e2e\n', 'utf8'),
    });
    await page.getByTestId('oms-recharge-voucher-upload').click();
    const voucherTable = page.getByTestId('oms-recharge-voucher-table');
    await expect(voucherTable).toContainText('r92-e2e-voucher.pdf');
    await expect(
      voucherTable.locator('[data-testid^="oms-recharge-voucher-download-"]'),
    ).toHaveCount(1);
    await expect(page.getByTestId('oms-recharge-voucher-error')).toHaveCount(0);

    await page.getByTestId('oms-recharge-voucher-dialog-close').click();
    await expect(page.getByTestId('oms-recharge-voucher-dialog')).toBeHidden();
  });
});
