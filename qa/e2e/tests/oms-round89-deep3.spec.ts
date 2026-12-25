import { expect, test, type Page } from '@playwright/test';
import { OMS_CUSTOMER } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';
import { fillByTestId } from '../lib/ui';

/**
 * 第 89 轮 · 充值幂等页面腿（frontend/README §93，backend §122）：
 * 双击提交充值只发一次 POST、只落一单（提交意图同键 + 在途合并
 * + 服务端幂等）；成功后同载荷再充换新键、落第二单。
 * 流水号专属唯一，行数按流水号计（列表不呈现流水号列，
 * 故以 POST 计数 + 表格行增量双锚：双击后恰增一行，
 * 再充后恰再增一行）。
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

test.describe('第 89 轮 · 充值幂等双击只落一单', () => {
  test('双击提交只发一次请求只增一行，成功后再充落第二单', async ({ page }) => {
    const serialNo = `R89-E2E-${Date.now().toString(36).toUpperCase()}`;
    let rechargePosts = 0;
    const idempotencyKeys: string[] = [];
    page.on('request', (req) => {
      if (req.method() === 'POST' && /\/api\/oms\/billing\/recharges(\?|$)/.test(req.url())) {
        rechargePosts += 1;
        idempotencyKeys.push(req.headers()['idempotency-key'] ?? '');
      }
    });
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await dismissPopups(page);
    await page.goto('/#/account/recharge');
    await expect(page.getByTestId('oms-recharge-table')).toBeVisible();
    const rows = page.getByTestId('oms-recharge-table').locator('tbody tr');
    const before = await rows.count();

    await page.getByTestId('oms-recharge-currency-select').click();
    await page.locator('.el-select-dropdown__item:visible', { hasText: 'USD' }).first().click();
    await fillByTestId(page, 'oms-recharge-amount-input', '0.01');
    await fillByTestId(page, 'oms-recharge-serial-input', serialNo);

    // 双击提交：意图同键 + 在途合并 + 按钮禁用，只发一次
    await page.getByTestId('oms-recharge-submit').dblclick();
    await expect(rows).toHaveCount(before + 1);
    expect(rechargePosts, '双击充值 POST 应恰为 1 次').toBe(1);
    expect(idempotencyKeys[0], '充值 POST 应带 Idempotency-Key').toBeTruthy();

    // 成功后表单已清（深挖十九轮 §114：防双击第二击落第二单）
    await expect(page.getByTestId('oms-recharge-amount-input')).toHaveValue('');
    await expect(page.getByTestId('oms-recharge-serial-input')).toHaveValue('');
    // 重填同载荷再充：意图已清换新键，落第二单
    await fillByTestId(page, 'oms-recharge-amount-input', '0.01');
    await fillByTestId(page, 'oms-recharge-serial-input', serialNo);
    await page.getByTestId('oms-recharge-submit').click();
    await expect(rows).toHaveCount(before + 2);
    expect(rechargePosts, '再充后充值 POST 应恰为 2 次').toBe(2);
    expect(idempotencyKeys[1], '再充应换新幂等键').toBeTruthy();
    expect(idempotencyKeys[1]).not.toBe(idempotencyKeys[0]);
  });
});
