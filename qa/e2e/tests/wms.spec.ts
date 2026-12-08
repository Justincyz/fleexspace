import { test } from '@playwright/test';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { WmsDispositionStatesPage, WmsExceptionsPage } from '../lib/pages';

/**
 * WMS 冒烟（B10 基建验证）：员工真实登录 → 异常件队列页渲染 +
 * 处置状态配置页 P0007 内置三态（BRAND_NEW / REPAIR_RETURN / DISPOSE）
 * 真实数据回显（后端懒种子经真实 API 落页）。
 */
test.describe('WMS 冒烟', () => {
  test('员工登录 → 异常件队列渲染 + 处置状态内置三态回显', async ({ page }) => {
    await loginAsEmployee(page, 'wms', EMPLOYEE.account, EMPLOYEE.password);
    await new WmsExceptionsPage(page).goto();
    const states = new WmsDispositionStatesPage(page);
    await states.goto();
    await states.expectBuiltinStates();
  });
});
