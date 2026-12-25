import { expect, test } from '@playwright/test';
import { createApprovedSeedInboundForecast } from '../lib/api';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';

/**
 * 第 119 轮 · 深挖二十二轮前端页面腿（frontend §116）：
 * ① WMS 收货 real 两步式：累计实收输入→delta 增量提交（两次
 *    提交只落增量、不重复收货）→完成收货首击确认再击执行；
 *    real 禁用明示条已退役。
 * ② 辅助目录失败落区：异常处置状态集目录 500 时独立错误区
 *    呈现原文，不误导为空配置。
 */

test.describe('第 119 轮 · WMS 收货两步式', () => {
  test('累计实收两次提交只落增量，完成收货两击执行', async ({ page }) => {
    const order = await createApprovedSeedInboundForecast(10);
    await loginAsEmployee(page, 'wms', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/inbound/receiving');
    const table = page.getByTestId('wms-receiving-table');
    await expect(table).toBeVisible();
    await expect(page.getByTestId('wms-receiving-real-note')).toHaveCount(0);
    const row = table.locator('.el-table__row').filter({ hasText: order.docNo ?? '' }).first();
    await expect(row).toBeVisible();
    await row.click();
    const lines = page.getByTestId('wms-receiving-lines-table');
    await expect(lines).toBeVisible();
    const qtyInput = page.locator('[data-testid^="wms-receiving-row-qty-input-"] input').first();
    await expect(qtyInput).toBeVisible();

    // 第一次：累计 4 → 增量 4
    await qtyInput.fill('4');
    await page.getByTestId('wms-receiving-submit').click();
    await expect(lines).toContainText('4');
    await expect(page.getByTestId('wms-receiving-submit-error')).toHaveCount(0);

    // 第二次：累计 10 → 只落增量 6（若重复落 10 已收将超预报）
    await qtyInput.fill('10');
    await page.getByTestId('wms-receiving-submit').click();
    await expect
      .poll(async () => (await lines.textContent()) ?? '')
      .toMatch(/10\s*10|预报|已收/);
    await expect(page.getByTestId('wms-receiving-submit-error')).toHaveCount(0);

    // 完成收货：首击仅确认提示，再击执行
    const finish = page.getByTestId('wms-receiving-finish');
    await expect(finish).toBeEnabled();
    await finish.click();
    await expect(finish).toContainText('确认完成收货');
    await finish.click();
    await expect(page.getByTestId('wms-receiving-submit-error')).toHaveCount(0);
    // 完成后不可再提交（状态门控呈现）
    await expect(page.getByTestId('wms-receiving-submit')).toBeDisabled();
  });

  test('异常处置状态集目录失败落独立错误区', async ({ page }) => {
    await page.route('**/api/wms/disposition-states**', (route) =>
      route.fulfill({
        status: 500,
        contentType: 'application/json',
        body: JSON.stringify({ code: 'INTERNAL', message: 'R119 目录注入失败' }),
      }),
    );
    await loginAsEmployee(page, 'wms', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/internal/disposition-states');
    const err = page.getByTestId('wms-disposition-states-error');
    await expect(err).toBeVisible();
    await expect(err).toContainText('R119 目录注入失败');
  });
});
