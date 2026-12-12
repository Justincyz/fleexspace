import { expect, test } from '@playwright/test';
import {
  seedCustomerWarningBalance,
  setSeedCustomerWarningBalance,
} from '../lib/api';
import { OMS_CUSTOMER } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';

/**
 * B10 第三批 · G5 OMS 预警呈现（2026-12-12 转化）。
 *
 * TC-WP07-023 页面腿：可下单金额（余额 + 信用）低于预警余额时，
 * OMS 首页须实时呈现余额预警弹窗 + 红标；恢复到阈值以上（本例以
 * 清除预警余额代偿恢复侧）后消失。服务端落记录/去重/设值腿已由
 * Cucumber wp07 卷转化，本文件只钉页面呈现。
 * 夹具：预警余额经 OMP REST 设为 999999（远高于种子客户可下单
 * 金额），收尾恢复原值；登录与断言全走真实页面。
 * testid：红标 oms-home-balance-warning、弹窗
 * oms-home-balance-warning-dialog、确认钮
 * oms-home-balance-warning-confirm。
 *
 * 曾发现缺陷 D-50-01（S2：OMS 首页仪表盘以演示数据计算余额
 * 预警、REST 阈值不触发红标/弹窗且无 testid），Frontend 首页
 * 接 real + 后端余额预警读面落地后第 51 轮去 fixme 真浏览器
 * 复跑销项。
 */

test.describe('B10 G5 · TC-WP07-023 OMS 首页余额预警呈现', () => {
  test.beforeEach(async ({ page }) => {
    await prepareOmsTrustedDevice(page);
  });

  // D-50-01 销项（第 51 轮）：首页已接 real 预警触发，REST 阈值触发
  // 红标/弹窗、清除后消失，原断言不变真浏览器复跑。
  test('TC-WP07-023 首页预警弹窗与红标随阈值触发/恢复', async ({ page }) => {
    const original = await seedCustomerWarningBalance();
    try {
      await setSeedCustomerWarningBalance(999999);
      await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
      await page.goto('/#/home');
      await expect(page.getByTestId('oms-home-announcements')).toBeVisible();
      // 触发侧：红标常驻 + 弹窗明示阈值，确认后弹窗关闭、红标保留。
      await expect(page.getByTestId('oms-home-balance-warning')).toBeVisible();
      await expect(page.getByTestId('oms-home-balance-warning')).toContainText('999999');
      await expect(page.getByTestId('oms-home-balance-warning-dialog')).toBeVisible();
      await page.getByTestId('oms-home-balance-warning-confirm').click();
      await expect(page.getByTestId('oms-home-balance-warning-dialog')).toBeHidden();
      await expect(page.getByTestId('oms-home-balance-warning')).toBeVisible();

      // 恢复侧：清除预警余额（未配置 = 不预警）后刷新，红标与弹窗均消失。
      await setSeedCustomerWarningBalance(null);
      await page.reload();
      await expect(page.getByTestId('oms-home-announcements')).toBeVisible();
      await expect(page.getByTestId('oms-home-balance-warning')).toHaveCount(0);
      await expect(page.getByTestId('oms-home-balance-warning-dialog')).toHaveCount(0);
    } finally {
      await setSeedCustomerWarningBalance(original);
    }
  });
});
