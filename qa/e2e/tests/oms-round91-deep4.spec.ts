import { expect, test, type Page } from '@playwright/test';
import { OMS_CUSTOMER } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';
import { fillByTestId } from '../lib/ui';

/**
 * 第 91 轮 · 凭证引用 + 脏离开页面腿（frontend/README §95）：
 * ① 充值填凭证引用提交，列表凭证引用列回显（trim 后落单；
 *    文件体上传后端无端点，登记维持不冒充）。
 * ② 脏表单离开：改表单后路由离开弹确认框，取消留页；
 *    提交成功后同值离开不提示（markClean 基线）。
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

test.describe('第 91 轮 · 凭证引用与脏离开', () => {
  test('凭证引用提交回显，脏离开取消留页、提交后离开不提示', async ({ page }) => {
    const run = Date.now().toString(36).toUpperCase();
    const serialNo = `R91-E2E-${run}`;
    const voucherRef = `voucher/r91-e2e-${run.toLowerCase()}.png`;
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await dismissPopups(page);
    await page.goto('/#/account/recharge');
    await expect(page.getByTestId('oms-recharge-table')).toBeVisible();

    await page.getByTestId('oms-recharge-currency-select').click();
    await page.locator('.el-select-dropdown__item:visible', { hasText: 'USD' }).first().click();
    await fillByTestId(page, 'oms-recharge-amount-input', '0.01');
    await fillByTestId(page, 'oms-recharge-serial-input', serialNo);
    // 前后空格验证 trim 落单
    await fillByTestId(page, 'oms-recharge-voucher-input', `  ${voucherRef}  `);

    // 脏离开：菜单跳资产页弹确认框，取消留页且表单值保留
    // （hash goto 与路由守卫异步确认相互干扰，走真实菜单路径）
    await page.locator('.el-menu-item', { hasText: '账户资产' }).first().click();
    const dialog = page.getByTestId('oms-recharge-dirty-leave-dialog');
    await expect(dialog).toBeVisible();
    await page.getByTestId('oms-recharge-dirty-leave-dialog-cancel').click();
    await expect(dialog).toBeHidden();
    await expect(page.getByTestId('oms-recharge-table')).toBeVisible();
    await expect(page.getByTestId('oms-recharge-voucher-input'))
      .toHaveValue(`  ${voucherRef}  `);

    // 提交：列表凭证引用列回显 trim 后引用
    const rows = page.getByTestId('oms-recharge-table').locator('tbody tr');
    const before = await rows.count();
    await page.getByTestId('oms-recharge-submit').click();
    await expect(rows).toHaveCount(before + 1);
    await expect(page.getByTestId('oms-recharge-table')).toContainText(voucherRef);

    // 提交成功基线已清：同值离开不弹确认框，直达资产页
    await page.goto('/#/account/assets');
    await expect(page.getByTestId('oms-account-flows-pagination')).toBeVisible();
    await expect(page.getByTestId('oms-recharge-dirty-leave-dialog')).toHaveCount(0);
  });
});
