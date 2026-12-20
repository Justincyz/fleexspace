import { expect, test, type Page } from '@playwright/test';
import { OMS_CUSTOMER } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';

/**
 * 第 83 轮 · TC-WP10-012 订单规则页面腿（frontend/README §90）：
 * OMS 订单规则真页新建落表、上移重排、批量禁用/删除规则、
 * 延时到期应用入口。REST 数据面归 Cucumber wp10-round83 卷。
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

async function createRule(page: Page, name: string, channel: string): Promise<void> {
  await page.getByTestId('oms-order-rules-create').click();
  await expect(page.getByTestId('oms-order-rules-dialog')).toBeVisible();
  await page.getByTestId('oms-order-rules-name-input').fill(name);
  await page.getByTestId('oms-order-rules-channel-input').fill(channel);
  await page.getByTestId('oms-order-rules-dialog-confirm').click();
  await expect(page.getByTestId('oms-order-rules-dialog')).toBeHidden();
  await expect(page.getByTestId('oms-order-rules-table')).toContainText(name);
}

test.describe('第 83 轮 · 订单规则真页', () => {
  test('新建落表 + 上移重排 + 批量禁用删除 + 到期应用入口', async ({ page }) => {
    const suffix = Date.now().toString(36);
    const first = `R83页面规则甲-${suffix}`;
    const second = `R83页面规则乙-${suffix}`;
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await dismissPopups(page);
    await page.goto('/#/platform/rules');
    await expect(page.getByTestId('oms-order-rules-table')).toBeVisible();

    await createRule(page, first, 'UPS');
    await createRule(page, second, 'USPS');
    const table = page.getByTestId('oms-order-rules-table');
    const rowOrder = async () => {
      const text = (await table.innerText()).replace(/\s+/g, ' ');
      return { a: text.indexOf(first), b: text.indexOf(second) };
    };
    let order = await rowOrder();
    expect(order.a).toBeGreaterThanOrEqual(0);
    expect(order.a).toBeLessThan(order.b);

    // 乙行上移后应排到甲之前
    const secondRow = table.locator('tr', { hasText: second });
    await secondRow.locator('[data-testid^="oms-order-rules-row-up-"]').click();
    await expect.poll(async () => {
      order = await rowOrder();
      return order.b < order.a;
    }).toBe(true);

    // 勾选乙批量禁用，再批量删除规则，甲保留
    await secondRow.locator('.el-checkbox').first().click();
    await expect(page.getByTestId('oms-order-rules-selected-count')).toContainText('1');
    await page.getByTestId('oms-order-rules-batch-disable').click();
    await expect(secondRow).toContainText('禁用');
    // 批量禁用后勾选已清，删除前重新勾选
    await secondRow.locator('.el-checkbox').first().click();
    await expect(page.getByTestId('oms-order-rules-selected-count')).toContainText('1');
    await page.getByTestId('oms-order-rules-batch-delete').click();
    const confirm = page.locator('.el-message-box:visible');
    if (await confirm.isVisible().catch(() => false)) {
      await confirm.locator('.el-button--primary').click();
    }
    await expect(table).not.toContainText(second);
    await expect(table).toContainText(first);

    // 延时到期应用入口可达（无到期单计数明示或无报错）
    await page.getByTestId('oms-order-rules-apply-due').click();
    await expect(page.getByTestId('oms-order-rules-load-error')).toHaveCount(0);

    // 清理甲，避免污染后续
    const firstRow = table.locator('tr', { hasText: first });
    await firstRow.locator('[data-testid^="oms-order-rules-row-delete-"]').click();
    const confirm2 = page.locator('.el-message-box:visible');
    if (await confirm2.isVisible().catch(() => false)) {
      await confirm2.locator('.el-button--primary').click();
    }
    await expect(table).not.toContainText(first);
  });
});
