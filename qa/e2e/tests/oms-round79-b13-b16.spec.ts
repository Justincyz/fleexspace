import { expect, test, type Page } from '@playwright/test';
import {
  createOmsSubAccountFixture,
  discardAnnouncementFixture,
  publishAnnouncementContentFixture,
} from '../lib/api';
import { OMS_CUSTOMER } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';

/**
 * 第 79 轮 · OMS 页面腿（D0019 B13/B16③，frontend/README §85）：
 * 登录弹窗与首页公告区消毒渲染（注入不执行）、转运/出库异常
 * 队列/充值三页整页门（无节点直链收口、管理员对照照常呈现）。
 * REST 装配面归 Cucumber wp10-round79 卷。
 */

const XSS_PAYLOAD =
  `<p onclick="window.__r79xss='click'">安全<strong>正文</strong></p>` +
  `<script>window.__r79xss='script'</script>` +
  `<img src=x onerror="window.__r79xss='img'">` +
  `<svg onload="window.__r79xss='svg'"></svg>` +
  `<iframe srcdoc="<script>parent.__r79xss='iframe'</script>"></iframe>` +
  `<a href="javascript:window.__r79xss='js'">坏链</a>` +
  `<a href="https://example.com" onclick="window.__r79xss='link'">好链</a>` +
  `<marquee>滚动文本</marquee>`;

async function expectSanitized(page: Page, html: string): Promise<void> {
  for (const bad of [
    '<script',
    '<img',
    '<svg',
    '<iframe',
    '<marquee',
    'onclick',
    'onerror',
    'onload',
    'javascript:',
    '__r79xss',
  ]) {
    expect(html.toLowerCase(), `消毒后正文不应含 ${bad}`).not.toContain(bad);
  }
  expect(html).toContain('<strong>正文</strong>');
  expect(html).toContain('href="https://example.com"');
  expect(html).toContain('rel="noopener noreferrer"');
  const xss = await page.evaluate(() => (window as any).__r79xss);
  expect(xss, '注入脚本/事件不得执行').toBeUndefined();
}

/** 处置登录双弹窗（公告优先、余额预警串行，同第 55 轮口径）。 */
async function dismissPopups(page: Page): Promise<void> {
  const popup = page.getByTestId('oms-announcement-popup');
  try {
    await popup.waitFor({ state: 'visible', timeout: 5000 });
    const close = page.getByTestId('oms-announcement-popup-close');
    if (await close.isVisible().catch(() => false)) await close.click();
    await expect(popup).toBeHidden();
  } catch {
    // 无公告弹窗直行
  }
  const warnConfirm = page.getByTestId('oms-home-balance-warning-confirm');
  try {
    await warnConfirm.waitFor({ state: 'visible', timeout: 5000 });
    await warnConfirm.click();
    await expect(page.getByTestId('oms-home-balance-warning-dialog')).toBeHidden();
  } catch {
    // 无预警弹窗直行
  }
  await expect(page.locator('.el-overlay:visible')).toHaveCount(0);
}

test.describe('第 79 轮 · OMS B13/B16 页面腿', () => {
  test('B13 登录弹窗与首页公告区消毒渲染：注入不执行', async ({ page }) => {
    const title = `R79消毒公告-${Date.now().toString(36)}`;
    const fixture = await publishAnnouncementContentFixture(title, XSS_PAYLOAD);
    try {
      await prepareOmsTrustedDevice(page);
      await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);

      const popup = page.getByTestId('oms-announcement-popup');
      await expect(popup).toBeVisible();
      await expect(popup).toContainText(title);
      const popupHtml = await popup
        .locator('.popup-item-content')
        .filter({ hasText: '安全正文' })
        .first()
        .evaluate((el) => el.innerHTML);
      await expectSanitized(page, popupHtml);

      await page.getByTestId(`oms-announcement-popup-ack-${fixture.announcementId}`).click();
      try {
        await page.getByTestId('oms-announcement-popup-close').click({ timeout: 3000 });
      } catch {
        // ack 最后一条时弹窗自动关闭
      }
      await expect(popup).toBeHidden();
      const warnConfirm = page.getByTestId('oms-home-balance-warning-confirm');
      try {
        await warnConfirm.waitFor({ state: 'visible', timeout: 10000 });
        await warnConfirm.click();
        await expect(page.getByTestId('oms-home-balance-warning-dialog')).toBeHidden();
      } catch {
        // 无预警弹窗直行
      }
      await expect(page.locator('.el-overlay:visible')).toHaveCount(0);

      const item = page.getByTestId(`oms-home-announcement-item-${fixture.announcementId}`);
      await expect(item).toBeVisible();
      await expect(item).toContainText('安全正文');
      const homeHtml = await item
        .locator('.announcement-content')
        .evaluate((el) => el.innerHTML);
      await expectSanitized(page, homeHtml);
    } finally {
      await discardAnnouncementFixture(fixture.announcementId);
    }
  });

  test('B16③ 三页整页门：无节点直链收口、管理员对照呈现', async ({ page }) => {
    const sub = await createOmsSubAccountFixture('r79gate', ['OMS-2.4']);
    await prepareOmsTrustedDevice(page);
    await loginAsOmsCustomer(page, sub.account, sub.password);
    await dismissPopups(page);

    const gated: Array<[string, string, string]> = [
      ['/#/transshipment', 'oms-transshipment-forbidden', 'oms-transshipment-table'],
      ['/#/service/exceptions', 'oms-outbound-exceptions-forbidden', 'oms-outbound-exceptions-table'],
      ['/#/account/recharge', 'oms-recharge-forbidden', 'oms-recharge-table'],
    ];
    for (const [route, forbidden, table] of gated) {
      await page.goto(route);
      await expect(page.getByTestId(forbidden)).toBeVisible();
      await expect(page.getByTestId(table)).toHaveCount(0);
    }
    await expect(page.getByTestId('oms-recharge-submit')).toHaveCount(0);
    await expect(page.getByTestId('oms-transshipment-create')).toHaveCount(0);

    // 管理员对照：同三页照常呈现（门不是整页打死）。
    await page.evaluate(() => {
      window.sessionStorage.clear();
      window.localStorage.clear();
    });
    // SPA 内存会话不随 storage 清理失效，须整页重载回登录页。
    await page.reload();
    await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
    await dismissPopups(page);
    for (const [route, , table] of gated) {
      await page.goto(route);
      await expect(page.getByTestId(table)).toBeVisible();
    }
    await expect(page.getByTestId('oms-recharge-submit')).toBeVisible();
    await page.goto('/#/transshipment');
    await expect(page.getByTestId('oms-transshipment-create')).toBeVisible();
  });
});
