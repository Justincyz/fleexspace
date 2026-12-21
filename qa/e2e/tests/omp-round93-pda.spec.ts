import { expect, test } from '@playwright/test';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';

/**
 * 第 93 轮 · PDA 设备管理页腿（frontend 设备页 / backend §128）：
 * OMP 设备页列表呈现，签发绑定令牌弹窗二维码 + 明文 +
 * 过期明示（仅呈现一次）。REST 守卫/幂等/停用腿见
 * Cucumber wp10-round93-pda。
 */
test.describe('第 93 轮 · PDA 设备管理页', () => {
  test('签发绑定令牌弹窗二维码与明文呈现', async ({ page }) => {
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/tools/pda-devices');
    await expect(page.getByTestId('omp-pda-devices-table')).toBeVisible();
    await expect(page.getByTestId('omp-pda-devices-error')).toHaveCount(0);

    // 签发仓库默认首仓，直接签发
    await page.getByTestId('omp-pda-devices-issue-button').click();
    await expect(page.getByTestId('omp-pda-devices-token-dialog')).toBeVisible();
    await expect(page.getByTestId('omp-pda-devices-token-qr')).toBeVisible();
    const plaintext = (
      await page.getByTestId('omp-pda-devices-token-plaintext').innerText()
    ).trim();
    expect(plaintext.length).toBeGreaterThanOrEqual(20);
    await expect(page.getByTestId('omp-pda-devices-token-expires')).toContainText(
      '24 小时',
    );
    await expect(page.getByTestId('omp-pda-devices-error')).toHaveCount(0);
  });
});
