import { expect, test, type Page } from '@playwright/test';
import { createWarehouseFixture, type WarehouseFixture } from '../lib/api';
import { OMS_CUSTOMER, SEED_WAREHOUSE_CODE } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';
import { closeSelectDropdown, openSelectOptions } from '../lib/ui';

/**
 * B10 第三批 · G6 主数据业务下拉（2026-12-12 转化）。
 *
 * TC-WP02-001 页面腿：停用仓不得进业务下拉与 OMS 建单页。
 * REST 双面（OMP/OMS business 只含启用仓）与四建单面服务端守卫
 * 已由 Cucumber wp02 卷转化，本文件钉三处真实页面下拉：
 * ① 转运建单仓库选择器；② 入库列表仓库筛选；③ 异常件仓库筛选。
 * 夹具：经 OMP REST 建一座启用仓 + 一座停用仓作正/反对照，
 * 断言以仓库 code 数据键核对选项集（种子仓恒在列为装配正对照）。
 */

let enabledWarehouse: WarehouseFixture;
let disabledWarehouse: WarehouseFixture;

async function expectBusinessOptions(page: Page, testId: string): Promise<void> {
  const options = await openSelectOptions(page, testId);
  const texts = await options.allTextContents();
  expect(texts.some((t) => t.includes(SEED_WAREHOUSE_CODE))).toBe(true);
  expect(texts.some((t) => t.includes(enabledWarehouse.code))).toBe(true);
  expect(texts.some((t) => t.includes(disabledWarehouse.code))).toBe(false);
  await closeSelectDropdown(page);
}

test.describe('B10 G6 · TC-WP02-001 停用仓不进 OMS 业务下拉', () => {
  test.beforeAll(async () => {
    enabledWarehouse = await createWarehouseFixture('G6ON', true);
    disabledWarehouse = await createWarehouseFixture('G6OFF', false);
  });

  test.beforeEach(async ({ page }) => {
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
  });

  test('TC-WP02-001 转运建单仓库选择器只列启用仓', async ({ page }) => {
    await page.goto('/#/transshipment');
    await expect(page.getByTestId('oms-transshipment-table')).toBeVisible();
    await page.getByTestId('oms-transshipment-create').click();
    await expect(page.getByTestId('oms-transshipment-create-dialog')).toBeVisible();
    await expectBusinessOptions(page, 'oms-transshipment-create-warehouse-select');
    await page.getByTestId('oms-transshipment-create-cancel').click();
  });

  test('TC-WP02-001 入库仓库筛选只列启用仓', async ({ page }) => {
    await page.goto('/#/service/inbound');
    await expect(page.getByTestId('oms-inbound-table')).toBeVisible();
    await expectBusinessOptions(page, 'oms-inbound-filter-warehouse');
  });

  test('TC-WP02-001 异常件仓库筛选只列启用仓', async ({ page }) => {
    await page.goto('/#/service/exception-parcels');
    await expect(page.getByTestId('oms-exception-parcels-table')).toBeVisible();
    await expectBusinessOptions(page, 'oms-exception-parcels-filter-warehouse');
  });
});
