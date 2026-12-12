import { expect, test, type Page } from '@playwright/test';
import { EMPLOYEE, SEED_WAREHOUSE_CODE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { closeSelectDropdown, fillByTestId, openSelectOptions, selectOptionByTestId } from '../lib/ui';

/**
 * B10 第二批 · G3 WMS 入库/库存页面复核（2026-12-12 转化）。
 *
 * ① TC-WP03-006 目标库位选择器腿：「移入次品区自动转次品」等内核事实
 *    已由 Cucumber wp03-inventory 转化，本腿只补页面呈现口径——移库页
 *    目标库位选择器只列可用库位。曾发现缺陷 D-49-01（S2：菜单有
 *    移库、WMS 无 /internal/transfer 路由落占位页），Frontend 建页
 *    后第 51 轮去 fixme 真浏览器复跑销项（目标库位选择器
 *    wms-transfer-target-location-select，只列启用库位）。
 * ② 异常件队列页全量（规格 §10.1 异常必有落点）：登记（落点必填、
 *    库位选择器只列启用库位）→ 入队回显 → 详情抽屉留痕 → 类型/状态
 *    筛选 → 确认处置（EXC_RESTORED）→ 未出清队列消失、已出清回读。
 *    REST 腿已由 Cucumber exception-disposition 卷转化，本文件钉页面链。
 * 定位一律 data-testid；下拉选项以数据键（库位 code / 状态 code）选定。
 */

async function registerException(page: Page, trackingNo: string): Promise<void> {
  await page.goto('/#/outbound/exceptions');
  await expect(page.getByTestId('wms-exceptions-table')).toBeVisible();
  await page.getByTestId('wms-exceptions-register').click();
  await expect(page.getByTestId('wms-exceptions-register-dialog')).toBeVisible();
  // 落点库位选择器只列启用库位：种子正品/次品库位在列（停用库位排除的
  // 夹具腿受「不在种子仓新建库位」纪律约束未造，见第 49 轮报告登记）。
  const options = await openSelectOptions(page, 'wms-exceptions-register-location-select');
  const optionTexts = await options.allTextContents();
  expect(optionTexts.some((t) => t.includes(`${SEED_WAREHOUSE_CODE}-KW01`))).toBe(true);
  expect(optionTexts.some((t) => t.includes(`${SEED_WAREHOUSE_CODE}-KW02`))).toBe(true);
  await closeSelectDropdown(page);
  await selectOptionByTestId(
    page,
    'wms-exceptions-register-location-select',
    `${SEED_WAREHOUSE_CODE}-KW01`,
  );
  await fillByTestId(page, 'wms-exceptions-register-tracking-input', trackingNo);
  await page.getByTestId('wms-exceptions-register-confirm').click();
  await expect(page.getByTestId('wms-exceptions-register-dialog')).toBeHidden();
  await expect(page.getByTestId('wms-exceptions-table')).toContainText(trackingNo);
}

test.describe('B10 G3 · WMS 入库/库存页面复核', () => {
  test.beforeEach(async ({ page }) => {
    await loginAsEmployee(page, 'wms', EMPLOYEE.account, EMPLOYEE.password);
  });

  // D-49-01 销项（第 51 轮）：移库页已建，目标库位选择器只列启用库位、
  // 不含系统虚拟位，原断言不变真浏览器复跑。
  test('TC-WP03-006 移库目标库位选择器只列可用库位', async ({ page }) => {
    await page.goto('/#/internal/transfer');
    const selector = page.getByTestId('wms-transfer-target-location-select');
    await expect(selector).toBeVisible();
    const options = await openSelectOptions(page, 'wms-transfer-target-location-select');
    const optionTexts = await options.allTextContents();
    expect(optionTexts.some((t) => t.includes(`${SEED_WAREHOUSE_CODE}-KW01`))).toBe(true);
    expect(optionTexts.some((t) => t.includes('Virtual_Location'))).toBe(false);
    await closeSelectDropdown(page);
  });

  test('异常件队列：登记入队 → 详情留痕 → 处置出清回读', async ({ page }) => {
    const trackingNo = `B10G3-${Date.now().toString(36).toUpperCase()}`;
    await registerException(page, trackingNo);

    // 详情抽屉：单据 + 登记留痕回显（异常必有落点、处置全程留痕）。
    const row = page
      .getByTestId('wms-exceptions-table')
      .locator('tr', { hasText: trackingNo })
      .first();
    await row.locator('[data-testid^="wms-exceptions-row-detail-"]').click();
    const drawer = page.getByTestId('wms-exceptions-detail-drawer');
    await expect(drawer).toBeVisible();
    await expect(drawer).toContainText(trackingNo);
    await expect(page.getByTestId('wms-exceptions-detail-actions-table')).toBeVisible();
    await page.keyboard.press('Escape');
    await expect(drawer).toBeHidden();

    // 确认处置：选项由 EXCEPTION_PARCEL 面配置集动态下发（四内置态），
    // 选 EXC_RESTORED（移除异常恢复）确认后关闭。
    await row.locator('[data-testid^="wms-exceptions-row-disposition-"]').click();
    await expect(page.getByTestId('wms-exceptions-disposition-dialog')).toBeVisible();
    for (const code of ['EXC_TO_DEFECTIVE', 'EXC_RETURNED', 'EXC_DISPOSE', 'EXC_RESTORED']) {
      await expect(page.getByTestId(`wms-exceptions-disposition-option-${code}`)).toBeVisible();
    }
    await page.getByTestId('wms-exceptions-disposition-option-EXC_RESTORED').click();
    await page.getByTestId('wms-exceptions-disposition-confirm').click();
    await expect(page.getByTestId('wms-exceptions-disposition-dialog')).toBeHidden();

    // 出清口径：未出清（默认筛选）队列不再含该件；切已出清回读在册。
    await expect(page.getByTestId('wms-exceptions-table')).not.toContainText(trackingNo);
    await selectOptionByTestId(page, 'wms-exceptions-status-filter', '已出清');
    await expect(page.getByTestId('wms-exceptions-table')).toContainText(trackingNo);
  });

  test('异常件队列：类型筛选互不串扰', async ({ page }) => {
    const trackingNo = `B10G3F-${Date.now().toString(36).toUpperCase()}`;
    await registerException(page, trackingNo);
    // 登记类型默认 DAMAGED（破损）：筛缺货不含、筛破损含。
    await selectOptionByTestId(page, 'wms-exceptions-type-filter', '缺货');
    await expect(page.getByTestId('wms-exceptions-table')).not.toContainText(trackingNo);
    await selectOptionByTestId(page, 'wms-exceptions-type-filter', '破损');
    await expect(page.getByTestId('wms-exceptions-table')).toContainText(trackingNo);
  });

  test('异常件登记：未选落点库位被拦截不入队', async ({ page }) => {
    const trackingNo = `B10G3X-${Date.now().toString(36).toUpperCase()}`;
    await page.goto('/#/outbound/exceptions');
    await expect(page.getByTestId('wms-exceptions-table')).toBeVisible();
    await page.getByTestId('wms-exceptions-register').click();
    await expect(page.getByTestId('wms-exceptions-register-dialog')).toBeVisible();
    await fillByTestId(page, 'wms-exceptions-register-tracking-input', trackingNo);
    await page.getByTestId('wms-exceptions-register-confirm').click();
    // 落点必填校验原文落弹窗错误区，弹窗不关、队列无此件。
    await expect(page.getByTestId('wms-exceptions-register-error')).toBeVisible();
    await expect(page.getByTestId('wms-exceptions-register-dialog')).toBeVisible();
    await page.getByTestId('wms-exceptions-register-cancel').click();
    await expect(page.getByTestId('wms-exceptions-table')).not.toContainText(trackingNo);
  });
});
