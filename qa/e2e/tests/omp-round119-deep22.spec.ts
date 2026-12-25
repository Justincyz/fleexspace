import { expect, test, type Page } from '@playwright/test';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { fillByTestId } from '../lib/ui';

/**
 * 第 119 轮 · 深挖二十二轮前端页面腿（frontend §116）：
 * ① 员工候选名单目录失败落独立错误区（S1 阻断处）。
 * ② 脏守卫新五组之二：定价费用项编辑、集成连接登记弹窗
 *    改表单后路由离开弹确认框，取消留页值保留、确认放行。
 */

async function leaveViaMenu(page: Page): Promise<void> {
  const clicked = await page.evaluate(() => {
    const items = Array.from(document.querySelectorAll('.el-menu-item'));
    const target = items.find((el) => {
      const r = el.getBoundingClientRect();
      return (
        r.width > 0 &&
        r.height > 0 &&
        !el.classList.contains('is-active') &&
        !(el.textContent ?? '').includes('套餐锁定')
      );
    }) as HTMLElement | undefined;
    if (!target) return false;
    target.click();
    return true;
  });
  expect(clicked).toBe(true);
}

async function assertDirtyGuard(
  page: Page,
  dialogTestId: string,
  inputTestId: string,
  dirtyTestId: string,
  value: string,
): Promise<void> {
  await expect(page.getByTestId(dialogTestId)).toBeVisible();
  await fillByTestId(page, inputTestId, value);
  await leaveViaMenu(page);
  const dirty = page.getByTestId(dirtyTestId);
  await expect(dirty).toBeVisible();
  await page.getByTestId(`${dirtyTestId}-cancel`).evaluate((el) => (el as HTMLElement).click());
  await expect(dirty).toBeHidden();
  await expect(page.getByTestId(dialogTestId)).toBeVisible();
  await expect(page.getByTestId(inputTestId)).toHaveValue(value);
  await leaveViaMenu(page);
  await expect(dirty).toBeVisible();
  await page.getByTestId(`${dirtyTestId}-confirm`).evaluate((el) => (el as HTMLElement).click());
  await expect(page.getByTestId(dialogTestId)).toHaveCount(0);
}

test.describe('第 119 轮 · OMP 目录失败与脏守卫', () => {
  test('员工候选名单目录失败落独立错误区', async ({ page }) => {
    await page.route('**/api/omp/employees/candidates**', (route) =>
      route.fulfill({
        status: 500,
        contentType: 'application/json',
        body: JSON.stringify({ code: 'INTERNAL', message: 'R119 候选注入失败' }),
      }),
    );
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/accounts/employees');
    const err = page.getByTestId('omp-employees-candidates-error');
    await expect(err).toBeVisible();
    await expect(err).toContainText('R119 候选注入失败');
  });

  test('定价费用项编辑脏离开确认', async ({ page }) => {
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/pricing/fees');
    await page.getByTestId('omp-pricing-fee-create').click();
    await assertDirtyGuard(
      page,
      'omp-pricing-fee-dialog',
      'omp-pricing-fee-name-input',
      'omp-pricing-fee-dirty-leave-dialog',
      `R119费用项${Date.now().toString(36)}`,
    );
  });

  test('集成连接登记弹窗脏离开确认', async ({ page }) => {
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/tools/push-records');
    await page.getByTestId('omp-integration-connection-create').click();
    await assertDirtyGuard(
      page,
      'omp-integration-create-dialog',
      'omp-integration-create-source-input',
      'omp-integration-create-dirty-leave-dialog',
      `R119来源${Date.now().toString(36)}`,
    );
  });
});
