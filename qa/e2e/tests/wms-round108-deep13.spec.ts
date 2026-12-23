import { expect, test } from '@playwright/test';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';

/**
 * 第 108 轮 · 深挖十三轮页面腿（frontend §106），第 109 轮适配：
 * 11 个 WMS 工作站页已逐页 real 接线（frontend §107/§108/§109），
 * real 明示条全数退役——逐页断言明示条不存在、台账表呈现、
 * 错误区无（真数据/空态，不再演示数据假成功）。
 */

const PAGES: Array<{ path: string; note: string; table: string; error: string }> = [
  { path: '/inbound/arrival-scan', note: 'wms-arrival-scan-real-note', table: 'wms-arrival-scan-table', error: 'wms-arrival-scan-error' },
  { path: '/internal/destroy', note: 'wms-destroy-real-note', table: 'wms-destroy-table', error: 'wms-destroy-error' },
  { path: '/outbound/interception', note: 'wms-interception-real-note', table: 'wms-interception-table', error: 'wms-interception-error' },
  { path: '/master/zones', note: 'wms-master-data-real-note', table: 'wms-master-data-zones-table', error: 'wms-master-data-error' },
  { path: '/inbound/new-product', note: 'wms-new-product-real-note', table: 'wms-new-product-table', error: 'wms-new-product-error' },
  { path: '/outbound/picking', note: 'wms-picking-real-note', table: 'wms-picking-table', error: 'wms-picking-error' },
  { path: '/inbound/putaway', note: 'wms-putaway-real-note', table: 'wms-putaway-table', error: 'wms-putaway-error' },
  { path: '/outbound/quick', note: 'wms-quick-outbound-real-note', table: 'wms-quick-outbound-table', error: 'wms-quick-outbound-error' },
  { path: '/outbound/review', note: 'wms-review-real-note', table: 'wms-review-order-select', error: 'wms-review-error' },
  { path: '/outbound/waves', note: 'wms-waves-real-note', table: 'wms-wave-table', error: 'wms-waves-error' },
  { path: '/outbound/weighing', note: 'wms-weigh-pack-real-note', table: 'wms-weigh-pack-order-select', error: 'wms-weigh-pack-error' },
];

test.describe('第 108 轮 · WMS 十一页接线后口径（109 适配）', () => {
  test('十一工作站页明示条退役台账真呈现无错误', async ({ page }) => {
    await loginAsEmployee(page, 'wms', EMPLOYEE.account, EMPLOYEE.password);
    for (const { path, note, table, error } of PAGES) {
      await page.goto(`/#${path}`);
      await expect(page.getByTestId(table), `${path} 台账表应呈现`).toBeVisible();
      await expect(page.getByTestId(note), `${path} 明示条应退役`).toHaveCount(0);
      await expect(page.getByTestId(error), `${path} 不应有错误区`).toHaveCount(0);
    }
  });
});
