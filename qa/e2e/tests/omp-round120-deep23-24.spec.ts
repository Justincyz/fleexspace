import { expect, test } from '@playwright/test';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { fillByTestId, openSelectOptions, selectOptionByTestId } from '../lib/ui';

/**
 * 第 120 轮 · 深挖二十四轮前端页面腿（frontend §117）OMP 面：
 * ① 脏弹窗关闭路：定价费用项弹窗改表单后点取消弹关闭确认，
 *    取消留窗值保留；再点 X 确认关闭。
 * ② 仓租归属拦截：查询设归属后改库存类型保存，硬拦截明示
 *    已拦截保存（防旧表内容整表误写他表），不走确认放行。
 */

test.describe('第 120 轮 · OMP 脏弹窗关闭路与仓租归属', () => {
  test('费用项弹窗脏关闭确认取消留窗确认关闭', async ({ page }) => {
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/pricing/fees');
    await page.getByTestId('omp-pricing-fee-create').click();
    await expect(page.getByTestId('omp-pricing-fee-dialog')).toBeVisible();
    const value = `R120费用项${Date.now().toString(36)}`;
    await fillByTestId(page, 'omp-pricing-fee-name-input', value);

    await page.getByTestId('omp-pricing-fee-dialog-cancel').click();
    const closeDialog = page.getByTestId('omp-pricing-fee-dirty-close-dialog');
    await expect(closeDialog).toBeVisible();
    await page
      .getByTestId('omp-pricing-fee-dirty-close-dialog-cancel')
      .evaluate((el) => (el as HTMLElement).click());
    await expect(closeDialog).toBeHidden();
    await expect(page.getByTestId('omp-pricing-fee-dialog')).toBeVisible();
    await expect(page.getByTestId('omp-pricing-fee-name-input')).toHaveValue(value);

    await page
      .getByTestId('omp-pricing-fee-dialog')
      .locator('.el-dialog__headerbtn')
      .click();
    await expect(closeDialog).toBeVisible();
    await page
      .getByTestId('omp-pricing-fee-dirty-close-dialog-confirm')
      .evaluate((el) => (el as HTMLElement).click());
    await expect(page.getByTestId('omp-pricing-fee-dialog')).toBeHidden();
  });

  test('仓租改类型保存归属不一致硬拦截', async ({ page }) => {
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/pricing/fees');
    await page.getByRole('tab', { name: '仓租表' }).click();
    await expect(page.getByTestId('omp-pricing-rent-plan-select')).toBeVisible();
    const options = await openSelectOptions(page, 'omp-pricing-rent-plan-select');
    await options.first().click();
    await page.getByTestId('omp-pricing-rent-query').click();
    // 查询回填/未配重置设归属后编辑器可用
    await expect(page.getByTestId('omp-pricing-rent-min-volume-input')).toBeVisible();
    await fillByTestId(page, 'omp-pricing-rent-min-volume-input', '0.5');
    await selectOptionByTestId(page, 'omp-pricing-rent-type-select', '箱库存');
    await page.getByTestId('omp-pricing-rent-save').click();
    const err = page.getByTestId('omp-pricing-rent-error');
    await expect(err).toBeVisible();
    await expect(err).toContainText('已拦截保存');
  });
});
