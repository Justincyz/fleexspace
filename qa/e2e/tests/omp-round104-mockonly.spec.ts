import { expect, test } from '@playwright/test';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { selectFirstOptionByTestId } from '../lib/ui';

/**
 * 第 104 轮 · mock-only 页黑盒（frontend/README §103）：
 * OMP 四页 real 回读/处置——成本对账客户回读、角色新建落表、
 * 费用试算提交出结果、运费设置附加费回读+无面登记明示。
 */

test.describe('第 104 轮 · mock-only OMP 四页 real', () => {
  test('成本对账/角色/试算/运费设置 real 回读与处置', async ({ page }) => {
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);

    // 成本对账：客户目录回读、选客户后费用单表呈现无错误
    await page.goto('/#/finance/cost');
    await expect(page.getByTestId('omp-cost-reconcile-table')).toBeVisible();
    // D-152-01：客户下拉统一 helper（文本精确+键盘优先+生效判定）
    await selectFirstOptionByTestId(page, 'omp-cost-reconcile-customer-select');
    await expect(page.getByTestId('omp-cost-reconcile-error')).toHaveCount(0);
    await expect(page.getByTestId('omp-cost-reconcile-table')).toBeVisible();

    // 角色管理：real 列表回读 + 新建唯一角色落表
    await page.goto('/#/accounts/roles');
    await expect(page.getByTestId('omp-roles-table')).toBeVisible();
    await expect(page.getByTestId('omp-roles-error')).toHaveCount(0);
    const roleName = `R104角色${Date.now().toString(36)}`;
    await page.getByTestId('omp-roles-create-name').fill(roleName);
    await page.getByTestId('omp-roles-create').click();
    await expect(page.getByTestId('omp-roles-table')).toContainText(roleName);

    // 费用试算：real 选择面呈现、提交后结果或明示错误（不假成功）
    await page.goto('/#/tools/trial');
    await expect(page.getByTestId('omp-trial-submit')).toBeVisible();
    await page.getByTestId('omp-trial-submit').click();
    await expect(
      page.getByTestId('omp-trial-real-result').or(page.getByTestId('omp-trial-error')),
    ).toBeVisible();

    // 运费设置：附加费页签回读、无列表面登记明示、无错误区
    await page.goto('/#/freight/surcharges');
    await expect(page.getByTestId('omp-freight-setup-tabs')).toBeVisible();
    await expect(page.getByTestId('omp-freight-setup-error')).toHaveCount(0);
  });
});
