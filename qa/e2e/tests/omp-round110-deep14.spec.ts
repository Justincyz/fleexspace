import { expect, test } from '@playwright/test';
import { createPendingProductFixture } from '../lib/api';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';

/**
 * 第 110 轮 · 深挖十四轮页面腿（frontend §110）：
 * OMP 产品审核待审队列尺寸/重量/体积重列消费目录字段
 * （30×20×10、1.5kg、体积重 30*20*10/5000=1.20），
 * 旧「不在目录面内」注记退役。
 */

test.describe('第 110 轮 · 产品审核尺寸列', () => {
  test('待审产品尺寸重量体积重呈现', async ({ page }) => {
    const { sku } = await createPendingProductFixture();
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/product/review');
    const table = page.getByTestId('omp-product-review-table');
    await expect(table).toBeVisible();
    await expect(table).toContainText(sku);
    const row = table.locator('tr', { hasText: sku });
    await expect(row).toContainText('30×20×10');
    await expect(row).toContainText('1.5');
    await expect(row).toContainText('1.20');
    await expect(page.locator('body')).not.toContainText('尺寸/重量/申报价不在目录面内');
    await expect(page.getByTestId('omp-product-review-load-error')).toHaveCount(0);
  });
});
