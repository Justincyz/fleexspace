import { expect, test } from '@playwright/test';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';

/**
 * 第 131 轮 · 深挖四十一轮前端 OMP 页面腿（frontend §134）：
 * bind-token 清理卡 dry-run 预览→天数改动真清禁用→确认真清。
 * 端点 route 注入回执并捕获入参；真实语义由 Cucumber R131-03 核。
 */

function ok(data: unknown) {
  return {
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({ code: '0', message: 'ok', data }),
  };
}

test.describe('第 131 轮 · 深挖四十一轮前端 OMP', () => {
  test('OMP绑定令牌清理dry-run预览与真清', async ({ page }) => {
    const calls: any[] = [];
    await page.route('**/api/omp/pda/**', async (route) => {
      const req = route.request();
      const url = req.url();
      if (url.includes('/bind-tokens/cleanup')) {
        const body = req.postDataJSON() as any;
        calls.push(body);
        return route.fulfill(
          ok({
            dryRun: body.dryRun,
            retentionDays: body.retentionDays,
            candidates: 3,
            deleted: body.dryRun ? 0 : 3,
          }),
        );
      }
      return route.fulfill(ok({ items: [], total: 0, page: 0, size: 20 }));
    });
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/tools/pda-devices');
    await expect(page.getByTestId('omp-pda-devices-token-cleanup')).toBeVisible();
    const days = page.getByTestId('omp-pda-devices-token-cleanup-days');
    await expect(days).toHaveValue('30');
    const run = page.getByTestId('omp-pda-devices-token-cleanup-run');
    await expect(run).toBeDisabled();

    await page.getByTestId('omp-pda-devices-token-cleanup-dry-run').click();
    await expect(page.getByTestId('omp-pda-devices-token-cleanup-result')).toContainText('3');
    await expect(run).toBeEnabled();
    expect(calls[0]).toMatchObject({ dryRun: true, retentionDays: 30 });

    // 天数改动后真清禁用，须重新预览
    await days.fill('0');
    await expect(run).toBeDisabled();
    await page.getByTestId('omp-pda-devices-token-cleanup-dry-run').click();
    await expect(run).toBeEnabled();
    await run.click();
    await expect(page.getByTestId('omp-pda-devices-token-cleanup-dialog')).toBeVisible();
    await page
      .getByTestId('omp-pda-devices-token-cleanup-dialog')
      .getByRole('button', { name: /确|清理|删除/ })
      .last()
      .click();
    await expect.poll(() => calls.length).toBe(3);
    expect(calls[2]).toMatchObject({ dryRun: false, retentionDays: 0 });
  });
});
