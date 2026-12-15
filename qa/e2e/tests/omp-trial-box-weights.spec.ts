import { expect, test } from '@playwright/test';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { fillByTestId } from '../lib/ui';

/**
 * 第 61 轮 · OMP 费用试算页逐箱重量输入腿（盘点 A12，
 * frontend/README §69）。试算页为 mock 方案面（MOCK_PRICING_PLANS，
 * 与 real 后端试算端点的逐箱口径由 Cucumber backlog-a7a12 卷
 * R61-03 双端核验）；本例只验页面呈现：默认锚点总计 6.5000、
 * 合法逐箱事实进试算不改锚点（当前方案无合格箱费项）、
 * 负值拦截明示不静默当 0 箱。定位一律 data-testid。
 */
test.describe('第 61 轮 · OMP 试算逐箱重量输入', () => {
  test('默认锚点、合法逐箱进试算、负值拦截明示', async ({ page }) => {
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/tools/trial');
    await expect(page.getByTestId('omp-trial-box-weights-input')).toBeVisible();
    await page.getByTestId('omp-trial-submit').click();
    await expect(page.getByText('试算总计 6.5000')).toBeVisible();

    await fillByTestId(page, 'omp-trial-box-weights-input', '10, 50, 80');
    await page.getByTestId('omp-trial-submit').click();
    await expect(page.getByText('试算总计 6.5000')).toBeVisible();

    await fillByTestId(page, 'omp-trial-box-weights-input', '10, -1');
    await page.getByTestId('omp-trial-submit').click();
    await expect(page.getByText(/逐箱重量须为非负数字/)).toBeVisible();
  });
});
