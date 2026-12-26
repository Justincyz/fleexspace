import { expect, test } from '@playwright/test';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { fillByTestId } from '../lib/ui';

/**
 * 第 125 轮 · 深挖三十二/三十三轮前端页面腿（frontend §124/§125）：
 * ① 回传消息认领列真呈现：SENDING 行认领人/认领时刻/租约到期，
 *    租约过期明示待回收（backend §153 认领三字段下发呈现面；
 *    消息列表 route 注入认领行，其余面真实加载）。
 * ② 凭证保留期清理面门控：未预览真清禁用、非法天数拦截、
 *    预览后天数变更真清再禁用、真清二次确认后结果明示
 *    （清理端点 route 注入回执并捕获 dryRun 入参；真实端点
 *    租户隔离/dry-run 默认/真清 REMOVED 由 Cucumber R125-04 核）。
 * ③ 费用单 real 四面接线：列表按客户加载、详情双面行、手动
 *    调整走端点、重新计费走端点（四端点 route 注入并捕获入参；
 *    此前 real 锁藏演示数据，§125 整面接线）。
 */

function ok(data: unknown) {
  return {
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({ code: '0', message: 'ok', data }),
  };
}

test.describe('第 125 轮 · 深挖三十二三十三轮前端 OMP', () => {
  test('回传消息认领列真呈现含租约过期明示', async ({ page }) => {
    const now = Date.now();
    const row = (id: number, claimedBy: string, leaseUntil: number) => ({
      id,
      direction: 'OUTBOUND',
      connectionId: 1,
      messageType: 'PLATFORM_INVENTORY_PUSH',
      poolEntryId: null,
      forecastPoolEntryId: null,
      externalRef: `R125-${id}`,
      status: 'SENDING',
      outcome: null,
      attempts: 1,
      nextRetryAt: new Date(leaseUntil).toISOString(),
      lastError: null,
      ownerAccount: 'qaauto',
      sentAt: null,
      createdAt: new Date(now - 600_000).toISOString(),
      claimedBy,
      claimedAt: new Date(now - 300_000).toISOString(),
      leaseUntil: new Date(leaseUntil).toISOString(),
    });
    await page.route('**/api/omp/integration/messages**', async (route) => {
      if (route.request().method() !== 'GET') return route.continue();
      await route.fulfill(
        ok([row(125001, 'r125-worker-live', now + 1_800_000), row(125002, 'r125-worker-old', now - 300_000)]),
      );
    });
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/tools/push-records');
    await page.locator('.el-tabs__item', { hasText: '回传消息' }).first().click();
    const live = page.getByTestId('omp-integration-message-claimed-by-125001');
    await expect(live).toBeVisible();
    await expect(live).toContainText('r125-worker-live');
    await expect(live).toContainText('租约至');
    await expect(live).not.toContainText('待回收');
    const expired = page.getByTestId('omp-integration-message-claimed-by-125002');
    await expect(expired).toContainText('r125-worker-old');
    await expect(expired).toContainText('租约已过期待回收');
  });

  test('凭证保留期清理面预览门控与真清确认', async ({ page }) => {
    const calls: Array<{ retentionDays: number; dryRun: boolean }> = [];
    await page.route('**/api/omp/recharges/voucher-retention/cleanup', async (route) => {
      const body = route.request().postDataJSON() as { retentionDays: number; dryRun: boolean };
      calls.push(body);
      await route.fulfill(
        ok({
          enabled: true,
          dryRun: body.dryRun,
          retentionDays: body.retentionDays,
          candidates: 2,
          removed: body.dryRun ? 0 : 2,
          removedBytes: body.dryRun ? 0 : 2468,
          deleteFailures: 0,
        }),
      );
    });
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/customer/recharge-audit');
    await expect(page.getByTestId('omp-recharge-audit-retention')).toBeVisible();
    const cleanupBtn = page.getByTestId('omp-recharge-audit-retention-cleanup');
    await expect(cleanupBtn).toBeDisabled();

    // 非法天数前端拦截不发请求
    await fillByTestId(page, 'omp-recharge-audit-retention-days', '0');
    await page.getByTestId('omp-recharge-audit-retention-dry-run').click();
    await expect(page.locator('.el-message', { hasText: '1~36500' })).toBeVisible();
    expect(calls.length).toBe(0);

    // 预览后真清可用；改天数与预览不一致真清再禁用
    await fillByTestId(page, 'omp-recharge-audit-retention-days', '365');
    await page.getByTestId('omp-recharge-audit-retention-dry-run').click();
    const result = page.getByTestId('omp-recharge-audit-retention-result');
    await expect(result).toContainText('预览（dry-run，未删除）');
    await expect(result).toContainText('候选 2 份');
    await expect(cleanupBtn).toBeEnabled();
    await fillByTestId(page, 'omp-recharge-audit-retention-days', '366');
    await expect(cleanupBtn).toBeDisabled();
    await fillByTestId(page, 'omp-recharge-audit-retention-days', '365');
    await expect(cleanupBtn).toBeEnabled();

    // 真清二次确认 → 结果明示，入参 dryRun 显式 false
    await cleanupBtn.click();
    const dialog = page.getByTestId('omp-recharge-audit-retention-cleanup-dialog');
    await expect(dialog).toBeVisible();
    await page
      .getByTestId('omp-recharge-audit-retention-cleanup-dialog-confirm')
      .evaluate((el) => (el as HTMLElement).click());
    await expect(result).toContainText('真清完成');
    await expect(result).toContainText('已清理 2 份');
    expect(calls).toEqual([
      { retentionDays: 365, dryRun: true },
      { retentionDays: 365, dryRun: false },
    ]);
  });

  test('费用单real四面列表详情调整重算', async ({ page }) => {
    const doc = {
      id: 125001,
      docNo: 'R125-FD-001',
      sourceType: 'OUTBOUND',
      sourceDocNo: 'R125-OBS-001',
      customerId: 1,
      warehouseId: 1,
      totalAmount: '6.5000',
      status: 'BILLED',
      businessDate: '2026-12-25',
      costStatus: 'CALCULATED',
      costTotalAmount: '4.0000',
      costNote: null,
      currency: 'USD',
      billId: null,
      settlementAmount: '6.5000',
      adjusted: false,
      lines: [
        {
          side: 'RECEIVABLE',
          feeItemId: null,
          feeItemName: 'R125出库操作费',
          qty: 1,
          unitPrice: '6.5000',
          amount: '6.5000',
          calcTrace: null,
        },
        {
          side: 'COST',
          feeItemId: null,
          feeItemName: 'R125成本行',
          qty: 1,
          unitPrice: '4.0000',
          amount: '4.0000',
          calcTrace: null,
        },
      ],
    };
    let adjustBody: unknown = null;
    let recalcCalls = 0;
    await page.route('**/api/omp/fee-documents**', async (route) => {
      const url = new URL(route.request().url());
      const method = route.request().method();
      if (method === 'GET' && url.pathname.endsWith('/fee-documents')) {
        return route.fulfill(ok([doc]));
      }
      if (method === 'GET' && url.pathname.endsWith('/fee-documents/125001')) {
        return route.fulfill(ok(doc));
      }
      if (method === 'POST' && url.pathname.endsWith('/adjustments')) {
        adjustBody = route.request().postDataJSON();
        return route.fulfill(
          ok({
            document: { ...doc, adjusted: true, settlementAmount: '8.0000' },
            warning: '调整后不可重新计费',
          }),
        );
      }
      if (method === 'POST' && url.pathname.endsWith('/recalculate')) {
        recalcCalls += 1;
        return route.fulfill(
          ok({ id: 125099, type: 'FEE_RECALCULATE', status: 'SUCCESS', failureReason: null }),
        );
      }
      return route.continue();
    });
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/finance/fee-documents');
    const table = page.getByTestId('omp-fee-documents-table');
    await expect(table).toBeVisible();
    await expect(table).toContainText('R125-FD-001');
    await expect(page.getByTestId('omp-fee-documents-real-note')).toBeHidden();

    // 详情双面行
    await page.getByTestId('omp-fee-documents-row-view-R125-FD-001').click();
    const dialog = page.getByTestId('omp-fee-documents-dialog');
    await expect(dialog).toBeVisible();
    await expect(page.getByTestId('omp-fee-documents-receivable-table')).toContainText(
      'R125出库操作费',
    );
    await page.locator('.el-dialog__headerbtn:visible').last().click();
    await expect(dialog).toBeHidden();

    // 重新计费走端点
    await page.getByTestId('omp-fee-documents-row-recalculate-R125-FD-001').click();
    await expect(page.locator('.el-message', { hasText: '重新计费任务 #125099 已完成' })).toBeVisible();
    expect(recalcCalls).toBe(1);

    // 手动调整走端点（人工行名称+金额）
    await page.getByTestId('omp-fee-documents-row-adjust-R125-FD-001').click();
    await fillByTestId(page, 'omp-fee-documents-adjust-name-input', 'R125人工调整');
    await fillByTestId(page, 'omp-fee-documents-adjust-amount-input', '1.5');
    await page.getByTestId('omp-fee-documents-adjust-dialog-confirm').click();
    const confirm = page.getByTestId('omp-fee-documents-adjust-dialog-confirm');
    await confirm.last().evaluate((el) => (el as HTMLElement).click());
    await expect
      .poll(() => adjustBody)
      .toEqual({ feeItemId: null, name: 'R125人工调整', amount: 1.5 });
  });
});
