import { expect, test } from '@playwright/test';
import { seedRechargeFlowFixture } from '../lib/api';
import { EMPLOYEE, SEED_CUSTOMER_CODE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { selectOptionByTestId } from '../lib/ui';

/**
 * E2E 覆盖补齐：OMP 资金流水页此前零 E2E 覆盖。
 * 造景经 REST 落一笔充值流水（只造数据），页面点击：导航到达 →
 * 流水回显 → 客户筛选点选 → 币种筛选点选 → 分页呈现。
 */

test.describe('E2E覆盖 · OMP 资金流水真实点击流', () => {
  test('流水回显与客户/币种筛选点击', async ({ page }) => {
    const flow = await seedRechargeFlowFixture(`E2E-FLOW-${Date.now()}`);
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/finance/balance-flows');
    const table = page.getByTestId('omp-balance-flows-table');
    await expect(table).toBeVisible();
    await expect(page.getByTestId('omp-balance-flows-error')).toHaveCount(0);
    await expect(page.getByTestId('omp-balance-flows-pagination')).toBeVisible();
    // 客户筛选点选种子客户后流水仍回显
    await selectOptionByTestId(page, 'omp-balance-flows-customer-select', SEED_CUSTOMER_CODE);
    await expect(table).toContainText(flow.serialNo);
    // 币种筛选点选 USD
    await selectOptionByTestId(page, 'omp-balance-flows-currency-select', 'USD');
    await expect(table).toContainText(flow.serialNo);
    await page.reload();
    await expect(table).toBeVisible();
    await expect(page.getByTestId('omp-balance-flows-error')).toHaveCount(0);
  });
});
