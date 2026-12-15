import { expect, test } from '@playwright/test';
import { wmsHomeRange, wmsHomeSummary } from '../lib/api';
import {
  expectHomeRangeCard,
  queryHomeRange,
  switchHomeRangeCaliber,
} from '../lib/home-range';
import { EMPLOYEE, SEED_WAREHOUSE_CODE, SEED_WAREHOUSE_ID } from '../lib/env';
import { loginAsEmployee } from '../lib/login';

/**
 * B10 收尾 · G7 首页概览卡页面腿（QA 第 53 轮，2026-12-13；
 * 第 58 轮随 WP-10 盘点 #2/#3/#5 扩真实数据断言）。
 *
 * TC-WP10-004/006/007 的 WMS 腿：当前仓库卡范围与作业时区
 * 口径明示；待处理队列卡五计数（待收货/待上架/待出库/截单
 * 待处理/换标待处理）与库存卡两值（有可用库存的 SKU 数 /
 * 在库总数不含在途，口径名随响应）与 GET /api/wms/home/
 * summary REST 真源逐值一致，范围 = 当前仓库；原骨架文案与
 * 建设进度卡已退役（wms-home-progress-card 缺席断言）。第 59
 * 轮随盘点 #6/#7（D0016）扩区间单量/费用卡腿：默认近 7 日、
 * 自定义过去区间、逐币种费用、已产生/已结算切换与重置，
 * 数值与 GET /api/wms/home/range REST 真源逐值一致，通用
 * 费用无仓库归属不计入本仓明示；人效（#8）本期不做。
 *
 * 缺陷 D-53-02（S2，QA 第 53 轮真浏览器首跑实证）：real 模式
 * WMS 首页当前仓库卡整卡消失，控制台 RangeError: Invalid time
 * zone specified:（空时区）。根因线索：会话装配把仓库 timeZone
 * 置空串（shared mock.ts 登记 /me 不含时区），HomeView 未像
 * TransshipmentView 以 `|| 'UTC'` 兜底即调用
 * formatDateTimeInTimeZone，渲染抛错使该卡落空。当前仓库卡例
 * 按正确行为保留并 fixme 隔离；队列/库存卡腿独立成例照常转化。
 * Frontend/Backend 修复后去 fixme 复跑销项。
 *
 * D-53-02 已销项（QA 第 54 轮，2026-12-13）：/me 时区下发 +
 * 装配消费修复全链合入 main 后，本轮去掉 fixme 以原断言
 * 真浏览器复跑转绿；见第 54 轮报告。
 */

test.describe('B10 G7 首页卡 · TC-WP10-004/006/007 WMS 范围腿', () => {
  // D-53-02 销项（第 54 轮）：断言按三卡补标的正确呈现原样
  // 保留，去 fixme 真浏览器复跑。
  test('TC-WP10-004/006/007 WMS 当前仓库卡范围与时区口径明确', async ({ page }) => {
    await loginAsEmployee(page, 'wms', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/home');

    const warehouse = page.getByTestId('wms-home-warehouse-card');
    await expect(warehouse).toBeVisible();
    await expect(warehouse).toContainText('当前仓库');
    await expect(warehouse).toContainText(SEED_WAREHOUSE_CODE);
    await expect(warehouse).toContainText('作业时间按仓库时区记录展示');
    await expect(warehouse).not.toContainText('可用 SKU');
    await expect(warehouse).not.toContainText('在库总数');
  });

  test('TC-WP10-004/006/007 WMS 五队列与两值真实数一致且建设进度卡退役', async ({ page }) => {
    const summary = await wmsHomeSummary();
    expect(summary.scope).toBe('WAREHOUSE');
    expect(summary.warehouseId).toBe(SEED_WAREHOUSE_ID);

    await loginAsEmployee(page, 'wms', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/home');

    await expect(page.getByTestId('wms-home-summary-error')).toHaveCount(0);
    // 建设进度卡随真实队列数值落地退役（盘点 #5）。
    await expect(page.getByTestId('wms-home-progress-card')).toHaveCount(0);

    const queue = page.getByTestId('wms-home-queue-card');
    await expect(queue).toBeVisible();
    await expect(queue).toContainText('待处理队列（当前仓库）');
    await expect(page.getByTestId('wms-home-queue-pending-receiving')).toHaveText(
      `待收货：${summary.pendingReceivingCount} 单`,
    );
    await expect(page.getByTestId('wms-home-queue-pending-putaway')).toHaveText(
      `待上架：${summary.pendingPutawayCount} 单`,
    );
    await expect(page.getByTestId('wms-home-queue-pending-outbound')).toHaveText(
      `待出库：${summary.pendingOutboundCount} 单`,
    );
    await expect(page.getByTestId('wms-home-queue-pending-interception')).toHaveText(
      `截单待处理：${summary.pendingInterceptionCount} 单`,
    );
    await expect(page.getByTestId('wms-home-queue-pending-relabel')).toHaveText(
      `换标待处理：${summary.pendingRelabelCount} 单`,
    );

    const stock = page.getByTestId('wms-home-stock-card');
    await expect(stock).toBeVisible();
    await expect(stock).toContainText('库存概览（当前仓库）');
    await expect(page.getByTestId('wms-home-stock-available-sku')).toHaveText(
      `${summary.availableSkuCaliber}：${summary.availableSkuCount}`,
    );
    await expect(page.getByTestId('wms-home-stock-total')).toHaveText(
      `${summary.stockInWarehouseCaliber}：${summary.stockInWarehouseTotal}`,
    );
    await expect(stock).toContainText(
      '与 OMS 口径不同：OMS 可用 SKU 为已审核在册数、在库总数含在途',
    );

    // 第 59 轮（盘点 #6/#7）：区间单量/费用卡默认近 7 日。
    const rangeDefault = await wmsHomeRange();
    expect(rangeDefault.scope).toBe('WAREHOUSE');
    expect(rangeDefault.warehouseId).toBe(SEED_WAREHOUSE_ID);
    await expect(page.getByTestId('wms-home-range-card')).toContainText('通用费用');
    await expectHomeRangeCard(page, 'wms', rangeDefault);

    const shift = (iso: string, days: number) => {
      const d = new Date(`${iso}T12:00:00Z`);
      d.setUTCDate(d.getUTCDate() + days);
      return d.toISOString().slice(0, 10);
    };
    const pastFrom = shift(rangeDefault.to, -10);
    const pastTo = shift(rangeDefault.to, -8);
    await queryHomeRange(page, 'wms', pastFrom, pastTo);
    await expectHomeRangeCard(page, 'wms', await wmsHomeRange({ from: pastFrom, to: pastTo }));

    await switchHomeRangeCaliber(page, 'wms', '已结算（已出账）');
    await expectHomeRangeCard(
      page,
      'wms',
      await wmsHomeRange({ from: pastFrom, to: pastTo, feeCaliber: 'SETTLED' }),
    );
    await page.getByTestId('wms-home-range-reset').click();
    await expectHomeRangeCard(page, 'wms', await wmsHomeRange());
  });
});
