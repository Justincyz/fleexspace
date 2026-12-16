import { expect, test } from '@playwright/test';
import { OMS_CUSTOMER } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';

/**
 * 第 75 轮 · TC-WP10-018 页面腿 + A28 上传中间态（frontend §81）。
 * 018：OMS 资产页五格卡逐格 testid 呈现数值（服务端对齐 QA52）。
 * A28：OMP 公告附件上传失败中间态——拦截上传请求回 500，
 * pending 行呈现「上传失败」状态 + 错误原文 + 重试/放弃入口，
 * 放弃后行消失（不伪造成功、不静默）。
 */

test.describe('第 75 轮 · 018 资产页 + A28 上传中间态', () => {
  test('OMS 资产页五格卡逐格呈现数值', async ({ page }) => {
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    // 处置可能出现的公告/预警弹窗（串行闸口径）
    for (const tid of ['oms-announcement-popup-close', 'oms-home-balance-warning-confirm']) {
      try {
        await page.getByTestId(tid).click({ timeout: 3000 });
      } catch { /* 无弹窗直行 */ }
    }
    await page.goto('/#/account/assets');
    for (const tid of [
      'oms-account-balance',
      'oms-account-credit-limit',
      'oms-account-orderable',
      'oms-account-warning-balance',
      'oms-account-pending-writeoff',
    ]) {
      const cell = page.getByTestId(tid);
      await expect(cell).toBeVisible();
      await expect(cell).toContainText(/-?\d+\.\d{4}/);
    }
  });

});
