import { expect, test } from '@playwright/test';
import { EMPLOYEE } from '../lib/env';
import { loginAsEmployee } from '../lib/login';
import { selectOptionByTestId } from '../lib/ui';

/**
 * 第 148 轮 · 深挖五十八轮前端 OMP 页面腿：预警队列 pushStatus
 * SENDING「发送中」标签呈现 + 推送状态筛选。消息行经 route 注入
 * （SENDING 为 8 秒级瞬时认领态，真实造景不可稳定停留；真实
 * 认领/回收语义由 Cucumber R148-01/02 核，同 round131 先例）。
 */

function ok(data: unknown) {
  return {
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({ code: '0', message: 'ok', data }),
  };
}

const base = {
  tenantId: 2,
  ruleId: 1,
  warningType: 'WAVE_PICKING_TIMEOUT',
  docType: 'WAVE',
  warehouseId: null,
  customerId: null,
  summary: 'R148 发送中呈现',
  warnedAt: '2026-12-29T10:00:00+08:00',
  status: 'PENDING',
  handlerId: null,
  handlerName: null,
  handledAt: null,
  waveAt: null,
  pickedAt: null,
  outboundAt: null,
  onlineAt: null,
  deliveredAt: null,
  receivedAt: null,
  countedAt: null,
  pushError: null,
  pushedAt: null,
};

test.describe('第 148 轮 · 深挖五十八轮前端 OMP', () => {
  test('OMP预警队列发送中标签与筛选', async ({ page }) => {
    await page.route('**/api/omp/warning-messages**', async (route) => {
      const url = route.request().url();
      if (/warning-messages\/\d+/.test(url)) {
        return route.fulfill(ok({ ...base, id: 14801, docNo: 'R148SENDING', pushStatus: 'SENDING' }));
      }
      return route.fulfill(ok([
        { ...base, id: 14801, docNo: 'R148SENDING', pushStatus: 'SENDING' },
        { ...base, id: 14802, docNo: 'R148PENDING', pushStatus: 'PENDING' },
      ]));
    });
    await loginAsEmployee(page, 'omp', EMPLOYEE.account, EMPLOYEE.password);
    await page.goto('/#/system/warning-messages');
    const table = page.getByTestId('omp-warning-queue-table');
    await expect(table).toContainText('R148SENDING');
    await expect(table).toContainText('发送中');
    await expect(table).toContainText('待推送');

    // 推送状态筛选选「发送中」：仅 SENDING 行保留
    await selectOptionByTestId(page, 'omp-warning-queue-push-status-select', '发送中');
    await page.getByTestId('omp-warning-queue-query').click();
    await expect(table).toContainText('R148SENDING');
    await expect(table).not.toContainText('R148PENDING');
  });
});
