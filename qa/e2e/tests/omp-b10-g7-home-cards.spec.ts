import { expect, test } from '@playwright/test';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';

/**
 * B10 收尾 · G7 首页统计卡页面腿（QA 第 53 轮，2026-12-13）。
 *
 * TC-WP10-004/006/007 的 OMP 现行可达腿：四张统计卡可按 testid
 * 定位且范围标签明确（客户/仓库层级/待审核产品/员工账号）；
 * 首页不呈现与 OMS 同名的「可用 SKU」「在库总数」指标，避免
 * 同名不同义混用。OMP「有可用库存 SKU 数」、不含在途的在库
 * 总数、自定义区间单量、费用卡及人效/出库效率口径面现行首页
 * 均未呈现，登记未转，不以现有主数据卡冒充。
 */

test.describe('B10 G7 首页卡 · TC-WP10-004/006/007 OMP 范围腿', () => {
  test('TC-WP10-004/006/007 OMP 四卡范围明确且无 OMS 同名库存指标', async ({ page }) => {
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/home');

    const customer = page.getByTestId('omp-home-customer-card');
    const warehouse = page.getByTestId('omp-home-warehouse-card');
    const pendingReview = page.getByTestId('omp-home-pending-review-card');
    const employee = page.getByTestId('omp-home-employee-card');

    await expect(customer).toBeVisible();
    await expect(customer).toContainText('客户总数');
    await expect(customer).toContainText('可用');
    await expect(customer).toContainText('待激活');
    await expect(customer).toContainText('停用');

    await expect(warehouse).toBeVisible();
    await expect(warehouse).toContainText('仓库 / 库区 / 库位');
    await expect(warehouse).toContainText('启用仓库');
    await expect(warehouse).toContainText('库区');
    await expect(warehouse).toContainText('库位');

    await expect(pendingReview).toBeVisible();
    await expect(pendingReview).toContainText('待审核产品');
    await expect(pendingReview).toContainText('免审客户产品直接生效，不入此数');

    await expect(employee).toBeVisible();
    await expect(employee).toContainText('员工账号');
    await expect(employee).toContainText('OMP/WMS 共用账号体系');

    for (const card of [customer, warehouse, pendingReview, employee]) {
      await expect(card).not.toContainText('可用 SKU');
      await expect(card).not.toContainText('在库总数');
    }
  });
});
