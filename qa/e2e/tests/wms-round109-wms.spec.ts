import { expect, test } from '@playwright/test';
import { createClaimFixture } from '../lib/api';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';

/**
 * 第 109 轮 · WMS 工作站页接线页面腿（frontend §107/§108/§109）：
 * ① 到仓扫描认领台账走真列表——REST 预置的既有认领单刷新后呈现
 *    （非本次会话创建回读，§139 前不可见）；
 * ② 基础数据产品目录尺寸重量回读——种子 DEV-SKU-001 呈现尺寸，
 *    不再「目录未返回」；
 * ③ 波次/上架真列表页台账呈现且无错误区。
 * 十二页 real 明示条退役断言在 wms/omp-round108-deep13 适配腿。
 */

test.describe('第 109 轮 · WMS 接线真列表页面', () => {
  test('到仓扫描既有认领台账真列表回读', async ({ page }) => {
    const { trackingNo } = await createClaimFixture();
    await loginAsEmployee(page, 'wms', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/inbound/arrival-scan');
    await expect(page.getByTestId('wms-arrival-scan-table')).toBeVisible();
    await expect(page.getByTestId('wms-arrival-scan-table')).toContainText(trackingNo);
    await expect(page.getByTestId('wms-arrival-scan-error')).toHaveCount(0);
    await page.reload();
    await expect(page.getByTestId('wms-arrival-scan-table')).toContainText(trackingNo);
  });

  test('基础数据产品目录尺寸重量回读', async ({ page }) => {
    await loginAsEmployee(page, 'wms', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/master/zones');
    await page.getByRole('tab', { name: /产品/ }).click();
    const products = page.getByTestId('wms-master-data-products-table');
    await expect(products).toBeVisible();
    await expect(products).toContainText('DEV-SKU-001');
    await expect(products).not.toContainText('目录未返回');
    await expect(page.getByTestId('wms-master-data-error')).toHaveCount(0);
  });

  test('波次与上架真列表台账呈现无错误', async ({ page }) => {
    await loginAsEmployee(page, 'wms', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/outbound/waves');
    await expect(page.getByTestId('wms-wave-table')).toBeVisible();
    await expect(page.getByTestId('wms-waves-error')).toHaveCount(0);
    await page.goto('/#/inbound/putaway');
    await expect(page.getByTestId('wms-putaway-table')).toBeVisible();
    await expect(page.getByTestId('wms-putaway-error')).toHaveCount(0);
  });
});
