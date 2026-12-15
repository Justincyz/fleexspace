import { expect, test } from '@playwright/test';
import { createAbnormalOutboundFixture, createGenericFeeFixture } from '../lib/api';
import { OMS_CUSTOMER } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';

/**
 * 第 62 轮 · OMS 页面腿（盘点 A18/A21，frontend/README
 * §70/§71）：出库详情异常记录表（详情 exceptions[] 全量
 * 映射，含状态呈现）与账单页通用费用明细区。数据经 REST
 * 夹具预置（lib/api 第 62 轮组），断言走页面；
 * 通用费用场景后作废清理，不留种子客户残留。
 */
test.describe('第 62 轮 · OMS A18/A21 页面腿', () => {
  test.beforeEach(async ({ page }) => {
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
  });

  test('A18 出库详情异常记录表呈现待处理异常', async ({ page }) => {
    const order = await createAbnormalOutboundFixture();
    await page.goto('/#/service/outbound');
    await expect(page.getByTestId('oms-outbound-table')).toBeVisible();
    const row = page
      .getByTestId('oms-outbound-table')
      .locator('tr', { hasText: order.docNo })
      .first();
    await expect(row).toBeVisible();
    await row.click();
    const table = page.getByTestId('oms-outbound-exceptions-table');
    await expect(table).toBeVisible();
    await expect(table).toContainText('ZONE_WEIGH_VALIDATION');
    await expect(table).toContainText('收件邮编超出物流渠道的分区范围');
    await expect(table).toContainText('待处理');
  });

  test('A21 账单页通用费用明细呈现', async ({ page }) => {
    const fee = await createGenericFeeFixture();
    try {
      await page.goto('/#/account/bills');
      const table = page.getByTestId('oms-generic-fee-table');
      await expect(table).toBeVisible();
      const row = table.locator('tr', { hasText: fee.docNo }).first();
      await expect(row).toBeVisible();
      await expect(row).toContainText(fee.remark);
      await expect(row).toContainText('19.75');
    } finally {
      await fee.voidRecord().catch(() => undefined);
    }
  });
});
