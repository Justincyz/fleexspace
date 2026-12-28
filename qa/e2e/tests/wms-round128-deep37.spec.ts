import { expect, test } from '@playwright/test';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';

/**
 * 第 128 轮 · 深挖三十七轮前端 WMS 页面腿（frontend §129）：
 * 本仓工单附件清单隔离明示/上传带 warehouseId、满意度只读。
 * 端点 route 注入回执并捕获入参；真实端点语义由 Cucumber
 * R128-01/02 核。
 */

function ok(data: unknown) {
  return {
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({ code: '0', message: 'ok', data }),
  };
}

test.describe('第 128 轮 · 深挖三十七轮前端 WMS', () => {
  test('WMS本仓工单附件上传与满意度只读', async ({ page }) => {
    const ticket: any = {
      id: 128601,
      docNo: 'WO-R128-WMS',
      customerId: 1,
      warehouseId: 1,
      category: 'INVENTORY',
      priority: 'NORMAL',
      status: 'IN_PROGRESS',
      source: 'OMS',
      title: 'R128 库存工单',
      description: null,
      relatedDocNo: null,
      assignee: null,
      resolution: null,
      resolvedAt: null,
      closedAt: null,
      satisfactionScore: 5,
      satisfactionComment: '很快',
      ratedAt: '2026-12-27T03:00:00Z',
      ratedBy: 'devcust',
      createdAt: '2026-12-27T01:00:00Z',
      updatedAt: '2026-12-27T01:00:00Z',
    };
    const attachments: any[] = [
      {
        id: 128701,
        ticketId: ticket.id,
        fileName: 'evil.zip',
        extension: 'zip',
        contentType: 'application/zip',
        sizeBytes: 256,
        status: 'QUARANTINED',
        scanStatus: 'INFECTED',
        downloadable: false,
        uploadedBy: 'devcust',
        uploadedEnd: 'OMS',
        createdAt: '2026-12-27T01:00:00Z',
      },
    ];
    const uploads: string[] = [];
    await page.route('**/api/wms/tickets**', async (route) => {
      const req = route.request();
      const url = req.url();
      if (url.includes('/attachments') && req.method() === 'GET') {
        return route.fulfill(ok(attachments));
      }
      if (url.includes('/attachments') && req.method() === 'POST') {
        uploads.push(url);
        const att = {
          id: 128702,
          ticketId: ticket.id,
          fileName: 'wh.pdf',
          extension: 'pdf',
          contentType: 'application/pdf',
          sizeBytes: 64,
          status: 'READY',
          scanStatus: 'PASSED',
          downloadable: true,
          uploadedBy: EMPLOYEE.account,
          uploadedEnd: 'WMS',
          createdAt: '2026-12-27T02:00:00Z',
        };
        attachments.push(att);
        return route.fulfill(ok(att));
      }
      if (req.method() === 'GET' && /\/tickets\/128601(\?|$)/.test(url)) {
        return route.fulfill(ok({ ticket: { ...ticket }, replies: [] }));
      }
      return route.fulfill(ok({ items: [{ ...ticket }], total: 1, page: 0, size: 10 }));
    });
    await loginAsEmployee(page, 'wms', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/workorders');
    await expect(page.getByTestId('wms-tickets-table')).toContainText('WO-R128-WMS');
    await page.getByTestId('wms-tickets-row-view-WO-R128-WMS').click();
    await expect(page.getByTestId('wms-tickets-attachment-128701')).toContainText('隔离');
    await expect(page.getByTestId('wms-tickets-attachment-blocked-128701')).toBeVisible();
    await expect(page.getByTestId('wms-tickets-attachment-download-128701')).toHaveCount(0);
    await expect(page.getByTestId('wms-tickets-satisfaction')).toContainText('5 分');

    await page.getByTestId('wms-tickets-attachment-file').setInputFiles({
      name: 'wh.pdf',
      mimeType: 'application/pdf',
      buffer: Buffer.from('%PDF-1.7 r128'),
    });
    await expect.poll(() => uploads.length).toBe(1);
    expect(uploads[0]).toContain('warehouseId=');
    await expect(page.getByTestId('wms-tickets-attachment-128702')).toContainText('wh.pdf');
    await expect(page.getByTestId('wms-tickets-attachment-download-128702')).toBeVisible();
  });
});
