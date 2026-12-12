import { expect, test } from '@playwright/test';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { closeSelectDropdown, fillByTestId, openSelectOptions, selectOptionByTestId } from '../lib/ui';

/**
 * B10 第一批 · G2 WMS 处置簇页面复核（2026-12-12 转化）。
 *
 * 依据 = D0010 动态处置状态集（退货面初始三态 全新→入库 /
 * 无原则性破坏→返修商家 / 无法返修→弃置，状态可扩展、非写死枚举）
 * + 规格 §10.1 异常必有落点。REST 腿已由 Cucumber wp03-disposition /
 * exception-disposition 卷转化，本文件补页面级三面：
 * ① 处置状态配置页：两适用面筛选互不串扰 + 自定义状态经页面新增
 *    并停用（动态可扩展的页面证据）；
 * ② 次品弃置单面：种子次品行发起申请——未二次确认被原文拦截、
 *    确认后入待审批队列、驳回后库存不动（队列状态回读）；
 * ③ 退件次品处置面：处置状态下拉由配置集动态下发，选返修商家
 *    出现去向必填、选弃置出现销毁三段链面板（落点随状态切换）。
 * 定位一律 data-testid；下拉选项以数据键（状态 code / SKU）选定。
 */

test.describe('B10 G2 · WMS 处置簇页面复核', () => {
  test.beforeEach(async ({ page }) => {
    await loginAsEmployee(page, 'wms', EMPLOYEE.account, EMPLOYEE.password);
  });

  test('处置状态配置：两适用面筛选互不串扰', async ({ page }) => {
    await page.goto('/#/internal/disposition-states');
    await expect(page.getByTestId('wms-disposition-states-table')).toBeVisible();
    // 退货面：D0010 初始三态在册，异常件面内置态不在册。
    await selectOptionByTestId(page, 'wms-disposition-states-scope-filter', '退货处置面');
    for (const code of ['BRAND_NEW', 'REPAIR_RETURN', 'DISPOSE']) {
      await expect(page.getByTestId(`wms-disposition-states-row-edit-${code}`)).toBeVisible();
    }
    await expect(page.getByTestId('wms-disposition-states-row-edit-EXC_TO_DEFECTIVE')).toHaveCount(0);
    // 异常件面：内置四态在册，退货面三态不在册。
    await selectOptionByTestId(page, 'wms-disposition-states-scope-filter', '异常件处置面');
    for (const code of ['EXC_TO_DEFECTIVE', 'EXC_RETURNED', 'EXC_DISPOSE', 'EXC_RESTORED']) {
      await expect(page.getByTestId(`wms-disposition-states-row-edit-${code}`)).toBeVisible();
    }
    await expect(page.getByTestId('wms-disposition-states-row-edit-BRAND_NEW')).toHaveCount(0);
  });

  test('处置状态配置：自定义状态经页面新增并可停用（动态状态集）', async ({ page }) => {
    const code = `B10_STATE_${Date.now().toString(36).toUpperCase()}`;
    await page.goto('/#/internal/disposition-states');
    await expect(page.getByTestId('wms-disposition-states-table')).toBeVisible();
    await page.getByTestId('wms-disposition-states-create').click();
    await expect(page.getByTestId('wms-disposition-state-create-dialog')).toBeVisible();
    await fillByTestId(page, 'wms-disposition-state-create-code-input', code);
    await fillByTestId(page, 'wms-disposition-state-create-name-input', 'B10 页面新增态');
    // 适用面/落点动作/适用部分取表单默认（退货面 · 入库次品区 · 次品部分）。
    await page.getByTestId('wms-disposition-state-create-confirm').click();
    await expect(page.getByTestId(`wms-disposition-states-row-edit-${code}`)).toBeVisible();
    // 停用：开关翻转后回读为关（停用态不可选的服务端腿已由 Cucumber 钉）。
    const toggle = page.getByTestId(`wms-disposition-states-row-enabled-${code}`);
    await expect(toggle.locator('input')).toBeChecked();
    await toggle.click();
    await expect(toggle.locator('input')).not.toBeChecked();
  });

  test('次品弃置单：未二次确认拦截 → 确认入队 → 驳回落点', async ({ page }) => {
    await page.goto('/#/internal/disposition');
    await expect(page.getByTestId('wms-disposition-queue-table')).toBeVisible();
    // 选种子次品行（DEV-SKU-DEFECT 次品 ×5，DevSeedRunner 夹具）。
    await selectOptionByTestId(page, 'wms-disposition-apply-row-select', 'DEV-SKU-DEFECT');
    await fillByTestId(page, 'wms-disposition-apply-destination-input', 'B10 页面核验弃置去向');
    // 未勾二次确认提交：原文拦截，不建单。
    await page.getByTestId('wms-disposition-apply-submit').click();
    await expect(page.getByTestId('wms-disposition-apply-error')).toContainText(
      'DESTRUCTION_APPROVAL_REQUIRED',
    );
    // 勾选确认后提交：入待审批队列，结果回显 DSP 单号。
    await page.getByTestId('wms-disposition-apply-confirm-checkbox').click();
    await page.getByTestId('wms-disposition-apply-submit').click();
    const result = page.getByTestId('wms-disposition-apply-result');
    await expect(result).toBeVisible();
    const docNo = (await result.textContent())?.match(/DSP[0-9A-Z]+/)?.[0];
    expect(docNo, '弃置结果应回显 DSP 单号').toBeTruthy();
    // 队列行在册且可驳回；驳回后以已驳回状态筛选回读（库存不动的账本腿
    // 已由 Cucumber wp03-disposition 钉，本例钉页面队列落点）。
    await expect(page.getByTestId(`wms-disposition-row-reject-${docNo}`)).toBeVisible();
    await page.getByTestId(`wms-disposition-row-reject-${docNo}`).click();
    await selectOptionByTestId(page, 'wms-disposition-queue-status-select', '已驳回');
    await page.getByTestId('wms-disposition-queue-query').click();
    await expect(page.getByTestId(`wms-disposition-row-detail-${docNo}`)).toBeVisible();
    await expect(page.getByTestId(`wms-disposition-row-reject-${docNo}`)).toHaveCount(0);
  });

  test('退件次品处置面：状态下拉动态下发，落点随状态切换', async ({ page }) => {
    await page.goto('/#/returns/defective');
    await expect(page.getByTestId('wms-returns-defective-state-select')).toBeVisible();
    // 返修商家（REPAIR_RETURN）：去向必填输入出现（处置必有落点）。
    await selectOptionByTestId(page, 'wms-returns-defective-state-select', 'REPAIR_RETURN');
    await expect(page.getByTestId('wms-returns-defective-destination-input')).toBeVisible();
    await expect(page.getByTestId('wms-returns-defective-destroy-panel')).toHaveCount(0);
    // 弃置（DISPOSE）：销毁三段链面板出现（申请二次确认 → 审批 → 执行）。
    await selectOptionByTestId(page, 'wms-returns-defective-state-select', 'DISPOSE');
    await expect(page.getByTestId('wms-returns-defective-destroy-panel')).toBeVisible();
    await expect(page.getByTestId('wms-returns-defective-destroy-confirm-checkbox')).toBeVisible();
    // 选项集口径：仅退货面启用且适用次品部分——正品部分态（BRAND_NEW）
    // 与异常件面态（EXC_*）不入列（两面子集互不串扰，页面实测）。
    const options = await openSelectOptions(page, 'wms-returns-defective-state-select');
    const optionTexts = await options.allTextContents();
    expect(optionTexts.some((t) => t.includes('REPAIR_RETURN'))).toBe(true);
    expect(optionTexts.some((t) => t.includes('BRAND_NEW'))).toBe(false);
    expect(optionTexts.some((t) => t.includes('EXC_'))).toBe(false);
    await closeSelectDropdown(page);
  });
});
