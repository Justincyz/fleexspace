import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import {
  backdateWarningRuleLastPush,
  insertWaveFixtures,
  runSql,
} from '../../../lib/db';
import { loadSeedEnv } from '../../../lib/seed-env';
import {
  clearStubRequests,
  startWebhookStub,
  stubRequestsTo,
  webhookStubUrl,
} from '../../../lib/webhook-stub';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 148 轮 · 深挖五十八轮黑盒（backend §178 + frontend SENDING）：
 * ① 预警推送认领——慢 webhook 发送窗口内 pushStatus=SENDING
 *    （深挖五十八轮前为 PENDING，R146 断言同批适配），调度每 10 秒
 *    并发冲刷不得双发，假端点恰收 1 次。
 * ② 陈旧认领（租约 300 秒已过期）经调度冲刷回收重发；新鲜认领
 *    不被抢（多轮调度后仍 SENDING 且无发送），认领转陈旧后回收。
 *    认领时刻直写口径同波次夹具登记（崩溃留痕无 REST 面可造），
 *    断言全走 REST + 假端点计数。
 * ③ PDA 积压最老优先——12 张新收货单积压下，最老拣货波次与
 *    次老收货单仍居 limit 前列（分页下推不丢最老）。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms));

async function makeRule(world: FleexWorld, tag: string, path: string) {
  const name = `R148${tag}规则-${RUN}`;
  const res = await world.client.createWarningRule({
    name,
    remindType: 'WECOM_WEBHOOK',
    remindTarget: webhookStubUrl(path),
    conditions: [{ code: 'WAVE_PICKING_TIMEOUT', thresholdHours: 1 }],
  });
  mustOk(res, `建 R148${tag} 预警规则`);
  const ruleId = Number(res.body.data.id);
  world.warnRuleIds.push(ruleId);
  return { name, ruleId };
}

async function messagesOf(world: FleexWorld, ruleId: number, docNo: string) {
  const res = await world.client.listWarningMessages({
    warningType: 'WAVE_PICKING_TIMEOUT', ruleId,
  });
  mustOk(res, 'R148 预警消息查询');
  return (res.body.data as any[]).filter((m) => m.docNo === docNo);
}

async function waitMessage(
  world: FleexWorld, ruleId: number, docNo: string,
  pred: (m: any) => boolean, label: string, timeoutMs = 90_000,
) {
  const deadline = Date.now() + timeoutMs;
  let last: any[] = [];
  while (Date.now() < deadline) {
    last = await messagesOf(world, ruleId, docNo);
    if (last.length > 0 && pred(last[0])) return last[0];
    await sleep(300);
  }
  assert.fail(`等待超时（${label}）：${JSON.stringify(last.map((m) => [m.docNo, m.pushStatus]))}`);
}

Then('预警认领只发一次语义正确', { timeout: 300_000 }, async function (this: FleexWorld) {
  await startWebhookStub();
  clearStubRequests();
  const { ruleId } = await makeRule(this, 'A', '/slow-ok');
  const docNo = `R148WAVA${RUN}`;
  this.warnWaveFixtures.push(docNo);
  await insertWaveFixtures([
    { tenantId: seed.TENANT_ID, warehouseId: seed.WAREHOUSE_ID, docNo, hoursAgo: 2 },
  ]);

  // 慢发送窗口（8 秒）内应观测到 SENDING 认领态
  const sending = await waitMessage(
    this, ruleId, docNo, (m) => m.pushStatus === 'SENDING', '发送窗口 SENDING', 60_000);
  assert.equal(sending.pushStatus, 'SENDING', '认领发送中应明示 SENDING 而非 PENDING');

  const sent = await waitMessage(
    this, ruleId, docNo, (m) => m.pushStatus === 'SENT', '推送完成 SENT');
  assert.ok(sent.pushedAt, '推送时刻应落痕');

  // 再等一个调度周期：并发冲刷不得二次发送
  await sleep(12_000);
  const reqs = stubRequestsTo('/slow-ok').filter((r) => r.body.includes(docNo));
  assert.equal(reqs.length, 1, `认领后应恰发送 1 次，实际 ${reqs.length}`);
  const after = await messagesOf(this, ruleId, docNo);
  assert.equal(after[0].pushStatus, 'SENT', '不得被二次冲刷改状态');
});

Then('预警陈旧认领回收语义正确', { timeout: 300_000 }, async function (this: FleexWorld) {
  await startWebhookStub();
  clearStubRequests();
  const { ruleId } = await makeRule(this, 'B', '/ok');
  const docNo = `R148WAVB${RUN}`;
  this.warnWaveFixtures.push(docNo);
  await insertWaveFixtures([
    { tenantId: seed.TENANT_ID, warehouseId: seed.WAREHOUSE_ID, docNo, hoursAgo: 2 },
  ]);
  const sent = await waitMessage(
    this, ruleId, docNo, (m) => m.pushStatus === 'SENT', '首发 SENT');
  const msgId = Number(sent.id);
  const sendsFor = () => stubRequestsTo('/ok').filter((r) => r.body.includes(docNo)).length;
  assert.equal(sendsFor(), 1, '首发应恰 1 次');

  // 新鲜认领：模拟另一实例刚认领发送中——调度冲刷不得抢发
  await runSql(
    `UPDATE platform_warning_message SET push_status='SENDING', push_claimed_at=now(), pushed_at=NULL WHERE id=${msgId} RETURNING id`);
  await backdateWarningRuleLastPush(ruleId, 61);
  await sleep(25_000);
  const fresh = await messagesOf(this, ruleId, docNo);
  assert.equal(fresh[0].pushStatus, 'SENDING', '新鲜认领不得被调度冲刷抢走');
  assert.equal(sendsFor(), 1, '新鲜认领期间不得二次发送');

  // 认领转陈旧（超 300 秒租约，模拟发送实例崩溃）：冲刷回收重发
  await runSql(
    `UPDATE platform_warning_message SET push_claimed_at=now() - interval '301 seconds' WHERE id=${msgId} RETURNING id`);
  await backdateWarningRuleLastPush(ruleId, 61);
  const recovered = await waitMessage(
    this, ruleId, docNo, (m) => m.pushStatus === 'SENT', '陈旧认领回收 SENT');
  assert.ok(recovered.pushedAt, '回收重发应落推送时刻');
  assert.equal(sendsFor(), 2, '陈旧认领回收应恰重发 1 次');
});

Then('PDA积压最老优先语义正确', { timeout: 180_000 }, async function (this: FleexWorld) {
  const code = `R148WH${RUN}`.slice(0, 20);
  const w = await this.client.createWarehouse({
    code, name: `R148 隔离仓 ${code}`, currency: 'USD',
    timezone: 'America/Los_Angeles', address: '1 Auto Way',
  });
  mustOk(w, '建 R148 隔离仓');
  const whId = Number(w.body.data.id);
  const issued = await this.client.issuePdaBindToken(whId);
  mustOk(issued, '签发 R148 绑定令牌');
  const reg = await this.client.registerPdaDevice({
    bindToken: (issued.body.data as any).bindToken,
    deviceSerial: `R148-${RUN}`,
    vendor: 'UROVO', model: 'DT50', appVersion: '1.0.0',
  });
  mustOk(reg, '注册 R148 设备');
  const dev = {
    deviceId: Number(reg.body.data.deviceId),
    credential: reg.body.data.deviceCredential as string,
  };
  const waveDoc = `R148PICK${RUN}`;
  const oldInbound = `R148INOLD${RUN}`;
  const newInbounds = Array.from({ length: 12 }, (_, i) => `R148IN${RUN}-${i}`);
  try {
    await runSql(
      `INSERT INTO out_wave_order (tenant_id, created_at, updated_at, created_by, doc_no, warehouse_id, type, status) ` +
      `VALUES (${seed.TENANT_ID}, now() - interval '3 days', now() - interval '3 days', 'qa-automation-fixture', '${waveDoc}', ${whId}, 'MANUAL', 'OPEN') RETURNING id`);
    await runSql(
      `INSERT INTO in_inbound_order (tenant_id, created_at, updated_at, created_by, updated_by, doc_no, customer_id, warehouse_id, arrival_type, status, has_abnormal) ` +
      `VALUES (${seed.TENANT_ID}, now() - interval '2 days', now() - interval '2 days', 'qa-automation-fixture', 'qa-automation-fixture', '${oldInbound}', ${seed.CUSTOMER_ID}, ${whId}, 'EXPRESS_PARCEL', 'SUBMITTED', false) RETURNING id`);
    for (let i = 0; i < newInbounds.length; i++) {
      await runSql(
        `INSERT INTO in_inbound_order (tenant_id, created_at, updated_at, created_by, updated_by, doc_no, customer_id, warehouse_id, arrival_type, status, has_abnormal) ` +
        `VALUES (${seed.TENANT_ID}, now() - interval '${12 - i} minutes', now() - interval '${12 - i} minutes', 'qa-automation-fixture', 'qa-automation-fixture', '${newInbounds[i]}', ${seed.CUSTOMER_ID}, ${whId}, 'EXPRESS_PARCEL', 'SUBMITTED', false) RETURNING id`);
    }
    const res = await this.client.pdaNextTasks(dev, whId, 3);
    mustOk(res, 'R148 PDA 任务队列');
    const tasks = (res.body.data as any).tasks as any[];
    assert.equal(tasks.length, 3, `limit=3 应回 3 条，实际 ${JSON.stringify(tasks)}`);
    assert.equal(tasks[0].docNo, waveDoc, '积压下最老拣货波次应居首');
    assert.equal(tasks[1].docNo, oldInbound, '次老收货单不应被新单积压挤出');
    assert.equal(tasks[2].docNo, newInbounds[0], '第三条应为新单中最老者');
  } finally {
    await runSql(`DELETE FROM out_wave_order WHERE doc_no='${waveDoc}' RETURNING id`).catch(() => undefined);
    for (const d of [oldInbound, ...newInbounds]) {
      await runSql(`DELETE FROM in_inbound_order WHERE doc_no='${d}' RETURNING id`).catch(() => undefined);
    }
    await this.client.disablePdaDevice(dev.deviceId).catch(() => undefined);
  }
});
