import { expect, test } from '@playwright/test';
import { EMPLOYEE, SEED_WAREHOUSE_CODE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';

/**
 * B10 收尾 · G7 首页概览卡页面腿（QA 第 53 轮，2026-12-13）。
 *
 * TC-WP10-004/006/007 的 WMS 现行可达腿：当前仓库、待处理队列、
 * 建设进度三卡可按 testid 定位，仓库范围与作业时区口径明示；
 * 首页不呈现与 OMS 同名的「可用 SKU」「在库总数」指标，避免
 * 同名不同义混用。WMS「有可用库存 SKU 数」、不含在途的在库
 * 总数、真实队列数值、自定义区间单量、费用卡及人效/出库效率
 * 口径面现行首页均未呈现，登记未转，不以骨架卡冒充。
 *
 * 缺陷 D-53-02（S2，QA 第 53 轮真浏览器首跑实证）：real 模式
 * WMS 首页当前仓库卡整卡消失，控制台 RangeError: Invalid time
 * zone specified:（空时区）。根因线索：会话装配把仓库 timeZone
 * 置空串（shared mock.ts 登记 /me 不含时区），HomeView 未像
 * TransshipmentView 以 `|| 'UTC'` 兜底即调用
 * formatDateTimeInTimeZone，渲染抛错使该卡落空。当前仓库卡例
 * 按正确行为保留并 fixme 隔离；队列/进度卡与同名指标缺席腿
 * 独立成例照常转化。Frontend/Backend 修复后去 fixme 复跑销项。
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

  test('TC-WP10-004/006/007 WMS 队列/进度卡范围明确且无 OMS 同名库存指标', async ({ page }) => {
    await loginAsEmployee(page, 'wms', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/home');

    const queue = page.getByTestId('wms-home-queue-card');
    const progress = page.getByTestId('wms-home-progress-card');

    await expect(queue).toBeVisible();
    await expect(queue).toContainText('待处理队列');
    await expect(queue).toContainText('待收货 / 待上架 / 待出库队列');

    await expect(progress).toBeVisible();
    await expect(progress).toContainText('建设进度');

    for (const card of [queue, progress]) {
      await expect(card).not.toContainText('可用 SKU');
      await expect(card).not.toContainText('在库总数');
    }
  });
});
