import { expect, test } from '@playwright/test';
import { createTransferFixture } from '../lib/api';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { fillByTestId, selectOptionByTestId } from '../lib/ui';

/**
 * 第 115 轮 · 移库取消接线页面腿（frontend §113，backend §143）：
 * REST 预置在途移库单后走真实页面——
 * ① 滞留筛选：olderThanHours=0 含刚建在途单、=1 不含（服务端查询）；
 * ② 取消动作：行取消 → 确认框 → 结果明示已取消；状态筛选「已取消」
 *    呈现本单且终态行无完成/取消动作。
 * REST 语义（源行恢复/终态 409/冻结拒绝）已由第 114 轮 Cucumber 钉住，
 * 本腿只验页面呈现与动作接线。
 */

test.describe('第 115 轮 · 移库取消/滞留筛选/CANCELLED 呈现', () => {
  test('滞留筛选 0 小时含刚建在途单、1 小时不含', async ({ page }) => {
    const { docNo } = await createTransferFixture();
    await loginAsEmployee(page, 'wms', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/internal/transfer');
    const table = page.getByTestId('wms-transfer-orders-table');
    await expect(table).toBeVisible();
    await expect(table).toContainText(docNo);

    await fillByTestId(page, 'wms-transfer-stale-hours-input', '0');
    await page.getByTestId('wms-transfer-stale-query').click();
    await expect(table).toContainText(docNo);

    await fillByTestId(page, 'wms-transfer-stale-hours-input', '1');
    await page.getByTestId('wms-transfer-stale-query').click();
    await expect(table).not.toContainText(docNo);
    await expect(page.getByTestId('wms-transfer-error')).toHaveCount(0);
  });

  test('页面取消移库后已取消筛选呈现且终态无动作', async ({ page }) => {
    const { id, docNo } = await createTransferFixture();
    await loginAsEmployee(page, 'wms', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/internal/transfer');
    const table = page.getByTestId('wms-transfer-orders-table');
    await expect(table).toContainText(docNo);
    await expect(page.getByTestId(`wms-transfer-row-cancel-${id}`)).toBeVisible();

    await page.getByTestId(`wms-transfer-row-cancel-${id}`).click();
    await expect(page.getByTestId('wms-transfer-cancel-dialog')).toBeVisible();
    await page.getByTestId('wms-transfer-cancel-dialog-confirm').click();
    await expect(page.getByTestId('wms-transfer-result')).toContainText('已取消');
    await expect(page.getByTestId(`wms-transfer-row-cancel-${id}`)).toHaveCount(0);
    await expect(page.getByTestId(`wms-transfer-row-complete-${id}`)).toHaveCount(0);

    await selectOptionByTestId(page, 'wms-transfer-status-filter', '已取消');
    await expect(table).toContainText(docNo);
    await expect(table).toContainText('已取消');
    await expect(page.getByTestId(`wms-transfer-row-cancel-${id}`)).toHaveCount(0);
    await expect(page.getByTestId(`wms-transfer-row-complete-${id}`)).toHaveCount(0);
    await expect(page.getByTestId('wms-transfer-error')).toHaveCount(0);
  });
});
