import { expect, test } from '@playwright/test';
import { integrationAdminFixture } from '../lib/api';
import { SEED_CUSTOMER_CODE, SEED_WAREHOUSE_CODE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { fillByTestId, selectOptionByTestId } from '../lib/ui';

/**
 * 第 76 轮 · OMP 平台连接健康呈现页面腿（frontend/README
 * §82）：健康三列（健康态/令牌到期/处置指引）+ 手动巡检
 * 入口与结果摘要。REST 数据面（临期/过期/去重/custom
 * 不误报）归 Cucumber wp10-round76 卷；页面腿以待授权
 * 连接实证健康呈现与巡检触发，不冒充真实平台探活。
 */

const RUN = Date.now().toString(36).toLowerCase();

test.describe('第 76 轮 · 平台连接健康呈现与手动巡检', () => {
  test('平台连接页签：健康三列呈现、手动巡检出结果摘要', async ({ page }) => {
    const admin = await integrationAdminFixture();
    await loginAsEmployee(page, 'omp', admin.account, admin.password);
    await page.goto('/#/tools/push-records');
    await expect(page.getByTestId('omp-integration-tabs')).toBeVisible();
    await page
      .getByTestId('omp-integration-tabs')
      .locator('.el-tabs__item', { hasText: '平台连接' })
      .first()
      .click();
    await expect(page.getByTestId('omp-platform-table')).toBeVisible();

    const shop = `r76ui-${RUN}.myshopify.com`;
    await page.getByTestId('omp-platform-create').click();
    await expect(page.getByTestId('omp-platform-create-dialog')).toBeVisible();
    await selectOptionByTestId(
      page, 'omp-platform-create-customer-select', SEED_CUSTOMER_CODE);
    await fillByTestId(page, 'omp-platform-create-shop-input', shop);
    await selectOptionByTestId(
      page, 'omp-platform-create-warehouse-select', SEED_WAREHOUSE_CODE);
    await page.keyboard.press('Escape');
    await page.getByTestId('omp-platform-create-submit').click();
    await expect(page.getByTestId('omp-platform-create-dialog')).toBeHidden();

    const row = page
      .getByTestId('omp-platform-table')
      .locator('tr', { hasText: shop })
      .first();
    await expect(row).toBeVisible();
    // 健康三列：待授权态 + 到期无事实明示 + 处置指引原文。
    await expect(row.locator('[data-testid^="omp-platform-health-"]').first())
      .toContainText('待授权');
    await expect(row.locator('[data-testid^="omp-platform-health-expiry-"]').first())
      .toContainText('—');
    await expect(row.locator('[data-testid^="omp-platform-health-action-"]').first())
      .toContainText('发起授权或录入 token');

    // 手动巡检：结果摘要呈现计数，待授权不误报落异常由
    // Cucumber R76-04 实证，页面只验触发与摘要呈现。
    await page.getByTestId('omp-platform-health-patrol').click();
    const result = page.getByTestId('omp-platform-health-patrol-result');
    await expect(result).toBeVisible({ timeout: 30_000 });
    await expect(result).toContainText('巡检');
    await expect(row).toContainText('待授权');
  });
});
