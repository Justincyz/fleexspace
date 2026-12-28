import { expect, test } from '@playwright/test';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { fillByTestId } from '../lib/ui';

/**
 * 第 128 轮 · 深挖三十七轮前端 OMP 页面腿（frontend §129）：
 * 工单附件清单/终态禁传明示、满意度只读呈现、预警规则新条件
 * 「工单SLA超时」可勾选填阈值建规则。端点 route 注入回执并
 * 捕获入参；真实端点语义由 Cucumber R128-01/02/04/05 核。
 */

function ok(data: unknown) {
  return {
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({ code: '0', message: 'ok', data }),
  };
}

test.describe('第 128 轮 · 深挖三十七轮前端 OMP', () => {
  test('OMP工单附件终态禁传与满意度只读', async ({ page }) => {
    const ticket: any = {
      id: 128201,
      docNo: 'WO-R128-OMP',
      customerId: 1,
      warehouseId: 1,
      category: 'FEE',
      priority: 'HIGH',
      status: 'CLOSED',
      source: 'OMS',
      title: 'R128 费用工单',
      description: null,
      relatedDocNo: null,
      assignee: 'ops-r128',
      resolution: '已处理',
      resolvedAt: '2026-12-27T01:00:00Z',
      closedAt: '2026-12-27T02:00:00Z',
      satisfactionScore: 4,
      satisfactionComment: '处理及时',
      ratedAt: '2026-12-27T03:00:00Z',
      ratedBy: 'devcust',
      createdAt: '2026-12-27T01:00:00Z',
      updatedAt: '2026-12-27T01:00:00Z',
    };
    await page.route('**/api/omp/tickets**', async (route) => {
      const req = route.request();
      const url = req.url();
      if (url.includes('/attachments')) {
        return route.fulfill(
          ok([
            {
              id: 128301,
              ticketId: ticket.id,
              fileName: 'ops.pdf',
              extension: 'pdf',
              contentType: 'application/pdf',
              sizeBytes: 99,
              status: 'READY',
              scanStatus: 'PASSED',
              downloadable: true,
              uploadedBy: 'ops-r128',
              uploadedEnd: 'OMP',
              createdAt: '2026-12-27T01:00:00Z',
            },
          ]),
        );
      }
      if (req.method() === 'GET' && /\/tickets\/128201(\?|$)/.test(url)) {
        return route.fulfill(ok({ ticket: { ...ticket }, replies: [] }));
      }
      return route.fulfill(ok({ items: [{ ...ticket }], total: 1, page: 0, size: 10 }));
    });
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/orders/tickets');
    await expect(page.getByTestId('omp-tickets-table')).toContainText('WO-R128-OMP');
    await page.getByTestId('omp-tickets-row-view-WO-R128-OMP').click();
    await expect(page.getByTestId('omp-tickets-attachment-128301')).toContainText('ops.pdf');
    await expect(page.getByTestId('omp-tickets-attachment-download-128301')).toBeVisible();
    await expect(page.getByTestId('omp-tickets-attachment-terminal')).toContainText('终态');
    await expect(page.getByTestId('omp-tickets-attachment-upload')).toHaveCount(0);
    await expect(page.getByTestId('omp-tickets-satisfaction')).toContainText('4 分');
    await expect(page.getByTestId('omp-tickets-satisfaction')).toContainText('处理及时');
  });

  test('OMP预警规则工单SLA条件建规则', async ({ page }) => {
    const creates: any[] = [];
    await page.route('**/api/omp/warning-rules**', async (route) => {
      const req = route.request();
      if (req.method() === 'POST') {
        const body = req.postDataJSON();
        creates.push(body);
        return route.fulfill(ok({ id: 128901, ...body }));
      }
      return route.fulfill(ok([]));
    });
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/system/alert-settings');
    await page.getByTestId('omp-warning-rules-create').click();
    await fillByTestId(page, 'omp-warning-rules-name-input', 'R128 工单SLA规则');
    const cond = page.getByTestId('omp-warning-rules-cond-WORK_TICKET_SLA_TIMEOUT');
    await expect(cond).toContainText('工单SLA超时');
    await cond.click();
    await fillByTestId(page, 'omp-warning-rules-cond-hours-WORK_TICKET_SLA_TIMEOUT', '24');
    await page.getByTestId('omp-warning-rules-dialog-confirm').click();
    await expect.poll(() => creates.length).toBe(1);
    const conditions = creates[0].conditions as any[];
    expect(
      conditions.some((c) => c.code === 'WORK_TICKET_SLA_TIMEOUT' && Number(c.thresholdHours) === 24),
    ).toBe(true);
  });
});
