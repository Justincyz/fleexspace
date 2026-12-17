import { expect, test } from '@playwright/test';
import {
  integrationAdminFixture,
  openIntegrationConnectionFixture,
  pushSignedOrderFixture,
} from '../lib/api';
import { loginAsEmployee } from '../lib/login';

/**
 * 第 77 轮 · OMP 批量操作面页面腿（frontend/README §83）：
 * 订单池勾选（计数呈现、未勾选禁用）→ 批量放行 → 逐单
 * 结果弹窗（共/成功/失败计数 + 逐单落定状态或错误原文），
 * 部分失败不回滚成功单。REST 数据面（去重/上限/出清重放）
 * 归 Cucumber wp10-round77 卷。
 */

const RUN = Date.now().toString(36).toUpperCase();

test.describe('第 77 轮 · 批量操作面', () => {
  test('订单池勾选批量放行：计数、逐单结果弹窗部分失败明示', async ({ page }) => {
    const conn = await openIntegrationConnectionFixture();
    const orderOk = `R77E2E-OK-${RUN}`;
    const orderHeld = `R77E2E-HELD-${RUN}`;
    await pushSignedOrderFixture(conn.appKey, conn.secret, orderOk, [
      { externalSku: 'DEV-SKU-001', qty: 1 },
    ]);
    await pushSignedOrderFixture(conn.appKey, conn.secret, orderHeld, [
      { externalSku: `R77E2E-UNKNOWN-${RUN}`, qty: 1 },
    ]);

    const admin = await integrationAdminFixture();
    await loginAsEmployee(page, 'omp', admin.account, admin.password);
    await page.goto('/#/tools/push-records');
    await expect(page.getByTestId('omp-integration-tabs')).toBeVisible();
    await page
      .getByTestId('omp-integration-tabs')
      .locator('.el-tabs__item', { hasText: '订单池' })
      .first()
      .click();
    await expect(page.getByTestId('omp-integration-pool-table')).toBeVisible();
    await page.getByTestId('omp-integration-pool-refresh').click();

    const batchBtn = page.getByTestId('omp-integration-pool-batch-release');
    await expect(batchBtn).toBeDisabled();
    await expect(page.getByTestId('omp-integration-pool-batch-count')).toContainText('已勾选 0');

    const table = page.getByTestId('omp-integration-pool-table');
    for (const orderNo of [orderOk, orderHeld]) {
      const row = table.locator('tr', { hasText: orderNo }).first();
      await expect(row).toBeVisible();
      await row.locator('.el-checkbox').first().click();
    }
    await expect(page.getByTestId('omp-integration-pool-batch-count')).toContainText('已勾选 2');
    await expect(batchBtn).toBeEnabled();
    await batchBtn.click();

    // 逐单结果弹窗：共 2 / 成功 1 / 失败 1，逐单状态与错误原文。
    await expect(page.getByTestId('omp-integration-batch-result-dialog')).toBeVisible({
      timeout: 30_000,
    });
    const summary = page.getByTestId('omp-integration-batch-result-summary');
    await expect(summary).toContainText('共 2');
    await expect(summary).toContainText('成功 1');
    await expect(summary).toContainText('失败 1');
    const resultTable = page.getByTestId('omp-integration-batch-result-table');
    await expect(resultTable).toContainText('RELEASED');
    await expect(resultTable).toContainText('SKU');
    await page.getByTestId('omp-integration-batch-result-close').click();
    await expect(page.getByTestId('omp-integration-batch-result-dialog')).toBeHidden();

    // 成功单已放行、挂起单未被绕过；勾选已清。
    await expect(table.locator('tr', { hasText: orderOk }).first()).toContainText('已放行');
    await expect(table.locator('tr', { hasText: orderHeld }).first()).not.toContainText('已放行');
    await expect(page.getByTestId('omp-integration-pool-batch-count')).toContainText('已勾选 0');
  });
});
