import { expect, test } from '@playwright/test';
import { integrationAdminFixture } from '../lib/api';
import { loginAsEmployee } from '../lib/login';

/**
 * 第 114 轮 · 深挖十七轮页面腿（frontend §112）：
 * OMP 对接页目录面（客户目录）注入 500 时，其余面（连接表）
 * 照常呈现，失败原文落 omp-integration-error，不整页空白。
 */

test.describe('第 114 轮 · 对接页单面失败', () => {
  test('目录面失败连接表仍呈现且错误落区', async ({ page }) => {
    const admin = await integrationAdminFixture();
    await page.route('**/api/omp/customers**', (route) =>
      route.fulfill({
        status: 500,
        contentType: 'application/json',
        body: JSON.stringify({ code: 'INTERNAL', message: 'R114注入目录失败' }),
      }),
    );
    await loginAsEmployee(page, 'omp', admin.account, admin.password);
    await page.goto('/#/tools/push-records');
    await expect(page.getByTestId('omp-integration-tabs')).toBeVisible();
    await expect(page.getByTestId('omp-integration-connection-table')).toBeVisible();
    await expect(page.getByTestId('omp-integration-error')).toContainText('R114注入目录失败');
    await page.unroute('**/api/omp/customers**');
  });
});
