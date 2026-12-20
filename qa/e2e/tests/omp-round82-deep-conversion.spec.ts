import { expect, test, type Page } from '@playwright/test';
import { integrationAdminFixture } from '../lib/api';
import { EMPLOYEE, SEED_CUSTOMER_CODE, SEED_WAREHOUSE_CODE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { fillByTestId, selectOptionByTestId } from '../lib/ui';

/**
 * 第 82 轮 · WP10 深转化页面腿（TC-WP10-013/014/016；
 * 数据面归 Cucumber wp10-round82-deep-conversion 卷）。
 * 016：B1 锁藏口径——全权限账号壳菜单不展示打印模板、
 * 直达明示未开放（权限节点保留归 Cucumber R82-04）。
 * 013/014：平台连接行状态/授权到期/拉单水位/库存回写
 * 列呈现 + 同步设置弹窗比例/固定/临界三选字段面 +
 * 未授权拉单/回写禁用（状态映射呈现）。
 */

const RUN = Date.now().toString(36).toUpperCase();

async function gotoPlatformTab(page: Page): Promise<void> {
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
}

test.describe('第 82 轮 · WP10 深转化页面腿', () => {
  test('TC-WP10-016 打印模板菜单锁藏不展示、直达明示未开放', async ({ page }) => {
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/home');
    await expect(page.getByTestId('omp-home-scope-note')).toBeVisible();
    await expect(page.getByText('打印模板', { exact: true })).toHaveCount(0);
    await expect(
      page.locator('[data-testid="omp-shell-menu-item-omp.system.print-templates"]'),
    ).toHaveCount(0);
    await page.goto('/#/system/print-templates');
    const note = page.getByTestId('omp-placeholder-not-open');
    await expect(note).toBeVisible();
    await expect(note).toContainText('该功能尚未开放（菜单已锁藏，权限节点保留）');
  });

  test('TC-WP10-013/014 平台行状态水位呈现与同步设置临界三选字段面', async ({ page }) => {
    await gotoPlatformTab(page);
    const shop = `r82ui-${RUN.toLowerCase()}.myshopify.com`;

    await page.getByTestId('omp-platform-create').click();
    await expect(page.getByTestId('omp-platform-create-dialog')).toBeVisible();
    await selectOptionByTestId(page, 'omp-platform-create-customer-select', SEED_CUSTOMER_CODE);
    await fillByTestId(page, 'omp-platform-create-shop-input', shop);
    await selectOptionByTestId(page, 'omp-platform-create-warehouse-select', SEED_WAREHOUSE_CODE);
    await page.keyboard.press('Escape');
    await page.getByTestId('omp-platform-create-submit').click();
    await expect(page.getByTestId('omp-platform-create-dialog')).toBeHidden();

    const table = page.getByTestId('omp-platform-table');
    const row = table.locator('tr', { hasText: shop }).first();
    await expect(row).toBeVisible();
    // 状态映射呈现：待授权 + 库存未启用；授权到期/拉单水位列在册；
    // 未授权拉单/库存回写禁用（不假报可同步）。
    await expect(row).toContainText('待授权');
    await expect(row).toContainText('未启用');
    await expect(table).toContainText('授权到期');
    await expect(table).toContainText('拉单水位');
    await expect(row.locator('[data-testid^="omp-platform-pull-"]')).toBeDisabled();
    await expect(row.locator('[data-testid^="omp-platform-push-"]')).toBeDisabled();

    // 同步设置字段面：开关/方式（比例·固定）/比例/固定值/临界
    // 阈值/临界兜底三选齐备，默认比例 100。
    await row.locator('[data-testid^="omp-platform-settings-"]').click();
    const dialog = page.getByTestId('omp-platform-settings-dialog');
    await expect(dialog).toBeVisible();
    await expect(page.getByTestId('omp-platform-settings-inventory-switch')).toBeVisible();
    await expect(page.getByTestId('omp-platform-settings-mode-select')).toBeVisible();
    await expect(page.getByTestId('omp-platform-settings-ratio-input')).toBeVisible();
    await expect(page.getByTestId('omp-platform-settings-fixed-input')).toBeVisible();
    await expect(page.getByTestId('omp-platform-settings-threshold-input')).toBeVisible();
    await expect(
      page.getByTestId('omp-platform-settings-threshold-action-select'),
    ).toBeVisible();
    await expect(dialog).toContainText('临界');
    await page.getByTestId('omp-platform-settings-cancel').click();
    await expect(dialog).toBeHidden();
  });
});
