import { test } from '@playwright/test';
import { EMPLOYEE, SEED_CUSTOMER_CODE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { OmpCustomersPage } from '../lib/pages';

/**
 * OMP 冒烟（B10 基建验证）：员工真实登录 → 客户列表渲染 +
 * 种子主客户行真实数据回显。正式 UI 用例转化在 B10 转化包。
 */
test.describe('OMP 冒烟', () => {
  test('员工登录 → 客户列表渲染种子主客户行', async ({ page }) => {
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    const customers = new OmpCustomersPage(page);
    await customers.goto();
    await customers.expectCustomerRow(SEED_CUSTOMER_CODE);
  });
});
