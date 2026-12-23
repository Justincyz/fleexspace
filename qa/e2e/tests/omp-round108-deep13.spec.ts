import { expect, test } from '@playwright/test';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { createFreightGaps2Fixture } from '../lib/api';

/**
 * 第 108 轮 · 深挖十三轮页面腿（frontend §106）：
 * ① OMP 附加费编辑全字段——real 改名/金额/停用 + 新增日期窗与
 * 省州费率子行，保存后刷新重开弹窗逐项回读保持、同 id 恰一行
 * （原地更新落服务端，非新建）；名称清空保存明示拦截不落库。
 * ② OMP 任务中心 real 明示条呈现（演示数据不静默假成功）。
 */

test.describe('第 108 轮 · 深挖十三轮 OMP 附加费全字段与任务中心明示', () => {
  test('附加费全字段编辑保存刷新回读保持，空名拦截', async ({ page }) => {
    const fixture = await createFreightGaps2Fixture();
    const newName = `${fixture.surchargeName}改`;
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/freight/surcharges');
    await expect(page.getByTestId('omp-freight-setup-tabs')).toBeVisible();
    await page.getByRole('tab', { name: '附加费规则' }).click();
    await expect(page.getByTestId('omp-freight-setup-freight-select')).toBeVisible();

    const selectFreight = async () => {
      await page.getByTestId('omp-freight-setup-freight-select').click();
      await page
        .locator('.el-select-dropdown__item:visible', { hasText: fixture.freightName })
        .click();
    };
    await selectFreight();
    const row = page
      .getByTestId('omp-freight-setup-surcharges-table')
      .locator('tr', { hasText: fixture.surchargeName });
    await expect(row).toHaveCount(1);

    // 打开全字段弹窗：既有子行回读（日期窗 1 行、省州 CA 1 行）
    await page.getByTestId(`omp-freight-setup-surcharge-row-edit-${fixture.surchargeId}`).click();
    await expect(page.getByTestId('omp-freight-setup-surcharge-dialog')).toBeVisible();
    await expect(
      page.getByTestId('omp-freight-setup-surcharge-name-input'),
    ).toHaveValue(fixture.surchargeName);
    await expect(
      page.getByTestId('omp-freight-setup-surcharge-window-from-0'),
    ).toHaveValue('2026-11-01');
    await expect(
      page.getByTestId('omp-freight-setup-surcharge-province-0'),
    ).toHaveValue('CA');

    // 名称清空保存：明示拦截、弹窗保留不落库
    await page.getByTestId('omp-freight-setup-surcharge-name-input').fill('');
    await page.getByTestId('omp-freight-setup-surcharge-dialog-confirm').click();
    await expect(page.locator('.el-message', { hasText: '附加费名称不能为空' })).toBeVisible();
    await expect(page.getByTestId('omp-freight-setup-surcharge-dialog')).toBeVisible();

    // 全字段编辑：改名 + 金额 5.5→6.25 + 停用 + 新增日期窗/省州子行
    await page.getByTestId('omp-freight-setup-surcharge-name-input').fill(newName);
    await page
      .getByTestId('omp-freight-setup-surcharge-amount-input')
      .locator('input')
      .fill('6.25');
    await page.getByTestId('omp-freight-setup-surcharge-enabled-switch').click();
    await page.getByTestId('omp-freight-setup-surcharge-window-add').click();
    await page
      .getByTestId('omp-freight-setup-surcharge-window-from-1')
      .fill('2027-01-01');
    await page
      .getByTestId('omp-freight-setup-surcharge-window-to-1')
      .fill('2027-01-31');
    await page.getByTestId('omp-freight-setup-surcharge-province-add').click();
    await page.getByTestId('omp-freight-setup-surcharge-province-1').fill('TX');
    await page
      .getByTestId('omp-freight-setup-surcharge-province-rate-1')
      .locator('input')
      .fill('3.5');
    await page.getByTestId('omp-freight-setup-surcharge-dialog-confirm').click();
    await expect(page.locator('.el-message', { hasText: '附加费已保存' })).toBeVisible();
    await expect(page.getByTestId('omp-freight-setup-surcharge-dialog')).toBeHidden();
    await expect(page.getByTestId('omp-freight-setup-error')).toHaveCount(0);

    // 刷新重选：同 id 恰一行、新名呈现；重开弹窗逐项回读保持
    await page.reload();
    await expect(page.getByTestId('omp-freight-setup-tabs')).toBeVisible();
    await page.getByRole('tab', { name: '附加费规则' }).click();
    await expect(page.getByTestId('omp-freight-setup-freight-select')).toBeVisible();
    await selectFreight();
    const rowAfter = page
      .getByTestId('omp-freight-setup-surcharges-table')
      .locator('tr', { hasText: newName });
    await expect(rowAfter).toHaveCount(1);
    await page.getByTestId(`omp-freight-setup-surcharge-row-edit-${fixture.surchargeId}`).click();
    await expect(page.getByTestId('omp-freight-setup-surcharge-dialog')).toBeVisible();
    await expect(
      page.getByTestId('omp-freight-setup-surcharge-name-input'),
    ).toHaveValue(newName);
    await expect(
      page.getByTestId('omp-freight-setup-surcharge-amount-input').locator('input'),
    ).toHaveValue('6.25');
    await expect(page.getByTestId('omp-freight-setup-surcharge-enabled-switch')).not.toHaveClass(
      /is-checked/,
    );
    await expect(
      page.getByTestId('omp-freight-setup-surcharge-window-from-1'),
    ).toHaveValue('2027-01-01');
    await expect(
      page.getByTestId('omp-freight-setup-surcharge-window-to-1'),
    ).toHaveValue('2027-01-31');
    await expect(
      page.getByTestId('omp-freight-setup-surcharge-province-1'),
    ).toHaveValue('TX');
    await expect(page.getByTestId('omp-freight-setup-error')).toHaveCount(0);
  });

  test('任务中心接线后真列表呈现（109 适配）', async ({ page }) => {
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/tools/tasks');
    await expect(page.getByTestId('omp-tasks-table')).toBeVisible();
    await expect(page.getByTestId('omp-tasks-real-note')).toHaveCount(0);
    await expect(page.getByTestId('omp-tasks-error')).toHaveCount(0);
  });
});
