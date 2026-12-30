import { expect, test } from '@playwright/test';
import { createSeedOutboundDraft, submitSeedOutboundOrder } from '../lib/api';
import { EMPLOYEE, SEED_CUSTOMER_CODE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { fillByTestId, trySelectFirstOptionByTestId } from '../lib/ui';

/**
 * E2E 覆盖补齐：WMS 出库待处理/拣货/复核/称重此前零或仅冒烟覆盖。
 * 造景经 REST 提交一单种子出库（只造状态），断言与操作全走页面点击：
 * 待处理列表回显 → 客户筛选 → 展开明细行 → 页签切换；
 * 拣货/复核/称重页导航到达 + 控件呈现 + 无错误区。
 * 登记：待处理页「批量生成手工波次」real 模式禁用（页面明示留下轮），
 * 本卷断言其禁用态，不冒充已接线。
 */

test.describe('E2E覆盖 · WMS 出库链真实点击流', () => {
  test('待处理列表筛选/展开明细/页签切换', async ({ page }) => {
    test.setTimeout(120_000);
    const draft = await createSeedOutboundDraft();
    await submitSeedOutboundOrder(draft.id);
    await loginAsEmployee(page, 'wms', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/outbound/pending');
    const table = page.getByTestId('wms-outbound-pending-table');
    await expect(table).toBeVisible();
    await expect(table).toContainText(SEED_CUSTOMER_CODE);
    await expect(page.getByTestId('wms-outbound-pending-error')).toHaveCount(0);
    // 客户筛选：不存在客户 → 空表；种子客户 → 回显
    await fillByTestId(page, 'wms-outbound-pending-customer-filter', 'NO-SUCH-CUST');
    await expect(table).not.toContainText(SEED_CUSTOMER_CODE);
    await fillByTestId(page, 'wms-outbound-pending-customer-filter', SEED_CUSTOMER_CODE);
    await expect(table).toContainText(SEED_CUSTOMER_CODE);
    // 展开首行明细（expand 列点击）
    await table.locator('.el-table__expand-icon').first().click();
    await expect(table.locator('[data-testid^="wms-outbound-pending-detail-lines-"]').first()).toBeVisible();
    // 建波按钮 real 模式禁用明示（登记缺口，不冒充）
    await expect(page.getByTestId('wms-outbound-pending-batch-wave')).toBeDisabled();
    // 页签切换到已出库再切回
    await page.locator('#tab-shipped').click();
    await expect(table).toBeVisible();
    await page.locator('#tab-all').click();
    await expect(table).toContainText(SEED_CUSTOMER_CODE);
  });

  test('拣货/复核/称重页导航与控件呈现', async ({ page }) => {
    await loginAsEmployee(page, 'wms', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/outbound/picking');
    await expect(page.getByTestId('wms-picking-table')).toBeVisible();
    await expect(page.getByTestId('wms-picking-wave-select')).toBeVisible();
    await expect(page.getByTestId('wms-picking-error')).toHaveCount(0);
    await page.goto('/#/outbound/review');
    await expect(page.getByTestId('wms-review-order-select')).toBeVisible();
    // 选一单待复核订单后扫码区呈现（真实点击选单）
    if (await trySelectFirstOptionByTestId(page, 'wms-review-order-select')) {
      await expect(page.getByTestId('wms-review-scan-input')).toBeVisible();
      await expect(page.getByTestId('wms-review-table')).toBeVisible();
    } else {
      await page.keyboard.press('Escape');
    }
    await expect(page.getByTestId('wms-review-error')).toHaveCount(0);
    await page.goto('/#/outbound/weighing');
    await expect(page.getByTestId('wms-weigh-pack-order-select')).toBeVisible();
    if (await trySelectFirstOptionByTestId(page, 'wms-weigh-pack-order-select')) {
      await expect(page.getByTestId('wms-weigh-pack-table')).toBeVisible();
    } else {
      await page.keyboard.press('Escape');
    }
    await expect(page.getByTestId('wms-weigh-pack-error')).toHaveCount(0);
    await page.goto('/#/outbound/interception');
    await expect(page.getByTestId('wms-interception-table')).toBeVisible();
    await expect(page.getByTestId('wms-interception-error')).toHaveCount(0);
  });
});
