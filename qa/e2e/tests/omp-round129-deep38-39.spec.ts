import { expect, test } from '@playwright/test';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';

/**
 * 第 129 轮 · 深挖三十八/三十九轮前端 OMP 页面腿（frontend
 * §131/§132）：PDA bind-token 列表元数据呈现/撤销确认走端点、
 * 公告详情附件 summary 容量呈现。端点 route 注入回执并捕获
 * 入参；真实端点语义由 Cucumber R129-01/02/05 核。
 */

function ok(data: unknown) {
  return {
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({ code: '0', message: 'ok', data }),
  };
}

test.describe('第 129 轮 · 深挖三十八三十九轮前端 OMP', () => {
  test('OMP绑定令牌列表元数据与撤销', async ({ page }) => {
    const revokes: string[] = [];
    let revoked = false;
    await page.route('**/api/omp/pda/**', async (route) => {
      const req = route.request();
      const url = req.url();
      if (url.includes('/bind-tokens/') && url.endsWith('/revoke')) {
        revokes.push(url);
        revoked = true;
        return route.fulfill(
          ok({
            id: 129101,
            warehouseId: 1,
            status: 'REVOKED',
            expiresAt: '2026-12-28T01:00:00Z',
            consumedAt: null,
            consumedDeviceId: null,
            revokedAt: '2026-12-27T02:00:00Z',
            revokedBy: EMPLOYEE.account,
            issuedBy: EMPLOYEE.account,
            createdAt: '2026-12-27T01:00:00Z',
          }),
        );
      }
      if (url.includes('/bind-tokens')) {
        const status = new URL(url).searchParams.get('status') ?? 'ACTIVE';
        const row = {
          id: 129101,
          warehouseId: 1,
          status: revoked ? 'REVOKED' : 'ACTIVE',
          expiresAt: '2026-12-28T01:00:00Z',
          consumedAt: null,
          consumedDeviceId: null,
          revokedAt: revoked ? '2026-12-27T02:00:00Z' : null,
          revokedBy: revoked ? EMPLOYEE.account : null,
          issuedBy: EMPLOYEE.account,
          createdAt: '2026-12-27T01:00:00Z',
        };
        const items = row.status === status ? [row] : [];
        return route.fulfill(ok({ items, total: items.length, page: 0, size: 20 }));
      }
      return route.fulfill(ok({ items: [], total: 0, page: 0, size: 20 }));
    });
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/tools/pda-devices');
    const table = page.getByTestId('omp-pda-devices-token-table');
    await expect(table).toContainText('129101');
    await expect(table).toContainText('有效');
    await expect(table).not.toContainText('bindToken');
    await page.getByTestId('omp-pda-devices-token-row-revoke-129101').click();
    await expect(page.getByTestId('omp-pda-devices-token-revoke-dialog')).toBeVisible();
    await page
      .getByTestId('omp-pda-devices-token-revoke-dialog')
      .getByRole('button', { name: /确|撤销/ })
      .last()
      .click();
    await expect.poll(() => revokes.length).toBe(1);
    expect(revokes[0]).toContain('/api/omp/pda/bind-tokens/129101/revoke');
    // 撤销后 ACTIVE 列表刷新为空态明示
    await expect(page.getByTestId('omp-pda-devices-token-empty')).toBeVisible();
  });

  test('OMP公告详情附件summary容量呈现', async ({ page }) => {
    const ann: any = {
      id: 129201,
      title: 'R129 公告',
      contentHtml: '<p>R129</p>',
      audience: 'ALL',
      targetCustomerIds: [],
      status: 'PUBLISHED',
      attachments: [
        {
          id: 129301,
          fileName: 'notice.pdf',
          extension: 'pdf',
          contentType: 'application/pdf',
          sizeBytes: 2048,
          status: 'READY',
          scanStatus: 'PASSED',
          downloadable: true,
          createdAt: '2026-12-27T01:00:00Z',
        },
      ],
      createdAt: '2026-12-27T01:00:00Z',
      publishedAt: '2026-12-27T01:00:00Z',
    };
    await page.route('**/api/omp/announcements**', async (route) => {
      const url = route.request().url();
      if (url.includes('/attachments/summary')) {
        return route.fulfill(
          ok({
            count: 2,
            totalSizeBytes: 4096,
            maxCount: 10,
            maxFileSizeBytes: 10 * 1024 * 1024,
            remainingCount: 8,
          }),
        );
      }
      if (/\/announcements\/129201(\?|$)/.test(url)) return route.fulfill(ok({ ...ann }));
      return route.fulfill(ok([{ ...ann }]));
    });
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/system/announcements');
    await expect(page.getByTestId('omp-announcements-table')).toContainText('R129 公告');
    await page.getByTestId('omp-announcements-row-detail-129201').click();
    const summary = page.getByTestId('omp-announcements-detail-attachment-summary');
    await expect(summary).toContainText('已上传 2/10 份');
    await expect(summary).toContainText('还可上传 8 份');
  });
});
