import { expect, test } from '@playwright/test';
import { EMPLOYEE, SEED_CUSTOMER_CODE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';

/**
 * B10 第三批 · G7 TC-WP10 页面集（2026-12-12 转化，第一批）。
 *
 * TC-WP10-017：OMP 深链接直达任意内页不得白屏，刷新/直达均可
 * 恢复渲染。本例以客户列表（真实数据回显种子客户行）与费用项页
 * 两条内页深链为样本：登录后直达 hash 内页、整页刷新后仍渲染
 * 同页真实表格（会话恢复 + 路由恢复双腿）。
 */

test.describe('B10 G7 · TC-WP10-017 OMP 深链接直达与刷新恢复', () => {
  test.beforeEach(async ({ page }) => {
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
  });

  test('TC-WP10-017 深链接直达客户列表且刷新恢复渲染', async ({ page }) => {
    await page.goto('/#/customer/list');
    await expect(page.getByTestId('omp-customer-table')).toBeVisible();
    await expect(page.getByTestId('omp-customer-table')).toContainText(SEED_CUSTOMER_CODE);
    await page.reload();
    await expect(page).toHaveURL(/#\/customer\/list/);
    await expect(page.getByTestId('omp-customer-table')).toBeVisible();
    await expect(page.getByTestId('omp-customer-table')).toContainText(SEED_CUSTOMER_CODE);
  });

  test('TC-WP10-017 深链接直达费用项页且刷新恢复渲染', async ({ page }) => {
    await page.goto('/#/pricing/fees');
    await expect(page.getByTestId('omp-pricing-fees-table')).toBeVisible();
    await page.reload();
    await expect(page).toHaveURL(/#\/pricing\/fees/);
    await expect(page.getByTestId('omp-pricing-fees-table')).toBeVisible();
    await expect(page.getByTestId('omp-pricing-fee-create')).toBeVisible();
  });
});
