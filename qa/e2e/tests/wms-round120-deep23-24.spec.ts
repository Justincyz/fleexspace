import { expect, test } from '@playwright/test';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { fillByTestId, openSelectOptions, selectOptionByTestId } from '../lib/ui';

/**
 * 第 120 轮 · 深挖二十四轮前端页面腿（frontend §117）WMS 面：
 * 盘点实盘录入脏时重新查询弹切换确认，取消保留录入；随后取消
 * 盘点同样先确认丢弃录入，确认后取消解冻（收尾不留冻结）。
 */

test.describe('第 120 轮 · WMS 盘点切单确认', () => {
  test('实盘脏查询确认取消保留取消盘点确认解冻', async ({ page }) => {
    await loginAsEmployee(page, 'wms', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/internal/stock');
    await page.getByRole('tab', { name: '盘点单' }).click();
    await expect(page.getByTestId('wms-stocktake-start-customer-select')).toBeVisible();
    const customerOptions = await openSelectOptions(
      page,
      'wms-stocktake-start-customer-select',
    );
    await customerOptions.first().click();
    // 种子产品有正品库存行（首项可能是无库存夹具产品，盘点范围无库存被拒）
    await selectOptionByTestId(page, 'wms-stocktake-start-product-select', 'DEV-SKU-001');
    await page.getByTestId('wms-stocktake-start-submit').click();
    await expect(page.getByTestId('wms-stocktake-start-result')).toContainText('已发起');
    await expect(page.getByTestId('wms-stocktake-detail')).toBeVisible();

    const counted = page.locator('[data-testid^="wms-stocktake-counted-input-"]').first();
    await expect(counted).toBeVisible();
    const countedTestId = await counted.getAttribute('data-testid');
    expect(countedTestId).toBeTruthy();
    await fillByTestId(page, countedTestId!, '7');

    // 实盘脏重新查询：弹切换确认，取消保留录入
    await page.getByTestId('wms-stocktake-query').click();
    const switchDialog = page.getByTestId('wms-stocktake-switch-dirty-dialog');
    await expect(switchDialog).toBeVisible();
    await page
      .getByTestId('wms-stocktake-switch-dirty-dialog-cancel')
      .evaluate((el) => (el as HTMLElement).click());
    await expect(switchDialog).toBeHidden();
    await expect(page.getByTestId(countedTestId!).locator('input')).toHaveValue('7');

    // 取消盘点：实盘脏先确认，确认后取消解冻收尾
    await page.getByTestId('wms-stocktake-cancel').click();
    const cancelDialog = page.getByTestId('wms-stocktake-cancel-dirty-dialog');
    await expect(cancelDialog).toBeVisible();
    await page
      .getByTestId('wms-stocktake-cancel-dirty-dialog-confirm')
      .evaluate((el) => (el as HTMLElement).click());
    await expect(cancelDialog).toBeHidden();
    await expect(page.getByTestId('wms-stocktake-action-result')).toContainText('已取消');
  });
});
