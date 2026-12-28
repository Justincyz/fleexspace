import { expect, test } from '@playwright/test';
import {
  discardAnnouncementFixture,
  publishAnnouncementWithAttachmentFixture,
} from '../lib/api';
import { OMS_CUSTOMER } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';

/**
 * 第 129 轮 · 深挖三十八/三十九轮前端 OMS 页面腿（frontend
 * §131/§132）：首页公告附件 summary 真实呈现（REST 预置带附件
 * 公告，summary 端点真回读）、工单附件 summary 容量呈现
 * （route 注入）。真实端点语义由 Cucumber R129-04/05 核。
 */

const PDF = Buffer.from('%PDF-1.7\n%fleex-e2e-r129-oms\n', 'utf8');

function ok(data: unknown) {
  return {
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({ code: '0', message: 'ok', data }),
  };
}

test.describe('第 129 轮 · 深挖三十八三十九轮前端 OMS', () => {
  test('OMS首页公告附件summary真实呈现', async ({ page }) => {
    const fixture = await publishAnnouncementWithAttachmentFixture('r129.pdf', PDF);
    try {
      await prepareOmsTrustedDevice(page);
      await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
      const popup = page.getByTestId('oms-announcement-popup');
      await expect(popup).toBeVisible();
      await page.getByTestId(`oms-announcement-popup-ack-${fixture.announcementId}`).click();
      try {
        await page.getByTestId('oms-announcement-popup-close').click({ timeout: 3000 });
      } catch {
        // 弹窗已自动关闭
      }
      await expect(popup).toBeHidden();
      const warnConfirm = page.getByTestId('oms-home-balance-warning-confirm');
      try {
        await warnConfirm.waitFor({ state: 'visible', timeout: 10000 });
        await warnConfirm.click();
        await expect(page.getByTestId('oms-home-balance-warning-dialog')).toBeHidden();
      } catch {
        // 无预警弹窗时直行
      }
      const summary = page.getByTestId(
        `oms-home-announcement-attachment-summary-${fixture.announcementId}`,
      );
      await expect(summary).toContainText('已上传 1/10 份');
      await expect(summary).toContainText('还可上传 9 份');
    } finally {
      await discardAnnouncementFixture(fixture.announcementId);
    }
  });

  test('OMS工单附件summary容量呈现', async ({ page }) => {
    const ticket: any = {
      id: 129401,
      docNo: 'WO-R129-OMS',
      customerId: 1,
      warehouseId: 1,
      category: 'GENERAL',
      priority: 'NORMAL',
      status: 'OPEN',
      source: 'OMS',
      title: 'R129 客户工单',
      description: null,
      relatedDocNo: null,
      assignee: null,
      resolution: null,
      resolvedAt: null,
      closedAt: null,
      satisfactionScore: null,
      satisfactionComment: null,
      ratedAt: null,
      ratedBy: null,
      createdAt: '2026-12-27T01:00:00Z',
      updatedAt: '2026-12-27T01:00:00Z',
    };
    await page.route('**/api/oms/warehouses/business**', (route) =>
      route.fulfill(ok([{ id: 1, code: 'DEVWH01', name: 'R129 仓' }])),
    );
    await page.route('**/api/oms/tickets**', async (route) => {
      const url = route.request().url();
      if (url.includes('/attachments/summary')) {
        return route.fulfill(
          ok({
            count: 3,
            totalSizeBytes: 3072,
            maxCount: 10,
            maxFileSizeBytes: 10 * 1024 * 1024,
            remainingCount: 7,
          }),
        );
      }
      if (url.includes('/attachments')) return route.fulfill(ok([]));
      if (/\/tickets\/129401(\?|$)/.test(url)) {
        return route.fulfill(ok({ ticket: { ...ticket }, replies: [] }));
      }
      return route.fulfill(ok({ items: [{ ...ticket }], total: 1, page: 0, size: 10 }));
    });
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await page.goto('/#/service/workorders');
    await expect(page.getByTestId('oms-tickets-table')).toContainText('WO-R129-OMS');
    await page.getByTestId('oms-tickets-row-view-WO-R129-OMS').click();
    const summary = page.getByTestId('oms-tickets-attachment-summary');
    await expect(summary).toContainText('已上传 3/10 份');
    await expect(summary).toContainText('还可上传 7 份');
  });
});
