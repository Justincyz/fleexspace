import { expect, test } from '@playwright/test';
import { OMS_CUSTOMER } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';
import { fillByTestId, selectOptionByTestId } from '../lib/ui';

/**
 * 第 127 轮 · 深挖三十六轮前端 OMS 页面腿（frontend §128）：
 * 工单建单（account 定归属、不自报 customerId）、详情回复、
 * RESOLVED 关闭呈现。端点 route 注入回执并捕获入参；真实端点
 * 语义由 Cucumber R127-02~04 核。
 */

function ok(data: unknown) {
  return {
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({ code: '0', message: 'ok', data }),
  };
}

test.describe('第 127 轮 · 深挖三十六轮前端 OMS', () => {
  test('OMS工单建单回复与关闭走端点', async ({ page }) => {
    const ticket: any = {
      id: 127401,
      docNo: 'WO-R127-OMS',
      customerId: 1,
      warehouseId: 1,
      category: 'GENERAL',
      priority: 'NORMAL',
      status: 'WAITING_CUSTOMER',
      source: 'OMS',
      title: 'R127 客户工单',
      description: null,
      relatedDocNo: 'OB-R127-OMS',
      assignee: 'ops-r127',
      resolution: null,
      resolvedAt: null,
      closedAt: null,
      createdAt: '2026-12-26T01:00:00Z',
      updatedAt: '2026-12-26T01:00:00Z',
    };
    const replies: any[] = [
      {
        id: 127501,
        ticketId: ticket.id,
        authorEnd: 'OMP',
        authorAccount: 'ops-r127',
        content: '请补充说明',
        createdAt: '2026-12-26T02:00:00Z',
      },
    ];
    const creates: Array<{ url: string; body: any }> = [];
    const replyCalls: Array<{ url: string; body: any }> = [];
    const closes: string[] = [];
    await page.route('**/api/oms/warehouses/business**', (route) =>
      route.fulfill(ok([{ id: 1, code: 'DEVWH01', name: 'R127 仓' }])),
    );
    await page.route('**/api/oms/tickets**', async (route) => {
      const req = route.request();
      const url = req.url();
      if (req.method() === 'GET' && /\/tickets\/127401(\?|$)/.test(url)) {
        return route.fulfill(ok({ ticket: { ...ticket }, replies }));
      }
      if (req.method() === 'GET') {
        return route.fulfill(ok({ items: [{ ...ticket }], total: 1, page: 0, size: 10 }));
      }
      if (url.includes('/replies')) {
        const body = req.postDataJSON();
        replyCalls.push({ url, body });
        replies.push({
          id: 127502,
          ticketId: ticket.id,
          authorEnd: 'OMS',
          authorAccount: OMS_CUSTOMER.account,
          content: body.content,
          createdAt: '2026-12-26T03:00:00Z',
        });
        ticket.status = 'RESOLVED';
        ticket.resolution = '已处理';
        return route.fulfill(ok({ ...ticket }));
      }
      if (url.includes('/close')) {
        closes.push(url);
        ticket.status = 'CLOSED';
        return route.fulfill(ok({ ...ticket }));
      }
      const body = req.postDataJSON();
      creates.push({ url, body });
      return route.fulfill(ok({ ...ticket, id: 127402, docNo: 'WO-R127-NEW', title: body.title }));
    });
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await page.goto('/#/service/workorders');
    await expect(page.getByTestId('oms-tickets-table')).toContainText('WO-R127-OMS');

    await page.getByTestId('oms-tickets-create').click();
    await fillByTestId(page, 'oms-tickets-create-title', 'R127 新工单');
    await selectOptionByTestId(page, 'oms-tickets-create-category', '费用');
    await selectOptionByTestId(page, 'oms-tickets-create-warehouse', 'R127 仓');
    await fillByTestId(page, 'oms-tickets-create-related', 'OB-R127-NEW');
    await page.getByTestId('oms-tickets-create-submit').click();
    await expect.poll(() => creates.length).toBe(1);
    expect(decodeURIComponent(creates[0].url)).toContain(`account=${OMS_CUSTOMER.account}`);
    expect(creates[0].body.title).toBe('R127 新工单');
    expect(creates[0].body.category).toBe('FEE');
    expect(creates[0].body.warehouseId).toBe(1);
    expect(creates[0].body.customerId).toBeUndefined();

    await page.getByTestId('oms-tickets-row-view-WO-R127-OMS').click();
    await expect(page.getByTestId('oms-tickets-replies')).toContainText('请补充说明');
    await fillByTestId(page, 'oms-tickets-reply-input', '已补充');
    await page.getByTestId('oms-tickets-reply-submit').click();
    await expect.poll(() => replyCalls.length).toBe(1);
    expect(replyCalls[0].body.content).toBe('已补充');
    await expect(page.getByTestId('oms-tickets-close')).toBeVisible();
    await page.getByTestId('oms-tickets-close').click();
    await expect.poll(() => closes.length).toBe(1);
    expect(closes[0]).toContain('/api/oms/tickets/127401/close');
  });
});
