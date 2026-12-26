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

test.describe('第 126 轮 · 深挖三十四轮前端 WMS', () => {
  test('WMS退件登记行呈现与登记到仓走动作端点', async ({ page }) => {
    const order = {
      id: 126401,
      docNo: 'R126-RTN-001',
      trackingNo: 'R126-TRK-001',
      customerId: 1,
      warehouseId: 1,
      status: 'FORECAST',
      arrivalStatus: 'NOT_ARRIVED',
      createdAt: new Date().toISOString(),
      updatedAt: new Date().toISOString(),
    };
    const lines = [
      {
        id: 126402,
        productId: 1,
        forecastQty: 3,
        countedGoodQty: 0,
        countedDefectiveQty: 0,
        goodProcessed: false,
        defectiveProcessed: false,
      },
    ];
    const arrivals: string[] = [];
    await page.route('**/api/wms/return-orders**', async (route) => {
      const req = route.request();
      const url = req.url();
      if (req.method() === 'POST' && url.includes('/register-arrival')) {
        arrivals.push(url);
        order.status = 'RECEIVED';
        order.arrivalStatus = 'ARRIVED';
        return route.fulfill(ok({ ...order }));
      }
      if (/\/return-orders\/126401(\?|$)/.test(url)) {
        return route.fulfill(ok({ order: { ...order }, lines }));
      }
      if (req.method() === 'GET') {
        return route.fulfill(ok({ items: [{ ...order }], total: 1, page: 0, size: 50 }));
      }
      return route.continue();
    });
    await loginAsEmployee(page, 'wms', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/returns/receiving');
    await expect(page.getByTestId('wms-returns-receiving-table')).toContainText('R126-RTN-001');
    await expect(page.getByTestId('wms-returns-receiving-table')).toContainText('R126-TRK-001');
    await page.getByTestId('wms-returns-row-register-R126-RTN-001').click();
    await expect.poll(() => arrivals.length).toBe(1);
    expect(arrivals[0]).toContain('/api/wms/return-orders/126401/register-arrival');
  });
});
