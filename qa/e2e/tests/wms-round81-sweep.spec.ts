import { expect, test } from '@playwright/test';
import { employeeFixture } from '../lib/api';
import { loginAsEmployee } from '../lib/login';

/**
 * 第 81 轮 · WMS 首页无权限呈现（frontend §87）：无
 * WMS 首页节点员工登录后首页数据面 403 明示「无首页
 * 看板权限」，不以供数错误呈现。OMP 侧同腿在
 * omp-round81-sweep.spec.ts。
 */
test.describe('第 81 轮 · WMS 清扫腿页面', () => {
  test('WMS 首页无权限呈现：403 明示无首页看板权限', async ({ page }) => {
    // 持 WMS 入库节点可登录、但无 WMS-13 首页节点
    const noHome = await employeeFixture('r81nohomew', ['OMP-11.7'], ['WMS-1']);
    await loginAsEmployee(page, 'wms', noHome.account, noHome.password);
    await page.goto('/#/home');
    const forbidden = page.getByTestId('wms-home-forbidden');
    await expect(forbidden).toBeVisible();
    await expect(forbidden).toContainText('无首页看板权限');
  });
});
