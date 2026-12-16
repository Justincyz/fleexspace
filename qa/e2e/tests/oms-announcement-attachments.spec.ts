import * as fs from 'node:fs';
import { expect, test } from '@playwright/test';
import {
  discardAnnouncementFixture,
  publishAnnouncementWithAttachmentFixture,
} from '../lib/api';
import { OMS_CUSTOMER } from '../lib/env';
import { loginAsOmsCustomer, prepareOmsTrustedDevice } from '../lib/login';

/**
 * 第 55 轮 · 公告附件 OMS 页面腿（D0014，frontend/README §60）。
 * 已发布带附件公告经 REST 预置（全员、常驻），断言走页面：
 * 登录弹窗先确认（ack 后关弹窗）→ 首页公告区该公告附件下载
 * 入口 → 点击下载字节与预置原文一致。收尾废弃夹具公告，
 * 不污染后续页面腿（弹窗待确认集/公告区）。
 */

const PDF = Buffer.from('%PDF-1.7\n%fleex-e2e-r55-oms\n', 'utf8');

test.describe('第 55 轮 · OMS 公告附件下载入口', () => {
  test('首页公告区附件下载字节一致', async ({ page }) => {
    const fixture = await publishAnnouncementWithAttachmentFixture('截单表.pdf', PDF);
    try {
      await prepareOmsTrustedDevice(page);
      await loginAsOmsCustomer(page, OMS_CUSTOMER.account, OMS_CUSTOMER.password);
      // 双弹窗串行口径（frontend dialogGate）：公告登录弹窗优先，
      // 余额预警弹窗等公告处置完才弹——先处置公告，再处置预警。
      // 新公告登录弹窗：本条为新发布、主账号未确认，弹窗必现——
      // 等其呈现后确认本条并关弹窗（即时 isVisible 判定会与渲染
      // 竞态，弹窗后到拦截下载点击，首跑实证）。
      const popup = page.getByTestId('oms-announcement-popup');
      await expect(popup).toBeVisible();
      await page.getByTestId(`oms-announcement-popup-ack-${fixture.announcementId}`).click();
      // ack 掉最后一条待确认公告时弹窗自动关闭（ShellView 口径）：
      // 新鲜库只有本条时关闭键随弹窗消失、直点会竞态挂死（第 56 轮
      // 实证）；仍可见才点关闭，断言仍为弹窗隐藏，不放宽。
      try {
        await page
          .getByTestId('oms-announcement-popup-close')
          .click({ timeout: 3000 });
      } catch {
        // 弹窗已自动关闭
      }
      await expect(popup).toBeHidden();
      // el-dialog 关闭动画的 overlay 残留会拦截后续点击（ack 已
      // 成功、下载请求未发出，trace 实证）——等 overlay 全退场。
      // 公告处置完后种子余额预警弹窗随即弹出（串行闸放行）：确认关闭。
      const warnConfirm = page.getByTestId('oms-home-balance-warning-confirm');
      try {
        await warnConfirm.waitFor({ state: 'visible', timeout: 10000 });
        await warnConfirm.click();
        await expect(page.getByTestId('oms-home-balance-warning-dialog')).toBeHidden();
      } catch {
        // 无预警弹窗时直行
      }
      await expect(page.locator('.el-overlay:visible')).toHaveCount(0);
      const item = page.getByTestId(`oms-home-announcement-item-${fixture.announcementId}`);
      await expect(item).toBeVisible();
      await expect(item).toContainText(fixture.title);
      const [download] = await Promise.all([
        page.waitForEvent('download'),
        page
          .getByTestId(`oms-home-announcement-attachment-download-${fixture.attachmentId}`)
          .click(),
      ]);
      const downloadPath = await download.path();
      expect(downloadPath).toBeTruthy();
      expect(fs.readFileSync(downloadPath!).equals(PDF)).toBe(true);
    } finally {
      await discardAnnouncementFixture(fixture.announcementId);
    }
  });
});
