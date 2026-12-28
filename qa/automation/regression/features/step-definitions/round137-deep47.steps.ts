import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { backdateWarningRuleLastPush, insertWaveFixtures } from '../../../lib/db';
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
 * 第 137 轮 · 深挖四十七轮黑盒（backend §167）：① 次品弃置双申请
 * ——requestDisposal 先查后插无锁时并发同行双落 PENDING_APPROVAL，
 * 审批可两次出仓/双费用单；修复后 advisory 锁串行化，8 并发全回
 * 同一既有申请、待审批恰一单。② 预警聚合溢出——聚合超 4096 字节
 * 此前全文截断后全部标 SENT，被截消息未送达却假成功；修复后只带
 * 装得下的前缀，溢出留 PENDING，限流窗口过后下轮冲刷真实送达。
 * 波次夹具直落口径同 warning-module 卷登记（扫描/评估/推送全走
 * 真实链路，After 钩子按 docNo 清理、规则删除）。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
let seq = 0;
const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms));

Then('并发弃置申请串行化语义正确', { timeout: 180_000 }, async function (this: FleexWorld) {
  seq += 1;
  const tag = `${RUN}-${seq}`;
  // 独立产品 + 退件全次品处置入次品区，造专属次品账本行
  const sku = `R137-DSP-${tag}`;
  const created = await this.client.createOmsProduct(seed.OMS_ACCOUNT, seed.CUSTOMER_ID, {
    sku,
    name: `R137 弃置产品 ${sku}`,
    lengthCm: 10, widthCm: 10, heightCm: 10, weightKg: 0.5,
  });
  mustOk(created, '建 R137 产品');
  const productId = Number(created.body.data.id);
  const ret = await this.client.createReturnOrder(seed.OMS_ACCOUNT, {
    type: 'BUYER',
    customerId: seed.CUSTOMER_ID,
    warehouseId: seed.WAREHOUSE_ID,
    trackingNo: `R137-RET-${tag}`,
    fba: false,
    lines: [{ productId, forecastQty: 10 }],
  });
  mustOk(ret, '建 R137 退件');
  const returnId = Number(ret.body.data.id);
  const lines = await this.client.omsReturnLines(seed.OMS_ACCOUNT, returnId);
  mustOk(lines, 'R137 退件行');
  const lineId = Number((lines.body.data as any[])[0].id);
  mustOk(await this.client.registerReturnArrival(returnId), 'R137 退件到仓');
  mustOk(await this.client.countReturn(returnId, lineId, 0, 10), 'R137 清点全次品');
  mustOk(await this.client.closeReturnCounting(returnId, true), 'R137 结束清点');
  const states = await this.client.listDispositionStates();
  mustOk(states, '处置状态列表');
  const found = (states.body.data as any[]).find((s) => s.code === 'DEFECTIVE_STOCK');
  if (!found) {
    mustOk(await this.client.createDispositionState({
      code: 'DEFECTIVE_STOCK', name: '次品入库', actionType: 'PUTAWAY_DEFECTIVE',
      targetPart: 'DEFECTIVE', destinationRequired: false, sortOrder: 20,
    }), '建次品入库状态');
  } else if (!found.enabled) {
    mustOk(await this.client.updateDispositionState(found.id, { enabled: true }), '启用次品入库状态');
  }
  mustOk(await this.client.processReturnDefective(returnId, lineId, 'DEFECTIVE_STOCK', {
    locationId: await this.client.seedDefectiveLocationId(),
  }), 'R137 次品入次品区');

  const stock = await this.client.locationStock(seed.WAREHOUSE_ID, {
    customerId: seed.CUSTOMER_ID, productId, page: 0, size: 200,
  });
  mustOk(stock, 'R137 库位库存');
  const row = (stock.body.data.items as any[]).find(
    (r) => r.quality === 'DEFECTIVE' && r.qtyAvailable >= 5);
  assert.ok(row, `应有次品账本行：${JSON.stringify(stock.body.data.items)}`);

  // 8 并发同行申请：全成功、全回同一申请（修复前双落两单）
  const results = await Promise.all(
    Array.from({ length: 8 }, () => this.client.requestDefectiveDisposal({
      inventoryId: row.id, qty: 5, destination: 'R137弃置场', confirmed: true,
    })),
  );
  for (const res of results) mustOk(res, '并发弃置申请');
  const ids = new Set(results.map((r) => Number(r.body.data.id)));
  assert.equal(ids.size, 1, `并发申请应回同一既有申请，实际 ${[...ids].join(',')}`);
  assert.equal(results[0].body.data.status, 'PENDING_APPROVAL', '弃置申请初始状态');

  const pending = await this.client.listDefectiveDisposals(seed.WAREHOUSE_ID, 'PENDING_APPROVAL');
  mustOk(pending, '待审批弃置列表');
  const mine = (pending.body.data as any[]).filter((d) => Number(d.inventoryId) === Number(row.id));
  assert.equal(mine.length, 1, `同行待审批弃置应恰一单，实际 ${mine.length}`);

  // 收尾驳回，库存不动
  const rejected = await this.client.rejectDefectiveDisposal([...ids][0]);
  mustOk(rejected, '驳回 R137 弃置单');
  assert.equal(rejected.body.data.status, 'REJECTED', '驳回后状态');
});

Then('预警聚合溢出冲刷语义正确', { timeout: 300_000 }, async function (this: FleexWorld) {
  seq += 1;
  await startWebhookStub();
  clearStubRequests();
  // 长规则名（128 字符上限）：摘要逐行含规则名，12 条聚合必超 4096
  const name = `R137${RUN}${seq}${'规'.repeat(128)}`.slice(0, 128);
  const ruleRes = await this.client.createWarningRule({
    name,
    remindType: 'WECOM_WEBHOOK',
    remindTarget: webhookStubUrl('/ok'),
    conditions: [{ code: 'WAVE_PICKING_TIMEOUT', thresholdHours: 1 }],
  });
  mustOk(ruleRes, '建 R137 长名预警规则');
  const ruleId = Number(ruleRes.body.data.id);
  this.warnRuleIds.push(ruleId);

  const docNos = Array.from({ length: 12 }, (_, i) => `R137WAV${RUN}${String(i + 1).padStart(2, '0')}`);
  for (const d of docNos) this.warnWaveFixtures.push(d);
  await insertWaveFixtures(docNos.map((docNo) => ({
    tenantId: seed.TENANT_ID, warehouseId: seed.WAREHOUSE_ID, docNo, hoursAgo: 2,
  })));

  const messages = async () => {
    const res = await this.client.listWarningMessages({
      warningType: 'WAVE_PICKING_TIMEOUT', ruleId,
    });
    mustOk(res, 'R137 预警消息查询');
    return (res.body.data as any[]).filter((m) => docNos.includes(m.docNo));
  };
  const waitFor = async (pred: (m: any[]) => boolean, label: string) => {
    const deadline = Date.now() + 90_000;
    let last: any[] = [];
    while (Date.now() < deadline) {
      last = await messages();
      if (pred(last)) return last;
      await sleep(1000);
    }
    assert.fail(`等待超时（${label}）：${JSON.stringify(last.map((m) => [m.docNo, m.pushStatus]))}`);
  };

  // 首轮聚合：装得下的前缀 SENT、溢出留 PENDING（不得假 SENT）
  const first = await waitFor(
    (m) => m.length >= 12 && m.some((x) => x.pushStatus === 'SENT')
      && m.some((x) => x.pushStatus === 'PENDING'),
    '首轮聚合部分 SENT 部分 PENDING',
  );
  assert.equal(first.length, 12, '夹具消息应恰 12 条');
  assert.ok(first.every((m) => m.pushStatus === 'SENT' || m.pushStatus === 'PENDING'),
    `首轮状态只应 SENT/PENDING：${JSON.stringify(first.map((m) => m.pushStatus))}`);
  const sentFirst = first.filter((m) => m.pushStatus === 'SENT');
  const pendingFirst = first.filter((m) => m.pushStatus === 'PENDING');
  const reqs = stubRequestsTo('/ok').filter((r) => r.body.includes(name.slice(0, 12)));
  assert.equal(reqs.length, 1, `首轮应恰 1 次聚合推送，实际 ${reqs.length}`);
  const content = JSON.parse(reqs[0].body).markdown.content as string;
  assert.ok(Buffer.byteLength(content, 'utf8') <= 4096, '聚合内容不得超 4096 字节');
  for (const m of sentFirst) {
    assert.ok(content.includes(m.docNo), `已 SENT 的 ${m.docNo} 应在聚合内容中真实送达`);
  }
  for (const m of pendingFirst) {
    assert.ok(!content.includes(m.docNo), `溢出 ${m.docNo} 未送达不得标 SENT（内容不应含）`);
    assert.equal(m.pushedAt ?? null, null, `溢出 ${m.docNo} 不应有推送时间`);
  }

  // 限流窗口回拨后下轮冲刷：溢出消息最终全部真实送达
  for (let round = 0; round < 4; round++) {
    const now = await messages();
    if (now.every((m) => m.pushStatus === 'SENT')) break;
    await backdateWarningRuleLastPush(ruleId, 61);
    await waitFor(
      (m) => m.filter((x) => x.pushStatus === 'SENT').length
        > now.filter((x) => x.pushStatus === 'SENT').length,
      `第 ${round + 1} 轮冲刷有新增 SENT`,
    );
  }
  const done = await messages();
  assert.ok(done.every((m) => m.pushStatus === 'SENT'),
    `冲刷后应全 SENT：${JSON.stringify(done.map((m) => [m.docNo, m.pushStatus]))}`);
  const allContent = stubRequestsTo('/ok')
    .filter((r) => r.body.includes(name.slice(0, 12)))
    .map((r) => JSON.parse(r.body).markdown.content as string)
    .join('\n');
  for (const d of docNos) {
    assert.ok(allContent.includes(d), `${d} 应在某轮聚合内容中真实送达`);
  }
});
