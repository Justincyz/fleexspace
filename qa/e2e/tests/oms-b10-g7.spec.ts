import { expect, test, type Page } from '@playwright/test';
import { createSeedOutboundDraft, submitSeedOutboundOrder } from '../lib/api';
import { OMS_CUSTOMER } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';

/**
 * B10 第三批 · G7 TC-WP10 页面集（2026-12-12 转化，第一批）。
 *
 * TC-WP10-003：列表页签计数在数据变更后须实时正确，不得先显
 * 旧值/0 条须刷新。本例以 OMS 出库页签计数为样本：先读基线
 * （全部 = 各状态之和），经 REST 真建一单待提交出库单后整页
 * 刷新，全部/待提交计数各 +1、其余状态不变——计数源与列表
 * 同源全量（OutboundView countOrders 口径）的页面证据。
 * 页签 testid 落 pane 非页签头，计数文本经 tabs 容器 testid 读取。
 *
 * TC-WP10-002（第 51 轮 G7 第二批）：WMS/仓库侧状态变化后 OMS
 * 单据状态须事件驱动秒级一致，不得长时间停旧状态。本例以提交
 * 为状态变化样本：REST 建草稿 → OMS 列表行显「待提交」→ REST
 * 提交 → 整页刷新行即显「仓库处理中」（无滞后窗口展示旧终值）。
 * 收货/上架/出库完成同理的服务端一致性已由各卷 Cucumber 转化，
 * 本例钉页面呈现腿。
 */

const TAB_LABELS = ['全部', '草稿', '待提交', '仓库处理中', '异常', '已出库', '已取消'] as const;

async function readTabCounts(page: Page): Promise<Record<string, number>> {
  const text = (await page.getByTestId('oms-outbound-tabs').textContent()) ?? '';
  const counts: Record<string, number> = {};
  for (const label of TAB_LABELS) {
    const m = text.match(new RegExp(`${label}（(\\d+)）`));
    if (!m) throw new Error(`页签计数未解析：${label}，容器文本=${text}`);
    counts[label] = Number(m[1]);
  }
  return counts;
}

test.describe('B10 G7 · TC-WP10-003 OMS 出库页签计数实时正确', () => {
  test.beforeEach(async ({ page }) => {
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
  });

  test('TC-WP10-003 建单后页签计数全部/待提交同步 +1', async ({ page }) => {
    await page.goto('/#/service/outbound');
    await expect(page.getByTestId('oms-outbound-table')).toBeVisible();
    // 等计数源全量落地（全部计数与各状态之和勾稽成立）再读基线，
    // 避免把异步加载中的 0 值误读为基线。
    await expect
      .poll(async () => {
        const c = await readTabCounts(page);
        return c['全部'] === TAB_LABELS.slice(1).reduce((s, l) => s + c[l], 0);
      })
      .toBe(true);
    const before = await readTabCounts(page);

    await createSeedOutboundDraft();
    await page.reload();
    await expect(page.getByTestId('oms-outbound-table')).toBeVisible();
    await expect
      .poll(async () => (await readTabCounts(page))['全部'])
      .toBe(before['全部'] + 1);
    const after = await readTabCounts(page);
    expect(after['待提交']).toBe(before['待提交'] + 1);
    for (const label of TAB_LABELS.slice(1)) {
      if (label !== '待提交') expect(after[label]).toBe(before[label]);
    }
    expect(after['全部']).toBe(TAB_LABELS.slice(1).reduce((s, l) => s + after[l], 0));
  });

  test('TC-WP10-002 提交后 OMS 列表行状态即时翻仓库处理中', async ({ page }) => {
    const draft = await createSeedOutboundDraft();
    expect(draft.docNo).toBeTruthy();
    await page.goto('/#/service/outbound');
    await expect(page.getByTestId('oms-outbound-table')).toBeVisible();
    const row = page
      .getByTestId('oms-outbound-table')
      .locator('tr', { hasText: draft.docNo! })
      .first();
    await expect(row).toBeVisible();
    await expect(row).toContainText('待提交');

    await submitSeedOutboundOrder(draft.id);
    await page.reload();
    await expect(page.getByTestId('oms-outbound-table')).toBeVisible();
    const rowAfter = page
      .getByTestId('oms-outbound-table')
      .locator('tr', { hasText: draft.docNo! })
      .first();
    await expect(rowAfter).toBeVisible();
    await expect(rowAfter).toContainText('仓库处理中');
    await expect(rowAfter).not.toContainText('待提交');
  });
});
