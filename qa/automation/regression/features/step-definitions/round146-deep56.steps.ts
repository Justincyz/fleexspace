import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { insertWaveFixtures, runSql } from '../../../lib/db';
import { loadSeedEnv } from '../../../lib/seed-env';
import { startWebhookStub, webhookStubUrl } from '../../../lib/webhook-stub';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 146 轮 · 深挖五十六轮黑盒（backend §176）：
 * ① 预警推送陈旧回写——慢 webhook（/slow-ok 延迟 8s）发送窗口内
 *    运营标记已处理 + 规则改名停用，推送回写只动 push 三列，
 *    已处理/处理人/改名/停用不得被陈旧快照覆盖复活。
 * ② PDA 任务饿死——新仓隔离：最老任务为待拣波次（2 天前），
 *    其后 3 张较新待收货单，limit=2 时波次须居首入列。
 * 波次/入库夹具直落口径同第 137 轮登记，断言全走 REST。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms));

Then('预警推送陈旧回写语义正确', { timeout: 300_000 }, async function (this: FleexWorld) {
  await startWebhookStub();
  const name = `R146规则-${RUN}`;
  const ruleRes = await this.client.createWarningRule({
    name,
    remindType: 'WECOM_WEBHOOK',
    remindTarget: webhookStubUrl('/slow-ok'),
    conditions: [{ code: 'WAVE_PICKING_TIMEOUT', thresholdHours: 1 }],
  });
  mustOk(ruleRes, '建 R146 预警规则');
  const rule = ruleRes.body.data as any;
  const ruleId = Number(rule.id);
  this.warnRuleIds.push(ruleId);

  const docNo = `R146WAV${RUN}`;
  this.warnWaveFixtures.push(docNo);
  await insertWaveFixtures([
    { tenantId: seed.TENANT_ID, warehouseId: seed.WAREHOUSE_ID, docNo, hoursAgo: 2 },
  ]);

  const messages = async () => {
    const res = await this.client.listWarningMessages({
      warningType: 'WAVE_PICKING_TIMEOUT', ruleId,
    });
    mustOk(res, 'R146 预警消息查询');
    return (res.body.data as any[]).filter((m) => m.docNo === docNo);
  };

  // 等消息落库（推送随即进入 8s 慢发送窗口），窗口内标记已处理+改名停用
  let msg: any;
  const deadline = Date.now() + 90_000;
  while (Date.now() < deadline) {
    const list = await messages();
    if (list.length > 0 && list[0].pushStatus === 'SENDING') { msg = list[0]; break; }
    await sleep(200);
  }
  assert.ok(msg, 'R146 预警消息应落库');
  // 深挖五十八轮口径适配：发送窗口内已认领为 SENDING（此前 PENDING）
  assert.equal(msg.pushStatus, 'SENDING', '发送窗口内推送状态应为认领中 SENDING');
  mustOk(await this.client.handleWarningMessage(Number(msg.id)), '窗口内标记已处理');
  const renamed = `R146改名后-${RUN}`;
  mustOk(await this.client.updateWarningRule(ruleId, {
    name: renamed,
    remindType: 'WECOM_WEBHOOK',
    remindTarget: webhookStubUrl('/slow-ok'),
    conditions: rule.conditions,
  }), '窗口内规则改名');
  mustOk(await this.client.setWarningRuleEnabled(ruleId, false), '窗口内规则停用');

  // 等推送回写完成：pushStatus SENT 且已处理不被覆盖
  let after: any;
  const deadline2 = Date.now() + 90_000;
  while (Date.now() < deadline2) {
    const list = await messages();
    if (list.length > 0 && list[0].pushStatus === 'SENT') { after = list[0]; break; }
    await sleep(500);
  }
  assert.ok(after, `推送应最终 SENT：${JSON.stringify(await messages())}`);
  assert.equal(after.status, 'HANDLED', '已处理标记不得被陈旧回写覆盖回 PENDING');
  assert.ok(after.handlerName, '处理人不得丢失');
  assert.ok(after.handledAt, '处理时刻不得丢失');
  assert.ok(after.pushedAt, '推送时刻应落痕');

  const rules = await this.client.request('GET', '/api/omp/warning-rules', undefined,
    await (await import('../../../lib/auth')).employeeToken());
  mustOk(rules, '规则列表回读');
  const mine = (rules.body.data as any[]).find((r) => Number(r.id) === ruleId);
  assert.ok(mine, 'R146 规则应在列表中');
  assert.equal(mine.name, renamed, '规则改名不得被陈旧快照覆盖');
  assert.equal(mine.enabled, false, '规则停用不得被陈旧快照复活');
});

Then('PDA任务最老优先语义正确', { timeout: 180_000 }, async function (this: FleexWorld) {
  const code = `R146WH${RUN}`.slice(0, 20);
  const w = await this.client.createWarehouse({
    code, name: `R146 隔离仓 ${code}`, currency: 'USD',
    timezone: 'America/Los_Angeles', address: '1 Auto Way',
  });
  mustOk(w, '建 R146 隔离仓');
  const whId = Number(w.body.data.id);

  const issued = await this.client.issuePdaBindToken(whId);
  mustOk(issued, '签发 R146 绑定令牌');
  const reg = await this.client.registerPdaDevice({
    bindToken: (issued.body.data as any).bindToken,
    deviceSerial: `R146-${RUN}`,
    vendor: 'UROVO', model: 'DT50', appVersion: '1.0.0',
  });
  mustOk(reg, '注册 R146 设备');
  const dev = {
    deviceId: Number(reg.body.data.deviceId),
    credential: reg.body.data.deviceCredential as string,
  };
  const waveDoc = `R146PICK${RUN}`;
  const inboundDocs = [0, 1, 2].map((i) => `R146IN${RUN}-${i}`);
  try {
    // 最老：待拣波次 2 天前；其后 3 张待收货单（3/2/1 小时前）
    await runSql(
      `INSERT INTO out_wave_order (tenant_id, created_at, updated_at, created_by, doc_no, warehouse_id, type, status) ` +
      `VALUES (${seed.TENANT_ID}, now() - interval '2 days', now() - interval '2 days', 'qa-automation-fixture', '${waveDoc}', ${whId}, 'MANUAL', 'OPEN') RETURNING id`,
    );
    for (let i = 0; i < 3; i++) {
      await runSql(
        `INSERT INTO in_inbound_order (tenant_id, created_at, updated_at, created_by, updated_by, doc_no, customer_id, warehouse_id, arrival_type, status, has_abnormal) ` +
        `VALUES (${seed.TENANT_ID}, now() - interval '${3 - i} hours', now() - interval '${3 - i} hours', 'qa-automation-fixture', 'qa-automation-fixture', '${inboundDocs[i]}', ${seed.CUSTOMER_ID}, ${whId}, 'EXPRESS_PARCEL', 'SUBMITTED', false) RETURNING id`,
      );
    }
    const res = await this.client.pdaNextTasks(dev, whId, 2);
    mustOk(res, 'R146 PDA 任务队列');
    const tasks = (res.body.data as any).tasks as any[];
    assert.equal(tasks.length, 2, `limit=2 应回 2 条，实际 ${JSON.stringify(tasks)}`);
    assert.equal(tasks[0].taskType, 'PICKING', '最老拣货任务应居首，不被收货积压饿死');
    assert.equal(tasks[0].docNo, waveDoc, '首条应为老波次');
    assert.equal(tasks[1].docNo, inboundDocs[0], '次条应为最老待收货单');
  } finally {
    await runSql(`DELETE FROM out_wave_order WHERE doc_no='${waveDoc}' RETURNING id`).catch(() => undefined);
    for (const d of inboundDocs) {
      await runSql(`DELETE FROM in_inbound_order WHERE doc_no='${d}' RETURNING id`).catch(() => undefined);
    }
    await this.client.disablePdaDevice(dev.deviceId).catch(() => undefined);
  }
});
