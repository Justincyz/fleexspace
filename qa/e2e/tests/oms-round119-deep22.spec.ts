import { expect, test, type Page } from '@playwright/test';
import { OMS_CUSTOMER } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';
import { fillByTestId } from '../lib/ui';

/**
 * 第 119 轮 · 深挖二十二轮前端页面腿（frontend §116）：
 * 脏守卫新五组之二：OMS 新建出库、OMS 角色弹窗改表单后
 * 路由离开弹确认框，取消留页值保留、确认放行。
 */

async function dismissPopups(page: Page): Promise<void> {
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

test.describe('第 119 轮 · OMS 脏守卫', () => {
  test('新建出库弹窗脏离开确认', async ({ page }) => {
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await dismissPopups(page);
    await page.goto('/#/service/outbound');
    await page.getByTestId('oms-outbound-create').click();
    await assertDirtyGuard(
      page,
      'oms-outbound-dialog',
      'oms-outbound-recipient-name-input',
      'oms-outbound-create-dirty-leave-dialog',
      `R119收件人${Date.now().toString(36)}`,
    );
  });

  test('角色弹窗脏离开确认', async ({ page }) => {
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await dismissPopups(page);
    await page.goto('/#/system/accounts');
    const tab = page.getByTestId('oms-accounts-tabs').getByText('角色', { exact: false }).first();
    await tab.click();
    await page.getByTestId('oms-roles-real-create').click();
    await assertDirtyGuard(
      page,
      'oms-roles-real-dialog',
      'oms-roles-real-name-input',
      'oms-roles-dirty-leave-dialog',
      `R119角色${Date.now().toString(36)}`,
    );
  });
});
