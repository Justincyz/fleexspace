import { expect, test } from '@playwright/test';
import { createIsolatedWarehouseLocationsFixture, wmsHomeSummary } from '../lib/api';
import { EMPLOYEE, SEED_WAREHOUSE_CODE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { closeSelectDropdown, openSelectOptions, selectOptionByTestId } from '../lib/ui';

/**
 * QA 第 65 轮 · 盘点 A26/A29 页面腿。
 * A26：异常件登记选择器停用库位排除（隔离仓夹具：启用/停用
 * 两库位，停用态 DbTool 直写——库位停用无 REST 面，见
 * lib/api.ts 夹具注记）；切仓后登记选择器只列启用库位。
 * A29：WMS 首页供数失败错误区（route fulfill 500 注入，错误
 * 原文落 wms-home-summary-error）+ 切仓重拉（当前仓库卡随
 * 壳层切仓更新为隔离仓、切回种子仓恢复）。
 */

test.describe('第 65 轮 A26/A29 残腿页面转化', () => {
  test.beforeEach(async ({ page }) => {
    await loginAsEmployee(page, 'wms', EMPLOYEE.account, EMPLOYEE.password);
  });

  test('A26 异常件登记选择器排除停用库位（隔离仓）', async ({ page }) => {
    const fixture = await createIsolatedWarehouseLocationsFixture();
    // 会话仓列表登录时装配：夹具建仓后 reload 重装配再切仓。
    await page.reload();
    await page.goto('/#/outbound/exceptions');
    await expect(page.getByTestId('wms-exceptions-table')).toBeVisible();
    await selectOptionByTestId(page, 'wms-shell-warehouse-select', fixture.warehouseCode);
    await page.getByTestId('wms-exceptions-register').click();
    await expect(page.getByTestId('wms-exceptions-register-dialog')).toBeVisible();
    const options = await openSelectOptions(page, 'wms-exceptions-register-location-select');
    const texts = await options.allTextContents();
    expect(
      texts.some((t) => t.includes(fixture.enabledLocationCode)),
      `启用库位应在列：${texts.join(' | ')}`,
    ).toBe(true);
    expect(
      texts.some((t) => t.includes(fixture.disabledLocationCode)),
      `停用库位不得在列：${texts.join(' | ')}`,
    ).toBe(false);
    await closeSelectDropdown(page);
  });

  test('A29 WMS 首页供数失败错误区与切仓重拉', async ({ page }) => {
    const fixture = await createIsolatedWarehouseLocationsFixture();
    // 供数失败注入：汇总面 500，错误原文落错误区、不冒充数值。
    await page.route('**/api/wms/home/summary**', (route) =>
      route.fulfill({
        status: 500,
        contentType: 'application/json',
        body: JSON.stringify({ code: '500', message: 'R65注入供数失败', data: null }),
      }),
    );
    await page.goto('/#/home');
    // 登录落地可能已在首页且汇总已拉取：reload 使注入路由生效重拉。
    await page.reload();
    await expect(page.getByTestId('wms-home-summary-error')).toContainText('R65注入供数失败');
    await page.unroute('**/api/wms/home/summary**');

    // 切仓重拉：当前仓库卡更新为隔离仓，再切回种子仓恢复。
    // reload 同时重装配会话仓列表（含夹具隔离仓）。
    await page.reload();
    const card = page.getByTestId('wms-home-warehouse-card');
    await expect(card).toContainText(SEED_WAREHOUSE_CODE);
    await selectOptionByTestId(page, 'wms-shell-warehouse-select', fixture.warehouseCode);
    await expect(card).toContainText(fixture.warehouseCode);
    const summary = await wmsHomeSummary();
    expect(summary.scope).toBe('WAREHOUSE');
    await selectOptionByTestId(page, 'wms-shell-warehouse-select', SEED_WAREHOUSE_CODE);
    await expect(card).toContainText(SEED_WAREHOUSE_CODE);
  });
});
