import { expect, test } from '@playwright/test';
import { announcementAdminFixture } from '../lib/api';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { fillByTestId } from '../lib/ui';

/**
 * 第 121 轮 · 深挖二十六轮前端页面腿（frontend §118）OMP 面：
 * ① P1 脏弹窗抽面：汇率维护弹窗改表单后点取消弹关闭确认，
 *    取消留窗值保留；再点 X 确认关闭。
 * ② 容量共池呈现：公告页水位标题明示公告附件 + 充值凭证
 *    共池（backend §148 口径，real 只呈现总量不估算分项）。
 */

test.describe('第 121 轮 · OMP P1 脏弹窗与容量共池', () => {
  test('汇率弹窗脏关闭确认取消留窗确认关闭', async ({ page }) => {
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/system/exchange-rates');
    await page.getByTestId('omp-exchange-rates-create').click();
    await expect(page.getByTestId('omp-exchange-rates-dialog')).toBeVisible();
    await fillByTestId(page, 'omp-exchange-rates-from-input', 'CHF');

    await page.getByTestId('omp-exchange-rates-dialog-cancel').click();
    const closeDialog = page.getByTestId('omp-exchange-rates-dirty-close-dialog');
    await expect(closeDialog).toBeVisible();
    await page
      .getByTestId('omp-exchange-rates-dirty-close-dialog-cancel')
      .evaluate((el) => (el as HTMLElement).click());
    await expect(closeDialog).toBeHidden();
    await expect(page.getByTestId('omp-exchange-rates-dialog')).toBeVisible();
    await expect(page.getByTestId('omp-exchange-rates-from-input')).toHaveValue('CHF');

    await page
      .getByTestId('omp-exchange-rates-dialog')
      .locator('.el-dialog__headerbtn')
      .click();
    await expect(closeDialog).toBeVisible();
    await page
      .getByTestId('omp-exchange-rates-dirty-close-dialog-confirm')
      .evaluate((el) => (el as HTMLElement).click());
    await expect(page.getByTestId('omp-exchange-rates-dialog')).toBeHidden();
  });

  test('公告页容量水位共池呈现', async ({ page }) => {
    const admin = await announcementAdminFixture();
    await loginAsEmployee(page, 'omp', admin.account, admin.password);
    await page.goto('/#/system/announcements');
    const panel = page.getByTestId('omp-announcements-capacity');
    await expect(panel).toBeVisible();
    // 深挖四十轮面板标题口径同步三类共池（frontend §133，强度不变）
    await expect(panel).toContainText('附件卷容量（公告附件 + 充值凭证 + 工单附件共池）');
    await expect(page.getByTestId('omp-announcements-capacity-usage')).toBeVisible();
  });
});
