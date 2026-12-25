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

test.describe('第 117 轮 · OMS 发起截单', () => {
  test('OMS 仓库处理中单发起截单走端点', async ({ page }) => {
    const draft = await createSeedOutboundDraft();
    await submitSeedOutboundOrder(draft.id);
    expect(draft.docNo, '草稿应回单号作页面锚').toBeTruthy();
    let interceptionPosts = 0;
    page.on('request', (req) => {
      if (
        req.method() === 'POST' &&
        /\/api\/oms\/outbound-orders\/\d+\/request-interception/.test(req.url())
      ) {
        interceptionPosts += 1;
      }
    });
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await dismissPopups(page);
    await page.goto('/#/service/outbound');
    // 页签 testid 落在 pane 上，点击走页签头（Element Plus tab id）
    await page.getByTestId('oms-outbound-tabs').locator('#tab-warehouse_processing').click();
    const table = page.getByTestId('oms-outbound-table');
    await expect(table).toContainText(draft.docNo!);
    const btn = page.getByTestId(`oms-outbound-row-interception-${draft.docNo}`);
    await expect(btn).toBeVisible();
    await expect(btn).toBeEnabled();
    await btn.click();
    await expect
      .poll(() => interceptionPosts, { message: '截单应恰发一次 POST' })
      .toBe(1);
    await expect(page.getByTestId('oms-outbound-list-error')).toHaveCount(0);
  });

});
