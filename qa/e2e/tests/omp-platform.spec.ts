import { expect, test, type Page } from '@playwright/test';
import { integrationAdminFixture } from '../lib/api';
import { SEED_CUSTOMER_CODE, SEED_WAREHOUSE_CODE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { fillByTestId, openSelectOptions, selectOptionByTestId } from '../lib/ui';

/**
 * 第 64 轮 · OMP 平台连接管理面页面腿（D0017 B2，
 * frontend/README §75，契约 OMP v1.0.37）。主体 = 具 OMP-11.7
 * 权限员工夹具。QA 栈只注入测试用 webhook secret、应用凭证
 * 未配置：发起授权应明示 PLATFORM_NOT_CONFIGURED 错误原文落
 * 页内错误区（backend §93），不冒充已联通。腿一：登记弹窗
 * 七平台选项 → 登记 Shopify 店铺待授权 → 未授权同步动作禁用
 * → 发起授权未配置明示。腿二：同步设置比例守卫、映射维护、
 * 同步记录弹窗、解绑确认后已解绑且授权/解绑禁用。
 * 定位一律 data-testid，行以店铺标识数据键圈定。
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

async function createShopViaUi(page: Page, shop: string) {
  await page.getByTestId('omp-platform-create').click();
  await expect(page.getByTestId('omp-platform-create-dialog')).toBeVisible();
  await selectOptionByTestId(page, 'omp-platform-create-customer-select', SEED_CUSTOMER_CODE);
  await fillByTestId(page, 'omp-platform-create-shop-input', shop);
  await selectOptionByTestId(page, 'omp-platform-create-warehouse-select', SEED_WAREHOUSE_CODE);
  await page.keyboard.press('Escape');
  await page.getByTestId('omp-platform-create-submit').click();
  await expect(page.getByTestId('omp-platform-create-dialog')).toBeHidden();
  const row = page
    .getByTestId('omp-platform-table')
    .locator('tr', { hasText: shop })
    .first();
  await expect(row).toBeVisible();
  return row;
}

test.describe('第 64 轮 · OMP 平台连接管理面', () => {
  test('登记七平台选项、待授权行与未配置凭证明示', async ({ page }) => {
    await gotoPlatformTab(page);
    const shop = `r64ui-${RUN.toLowerCase()}-a.myshopify.com`;

    // 登记弹窗平台下拉含排期七平台。
    await page.getByTestId('omp-platform-create').click();
    await expect(page.getByTestId('omp-platform-create-dialog')).toBeVisible();
    const options = await openSelectOptions(page, 'omp-platform-create-platform-select');
    for (const label of ['Shopify', 'TikTok Shop', 'eBay', 'Amazon', 'Walmart', 'Temu', 'Shopline']) {
      await expect(options.filter({ hasText: label }).first()).toBeVisible();
    }
    await page.keyboard.press('Escape');
    await page.getByTestId('omp-platform-create-cancel').click();
    await expect(page.getByTestId('omp-platform-create-dialog')).toBeHidden();

    // 登记 Shopify 店铺 → 待授权、库存未启用，未授权同步动作禁用。
    const row = await createShopViaUi(page, shop);
    await expect(row).toContainText('Shopify');
    await expect(row).toContainText('待授权');
    await expect(row).toContainText('未启用');
    await expect(row.locator('[data-testid^="omp-platform-pull-"]')).toBeDisabled();
    await expect(row.locator('[data-testid^="omp-platform-push-"]')).toBeDisabled();
    await expect(row.locator('[data-testid^="omp-platform-confirm-shipment-"]')).toBeDisabled();
    await expect(row.locator('[data-testid^="omp-platform-authorize-"]')).toBeEnabled();

    // 发起授权：应用凭证未配置明示错误原文落页内错误区，行仍待授权。
    await row.locator('[data-testid^="omp-platform-authorize-"]').click();
    const error = page.getByTestId('omp-integration-error');
    await expect(error).toBeVisible();
    await expect(error).toContainText('PLATFORM_NOT_CONFIGURED');
    await expect(error).toContainText('未配置');
    await expect(row).toContainText('待授权');
  });

  test('同步设置守卫、映射维护、同步记录与解绑', async ({ page }) => {
    await gotoPlatformTab(page);
    const shop = `r64ui-${RUN.toLowerCase()}-b.myshopify.com`;
    const row = await createShopViaUi(page, shop);

    // 同步设置：比例输入上限 1000 前端钳制（后端越界 400 守卫
    // 归 Cucumber R64-03）；改 50 保存落行呈现。
    await row.locator('[data-testid^="omp-platform-settings-"]').click();
    await expect(page.getByTestId('omp-platform-settings-dialog')).toBeVisible();
    await page.getByTestId('omp-platform-settings-inventory-switch').click();
    await fillByTestId(page, 'omp-platform-settings-ratio-input', '1001');
    const ratioInput = page.getByTestId('omp-platform-settings-ratio-input').locator('input').first();
    await ratioInput.blur();
    await expect(ratioInput).toHaveValue('1000');
    await fillByTestId(page, 'omp-platform-settings-ratio-input', '50');
    await page.getByTestId('omp-platform-settings-submit').click();
    await expect(page.getByTestId('omp-platform-settings-dialog')).toBeHidden();
    await expect(row).toContainText('50%');

    // 映射维护：SKU 映射（无产品待审核呈现）+ 位置映射落表。
    await row.locator('[data-testid^="omp-platform-mappings-"]').click();
    await expect(page.getByTestId('omp-platform-mappings-dialog')).toBeVisible();
    const platSku = `R64UI-SKU-${RUN}`;
    await fillByTestId(page, 'omp-platform-sku-mapping-sku-input', platSku);
    await page.getByTestId('omp-platform-sku-mapping-submit').click();
    await expect(page.getByTestId('omp-platform-sku-mapping-table')).toContainText(platSku);
    await fillByTestId(
      page, 'omp-platform-location-mapping-id-input', 'gid://shopify/Location/9');
    await selectOptionByTestId(
      page, 'omp-platform-location-mapping-warehouse-select', SEED_WAREHOUSE_CODE);
    await page.getByTestId('omp-platform-location-mapping-submit').click();
    await expect(page.getByTestId('omp-platform-location-mapping-table'))
      .toContainText('gid://shopify/Location/9');
    await page.getByTestId('omp-platform-mappings-close').click();
    await expect(page.getByTestId('omp-platform-mappings-dialog')).toBeHidden();

    // 同步记录弹窗可开（本行尚无运行记录时表呈现不报错）。
    await row.locator('[data-testid^="omp-platform-runs-"]').click();
    await expect(page.getByTestId('omp-platform-runs-dialog')).toBeVisible();
    await expect(page.getByTestId('omp-platform-runs-table')).toBeVisible();
    await page.getByTestId('omp-platform-runs-close').click();
    await expect(page.getByTestId('omp-platform-runs-dialog')).toBeHidden();

    // 解绑确认框（A14 testid 约定）→ 已解绑，授权/解绑禁用。
    await row.locator('[data-testid^="omp-platform-disconnect-"]').click();
    await expect(page.getByTestId('omp-platform-disconnect-dialog')).toBeVisible();
    await page.getByTestId('omp-platform-disconnect-dialog-confirm').click();
    await expect(row).toContainText('已解绑');
    await expect(row.locator('[data-testid^="omp-platform-authorize-"]')).toBeDisabled();
    await expect(row.locator('[data-testid^="omp-platform-disconnect-"]')).toBeDisabled();
  });
});
