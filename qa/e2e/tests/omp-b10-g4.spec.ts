import { expect, test } from '@playwright/test';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { fillByTestId, selectOptionByTestId } from '../lib/ui';

/**
 * B10 第二批 · G4 OMP 计费页复核（2026-12-12 转化）。
 *
 * ① 费用项 dispositionAction 输入（D0010 处置计费动作绑定面）：计费变量
 *    选 DISPOSITION_QTY 时「计费动作标识」输入出现且必填——空置保存被
 *    原文拦截（防静默 0 量）；填入后拦截解除（保存链的金额腿已由
 *    Cucumber wp08/wp09 转化，本例钉页面条件呈现与校验落点）。
 * ② TC-WP09-005 账单生成日期选择器「选择今日」腿：规格 §9.1 定案
 *    「账单生成的日期选择只允许选过去日期（实测 UI 怪癖，复刻勿学）」
 *    ——复刻须允许选当日、文本填入须真实更新内部值。曾发现缺陷
 *    D-49-02（S2：应收账单页 mock-only 且无生成日期选择器），
 *    Frontend 接 real + 补日期面后第 51 轮去 fixme 真浏览器复跑
 *    销项（omp-bill-generate-date-picker）。
 * 定位一律 data-testid；下拉选项以数据键（计费变量 code）选定。
 */

test.describe('B10 G4 · OMP 计费页复核', () => {
  test.beforeEach(async ({ page }) => {
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
  });

  test('费用项：DISPOSITION_QTY 时 dispositionAction 输入出现、必填拦截、保存回读', async ({
    page,
  }) => {
    const feeName = `B10G4处置费${Date.now().toString(36)}`;
    await page.goto('/#/pricing/fees');
    await expect(page.getByTestId('omp-pricing-fees-table')).toBeVisible();
    await page.getByTestId('omp-pricing-fee-create').click();
    await expect(page.getByTestId('omp-pricing-fee-dialog')).toBeVisible();
    // 默认计费变量（件数）下无计费动作标识输入。
    await expect(page.getByTestId('omp-pricing-fee-disposition-action-input')).toHaveCount(0);
    await fillByTestId(page, 'omp-pricing-fee-name-input', feeName);
    await selectOptionByTestId(page, 'omp-pricing-fee-billing-variable-select', 'DISPOSITION_QTY');
    await expect(page.getByTestId('omp-pricing-fee-disposition-action-input')).toBeVisible();
    // 空置保存：必填拦截、弹窗不关（防静默 0 量，D0010 绑定面）。
    await page.getByTestId('omp-pricing-fee-dialog-confirm').click();
    await expect(page.getByTestId('omp-pricing-fee-dialog')).toBeVisible();
    // 填入处置计费动作后保存：真 REST 落库，列表回读名称 + 动作标识。
    await fillByTestId(page, 'omp-pricing-fee-disposition-action-input', 'DISPOSED_QTY');
    await page.getByTestId('omp-pricing-fee-dialog-confirm').click();
    await expect(page.getByTestId('omp-pricing-fee-dialog')).toBeHidden();
    const row = page
      .getByTestId('omp-pricing-fees-table')
      .locator('tr', { hasText: feeName })
      .first();
    await expect(row).toBeVisible();
    await expect(row).toContainText('DISPOSED_QTY');
    // 条件呈现：再开新建切回件数，输入随计费变量消失（不残留呈现）。
    await page.getByTestId('omp-pricing-fee-create').click();
    await selectOptionByTestId(page, 'omp-pricing-fee-billing-variable-select', 'DISPOSITION_QTY');
    await expect(page.getByTestId('omp-pricing-fee-disposition-action-input')).toBeVisible();
    await selectOptionByTestId(page, 'omp-pricing-fee-billing-variable-select', '件数');
    await expect(page.getByTestId('omp-pricing-fee-disposition-action-input')).toHaveCount(0);
    await page.getByTestId('omp-pricing-fee-dialog-cancel').click();
    await expect(page.getByTestId('omp-pricing-fee-dialog')).toBeHidden();
  });

  // D-49-02 销项（第 51 轮）：账单页已接 real + 生成日期面，允许选今日 +
  // 文本填入更新内部值，原断言不变真浏览器复跑。
  test('TC-WP09-005 账单生成日期选择器允许选择今日', async ({ page }) => {
    await page.goto('/#/finance/bills');
    await expect(page.getByTestId('omp-bill-table')).toBeVisible();
    const picker = page.getByTestId('omp-bill-generate-date-picker');
    await expect(picker).toBeVisible();
    const today = new Date();
    const yyyy = today.getFullYear();
    const mm = String(today.getMonth() + 1).padStart(2, '0');
    const dd = String(today.getDate()).padStart(2, '0');
    await fillByTestId(page, 'omp-bill-generate-date-picker', `${yyyy}-${mm}-${dd}`);
    await page.keyboard.press('Enter');
    // 文本填入须真实更新内部值（领星缺陷为只改显示，复刻勿学）。
    await expect(picker.locator('input').first()).toHaveValue(`${yyyy}-${mm}-${dd}`);
  });
});
