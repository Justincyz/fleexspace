import { expect, test, type Page } from '@playwright/test';
import { OMS_CUSTOMER } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';

/**
 * 第 105 轮 · 契约缺口三面页面腿（backend §135 / frontend §104）：
 * OMS 产品库存逐产品全量行 real 呈现——全量行表（可用/锁定/
 * 总库存/在途/次品/主库位）有数据行、real-note 明示、汇总与
 * 可下单表同页、无错误区。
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

test.describe('第 105 轮 · 契约缺口 OMS 逐产品库存行', () => {
  test('产品库存全量行表 real 呈现有数据行无错误', async ({ page }) => {
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await dismissOmsPopups(page);

    await page.goto('/#/inventory/products');
    await expect(page.getByTestId('oms-product-stock-real-note')).toContainText(
      '逐产品全量库存行（锁定/在途/次品/主库位）',
    );
    await expect(page.getByTestId('oms-product-stock-summary')).toBeVisible();
    const table = page.getByTestId('oms-product-stock-table');
    await expect(table).toBeVisible();
    for (const header of ['SKU', '可用', '锁定', '总库存', '在途', '次品', '主库位']) {
      await expect(table).toContainText(header);
    }
    // 全量行有真实数据行（种子产品在册），非空表冒充
    await expect
      .poll(async () => table.locator('.el-table__body tbody tr').count())
      .toBeGreaterThan(0);
    await expect(page.getByTestId('oms-product-stock-warehouse-select')).toBeVisible();
    await expect(page.getByTestId('oms-product-stock-selectable-table')).toBeVisible();
    await expect(page.getByTestId('oms-product-stock-error')).toHaveCount(0);
  });
});
