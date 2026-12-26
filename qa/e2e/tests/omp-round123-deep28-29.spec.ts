import { expect, test } from '@playwright/test';
import { EMPLOYEE, authTokenStorageKey } from '../lib/env';
import { loginAsEmployee } from '../lib/login';

/**
 * 第 123 轮 · 深挖二十八轮前端页面腿（frontend §119）OMP 面：
 * ① 令牌按端分键：登录后 sessionStorage 落 fleex-auth-token-omp，
 *    旧共用键 fleex-auth-token 不再写入（同源单入口切端不串令牌）。
 * ② 角色权限回读失败禁用保存：拦截 GET /roles/{id} 回 500，
 *    未回读警示条可见且保存按钮禁用（防空集全量替换清空权限）。
 * ③ 请求超时：拦截角色列表挂起不回，30s 超时后错误区明示
 *    NETWORK_ERROR（此前 fetch 挂死在途合并表永不清）。
 */

test.describe('第 123 轮 · 深挖二十八轮前端', () => {
  test('令牌按端分键落盘旧共用键不写', async ({ page }) => {
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    const keys = await page.evaluate(() => ({
      omp: window.sessionStorage.getItem('fleex-auth-token-omp'),
      legacy: window.sessionStorage.getItem('fleex-auth-token'),
      oms: window.sessionStorage.getItem('fleex-auth-token-oms'),
    }));
    expect(keys.omp, 'OMP 令牌应落分端键').not.toBeNull();
    expect(JSON.parse(keys.omp as string).end).toBe('omp');
    expect(keys.legacy, '旧共用键不应再写入').toBeNull();
    expect(keys.oms, 'OMS 分端键不应被 OMP 登录污染').toBeNull();
    expect(authTokenStorageKey('omp')).toBe('fleex-auth-token-omp');
  });

  test('角色回读失败禁用保存', async ({ page }) => {
    await page.route('**/api/omp/roles/*', async (route) => {
      if (route.request().method() === 'GET') {
        await route.fulfill({
          status: 500,
          contentType: 'application/json',
          body: JSON.stringify({ code: 'INTERNAL_ERROR', message: 'R123 回读故障注入', data: null }),
        });
      } else {
        await route.continue();
      }
    });
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/accounts/roles');
    await expect(page.getByTestId('omp-roles-table')).toBeVisible();
    await expect(page.getByTestId('omp-roles-detail-unloaded')).toBeVisible();
    await expect(page.getByTestId('omp-roles-save')).toBeDisabled();
  });

  test('请求挂起三十秒超时明示错误', async ({ page }) => {
    test.setTimeout(90_000);
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.route('**/api/omp/roles', async (route) => {
      if (route.request().method() === 'GET') {
        // 挂起不回：等前端 30s AbortController 超时
        await new Promise((resolve) => setTimeout(resolve, 45_000));
        await route.abort().catch(() => undefined);
      } else {
        await route.continue();
      }
    });
    const started = Date.now();
    await page.goto('/#/accounts/roles');
    const error = page.getByTestId('omp-roles-error');
    await expect(error).toBeVisible({ timeout: 45_000 });
    const elapsed = Date.now() - started;
    expect(elapsed, `超时应在约 30s 后触发，实际 ${elapsed}ms`).toBeGreaterThan(25_000);
    await expect(error).toContainText('NETWORK_ERROR');
  });
});
