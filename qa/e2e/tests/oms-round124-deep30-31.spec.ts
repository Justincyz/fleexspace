import { expect, test, type Page } from '@playwright/test';
import { OMS_CUSTOMER } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';
import { fillByTestId } from '../lib/ui';

/**
 * 第 124 轮 · 深挖三十轮前端页面腿（frontend §121）OMS 面：
 * 充值凭证弹窗不串单——A 单凭证上传挂起期间关窗被 busy 锁
 * 拦截（不关 A 开 B 串清单）；上传落定后清单只含本单文件，
 * 切 B 单清单不含 A 单文件。route 注入上传迟到成功。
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

async function createRecharge(page: Page, serial: string): Promise<string> {
  const rows = page.getByTestId('oms-recharge-table').locator('tbody tr');
  const before = await rows.count();
  await fillByTestId(page, 'oms-recharge-amount-input', '0.01');
  await fillByTestId(page, 'oms-recharge-serial-input', serial);
  await page.getByTestId('oms-recharge-submit').click();
  await expect(rows).toHaveCount(before + 1);
  return (await rows.first().locator('td').first().innerText()).trim();
}

test.describe('第 124 轮 · OMS 凭证弹窗不串单', () => {
  test('上传挂起关窗被锁且两单清单不串', async ({ page }) => {
    const run = Date.now().toString(36).toUpperCase();
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await dismissPopups(page);
    await page.goto('/#/account/recharge');
    await expect(page.getByTestId('oms-recharge-table')).toBeVisible();
    await page.getByTestId('oms-recharge-currency-select').click();
    await page.locator('.el-select-dropdown__item:visible', { hasText: 'USD' }).first().click();
    await fillByTestId(page, 'oms-recharge-amount-input', '0.01');

    const docB = await createRecharge(page, `R124-E2E-B-${run}`);
    const docA = await createRecharge(page, `R124-E2E-A-${run}`);
    expect(docA).not.toBe(docB);

    // A 单凭证上传注入迟到（3s 后放行真实后端）
    let uploadStarted = false;
    await page.route('**/api/oms/billing/recharges/*/voucher*', async (route) => {
      if (route.request().method() === 'POST' && !uploadStarted) {
        uploadStarted = true;
        await new Promise((resolve) => setTimeout(resolve, 3000));
      }
      await route.continue();
    });

    await page.getByTestId(`oms-recharge-row-voucher-${docA}`).click();
    const dialog = page.getByTestId('oms-recharge-voucher-dialog');
    await expect(dialog).toBeVisible();
    const fileName = `r124-voucher-a-${run.toLowerCase()}.pdf`;
    await page.getByTestId('oms-recharge-voucher-file-input').setInputFiles({
      name: fileName,
      mimeType: 'application/pdf',
      buffer: Buffer.from('%PDF-1.7\n%fleex-qa-r124-e2e\n', 'utf8'),
    });
    await page.getByTestId('oms-recharge-voucher-upload').click();
    // 上传挂起期间关闭钮 busy 锁禁用、弹窗不关（防关 A 开 B 串单）
    await expect(page.getByTestId('oms-recharge-voucher-dialog-close')).toBeDisabled();
    await page.keyboard.press('Escape');
    await page.waitForTimeout(600);
    await expect(dialog).toBeVisible();
    // 落定后清单含本单文件
    await expect(page.getByTestId('oms-recharge-voucher-table')).toContainText(fileName, {
      timeout: 15000,
    });
    await page.getByTestId('oms-recharge-voucher-dialog-close').click();
    await expect(dialog).toBeHidden();

    // B 单清单不含 A 单文件（不串单）
    await page.getByTestId(`oms-recharge-row-voucher-${docB}`).click();
    await expect(dialog).toBeVisible();
    await expect(page.getByTestId('oms-recharge-voucher-table')).not.toContainText(fileName);
    await page.getByTestId('oms-recharge-voucher-dialog-close').click();
    await expect(dialog).toBeHidden();
  });
});
