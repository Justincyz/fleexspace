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

test.describe('第 126 轮 · 深挖三十四轮前端 OMS', () => {
  test('OMS改渠道选项走启用目录并提交', async ({ page }) => {
    await page.route('**/api/oms/outbound-orders/exceptions**', async (route) => {
      if (route.request().method() !== 'GET') return route.continue();
      await route.fulfill(
        ok([
          {
            id: 126301,
            outboundOrderId: 126302,
            docNo: 'R126-OB-001',
            type: 'CHANNEL_UNAVAILABLE',
            reason: 'R126 渠道不可用',
            status: 'OPEN',
            omsVisible: true,
            createdAt: new Date().toISOString(),
          },
        ]),
      );
    });
    await page.route('**/api/oms/logistics/channels**', async (route) => {
      await route.fulfill(
        ok([
          {
            id: 126303,
            code: 'R126-CH',
            name: 'R126 渠道',
            carrierCode: 'R126-CAR',
            kind: 'CARRIER',
            warehouseCodes: ['DEVWH01'],
            freightId: null,
            enabled: true,
          },
        ]),
      );
    });
    const changes: string[] = [];
    await page.route('**/api/oms/outbound-orders/126302/change-channel**', async (route) => {
      changes.push(route.request().url());
      await route.fulfill(ok({ id: 126302, channelCode: 'R126-CH' }));
    });
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await page.goto('/#/service/exceptions');
    await expect(page.getByTestId('oms-outbound-exceptions-table')).toContainText('R126-OB-001');
    await page.getByTestId('oms-outbound-exceptions-row-change-channel-R126-OB-001').click();
    await selectOptionByTestId(page, 'oms-outbound-exceptions-channel-select', 'R126 渠道');
    await page.getByTestId('oms-outbound-exceptions-channel-dialog-confirm').click();
    await expect.poll(() => changes.length).toBe(1);
    expect(decodeURIComponent(changes[0])).toContain('channelCode=R126-CH');
  });
});
