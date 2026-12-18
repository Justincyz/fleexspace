import { expect, test } from '@playwright/test';
import { announcementAdminFixture } from '../lib/api';
import { loginAsEmployee } from '../lib/login';

/**
 * 第 80 轮 · OMP 附件容量水位呈现（backend §114 / frontend
 * §86）：公告页水位面板等级/用量/进度呈现 + 手动巡检出
 * 结果摘要。REST 数据面（水位/去重/超限拒收）归 Cucumber
 * wp10-round80 卷；本例只验页面呈现与巡检入口。
 */
test.describe('第 80 轮 · OMP 附件容量水位', () => {
  test('水位面板呈现 + 手动巡检摘要', async ({ page }) => {
    const admin = await announcementAdminFixture();
    await loginAsEmployee(page, 'omp', admin.account, admin.password);
    await page.goto('/#/system/announcements');
    await expect(page.getByTestId('omp-announcements-table')).toBeVisible();
    const panel = page.getByTestId('omp-announcements-capacity');
    await expect(panel).toBeVisible();
    await expect(page.getByTestId('omp-announcements-capacity-level')).toContainText(
      /NORMAL|WARN|EXCEEDED/,
    );
    await expect(page.getByTestId('omp-announcements-capacity-usage')).toContainText('/');
    await expect(page.getByTestId('omp-announcements-capacity-progress')).toBeVisible();
    await page.getByTestId('omp-announcements-capacity-patrol').click();
    await expect(page.getByTestId('omp-announcements-capacity-patrol-result')).toBeVisible();
  });
});
