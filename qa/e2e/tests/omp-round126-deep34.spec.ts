import { expect, test } from '@playwright/test';
import { EMPLOYEE, OMS_CUSTOMER } from '../lib/env';
import { loginAsEmployee, loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';
import { fillByTestId, selectOptionByTestId } from '../lib/ui';

/**
 * 第 126 轮 · 深挖三十四轮前端页面腿（frontend §126 五面 real
 * 接线）：① OMP 物流渠道行呈现绑仓 + 启停开关走更新端点；
 * ② OMP 方案审核走端点 + 燃油表新建/费率段追加走端点；
 * ③ OMS 改渠道选项走启用目录、提交走 change-channel；
 * ④ WMS 退件登记行呈现 + 登记到仓走动作端点。
 * 端点 route 注入回执并捕获入参；真实端点语义由 Cucumber
 * R126-01~06 核。
 */

function ok(data: unknown) {
  return {
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({ code: '0', message: 'ok', data }),
  };
}

test.describe('第 126 轮 · 深挖三十四轮前端 OMP', () => {
  test('OMP渠道绑仓呈现与启停走更新端点', async ({ page }) => {
    const channel = {
      id: 126001,
      code: 'R126-CH',
      name: 'R126 渠道',
      carrierCode: 'R126-CAR',
      kind: 'CARRIER',
      warehouseCodes: ['DEVWH01'],
      freightId: null,
      enabled: true,
    };
    const updates: Array<{ url: string; body: any }> = [];
    await page.route('**/api/omp/logistics/carriers**', async (route) => {
      if (route.request().method() !== 'GET') return route.continue();
      await route.fulfill(
        ok([{ id: 126002, code: 'R126-CAR', name: 'R126 物流商', kind: 'CUSTOM', enabled: true }]),
      );
    });
    await page.route('**/api/omp/logistics/channels**', async (route) => {
      const req = route.request();
      if (req.method() === 'GET') return route.fulfill(ok([channel]));
      updates.push({ url: req.url(), body: req.postDataJSON() });
      channel.enabled = req.postDataJSON().enabled;
      return route.fulfill(ok({ ...channel }));
    });
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/logistics/channels');
    const table = page.getByTestId('omp-logistics-channels-table');
    await expect(table).toContainText('R126 渠道');
    await expect(table).toContainText('DEVWH01');
    await page.getByTestId('omp-logistics-channel-row-enabled-R126-CH').click();
    await expect.poll(() => updates.length).toBe(1);
    expect(updates[0].url).toContain('/api/omp/logistics/channels/126001');
    expect(updates[0].body.enabled).toBe(false);
  });
  test('OMP方案审核与燃油新建追加走端点', async ({ page }) => {
    const plan = {
      id: 126101,
      code: 'QS-R126',
      name: 'R126 方案',
      type: 'RECEIVABLE',
      customerId: 1,
      warehouseId: 1,
      currency: 'USD',
      status: 'DRAFT',
      validFrom: '2026-01-01',
      validTo: '2026-12-31',
      fuelPct: null,
    };
    const approveCalls: string[] = [];
    await page.route('**/api/omp/pricing-plans**', async (route) => {
      const req = route.request();
      if (req.method() === 'GET') return route.fulfill(ok([plan]));
      approveCalls.push(req.url());
      plan.status = 'APPROVED';
      return route.fulfill(ok({ ...plan }));
    });
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/pricing/plans');
    await expect(page.getByTestId('omp-pricing-plan-row-submit-QS-R126')).toBeVisible();
    await page.getByTestId('omp-pricing-plan-row-submit-QS-R126').click();
    await expect.poll(() => approveCalls.length).toBe(1);
    expect(approveCalls[0]).toContain('/api/omp/pricing-plans/126101/approve');

    const fuelCreates: any[] = [];
    const fuelAppends: Array<{ url: string; body: any }> = [];
    const tables: any[] = [];
    await page.route('**/api/omp/freight/fuel-rate-tables**', async (route) => {
      const req = route.request();
      const url = req.url();
      if (req.method() === 'GET' && url.includes('/rows')) return route.fulfill(ok([]));
      if (req.method() === 'GET') return route.fulfill(ok(tables));
      if (url.includes('/rows')) {
        fuelAppends.push({ url, body: req.postDataJSON() });
        return route.fulfill(ok({ id: 126202, ...req.postDataJSON() }));
      }
      const body = req.postDataJSON();
      fuelCreates.push(body);
      const row = { id: 126201, sourceCode: body.sourceCode, name: body.name };
      tables.push(row);
      return route.fulfill(ok(row));
    });
    await page.goto('/#/freight/fuel');
    await fillByTestId(page, 'omp-freight-setup-fuel-source-input', 'R126SRC');
    await fillByTestId(page, 'omp-freight-setup-fuel-name-input', 'R126燃油表');
    await page.getByTestId('omp-freight-setup-fuel-create').click();
    await expect.poll(() => fuelCreates.length).toBe(1);
    expect(fuelCreates[0].sourceCode).toBe('R126SRC');
    await expect(page.getByTestId('omp-freight-setup-fuel-table')).toContainText('R126燃油表');
    await selectOptionByTestId(page, 'omp-freight-setup-fuel-table-select', 'R126燃油表');
    await fillByTestId(page, 'omp-freight-setup-fuel-from-input', '2026-01-01');
    await fillByTestId(page, 'omp-freight-setup-fuel-to-input', '2026-01-31');
    await fillByTestId(page, 'omp-freight-setup-fuel-rate-input', '29.25');
    await page.getByTestId('omp-freight-setup-fuel-append').click();
    await expect.poll(() => fuelAppends.length).toBe(1);
    expect(fuelAppends[0].url).toContain('/api/omp/freight/fuel-rate-tables/126201/rows');
    expect(fuelAppends[0].body.periodFrom).toBe('2026-01-01');
    expect(Number(fuelAppends[0].body.ratePct)).toBe(29.25);
  });
});
