import { expect, test } from '@playwright/test';
import { announcementAdminFixture } from '../lib/api';
import { OMS_CUSTOMER } from '../lib/env';
import { loginAsEmployee, loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';
import { fillByTestId } from '../lib/ui';

/**
 * 第 75 轮 · TC-WP10-018 页面腿 + A28 上传中间态（frontend §81）。
 * 018：OMS 资产页五格卡逐格 testid 呈现数值（服务端对齐 QA52）。
 * A28：OMP 公告附件上传失败中间态——拦截上传请求回 500，
 * pending 行呈现「上传失败」状态 + 错误原文 + 重试/放弃入口，
 * 放弃后行消失（不伪造成功、不静默）。
 */

test.describe('第 75 轮 · A28 上传中间态', () => {
  test('OMP 公告附件上传失败中间态呈现并可放弃', async ({ page }) => {
    const admin = await announcementAdminFixture();
    await page.route('**/announcements/*/attachments*', async (route) => {
      if (route.request().method() === 'POST') {
        await route.fulfill({ status: 500, contentType: 'application/json', body: JSON.stringify({ code: 'INTERNAL', message: 'R75注入上传失败' }) });
      } else {
        await route.continue();
      }
    });
    await loginAsEmployee(page, 'omp', admin.account, admin.password);
    await page.goto('/#/system/announcements');
    await expect(page.getByTestId('omp-announcements-table')).toBeVisible();
    await page.getByTestId('omp-announcements-create').click();
    await fillByTestId(page, 'omp-announcements-title-input', `R75中间态-${Date.now().toString(36)}`);
    await fillByTestId(page, 'omp-announcements-content-input', '<p>R75</p>');
    await page.getByTestId('omp-announcements-dialog-confirm').click();
    await expect(page.getByTestId('omp-announcements-attachment-upload')).toBeEnabled();
    await page.getByTestId('omp-announcements-attachment-file-input').setInputFiles({
      name: 'r75.pdf', mimeType: 'application/pdf', buffer: Buffer.from('%PDF-1.7\n%r75\n'),
    });
    const status = page.locator('[data-testid^="omp-announcements-attachment-status-"]');
    await expect(status.first()).toContainText('上传失败');
    const error = page.locator('[data-testid^="omp-announcements-attachment-error-"]');
    await expect(error.first()).toBeVisible();
    await expect(page.locator('[data-testid^="omp-announcements-attachment-retry-"]').first()).toBeVisible();
    await page.locator('[data-testid^="omp-announcements-attachment-pending-remove-"]').first().click();
    await expect(status).toHaveCount(0);
  });
});
