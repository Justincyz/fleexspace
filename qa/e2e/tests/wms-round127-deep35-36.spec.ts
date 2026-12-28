import { expect, test } from '@playwright/test';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { fillByTestId, selectOptionByTestId } from '../lib/ui';

/**
 * 第 127 轮 · 深挖三十五/三十六轮前端 WMS 页面腿（frontend
 * §127/§128）：本仓工单回复/状态流转、退件正品逐行选位批量
 * 上架与次品逐行批量处置。端点 route 注入回执并捕获入参；
 * 真实端点语义由 Cucumber R127-03/05/06 核。
 */

function ok(data: unknown) {
  return {
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({ code: '0', message: 'ok', data }),
  };
}

test.describe('第 127 轮 · 深挖三十五/三十六轮前端 WMS', () => {
  test('WMS本仓工单回复与解决流转', async ({ page }) => {
    const ticket: any = {
      id: 127601,
      docNo: 'WO-R127-WMS',
      customerId: 1,
      warehouseId: 1,
      category: 'INVENTORY',
      priority: 'NORMAL',
      status: 'OPEN',
      source: 'OMS',
      title: 'R127 库存疑问',
      description: null,
      relatedDocNo: null,
      assignee: null,
      resolution: null,
      resolvedAt: null,
      closedAt: null,
      createdAt: '2026-12-26T01:00:00Z',
      updatedAt: '2026-12-26T01:00:00Z',
    };
    const replies: any[] = [];
    const calls: Array<{ url: string; body: any }> = [];
    await page.route('**/api/wms/tickets**', async (route) => {
      const req = route.request();
      const url = req.url();
      if (req.method() === 'GET' && /\/tickets\/127601(\?|$)/.test(url)) {
        return route.fulfill(ok({ ticket: { ...ticket }, replies }));
      }
      if (req.method() === 'GET') {
        return route.fulfill(ok({ items: [{ ...ticket }], total: 1, page: 0, size: 10 }));
      }
      const body = req.postDataJSON();
      calls.push({ url, body });
      if (url.includes('/replies')) {
        replies.push({
          id: 127701,
          ticketId: ticket.id,
          authorEnd: 'WMS',
          authorAccount: EMPLOYEE.account,
          content: body.content,
          createdAt: '2026-12-26T02:00:00Z',
        });
        ticket.status = 'IN_PROGRESS';
      }
      if (url.includes('/status')) {
        ticket.status = body.status;
        ticket.resolution = body.resolution ?? null;
      }
      return route.fulfill(ok({ ...ticket }));
    });
    await loginAsEmployee(page, 'wms', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/workorders');
    await expect(page.getByTestId('wms-tickets-table')).toContainText('WO-R127-WMS');
    await page.getByTestId('wms-tickets-row-view-WO-R127-WMS').click();
    await fillByTestId(page, 'wms-tickets-reply-input', '仓内已核查');
    await page.getByTestId('wms-tickets-reply-submit').click();
    await expect(page.getByTestId('wms-tickets-replies')).toContainText('仓内已核查');
    await selectOptionByTestId(page, 'wms-tickets-status-select', '已解决');
    await fillByTestId(page, 'wms-tickets-resolution-input', '库存无误');
    await page.getByTestId('wms-tickets-status-submit').click();
    await expect
      .poll(() => calls.some((c) => c.url.includes('/status') && c.body.status === 'RESOLVED'))
      .toBe(true);
    expect(calls.every((c) => c.url.includes('warehouseId='))).toBe(true);
    expect(calls.find((c) => c.url.includes('/status'))?.body.resolution).toBe('库存无误');
  });

  test('WMS退件正品逐行选位与次品批量处置（D-127-01 修复后去隔离复跑）', async ({ page }) => {
    const order: any = {
      id: 127801,
      docNo: 'RTN-R127-001',
      trackingNo: 'TRK-R127-RTN',
      customerId: 1,
      warehouseId: 1,
      status: 'COUNTED',
      arrivalStatus: 'ARRIVED',
      createdAt: '2026-12-26T01:00:00Z',
      updatedAt: '2026-12-26T01:00:00Z',
    };
    const lines: any[] = [
      {
        id: 127802,
        productId: 1,
        forecastQty: 2,
        countedGoodQty: 1,
        countedDefectiveQty: 1,
        goodProcessed: false,
        defectiveProcessed: false,
        defectiveDispositionCode: null,
      },
      {
        id: 127803,
        productId: 2,
        forecastQty: 2,
        countedGoodQty: 1,
        countedDefectiveQty: 1,
        goodProcessed: false,
        defectiveProcessed: false,
        defectiveDispositionCode: null,
      },
    ];
    const goodBatches: any[] = [];
    const defectiveBatches: any[] = [];
    await page.route('**/api/wms/disposition-states**', (route) =>
      route.fulfill(
        ok([
          {
            id: 127901,
            code: 'DEFECTIVE_STOCK',
            name: '次品入库',
            actionType: 'PUTAWAY_DEFECTIVE',
            targetPart: 'DEFECTIVE',
            scope: 'RETURN_LINE',
            billingAction: null,
            destinationRequired: false,
            builtIn: false,
            enabled: true,
            sortOrder: 1,
          },
        ]),
      ),
    );
    await page.route('**/api/wms/locations**', (route) =>
      route.fulfill(
        ok([
          { id: 127911, code: 'POS-R127', zoneCode: 'POS', zoneType: 'POSITIVE', enabled: true, systemVirtual: false },
          { id: 127912, code: 'DEF-R127', zoneCode: 'DEF', zoneType: 'DEFECTIVE', enabled: true, systemVirtual: false },
        ]),
      ),
    );
    await page.route('**/api/wms/return-orders**', async (route) => {
      const req = route.request();
      const url = req.url();
      if (url.includes('/location-candidates')) {
        const defective = url.includes('part=DEFECTIVE');
        const lineId = Number(url.match(/\/lines\/(\d+)\//)?.[1]);
        return route.fulfill(
          ok({
            returnOrderId: order.id,
            lineId,
            part: defective ? 'DEFECTIVE' : 'GOOD',
            countedQty: 1,
            processed: false,
            warehouseId: 1,
            candidates: [
              defective
                ? { locationId: 127912, code: 'DEF-R127', zoneId: 2, zoneCode: 'DEF', zoneType: 'DEFECTIVE' }
                : { locationId: 127911, code: 'POS-R127', zoneId: 1, zoneCode: 'POS', zoneType: 'POSITIVE' },
            ],
          }),
        );
      }
      if (req.method() === 'POST' && url.includes('/process-good-lines')) {
        goodBatches.push(req.postDataJSON());
        lines.forEach((l) => (l.goodProcessed = true));
        return route.fulfill(ok({ ...order }));
      }
      if (req.method() === 'POST' && url.includes('/process-defective-lines')) {
        defectiveBatches.push(req.postDataJSON());
        lines.forEach((l) => {
          l.defectiveProcessed = true;
          l.defectiveDispositionCode = 'DEFECTIVE_STOCK';
        });
        order.status = 'PROCESSED';
        return route.fulfill(ok({ ...order }));
      }
      if (/\/return-orders\/127801(\?|$)/.test(url)) {
        return route.fulfill(ok({ order: { ...order }, lines: lines.map((l) => ({ ...l })) }));
      }
      if (req.method() === 'GET') {
        return route.fulfill(ok({ items: [{ ...order }], total: 1, page: 0, size: 50 }));
      }
      return route.continue();
    });
    await loginAsEmployee(page, 'wms', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/returns/putaway');
    await expect(page.getByTestId('wms-returns-putaway-table')).toContainText('RTN-R127-001');
    await selectOptionByTestId(
      page,
      'wms-returns-putaway-line-location-RTN-R127-001-127802',
      'POS-R127',
    );
    await selectOptionByTestId(
      page,
      'wms-returns-putaway-line-location-RTN-R127-001-127803',
      'POS-R127',
    );
    await page.getByTestId('wms-returns-row-putaway-RTN-R127-001').click();
    await expect.poll(() => goodBatches.length).toBe(1);
    expect(goodBatches[0].lines).toEqual([
      { lineId: 127802, locationId: 127911 },
      { lineId: 127803, locationId: 127911 },
    ]);

    await page.goto('/#/returns/defective');
    await selectOptionByTestId(
      page,
      'wms-returns-defective-batch-order-select',
      'RTN-R127-001',
    );
    for (const lineId of [127802, 127803]) {
      await selectOptionByTestId(
        page,
        `wms-returns-defective-line-state-RTN-R127-001-${lineId}`,
        '次品入库',
      );
      await selectOptionByTestId(
        page,
        `wms-returns-defective-line-location-RTN-R127-001-${lineId}`,
        'DEF-R127',
      );
    }
    await page.getByTestId('wms-returns-defective-batch-submit').click();
    await expect.poll(() => defectiveBatches.length).toBe(1);
    expect(defectiveBatches[0].lines).toEqual([
      { lineId: 127802, dispositionCode: 'DEFECTIVE_STOCK', locationId: 127912 },
      { lineId: 127803, dispositionCode: 'DEFECTIVE_STOCK', locationId: 127912 },
    ]);
    await expect(page.getByTestId('wms-returns-defective-batch-result')).toContainText(
      '批量处置完成',
    );
  });
});
