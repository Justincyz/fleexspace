import { expect, test } from '@playwright/test';
import { announcementAdminFixture, discardAnnouncementFixture } from '../lib/api';
import { loginAsEmployee } from '../lib/login';
import { fillByTestId } from '../lib/ui';

/**
 * 第 89 轮 · 上传 FormData 去重页面腿（frontend/README §93）：
 * 同一文件在途并发选两次（路由延迟放大在途窗口），api 客户端
 * inFlightUploads 合并——只发一次附件 POST、只落一份附件行。
 * 草稿公告收尾废弃清理。
 * D-89-01（2026-12-20 首跑实锤）：POST 恰 1 次但两路 pending 各自
 * append 同一 attachment 呈现两行同 id 附件行；frontend §94 已修
 * （appendAnnouncementAttachment 按 attachment.id 去重追加）。
 * 第 90 轮去 fixme 以原断言（恰一行）真浏览器复跑销项。
 */

const PDF = Buffer.from('%PDF-1.7\n%fleex-e2e-r89\n', 'utf8');

test.describe('第 89 轮 · 上传双击只落一份附件', () => {
  test('同文件并发选两次只发一次上传、只落一份', async ({ page }) => {
    const admin = await announcementAdminFixture();
    const title = `R89上传去重-${Date.now().toString(36)}`;
    let uploadPosts = 0;
    await page.route('**/api/omp/announcements/*/attachments', async (route) => {
      if (route.request().method() !== 'POST') return route.continue();
      uploadPosts += 1;
      // 放大在途窗口：第二次选择必落在第一次未落定时
      await new Promise((resolve) => setTimeout(resolve, 1200));
      return route.continue();
    });
    await loginAsEmployee(page, 'omp', admin.account, admin.password);
    await page.goto('/#/system/announcements');
    await expect(page.getByTestId('omp-announcements-table')).toBeVisible();
    await page.getByTestId('omp-announcements-create').click();
    await expect(page.getByTestId('omp-announcements-dialog')).toBeVisible();
    await fillByTestId(page, 'omp-announcements-title-input', title);
    await fillByTestId(page, 'omp-announcements-content-input', '<p>R89</p>');
    await page.getByTestId('omp-announcements-dialog-confirm').click();
    await expect(page.getByTestId('omp-announcements-attachment-upload')).toBeEnabled();

    const fileInput = page.getByTestId('omp-announcements-attachment-file-input');
    const file = { name: 'R89去重.pdf', mimeType: 'application/pdf', buffer: PDF };
    await Promise.all([fileInput.setInputFiles(file), fileInput.setInputFiles(file)]);

    const item = page.locator('[data-testid^="omp-announcements-attachment-item-"]');
    await expect(item.first()).toBeVisible();
    await expect(item.first()).toContainText('R89去重.pdf');
    // 等在途窗口过完再计数，防第二份迟到落行漏检
    await page.waitForTimeout(1800);
    expect(uploadPosts, '同文件并发上传 POST 应恰为 1 次').toBe(1);
    await expect(item, '只应落一份附件行').toHaveCount(1);

    await page.unroute('**/api/omp/announcements/*/attachments');
    await page.getByTestId('omp-announcements-dialog-cancel').click();
    await expect(page.getByTestId('omp-announcements-dialog')).toBeHidden();
    const row = page
      .getByTestId('omp-announcements-table')
      .locator('tr', { hasText: title })
      .first();
    await expect(row).toBeVisible();
    const annId = Number(
      (await row
        .locator('[data-testid^="omp-announcements-row-detail-"]')
        .getAttribute('data-testid'))!.replace('omp-announcements-row-detail-', ''),
    );
    await discardAnnouncementFixture(annId);
  });
});
