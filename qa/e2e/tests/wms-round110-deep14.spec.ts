import { expect, test } from '@playwright/test';
import { createClaimPageFixture } from '../lib/api';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';

/**
 * 第 110 轮 · 深挖十四轮页面腿（frontend §110）：
 * 到仓扫描认领台账分页控件呈现总数，翻第二页服务端重拉换行。
 */

test.describe('第 110 轮 · 认领台账分页', () => {
  test('分页控件总数与翻页换行', async ({ page }) => {
    const { prefix } = await createClaimPageFixture();
    await loginAsEmployee(page, 'wms', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/inbound/arrival-scan');
    const table = page.getByTestId('wms-arrival-scan-table');
    await expect(table).toBeVisible();
    const pagination = page.getByTestId('wms-arrival-scan-claims-pagination');
    await expect(pagination).toBeVisible();
    await expect(pagination).toContainText(/共\s*\d+\s*条/);
    // 默认每页 50，切换 10 条/页后总数 ≥12 必有第二页
    await pagination.locator('.el-select').click();
    await page.getByRole('option', { name: '10条/页' }).click();
    await expect(pagination.locator('.btn-next')).toBeEnabled();
    const firstPageText = await table.innerText();
    await pagination.locator('.btn-next').click();
    await expect
      .poll(async () => table.innerText(), { timeout: 15000 })
      .not.toBe(firstPageText);
    await expect(page.getByTestId('wms-arrival-scan-error')).toHaveCount(0);
    expect(prefix.length).toBeGreaterThan(0);
  });
});
