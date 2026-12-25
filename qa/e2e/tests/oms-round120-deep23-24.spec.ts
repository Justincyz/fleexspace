import { expect, test } from '@playwright/test';
import { createWarehouseFixture, type WarehouseFixture } from '../lib/api';
import { OMS_CUSTOMER, SEED_WAREHOUSE_CODE } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';
import { fillByTestId, openSelectOptions, selectOptionByTestId } from '../lib/ui';
import type { Page } from '@playwright/test';

/** el-select 已选标签落在 span 而非 input，读 testid 元素文本。 */
async function selectLabel(page: Page, testId: string): Promise<string> {
  return ((await page.getByTestId(testId).textContent()) ?? '').trim();
}

/**
 * 第 120 轮 · 深挖二十四轮前端页面腿（frontend §117）OMS 面：
 * 转运建单切仓确认——已选产品时切换仓库弹确认，取消回滚旧仓
 * 且产品保留；再切换确认清产品、逐箱重量保留。
 */

let otherWarehouse: WarehouseFixture;

test.describe('第 120 轮 · OMS 转运切仓确认', () => {
  test.beforeAll(async () => {
    otherWarehouse = await createWarehouseFixture('R120ON', true);
  });

  test('切仓取消回滚确认清产品留重量', async ({ page }) => {
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await page.goto('/#/transshipment');
    await expect(page.getByTestId('oms-transshipment-table')).toBeVisible();
    await page.getByTestId('oms-transshipment-create').click();
    await expect(page.getByTestId('oms-transshipment-create-dialog')).toBeVisible();
    await expect
      .poll(() => selectLabel(page, 'oms-transshipment-create-warehouse-select'))
      .toContain(SEED_WAREHOUSE_CODE);

    const productOptions = await openSelectOptions(
      page,
      'oms-transshipment-create-line-product-0',
    );
    await productOptions.first().click();
    await fillByTestId(page, 'oms-transshipment-create-line-weights-0', '1.5');
    const productBefore = await selectLabel(
      page,
      'oms-transshipment-create-line-product-0',
    );
    expect(productBefore.length).toBeGreaterThan(0);

    // 切仓取消：回滚旧仓、产品保留
    await selectOptionByTestId(
      page,
      'oms-transshipment-create-warehouse-select',
      otherWarehouse.code,
    );
    const switchDialog = page.getByTestId(
      'oms-transshipment-create-warehouse-switch-dialog',
    );
    await expect(switchDialog).toBeVisible();
    await page
      .getByTestId('oms-transshipment-create-warehouse-switch-dialog-cancel')
      .evaluate((el) => (el as HTMLElement).click());
    await expect(switchDialog).toBeHidden();
    await expect
      .poll(() => selectLabel(page, 'oms-transshipment-create-warehouse-select'))
      .toContain(SEED_WAREHOUSE_CODE);
    await expect
      .poll(() => selectLabel(page, 'oms-transshipment-create-line-product-0'))
      .toBe(productBefore);

    // 切仓确认：清产品、重量保留
    await selectOptionByTestId(
      page,
      'oms-transshipment-create-warehouse-select',
      otherWarehouse.code,
    );
    await expect(switchDialog).toBeVisible();
    await page
      .getByTestId('oms-transshipment-create-warehouse-switch-dialog-confirm')
      .evaluate((el) => (el as HTMLElement).click());
    await expect(switchDialog).toBeHidden();
    await expect
      .poll(() => selectLabel(page, 'oms-transshipment-create-warehouse-select'))
      .toContain(otherWarehouse.code);
    await expect
      .poll(() => selectLabel(page, 'oms-transshipment-create-line-product-0'))
      .not.toContain(productBefore);
    await expect(page.getByTestId('oms-transshipment-create-line-weights-0')).toHaveValue(
      '1.5',
    );
  });
});
