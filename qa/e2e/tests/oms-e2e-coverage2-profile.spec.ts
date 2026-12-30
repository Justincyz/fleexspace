import { expect, test } from '@playwright/test';
import { OMS_CUSTOMER } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';
import { fillByTestId } from '../lib/ui';

/**
 * E2E 覆盖补齐第二轮（OMS）：个人中心、API 信息、退货出库、换标此前
 * 零 E2E 覆盖。真实后端栈页面点击：个人中心账号回显、API 信息凭证表
 * 呈现、退货出库关键词查询/重置、换标列表呈现。退货出库/换标为
 * B15 口径页面，本卷只验列表与筛选点击，不发起出库/换标动作。
 */

test.describe('E2E覆盖二 · OMS 个人中心/API信息/退货出库/换标真实点击流', () => {
  test('个人中心账号回显与 API 信息凭证表', async ({ page }) => {
    test.setTimeout(120_000);
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await page.goto('/#/profile');
    const card = page.getByTestId('oms-profile-card');
    await expect(card).toBeVisible();
    await expect(card).toContainText(OMS_CUSTOMER.account);
    await page.reload();
    await expect(card).toContainText(OMS_CUSTOMER.account);
    await page.goto('/#/system/api-info');
    await expect(page.getByTestId('oms-api-info-table')).toBeVisible();
    await expect(page.getByTestId('oms-api-info-load-error')).toHaveCount(0);
  });

  test('退货出库关键词查询重置与换标列表', async ({ page }) => {
    test.setTimeout(120_000);
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await page.goto('/#/fba/outbound');
    const table = page.getByTestId('oms-return-outbound-table');
    await expect(table).toBeVisible();
    await expect(page.getByTestId('oms-return-outbound-list-error')).toHaveCount(0);
    await expect(page.getByTestId('oms-return-outbound-pagination')).toBeVisible();
    // 不存在关键词查询 → 空表；重置恢复
    await fillByTestId(page, 'oms-return-outbound-keyword-input', 'NO-SUCH-DOC-E2E2');
    await page.getByTestId('oms-return-outbound-query').click();
    await expect(table).toContainText('暂无数据');
    await page.getByTestId('oms-return-outbound-reset').click();
    await expect(table).toBeVisible();
    await expect(page.getByTestId('oms-return-outbound-list-error')).toHaveCount(0);

    await page.goto('/#/fba/relabel');
    await expect(page.getByTestId('oms-relabel-table')).toBeVisible();
    await expect(page.getByTestId('oms-relabel-page-error')).toHaveCount(0);
    await page.reload();
    await expect(page.getByTestId('oms-relabel-table')).toBeVisible();
  });
});
