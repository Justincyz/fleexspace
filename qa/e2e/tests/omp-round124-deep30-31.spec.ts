import { expect, test } from '@playwright/test';
import { BACKEND_BASE, EMPLOYEE, SEED_TENANT_ID } from '../lib/env';
import { employeeToken } from '../lib/api';
import { loginAsEmployee } from '../lib/login';
import {
  fillByTestId,
  selectDifferentOptionByTestId,
  selectOptionByTestId,
} from '../lib/ui';

/**
 * 第 124 轮 · 深挖三十轮前端页面腿（frontend §121）OMP 面：
 * ① 定价假成功锁藏：总报价方案/物流费两页签 real 明示演示
 *    数据、新建入口禁用（此前 real 假成功写不落库）。
 * ② 员工停用预览脏关闭：改选转交目标后取消弹脏关闭确认，
 *    取消留弹窗、确认才关（此前误称只读无守卫）。
 * ③ 账单切客户不出错账：旧客户账单响应迟到不回写新客户面
 *    （route 注入迟到 STALE 单，断言只见 FRESH 单）。
 */

async function empFetch(
  method: string,
  path: string,
  body?: unknown,
): Promise<{ status: number; body: { code: string; message?: string; data: any } }> {
  const token = await employeeToken();
  const resp = await fetch(`${BACKEND_BASE}${path}`, {
    method,
    headers: {
      'X-Tenant-Id': String(SEED_TENANT_ID),
      'Content-Type': 'application/json',
      Authorization: `Bearer ${token}`,
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  return { status: resp.status, body: await resp.json().catch(() => ({ code: '', data: null })) };
}

test.describe('第 124 轮 · 深挖三十轮前端 OMP', () => {
  test('定价总方案与物流费real接通明示（§126适配）', async ({ page }) => {
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/pricing/plans');
    const plansNote = page.getByTestId('omp-pricing-plans-real-note');
    await expect(plansNote).toBeVisible();
    await expect(plansNote).toContainText('已接通服务端');
    await expect(page.getByTestId('omp-pricing-plan-create')).toBeEnabled();

    await page.goto('/#/pricing/freight');
    const freightNote = page.getByTestId('omp-pricing-freight-real-note');
    await expect(freightNote).toBeVisible();
    await expect(freightNote).toContainText('已接通服务端');
  });

  test('停用预览改选目标脏关闭确认', async ({ page }) => {
    const run = Date.now().toString(36).toLowerCase();
    // REST 造景：上级员工（qaauto）+ 下属员工，预览转交候选含上级
    const roles = await empFetch('GET', '/api/omp/roles');
    expect(roles.body.code).toBe('0');
    const roleId = (roles.body.data as any[])[0].id;
    const employees = await empFetch('GET', '/api/omp/employees/candidates');
    expect(employees.body.code).toBe('0');
    const rows = employees.body.data as any[];
    const superior = rows.find((e) => e.account === EMPLOYEE.account) ?? rows[0];
    const account = `r124sub${run}`;
    const created = await empFetch('POST', '/api/omp/employees', {
      account,
      name: 'R124下属',
      password: 'R124Sub!2345',
      roleId,
      superiorEmployeeId: superior.id,
    });
    expect(created.body.code, JSON.stringify(created.body)).toBe('0');
    const subId = created.body.data.id as number;

    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/accounts/employees');
    await expect(page.getByTestId('omp-employees-real-table')).toBeVisible();
    await fillByTestId(page, 'omp-employees-real-keyword-input', account);
    await page.getByTestId('omp-employees-real-search').click();
    await page.getByTestId(`omp-employees-real-row-disable-${subId}`).click();

    const dialog = page.getByTestId('omp-employees-disable-preview-dialog');
    await expect(dialog).toBeVisible();
    await expect(
      page.getByTestId('omp-employees-disable-preview-target-select'),
    ).toBeVisible();
    await selectOptionByTestId(
      page,
      'omp-employees-disable-preview-target-select',
      EMPLOYEE.account,
    );
    // 改选后取消 → 脏关闭确认；取消留弹窗
    await page.getByTestId('omp-employees-disable-preview-cancel').click();
    const dirty = page.getByTestId('omp-employees-disable-preview-dirty-close-dialog');
    await expect(dirty).toBeVisible();
    await page
      .getByTestId('omp-employees-disable-preview-dirty-close-dialog-cancel')
      .evaluate((el) => (el as HTMLElement).click());
    await expect(dirty).toBeHidden();
    await expect(dialog).toBeVisible();
    // 再次取消 → 确认关闭
    await page.getByTestId('omp-employees-disable-preview-cancel').click();
    await expect(dirty).toBeVisible();
    await page
      .getByTestId('omp-employees-disable-preview-dirty-close-dialog-confirm')
      .evaluate((el) => (el as HTMLElement).click());
    await expect(dialog).toBeHidden();
  });

  test('账单切客户旧响应迟到不回写', async ({ page }) => {
    let firstCustomerId: string | null = null;
    await page.route('**/api/omp/bills?**', async (route) => {
      const url = new URL(route.request().url());
      const customerId = url.searchParams.get('customerId') ?? '';
      if (firstCustomerId === null) firstCustomerId = customerId;
      const stale = customerId === firstCustomerId;
      const bill = {
        id: stale ? 124001 : 124002,
        docNo: stale ? 'R124-STALE-BILL' : 'R124-FRESH-BILL',
        customerId: Number(customerId),
        currency: 'USD',
        periodStart: '2026-12-01',
        periodEnd: '2026-12-31',
        totalAmount: '1.00',
        writtenOffAmount: '0.00',
        status: 'PENDING_AUDIT',
        generateDate: '2026-12-25',
        createdAt: '2026-12-25T00:00:00Z',
      };
      if (stale) await new Promise((resolve) => setTimeout(resolve, 3500));
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: '0', message: 'ok', data: [bill] }),
      });
    });
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/finance/bills');
    await expect(page.getByTestId('omp-bill-table')).toBeVisible();
    // 首客户响应挂起期间切到另一客户（D-151-02/D-152-01 统一
    // helper：文本精确选异于当前客户项+键盘优先+生效判定，
    // 随后断言下拉关闭证明选择生效，断言不弱化）
    await selectDifferentOptionByTestId(page, 'omp-bill-customer-select');
    await expect(page.locator('.el-select-dropdown__item:visible')).toHaveCount(0, {
      timeout: 5000,
    });
    const table = page.getByTestId('omp-bill-table');
    await expect(table).toContainText('R124-FRESH-BILL');
    // 等旧响应迟到落地后仍只见新客户账单
    await page.waitForTimeout(4200);
    await expect(table).toContainText('R124-FRESH-BILL');
    await expect(table).not.toContainText('R124-STALE-BILL');
  });
});
