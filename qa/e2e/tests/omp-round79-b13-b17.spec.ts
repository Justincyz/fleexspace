import { expect, test } from '@playwright/test';
import {
  announcementAdminFixture,
  discardAnnouncementFixture,
  employeeFixture,
  publishAnnouncementContentFixture,
} from '../lib/api';
import { loginAsEmployee } from '../lib/login';
import { fillByTestId } from '../lib/ui';

/**
 * 第 79 轮 · OMP 页面腿（D0019 B13/B14，frontend/README §85）：
 * 公告详情正文消毒渲染（脚本/事件属性/危险标签注入不执行、
 * 白名单富文本与安全链接保留）、仓租费占位锁藏（持报价设置
 * 节点菜单仍不展示、直达明示未开放、PricingView 仓租表页签
 * 真实面保留）。REST 数据面归 Cucumber wp10-round79 卷。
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

test.describe('第 79 轮 · OMP B13/B14 页面腿', () => {
  test('B13 公告详情消毒渲染：注入不执行、白名单保留', async ({ page }) => {
    const title = `R79消毒公告-${Date.now().toString(36)}`;
    const fixture = await publishAnnouncementContentFixture(title, XSS_PAYLOAD);
    try {
      const admin = await announcementAdminFixture();
      await loginAsEmployee(page, 'omp', admin.account, admin.password);
      await page.goto('/#/system/announcements');
      await expect(page.getByTestId('omp-announcements-table')).toBeVisible();
      await fillByTestId(page, 'omp-announcements-keyword-input', title);
      await page.getByTestId('omp-announcements-query').click();
      const row = page
        .getByTestId('omp-announcements-table')
        .locator('tr', { hasText: title })
        .first();
      await expect(row).toBeVisible();
      await row.locator('[data-testid^="omp-announcements-row-detail-"]').click();
      const drawer = page.getByTestId('omp-announcements-detail-drawer');
      await expect(drawer).toBeVisible();
      const content = drawer.locator('.announcement-content');
      await expect(content).toContainText('安全正文');
      await expect(content).toContainText('坏链');
      await expect(content).toContainText('好链');
      await expect(content).toContainText('滚动文本');

      const html = await content.evaluate((el) => el.innerHTML);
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
    } finally {
      await discardAnnouncementFixture(fixture.announcementId);
    }
  });

  test('B14 仓租费锁藏：菜单不展示、直达未开放、仓租表页签保留', async ({ page }) => {
    const emp = await employeeFixture('r79rent', ['OMP-9']);
    await loginAsEmployee(page, 'omp', emp.account, emp.password);
    await page.goto('/#/home');
    // 持报价设置节点：兄弟菜单在集内，仓租费仍锁藏不展示。
    await expect(page.getByText('操作费', { exact: true }).first()).toBeAttached();
    await expect(page.getByText('仓租费', { exact: true })).toHaveCount(0);

    // 仓租表配置真实面在 PricingView 页签，不随占位路由锁藏。
    await page.goto('/#/pricing/fees');
    // testid 落在 tab pane（未激活时 hidden），页签头以 role 定位。
    await page.getByRole('tab', { name: '仓租表' }).click();
    await expect(page.getByTestId('omp-pricing-tab-rent')).toBeVisible();
    await expect(page.getByTestId('omp-pricing-rent-plan-select')).toBeVisible();

    await page.goto('/#/pricing/rent');
    const note = page.getByTestId('omp-placeholder-not-open');
    await expect(note).toBeVisible();
    await expect(note).toContainText('该功能尚未开放（菜单已锁藏，权限节点保留）');
  });
});
