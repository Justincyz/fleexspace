import { expect, test, type Page } from '@playwright/test';
import { BACKEND_BASE, OMS_CUSTOMER, SEED_CUSTOMER_ID, SEED_TENANT_ID } from '../lib/env';
import { employeeToken, omsAdminToken } from '../lib/api';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';

/**
 * 第 97 轮 · 深挖九轮黑盒（frontend/README §100）：
 * OMS 店铺新建/编辑两弹窗脏离开确认/取消留页/未改不提示。
 * 子账号守卫仅 mock 分支弹窗，real 新建弹窗未接守卫——
 * D-97-01 隔离腿断言正确行为；Frontend §101 修复后 QA 第 98 轮去 fixme 复跑。
 */

async function dismissOmsPopups(page: Page): Promise<void> {
  const popup = page.getByTestId('oms-announcement-popup');
  try {
    await popup.waitFor({ state: 'visible', timeout: 5000 });
    const close = page.getByTestId('oms-announcement-popup-close');
    if (await close.isVisible().catch(() => false)) await close.click();
    await expect(popup).toBeHidden();
  } catch {
    // 无公告弹窗直行
  }
  const warnConfirm = page.getByTestId('oms-home-balance-warning-confirm');
  try {
    await warnConfirm.waitFor({ state: 'visible', timeout: 5000 });
    await warnConfirm.click();
    await expect(page.getByTestId('oms-home-balance-warning-dialog')).toBeHidden();
  } catch {
    // 无预警弹窗直行
  }
  await expect(page.locator('.el-overlay:visible')).toHaveCount(0);
}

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

test.describe('第 97 轮 · 深挖九轮 OMS', () => {
  test('OMS 店铺新建弹窗脏离开 + 建店后编辑弹窗脏离开', async ({ page }) => {
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await dismissOmsPopups(page);
    await runDirtyLeg(
      page,
      {
        pageHash: '/platform/stores',
        tableTestId: 'oms-stores-table',
        openTestId: 'oms-stores-create',
        dialogTestId: 'oms-stores-create-dialog',
        inputTestId: 'oms-stores-name-input',
        dirtyTestId: 'oms-stores-create-dirty-leave-dialog',
        leaveTexts: ['首页', '首页', '首页'],
      },
      `R97脏店铺-${Date.now().toString(36)}`,
    );

    // API 建一家唯一店铺供编辑面（UI 建店表单来源/代码值被重置，登记见报告）
    const shopCode = `r97shop${Date.now().toString(36)}`;
    const sourceCode = `R97SRC${Date.now().toString(36).toUpperCase()}`;
    const empToken = await employeeToken();
    const srcResp = await fetch(`${BACKEND_BASE}/api/omp/source-platforms`, {
      method: 'POST',
      headers: {
        'X-Tenant-Id': String(SEED_TENANT_ID),
        'Content-Type': 'application/json',
        Authorization: `Bearer ${empToken}`,
      },
      body: JSON.stringify({
        code: sourceCode,
        name: `R97来源-${sourceCode}`,
        sourceType: 'PLATFORM',
        authorizable: true,
      }),
    });
    expect(srcResp.status, await srcResp.clone().text()).toBe(200);
    const token = await omsAdminToken();
    const resp = await fetch(
      `${BACKEND_BASE}/api/oms/stores?account=${encodeURIComponent(OMS_CUSTOMER.account)}`,
      {
        method: 'POST',
        headers: {
          'X-Tenant-Id': String(SEED_TENANT_ID),
          'Content-Type': 'application/json',
          Authorization: `Bearer ${token}`,
        },
        body: JSON.stringify({
          customerId: SEED_CUSTOMER_ID,
          sourceCode,
          shopCode,
          name: `R97店铺-${shopCode}`,
          inventorySyncEnabled: false,
        }),
      },
    );
    const body = (await resp.json()) as { code: string; message?: string };
    expect(resp.status, JSON.stringify(body)).toBe(200);
    expect(body.code).toBe('0');
    await page.goto('/#/platform/stores');
    await expect(page.getByTestId('oms-stores-table')).toBeVisible();
    await expect(page.getByTestId(`oms-stores-row-edit-${shopCode}`)).toBeVisible();

    await runDirtyLeg(
      page,
      {
        pageHash: '/platform/stores',
        tableTestId: 'oms-stores-table',
        openTestId: `oms-stores-row-edit-${shopCode}`,
        dialogTestId: 'oms-stores-edit-dialog',
        inputTestId: 'oms-stores-edit-name-input',
        dirtyTestId: 'oms-stores-edit-dirty-leave-dialog',
        leaveTexts: ['首页', '首页', '首页'],
      },
      `R97脏改名-${Date.now().toString(36)}`,
    );
  });

  // D-97-01：子账号守卫仅 mock 分支弹窗，real 新建弹窗未接脏守卫，
  // 脏离开不弹确认框直接离页。断言正确行为，Frontend §101 修复后第 98 轮去 fixme 复跑。
  test('OMS 子账号 real 新建弹窗脏离开应弹确认框（D-97-01）', async ({ page }) => {
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await dismissOmsPopups(page);
    await page.goto('/#/system/accounts');
    await expect(page.getByTestId('oms-accounts-real-table')).toBeVisible();
    await page.getByTestId('oms-accounts-real-create').click();
    await expect(page.getByTestId('oms-accounts-create-dialog')).toBeVisible();
    await page
      .getByTestId('oms-accounts-create-email-input')
      .fill(`r97-${Date.now().toString(36)}@example.com`);
    await leaveViaMenu(page, '首页');
    await expect(page.getByTestId('oms-accounts-dirty-leave-dialog')).toBeVisible();
  });
});
