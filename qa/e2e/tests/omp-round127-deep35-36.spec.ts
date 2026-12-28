import { expect, test } from '@playwright/test';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { fillByTestId, selectOptionByTestId } from '../lib/ui';

/**
 * 第 127 轮 · 深挖三十五/三十六轮前端 OMP 页面腿（frontend
 * §127/§128）：全局订单到货/工单页签筛选与详情、工单监管分派/
 * 回复/状态流转。端点 route 注入回执并捕获入参；真实端点语义由
 * Cucumber R127-01~04 核。
 */

function ok(data: unknown) {
  return {
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({ code: '0', message: 'ok', data }),
  };
}

const ticket = {
  id: 127201,
  docNo: 'WO-R127-001',
  customerId: 1,
  warehouseId: 1,
  category: 'FEE',
  priority: 'HIGH',
  status: 'OPEN',
  source: 'OMS',
  title: 'R127 费用疑问',
  description: '请核对费用',
  relatedDocNo: 'OB-R127-001',
  assignee: null as string | null,
  resolution: null as string | null,
  resolvedAt: null,
  closedAt: null,
  createdAt: '2026-12-26T01:00:00Z',
  updatedAt: '2026-12-26T01:00:00Z',
};

test.describe('第 127 轮 · 深挖三十五/三十六轮前端 OMP', () => {
  test('OMP全局订单到货与工单页签筛选详情', async ({ page }) => {
    const globalQueries: string[] = [];
    await page.route('**/api/omp/customers**', (route) =>
      route.fulfill(ok([{ id: 1, code: '5PAE001', name: 'R127 客户' }])),
    );
    await page.route('**/api/omp/warehouses**', (route) =>
      route.fulfill(ok([{ id: 1, code: 'DEVWH01', name: 'R127 仓' }])),
    );
    await page.route('**/api/omp/global-orders**', async (route) => {
      const url = route.request().url();
      globalQueries.push(url);
      if (url.includes('/global-orders/ARRIVAL/127101')) {
        return route.fulfill(
          ok({
            kind: 'ARRIVAL',
            id: 127101,
            docNo: 'IN-R127-001',
            customerId: 1,
            customerCode: '5PAE001',
            warehouseId: 1,
            warehouseCode: 'DEVWH01',
            status: 'SUBMITTED',
            secondaryStatus: null,
            trackingNo: 'TRK-R127-001',
            routingCarrier: null,
            routingZone: null,
            routingTrace: null,
            createdAt: '2026-12-26T01:00:00Z',
          }),
        );
      }
      if (url.includes('kind=TICKET')) {
        return route.fulfill(
          ok({
            items: [
              {
                kind: 'TICKET',
                id: 127201,
                docNo: 'WO-R127-001',
                customerId: 1,
                customerCode: '5PAE001',
                warehouseId: 1,
                warehouseCode: 'DEVWH01',
                status: 'OPEN',
                secondaryStatus: 'FEE',
                trackingNo: 'OB-R127-001',
                routingCarrier: null,
                routingZone: null,
                routingTrace: 'R127 费用疑问',
                createdAt: '2026-12-26T01:00:00Z',
              },
            ],
            total: 1,
            page: 0,
            size: 10,
          }),
        );
      }
      return route.fulfill(
        ok({
          items: [
            {
              kind: 'ARRIVAL',
              id: 127101,
              docNo: 'IN-R127-001',
              customerId: 1,
              customerCode: '5PAE001',
              warehouseId: 1,
              warehouseCode: 'DEVWH01',
              status: 'SUBMITTED',
              secondaryStatus: null,
              trackingNo: 'TRK-R127-001',
              routingCarrier: null,
              routingZone: null,
              routingTrace: null,
              createdAt: '2026-12-26T01:00:00Z',
            },
          ],
          total: 1,
          page: 0,
          size: 10,
        }),
      );
    });
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/orders/arrival');
    const table = page.getByTestId('omp-global-orders-table');
    await expect(table).toContainText('IN-R127-001');
    await expect(table).toContainText('TRK-R127-001');
    await fillByTestId(page, 'omp-global-orders-filter-keyword', 'TRK-R127');
    await selectOptionByTestId(page, 'omp-global-orders-filter-status', '已提交（待入库）');
    await page.getByTestId('omp-global-orders-query').click();
    await expect
      .poll(() =>
        globalQueries.some(
          (u) =>
            u.includes('kind=ARRIVAL') &&
            u.includes('status=SUBMITTED') &&
            decodeURIComponent(u).includes('keyword=TRK-R127'),
        ),
      )
      .toBe(true);
    await page.getByTestId('omp-global-orders-row-view-IN-R127-001').click();
    await expect(page.getByTestId('omp-global-orders-dialog')).toContainText('IN-R127-001');

    await page.goto('/#/orders/workorders');
    await expect(table).toContainText('WO-R127-001');
    await expect(table).toContainText('OB-R127-001');
    await expect(table).toContainText('费用');
    await expect(page.getByTestId('omp-global-orders-tickets-manage')).toBeVisible();
  });

  test('OMP工单监管筛选分派回复流转', async ({ page }) => {
    ticket.status = 'OPEN';
    ticket.assignee = null;
    const replies: any[] = [];
    const calls: Array<{ url: string; body: any }> = [];
    await page.route('**/api/omp/customers**', (route) =>
      route.fulfill(ok([{ id: 1, code: '5PAE001', name: 'R127 客户' }])),
    );
    await page.route('**/api/omp/warehouses**', (route) =>
      route.fulfill(ok([{ id: 1, code: 'DEVWH01', name: 'R127 仓' }])),
    );
    await page.route('**/api/omp/tickets**', async (route) => {
      const req = route.request();
      const url = req.url();
      if (req.method() === 'GET' && /\/tickets\/127201(\?|$)/.test(url)) {
        return route.fulfill(ok({ ticket: { ...ticket }, replies }));
      }
      if (req.method() === 'GET') {
        return route.fulfill(ok({ items: [{ ...ticket }], total: 1, page: 0, size: 10 }));
      }
      const body = req.postDataJSON();
      calls.push({ url, body });
      if (url.includes('/assign')) ticket.assignee = body.assignee;
      if (url.includes('/replies')) {
        replies.push({
          id: 127301,
          ticketId: ticket.id,
          authorEnd: 'OMP',
          authorAccount: EMPLOYEE.account,
          content: body.content,
          createdAt: '2026-12-26T02:00:00Z',
        });
        if (ticket.status === 'OPEN') ticket.status = 'IN_PROGRESS';
      }
      if (url.includes('/status')) ticket.status = body.status;
      return route.fulfill(ok({ ...ticket }));
    });
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/orders/tickets');
    await expect(page.getByTestId('omp-tickets-table')).toContainText('WO-R127-001');
    await fillByTestId(page, 'omp-tickets-filter-keyword', 'R127 费用');
    await page.getByTestId('omp-tickets-query').click();
    await page.getByTestId('omp-tickets-row-view-WO-R127-001').click();
    await expect(page.getByTestId('omp-tickets-detail-dialog')).toContainText('R127 费用疑问');
    await fillByTestId(page, 'omp-tickets-assign-input', 'ops-r127');
    await page.getByTestId('omp-tickets-assign-submit').click();
    await expect.poll(() => calls.some((c) => c.url.includes('/assign'))).toBe(true);
    await fillByTestId(page, 'omp-tickets-reply-input', '运营已受理');
    await page.getByTestId('omp-tickets-reply-submit').click();
    await expect(page.getByTestId('omp-tickets-replies')).toContainText('运营已受理');
    await selectOptionByTestId(page, 'omp-tickets-status-select', '待客户回复');
    await page.getByTestId('omp-tickets-status-submit').click();
    await expect
      .poll(() => calls.some((c) => c.url.includes('/status') && c.body.status === 'WAITING_CUSTOMER'))
      .toBe(true);
    expect(calls.find((c) => c.url.includes('/assign'))?.body.assignee).toBe('ops-r127');
    expect(calls.find((c) => c.url.includes('/replies'))?.body.content).toBe('运营已受理');
  });

  test('UI换肤冒烟 OMP首页testid在位', async ({ page }) => {
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/home');
    await expect(page.getByTestId('omp-shell-menu')).toBeVisible();
    await expect(page.getByTestId('omp-home-scope-note')).toBeVisible();
    await expect(page.getByTestId('omp-home-customer-card')).toBeVisible();
    await expect(page.getByTestId('omp-home-pending-review-card')).toBeVisible();
  });
});
