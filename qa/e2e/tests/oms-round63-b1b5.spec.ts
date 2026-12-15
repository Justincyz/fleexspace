import { expect, test } from '@playwright/test';
import { OMS_CUSTOMER } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';

/**
 * 第 63 轮 · OMS 页面腿（D0017 B5，frontend/README §74）：
 * 首页看板按 key 映射渲染、自定义弹窗目录不含主数据/人效
 * 字段（端过滤）、勾选保存后按配置呈现。REST 数据面归
 * Cucumber round63-b1b5 卷。
 */
test.describe('第 63 轮 · OMS B5 看板页面腿', () => {
  test('看板渲染与自定义目录端过滤、勾选保存', async ({ page }) => {
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await page.goto('/#/home');
    const ack = page.getByTestId('oms-home-balance-warning-confirm');
    if (await ack.isVisible().catch(() => false)) await ack.click();
    await expect(page.getByTestId('oms-dashboard-board')).toBeVisible();
    await expect(page.getByTestId('oms-dashboard-error')).toHaveCount(0);
    await page.getByTestId('oms-dashboard-customize-open').click();
    await expect(page.getByTestId('oms-dashboard-customize-dialog')).toBeVisible();
    await expect(page.getByTestId('oms-dashboard-draft-stock_total_qty')).toBeVisible();
    await expect(page.getByTestId('oms-dashboard-draft-customer_total')).toHaveCount(0);
    await expect(
      page.getByTestId('oms-dashboard-draft-outbound_orders_per_operator'),
    ).toHaveCount(0);
    const visibleBox = page.getByTestId('oms-dashboard-draft-visible-stock_total_qty');
    if (!(await visibleBox.locator('input').isChecked())) await visibleBox.click();
    await page.getByTestId('oms-dashboard-customize-save').click();
    await expect(page.getByTestId('oms-dashboard-customize-dialog')).toBeHidden();
    await expect(page.getByTestId('oms-dashboard-field-stock_total_qty')).toBeVisible();
  });
});
