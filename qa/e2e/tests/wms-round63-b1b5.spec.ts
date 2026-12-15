import { expect, test } from '@playwright/test';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';

/**
 * 第 63 轮 · WMS 页面腿（D0017 B1/B3/B5，frontend/README
 * §73/§74）：换单工作台菜单锁藏不展示 + 直达明示未开放、
 * 新品申报尺寸/重量单位标注、首页看板渲染与自定义目录
 * 不含在途字段（端过滤）。
 */
test.describe('第 63 轮 · WMS B1/B3/B5 页面腿', () => {
  test.beforeEach(async ({ page }) => {
    await loginAsEmployee(page, 'wms', EMPLOYEE.account, EMPLOYEE.password);
  });

  test('B1 换单工作台锁藏不展示、直达明示未开放', async ({ page }) => {
    await page.goto('/#/home');
    await expect(page.getByText('换单工作台', { exact: true })).toHaveCount(0);
    await page.goto('/#/outbound/label-swap');
    const note = page.getByTestId('wms-placeholder-not-open');
    await expect(note).toBeVisible();
    await expect(note).toContainText('该功能尚未开放（菜单已锁藏，权限节点保留）');
  });

  test('B3 单位标注与 B5 看板端过滤', async ({ page }) => {
    await page.goto('/#/home');
    await expect(page.getByTestId('wms-dashboard-board')).toBeVisible();
    await expect(page.getByTestId('wms-dashboard-error')).toHaveCount(0);
    await page.getByTestId('wms-dashboard-customize-open').click();
    await expect(page.getByTestId('wms-dashboard-customize-dialog')).toBeVisible();
    await expect(page.getByTestId('wms-dashboard-draft-stock_total_qty')).toBeVisible();
    await expect(page.getByTestId('wms-dashboard-draft-in_transit_qty')).toHaveCount(0);
    await page.getByTestId('wms-dashboard-customize-cancel').click();
    await page.goto('/#/inbound/new-product');
    await expect(page.locator('body')).toContainText('申报尺寸/重量（cm/kg）');
  });
});
