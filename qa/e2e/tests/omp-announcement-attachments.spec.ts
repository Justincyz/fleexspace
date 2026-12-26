import * as fs from 'node:fs';
import { expect, test } from '@playwright/test';
import { announcementAdminFixture, discardAnnouncementFixture } from '../lib/api';
import { loginAsEmployee } from '../lib/login';
import { fillByTestId } from '../lib/ui';

/**
 * 第 55 轮 · 公告附件 OMP 页面腿（D0014，frontend/README §60）。
 * 主体 = 具公告权限员工夹具（qaauto 无 OMP-7 节点，附件三操作
 * 服务端真校验）。链路：新建先存草稿（弹窗切编辑态）→ 文件选择
 * 上传 → 附件行呈现 READY/扫描通过（B4 ClamAV） → 移除 → 再上传 → 编辑器内
 * 下载字节一致 → 关弹窗发布 → 详情抽屉追溯下载 → 废弃清理
 * （不污染 OMS 页面腿）。定位一律 data-testid，附件 id 从行
 * testid 后缀解析（不假设 id 数值）。
 */

const PDF = Buffer.from('%PDF-1.7\n%fleex-e2e-r55\n', 'utf8');

test.describe('第 55 轮 · OMP 公告附件上传/移除/追溯下载', () => {
  test('草稿上传呈现、移除、再上传、下载字节一致、发布后详情追溯', async ({ page }) => {
    const admin = await announcementAdminFixture();
    const title = `R55附件页面-${Date.now().toString(36)}`;
    await loginAsEmployee(page, 'omp', admin.account, admin.password);
    await page.goto('/#/system/announcements');
    await expect(page.getByTestId('omp-announcements-table')).toBeVisible();

    // 新建：先保存草稿，弹窗保留并切编辑态后才可上传。
    await page.getByTestId('omp-announcements-create').click();
    await expect(page.getByTestId('omp-announcements-dialog')).toBeVisible();
    await fillByTestId(page, 'omp-announcements-title-input', title);
    await fillByTestId(page, 'omp-announcements-content-input', '<p>R55</p>');
    await expect(page.getByTestId('omp-announcements-attachment-upload')).toBeDisabled();
    await page.getByTestId('omp-announcements-dialog-confirm').click();
    await expect(page.getByTestId('omp-announcements-attachment-upload')).toBeEnabled();

    const fileInput = page.getByTestId('omp-announcements-attachment-file-input');
    const item = page.locator('[data-testid^="omp-announcements-attachment-item-"]');
    await fileInput.setInputFiles({ name: '截单表.pdf', mimeType: 'application/pdf', buffer: PDF });
    await expect(item).toHaveCount(1);
    await expect(item.first()).toContainText('截单表.pdf');
    await expect(item.first()).toContainText('可下载');
    await expect(item.first()).toContainText('扫描通过');

    // 草稿移除：行消失。
    const firstTestId = await item.first().getAttribute('data-testid');
    const firstAttId = firstTestId!.replace('omp-announcements-attachment-item-', '');
    await page.getByTestId(`omp-announcements-attachment-remove-${firstAttId}`).click();
    await expect(item).toHaveCount(0);

    // 再上传 + 编辑器内下载：字节与上传原文一致。
    await fileInput.setInputFiles({ name: '截单表.pdf', mimeType: 'application/pdf', buffer: PDF });
    await expect(item).toHaveCount(1);
    const secondTestId = await item.first().getAttribute('data-testid');
    const secondAttId = secondTestId!.replace('omp-announcements-attachment-item-', '');
    const [download] = await Promise.all([
      page.waitForEvent('download'),
      page.getByTestId(`omp-announcements-attachment-download-${secondAttId}`).click(),
    ]);
    const downloadPath = await download.path();
    expect(downloadPath).toBeTruthy();
    expect(fs.readFileSync(downloadPath!).equals(PDF)).toBe(true);

    // 关弹窗 → 行发布 → 详情抽屉追溯下载入口在。
    await page.getByTestId('omp-announcements-dialog-cancel').click();
    await expect(page.getByTestId('omp-announcements-dialog')).toBeHidden();
    const row = page
      .getByTestId('omp-announcements-table')
      .locator('tr', { hasText: title })
      .first();
    await expect(row).toBeVisible();
    const detailBtn = row.locator('[data-testid^="omp-announcements-row-detail-"]');
    const annId = Number(
      (await detailBtn.getAttribute('data-testid'))!.replace('omp-announcements-row-detail-', ''),
    );
    try {
      await row.locator('[data-testid^="omp-announcements-row-publish-"]').click();
      // 深挖二十八轮 §119：立即发布加二次确认，确认后才发布（断言不变）
      await page
        .getByTestId('omp-announcements-publish-dialog-confirm')
        .evaluate((el) => (el as HTMLElement).click());
      await expect(row).toContainText('已发布');
      await detailBtn.click();
      await expect(page.getByTestId('omp-announcements-detail-drawer')).toBeVisible();
      await expect(
        page.getByTestId(`omp-announcements-detail-attachment-download-${secondAttId}`),
      ).toBeVisible();
      await expect(page.getByTestId('omp-announcements-detail-attachment-note')).toContainText(
        '不可新增或移除附件',
      );
    } finally {
      await discardAnnouncementFixture(annId);
    }
  });
});
