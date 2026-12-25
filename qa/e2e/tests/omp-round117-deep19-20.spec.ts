import { expect, test, type Page } from '@playwright/test';
import {
  createCustomerFixture,
  createSeedOutboundDraft,
  submitSeedOutboundOrder,
} from '../lib/api';
import { EMPLOYEE, OMS_CUSTOMER } from '../lib/env';
import { loginAsEmployee, loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';
import { fillByTestId } from '../lib/ui';

/**
 * 第 117 轮 · 深挖十九/二十轮页面腿（frontend §114/§115，
 * backend §145）：
 * ① OMP 客户编辑 real 接线：行编辑启用、改联系邮箱保存走
 *    更新端点、重开回填新值（§114 禁用退役）。
 * ② OMS 发起截单 real 接线：仓库处理中单按钮启用、点击走
 *    request-interception 端点、成功后按钮退役/状态呈现。
 * ③ WMS 收货 real 禁用明示条（§114 不假成功）。
 * REST 语义（归属 404/重复 409/审计脱敏）由本轮 Cucumber 钉。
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

test.describe('第 117 轮 · OMP 客户编辑', () => {
  test('OMP 客户编辑保存联系邮箱并回填', async ({ page }) => {
    const cust = await createCustomerFixture();
    const email = `r117-${Date.now().toString(36)}@example.com`;
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/customer/list');
    await expect(page.getByTestId('omp-customer-table')).toBeVisible();
    await fillByTestId(page, 'omp-customer-keyword-input', cust.name);
    const editBtn = page.getByTestId(`omp-customer-row-edit-${cust.code}`);
    await expect(editBtn).toBeVisible();
    await expect(editBtn).toBeEnabled();
    await editBtn.click();
    await expect(page.getByTestId('omp-customer-dialog')).toBeVisible();
    await fillByTestId(page, 'omp-customer-contact-email-input', email);
    await page.getByTestId('omp-customer-dialog-confirm').click();
    await expect(page.getByTestId('omp-customer-dialog')).toBeHidden();
    await expect(page.getByTestId('omp-customer-error')).toHaveCount(0);

    // 重开回填新联系邮箱（服务端回读，非本地假保存）
    await editBtn.click();
    await expect(page.getByTestId('omp-customer-dialog')).toBeVisible();
    await expect(
      page.getByTestId('omp-customer-contact-email-input'),
    ).toHaveValue(email);
    await page.getByTestId('omp-customer-dialog-cancel').click();
  });

});
