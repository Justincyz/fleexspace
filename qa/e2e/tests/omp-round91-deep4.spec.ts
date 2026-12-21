import { expect, test } from '@playwright/test';
import { seedRechargeFlowFixture } from '../lib/api';
import { EMPLOYEE, SEED_CUSTOMER_CODE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';

/**
 * 第 91 轮 · OMP 流水呈现页页面腿（frontend/README §95，
 * backend §120 分页端点）：经应收账单页入口进入资金流水页，
 * 选种子客户后分页 total 与真实夹具流水回显、无加载错误区。
 * 客户/币种/分页 REST 语义归 Cucumber wp10-round86 卷。
 */

test.describe('第 91 轮 · OMP 资金流水页', () => {
  test('账单页入口进入流水页，种子客户流水与分页呈现', async ({ page }) => {
    const serialNo = `R91-FLOW-${Date.now().toString(36).toUpperCase()}`;
    const fixture = await seedRechargeFlowFixture(serialNo);
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/finance/bills');
    await expect(page.getByTestId('omp-bill-balance-flows-entry')).toBeVisible();
    await page.getByTestId('omp-bill-balance-flows-entry').click();
    await expect(page.getByTestId('omp-balance-flows-table')).toBeVisible();

    // 选种子客户（默认首客户未必为种子客户）
    await page.getByTestId('omp-balance-flows-customer-select').click();
    await page
      .locator('.el-select-dropdown__item:visible', { hasText: SEED_CUSTOMER_CODE })
      .first()
      .click();

    const pagination = page.getByTestId('omp-balance-flows-pagination');
    await expect(pagination).toBeVisible();
    await expect(pagination).toContainText(/共\s*[1-9]\d*\s*条/);
    await expect(pagination.locator('.el-select')).toBeVisible();
    // 真实夹具流水回显（关联单号或备注含流水号/单号其一）
    const table = page.getByTestId('omp-balance-flows-table');
    await expect(table).toContainText(fixture.docNo ?? serialNo);
    await expect(page.getByTestId('omp-balance-flows-error')).toHaveCount(0);
  });
});
