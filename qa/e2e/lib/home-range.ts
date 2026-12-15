import { expect, type Page } from '@playwright/test';
import type { HomeRangeSummary } from './api';
import { selectOptionByTestId } from './ui';

/**
 * 第 59 轮 · 三端首页区间单量/费用卡页面腿共享断言（WP-10
 * 盘点 #6/#7，D0016）。三端卡同形（testid 前缀 omp/oms/wms），
 * 数值与 REST 真源逐值对照；自定义区间经 daterange 两输入填
 * 起止日期后点查询，费用口径经 select 切换已产生/已结算。
 */

function money4(v: number): string {
  return Number(v).toFixed(4);
}

/** 区间卡数值/逐币种费用/口径名与 REST 真源一致且无错误区。 */
export async function expectHomeRangeCard(
  page: Page,
  prefix: 'omp' | 'oms' | 'wms',
  summary: HomeRangeSummary,
): Promise<void> {
  const card = page.getByTestId(`${prefix}-home-range-card`);
  await expect(card).toBeVisible();
  await expect(page.getByTestId(`${prefix}-home-range-error`)).toHaveCount(0);
  await expect(page.getByTestId(`${prefix}-home-range-inbound-count`)).toHaveText(
    `入库单量：${summary.inboundOrderCount} 单`,
  );
  await expect(page.getByTestId(`${prefix}-home-range-outbound-count`)).toHaveText(
    `出库单量：${summary.outboundOrderCount} 单`,
  );
  const fees = page.getByTestId(`${prefix}-home-range-fees`);
  await expect(fees).toContainText(`${summary.feeCaliberLabel}（逐币种单列，不折算）`);
  if (summary.feesByCurrency.length === 0) {
    await expect(page.getByTestId(`${prefix}-home-range-fees-empty`)).toHaveText('暂无费用');
  } else {
    await expect(page.getByTestId(`${prefix}-home-range-fees-empty`)).toHaveCount(0);
    for (const row of summary.feesByCurrency) {
      await expect(page.getByTestId(`${prefix}-home-range-fee-${row.currency}`)).toHaveText(
        `${money4(row.amount)} ${row.currency}（${row.documentCount} 笔）`,
      );
    }
  }
  await expect(card).toContainText('单量按创建时间；费用按业务日期');
  await expect(card).toContainText('仓库当地时间后台留痕');
}

/** daterange 自定义起止并查询（输入落点在 picker 外包 div 内）。 */
export async function queryHomeRange(
  page: Page,
  prefix: 'omp' | 'oms' | 'wms',
  from: string,
  to: string,
): Promise<void> {
  const inputs = page.getByTestId(`${prefix}-home-range-picker`).locator('input');
  await expect(inputs).toHaveCount(2);
  await inputs.nth(0).fill(from);
  await inputs.nth(1).fill(to);
  await page.keyboard.press('Enter');
  await page.getByTestId(`${prefix}-home-range-query`).click();
}

/** 费用口径切换（已产生 / 已结算（已出账））并查询。 */
export async function switchHomeRangeCaliber(
  page: Page,
  prefix: 'omp' | 'oms' | 'wms',
  label: '已产生' | '已结算（已出账）',
): Promise<void> {
  await selectOptionByTestId(page, `${prefix}-home-range-fee-caliber-select`, label);
  await page.getByTestId(`${prefix}-home-range-query`).click();
}
