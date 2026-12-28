import { expect, test } from '@playwright/test';
import { announcementAdminFixture } from '../lib/api';
import { loginAsEmployee } from '../lib/login';

/**
 * 第 130 轮 · 深挖四十轮前端 OMP 页面腿（frontend §133）：
 * 公告页容量面板 breakdown 三分项真实呈现（公告附件/充值凭证/
 * 工单附件，real DTO breakdownBytes 映射）。分项和=usedBytes
 * 数据面归 Cucumber R130-02；本例验页面三项齐全呈现。
 */
test.describe('第 130 轮 · 深挖四十轮前端 OMP', () => {
  test('OMP容量面板三分项呈现', async ({ page }) => {
    const admin = await announcementAdminFixture();
    await loginAsEmployee(page, 'omp', admin.account, admin.password);
    await page.goto('/#/system/announcements');
    await expect(page.getByTestId('omp-announcements-table')).toBeVisible();
    const breakdown = page.getByTestId('omp-announcements-capacity-breakdown');
    await expect(breakdown).toBeVisible();
    await expect(breakdown).toContainText('公告附件');
    await expect(breakdown).toContainText('充值凭证');
    const ticket = page.getByTestId('omp-announcements-capacity-ticket');
    await expect(ticket).toBeVisible();
    await expect(ticket).toContainText('工单附件');
  });
});
