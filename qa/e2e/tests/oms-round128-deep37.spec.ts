import { expect, test } from '@playwright/test';
import { OMS_CUSTOMER } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';
import { fillByTestId } from '../lib/ui';

/**
 * 第 128 轮 · 深挖三十七轮前端 OMS 页面腿（frontend §129）：
 * 工单附件清单隔离明示/上传走端点、RESOLVED 满意度评价一次
 * 定版呈现。端点 route 注入回执并捕获入参；真实端点语义由
 * Cucumber R128-01~03 核。
 */

function ok(data: unknown) {
  return {
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({ code: '0', message: 'ok', data }),
  };
}

test.describe('第 128 轮 · 深挖三十七轮前端 OMS', () => {
  test('OMS工单附件隔离明示上传与满意度评价', async ({ page }) => {
    const ticket: any = {
      id: 128401,
      docNo: 'WO-R128-OMS',
      customerId: 1,
      warehouseId: 1,
      category: 'GENERAL',
      priority: 'NORMAL',
      status: 'RESOLVED',
      source: 'OMS',
      title: 'R128 客户工单',
      description: null,
      relatedDocNo: null,
      assignee: 'ops-r128',
      resolution: '已处理',
      resolvedAt: '2026-12-27T01:00:00Z',
      closedAt: null,
      satisfactionScore: null,
      satisfactionComment: null,
      ratedAt: null,
      ratedBy: null,
      createdAt: '2026-12-27T01:00:00Z',
      updatedAt: '2026-12-27T01:00:00Z',
    };
    const attachments: any[] = [
      {
        id: 128501,
        ticketId: ticket.id,
        fileName: 'evidence.pdf',
        extension: 'pdf',
        contentType: 'application/pdf',
        sizeBytes: 128,
        status: 'READY',
        scanStatus: 'PASSED',
        downloadable: true,
        uploadedBy: OMS_CUSTOMER.account,
        uploadedEnd: 'OMS',
        createdAt: '2026-12-27T01:00:00Z',
      },
      {
        id: 128502,
        ticketId: ticket.id,
        fileName: 'evil.zip',
        extension: 'zip',
        contentType: 'application/zip',
        sizeBytes: 256,
        status: 'QUARANTINED',
        scanStatus: 'INFECTED',
        downloadable: false,
        uploadedBy: OMS_CUSTOMER.account,
        uploadedEnd: 'OMS',
        createdAt: '2026-12-27T01:00:00Z',
      },
    ];
    const uploads: string[] = [];
    const ratings: Array<{ url: string; body: any }> = [];
    await page.route('**/api/oms/warehouses/business**', (route) =>
      route.fulfill(ok([{ id: 1, code: 'DEVWH01', name: 'R128 仓' }])),
    );
    await page.route('**/api/oms/tickets**', async (route) => {
      const req = route.request();
      const url = req.url();
      if (url.includes('/attachments') && req.method() === 'GET') {
        return route.fulfill(ok(attachments));
      }
      if (url.includes('/attachments') && req.method() === 'POST') {
        uploads.push(url);
        const att = {
          id: 128503,
          ticketId: ticket.id,
          fileName: 'new.pdf',
          extension: 'pdf',
          contentType: 'application/pdf',
          sizeBytes: 64,
          status: 'READY',
          scanStatus: 'PASSED',
          downloadable: true,
          uploadedBy: OMS_CUSTOMER.account,
          uploadedEnd: 'OMS',
          createdAt: '2026-12-27T02:00:00Z',
        };
        attachments.push(att);
        return route.fulfill(ok(att));
      }
      if (url.includes('/rating')) {
        const body = req.postDataJSON();
        ratings.push({ url, body });
        ticket.satisfactionScore = body.score;
        ticket.satisfactionComment = body.comment ?? null;
        return route.fulfill(ok({ ...ticket }));
      }
      if (req.method() === 'GET' && /\/tickets\/128401(\?|$)/.test(url)) {
        return route.fulfill(ok({ ticket: { ...ticket }, replies: [] }));
      }
      return route.fulfill(ok({ items: [{ ...ticket }], total: 1, page: 0, size: 10 }));
    });
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await page.goto('/#/service/workorders');
    await expect(page.getByTestId('oms-tickets-table')).toContainText('WO-R128-OMS');
    await page.getByTestId('oms-tickets-row-view-WO-R128-OMS').click();

    // 附件：READY 可下载、QUARANTINED 隔离明示无下载钮
    await expect(page.getByTestId('oms-tickets-attachment-128501')).toContainText('evidence.pdf');
    await expect(page.getByTestId('oms-tickets-attachment-download-128501')).toBeVisible();
    await expect(page.getByTestId('oms-tickets-attachment-128502')).toContainText('隔离');
    await expect(page.getByTestId('oms-tickets-attachment-blocked-128502')).toBeVisible();
    await expect(page.getByTestId('oms-tickets-attachment-download-128502')).toHaveCount(0);

    // 上传走端点带 account
    await page.getByTestId('oms-tickets-attachment-file').setInputFiles({
      name: 'new.pdf',
      mimeType: 'application/pdf',
      buffer: Buffer.from('%PDF-1.7 r128'),
    });
    await expect.poll(() => uploads.length).toBe(1);
    expect(decodeURIComponent(uploads[0])).toContain(`account=${OMS_CUSTOMER.account}`);
    await expect(page.getByTestId('oms-tickets-attachment-128503')).toContainText('new.pdf');

    // 满意度：选 5 星 + 说明提交，一次定版呈现
    await page.getByTestId('oms-tickets-rating-score').locator('.el-rate__item').nth(4).click();
    await fillByTestId(page, 'oms-tickets-rating-comment', '处理及时');
    await page.getByTestId('oms-tickets-rating-submit').click();
    await expect.poll(() => ratings.length).toBe(1);
    expect(ratings[0].body.score).toBe(5);
    expect(ratings[0].body.comment).toBe('处理及时');
    await expect(page.getByTestId('oms-tickets-rating-done')).toContainText('5 分');
    await expect(page.getByTestId('oms-tickets-rating-done')).toContainText('已定版不可改');
    await expect(page.getByTestId('oms-tickets-rating-submit')).toHaveCount(0);
  });
});
