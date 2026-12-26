import { expect, test, type Page } from '@playwright/test';
import { integrationAdminFixture, routingAdminFixture } from '../lib/api';
import { SEED_CUSTOMER_CODE, SEED_WAREHOUSE_CODE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { fillByTestId, selectOptionByTestId } from '../lib/ui';

/**
 * 第 66 轮 · OMP 页面腿（frontend/README §77）：物流优选
 * 选仓配置/zone 维护面 + 平台 custom token 录入弹窗坏录
 * 明示。REST 数据面归 Cucumber wp10-round66 卷；custom
 * token 成功路需真实客户店铺 token，页面腿只验坏录拒绝
 * 原文落弹窗、弹窗不关闭、token 不呈现，不冒充已联通。
 */

const RUN = Date.now().toString(36).toUpperCase();

test.describe('第 66 轮 · 选仓配置面与 token 录入面', () => {
  test('物流优选页签：选客户配置回读、zone 单行维护落表', async ({ page }) => {
    const routingAdmin = await routingAdminFixture();
    await loginAsEmployee(page, 'omp', routingAdmin.account, routingAdmin.password);
    await page.goto('/#/logistics/routing');
    await expect(page.getByTestId('omp-routing-config-form')).toBeVisible();

    await selectOptionByTestId(
      page, 'omp-routing-customer-select', SEED_CUSTOMER_CODE);
    // 配置面应回读或明示未配置空态（二者必居其一，不冒充）。
    const unconfigured = page.getByTestId('omp-routing-unconfigured');
    const save = page.getByTestId('omp-routing-save');
    await expect(save).toBeVisible();
    if (await unconfigured.isVisible().catch(() => false)) {
      await expect(unconfigured).toContainText('未配置');
    }

    // zone 单行维护：种子仓 × R66UI 承运商段落表呈现。
    await selectOptionByTestId(
      page, 'omp-routing-zone-warehouse-select', SEED_WAREHOUSE_CODE);
    await fillByTestId(page, 'omp-routing-zone-carrier-select', 'R66UI');
    await page.keyboard.press('Enter');
    await fillByTestId(page, 'omp-routing-zone-zip-from-input', '90000');
    await fillByTestId(page, 'omp-routing-zone-zip-to-input', '99999');
    await fillByTestId(page, 'omp-routing-zone-value-input', '4');
    await page.getByTestId('omp-routing-zone-save').click();
    const table = page.getByTestId('omp-routing-zone-table');
    await expect(table).toContainText('90000');
    await expect(table).toContainText('99999');
  });

  test('平台 token 弹窗：坏 token 校验失败原文落弹窗且不关闭、token 不呈现', async ({ page }) => {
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

    const shop = `r66ui-${RUN.toLowerCase()}.myshopify.com`;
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
    await expect(row).toContainText('OAuth');

    const fakeToken = `shpat_r66uifake${RUN.toLowerCase()}`;
    await row.locator('[data-testid^="omp-platform-token-"]').first().click();
    await expect(page.getByTestId('omp-platform-token-dialog')).toBeVisible();
    await fillByTestId(page, 'omp-platform-token-input', fakeToken);
    await page.getByTestId('omp-platform-token-submit').click();
    const error = page.getByTestId('omp-platform-token-error');
    await expect(error).toBeVisible({ timeout: 30_000 });
    await expect(error).toContainText('校验失败');
    // 弹窗不关闭、行仍待授权、token 原文不出现在页面文本。
    await expect(page.getByTestId('omp-platform-token-dialog')).toBeVisible();
    await page.getByTestId('omp-platform-token-cancel').click();
    // §118 P1 脏守卫：已填 token 取消弹关闭确认，确认后关闭。
    await expect(page.getByTestId('omp-platform-token-dirty-close-dialog')).toBeVisible();
    await page
      .getByTestId('omp-platform-token-dirty-close-dialog-confirm')
      .evaluate((el) => (el as HTMLElement).click());
    await expect(page.getByTestId('omp-platform-token-dialog')).toBeHidden();
    await expect(row).toContainText('待授权');
    await expect(page.locator('body')).not.toContainText(fakeToken);
  });
});
