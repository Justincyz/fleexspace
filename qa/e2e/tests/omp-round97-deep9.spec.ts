import { expect, test, type Page } from '@playwright/test';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';

/**
 * 第 97 轮 · 深挖九轮黑盒（frontend/README §100）：
 * OMP 客户/仓库编辑弹窗脏离开确认/取消留页/未改不提示；
 * 仓库页 real 回读/新建落表/行启停/启停失败回滚明示。
 * 员工编辑弹窗守卫仅 mock 分支，real 新建弹窗未接守卫——
 * D-97-01 隔离腿断言正确行为；Frontend §101 修复后 QA 第 98 轮去 fixme 复跑。
 */

async function leaveViaMenu(page: Page, targetText: string): Promise<void> {
  const clicked = await page.evaluate((text) => {
    const items = Array.from(document.querySelectorAll('.el-menu-item'));
    const target = items.find(
      (el) => (el.textContent ?? '').trim() === text,
    ) as HTMLElement | undefined;
    if (!target) return false;
    const sub = target.closest('.el-sub-menu');
    const title = sub?.querySelector('.el-sub-menu__title') as HTMLElement | undefined;
    const r = target.getBoundingClientRect();
    if ((r.width === 0 || r.height === 0) && title) title.click();
    target.click();
    return true;
  }, targetText);
  expect(clicked).toBe(true);
}

interface DirtyLeg {
  pageHash: string;
  tableTestId: string;
  openTestId: string;
  dialogTestId: string;
  inputTestId: string;
  dirtyTestId: string;
  leaveTexts: [string, string, string];
}

async function runDirtyLeg(page: Page, leg: DirtyLeg, dirtyValue: string): Promise<void> {
  await page.goto(`/#${leg.pageHash}`);
  await expect(page.getByTestId(leg.tableTestId)).toBeVisible();
  await page.getByTestId(leg.openTestId).click();
  await expect(page.getByTestId(leg.dialogTestId)).toBeVisible();
  await page.getByTestId(leg.inputTestId).fill(dirtyValue);

  await leaveViaMenu(page, leg.leaveTexts[0]);
  const dirtyDialog = page.getByTestId(leg.dirtyTestId);
  await expect(dirtyDialog).toBeVisible();
  await page.getByTestId(`${leg.dirtyTestId}-cancel`).evaluate((el) => (el as HTMLElement).click());
  await expect(dirtyDialog).toBeHidden();
  await expect(page.getByTestId(leg.tableTestId)).toBeVisible();
  await expect(page.getByTestId(leg.dialogTestId)).toBeVisible();
  await expect(page.getByTestId(leg.inputTestId)).toHaveValue(dirtyValue);

  await leaveViaMenu(page, leg.leaveTexts[1]);
  await expect(dirtyDialog).toBeVisible();
  await page.getByTestId(`${leg.dirtyTestId}-confirm`).evaluate((el) => (el as HTMLElement).click());
  await expect(page.getByTestId(leg.tableTestId)).toBeHidden();
  await expect(page.getByTestId(leg.dirtyTestId)).toHaveCount(0);

  await page.goto(`/#${leg.pageHash}`);
  await expect(page.getByTestId(leg.tableTestId)).toBeVisible();
  await page.getByTestId(leg.openTestId).click();
  await expect(page.getByTestId(leg.dialogTestId)).toBeVisible();
  await leaveViaMenu(page, leg.leaveTexts[2]);
  await expect(page.getByTestId(leg.tableTestId)).toBeHidden();
  await expect(page.getByTestId(leg.dirtyTestId)).toHaveCount(0);
}

test.describe('第 97 轮 · 深挖九轮 OMP', () => {
  test('OMP 客户编辑弹窗脏离开确认/取消留页/未改不提示', async ({ page }) => {
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await runDirtyLeg(
      page,
      {
        pageHash: '/customer/list',
        tableTestId: 'omp-customer-table',
        openTestId: 'omp-customer-create',
        dialogTestId: 'omp-customer-dialog',
        inputTestId: 'omp-customer-company-input',
        dirtyTestId: 'omp-customer-dirty-leave-dialog',
        leaveTexts: ['首页', '首页', '首页'],
      },
      `R97脏客户-${Date.now().toString(36)}`,
    );
  });

  test('OMP 仓库编辑弹窗脏离开 + real 新建落表/启停/失败回滚', async ({ page }) => {
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await runDirtyLeg(
      page,
      {
        pageHash: '/warehouse/list',
        tableTestId: 'omp-warehouse-table',
        openTestId: 'omp-warehouse-create',
        dialogTestId: 'omp-warehouse-dialog',
        inputTestId: 'omp-warehouse-name-input',
        dirtyTestId: 'omp-warehouse-dirty-leave-dialog',
        leaveTexts: ['首页', '首页', '首页'],
      },
      `R97脏仓-${Date.now().toString(36)}`,
    );

    // real 回读：回仓库页无错误区，新建唯一仓落表
    const code = `R97WH${Date.now().toString(36).toUpperCase()}`;
    await page.goto('/#/warehouse/list');
    await expect(page.getByTestId('omp-warehouse-table')).toBeVisible();
    await expect(page.getByTestId('omp-warehouse-error')).toHaveCount(0);
    await page.getByTestId('omp-warehouse-create').click();
    await expect(page.getByTestId('omp-warehouse-dialog')).toBeVisible();
    await page.getByTestId('omp-warehouse-code-input').fill(code);
    await page.getByTestId('omp-warehouse-name-input').fill(`R97仓-${code}`);
    await page.getByTestId('omp-warehouse-dialog-confirm').click();
    await expect(page.getByTestId('omp-warehouse-dialog')).toBeHidden();
    const toggle = page.getByTestId(`omp-warehouse-row-enabled-${code}`);
    await expect(toggle).toBeVisible();
    await expect(toggle).toHaveClass(/is-checked/);

    // 启停失败回滚：拦截 PUT 回 500，开关回滚保持启用且错误明示
    await page.route('**/api/omp/warehouses/*', async (route) => {
      if (route.request().method() === 'PUT') {
        await route.fulfill({
          status: 500,
          contentType: 'application/json',
          body: JSON.stringify({ code: 'INTERNAL', message: 'R97注入失败', data: null }),
        });
      } else {
        await route.continue();
      }
    });
    await toggle.click();
    await expect(page.locator('.el-message--error')).toContainText('R97注入失败');
    await expect(toggle).toHaveClass(/is-checked/);
    await page.unroute('**/api/omp/warehouses/*');

    // 真启停：停用落服务端开关熄灭，再启用恢复
    await toggle.click();
    await expect(toggle).not.toHaveClass(/is-checked/);
    await toggle.click();
    await expect(toggle).toHaveClass(/is-checked/);
  });

  // D-97-01：员工守卫仅 mock 分支弹窗，real 新建弹窗未接脏守卫，
  // 脏离开不弹确认框直接离页。断言正确行为，Frontend §101 修复后第 98 轮去 fixme 复跑。
  test('OMP 员工 real 新建弹窗脏离开应弹确认框（D-97-01）', async ({ page }) => {
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/accounts/employees');
    await expect(page.getByTestId('omp-employees-real-table')).toBeVisible();
    await page.getByTestId('omp-employees-real-create').click();
    await expect(page.getByTestId('omp-employees-real-create-dialog')).toBeVisible();
    await page
      .getByTestId('omp-employees-real-create-name-input')
      .fill(`R97脏员工-${Date.now().toString(36)}`);
    await leaveViaMenu(page, '首页');
    await expect(page.getByTestId('omp-employees-dirty-leave-dialog')).toBeVisible();
  });
});
