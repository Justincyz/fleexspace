import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import type { FleexWorld } from '../support/world';

/**
 * 第 140 轮 · 深挖五十轮黑盒（backend §170）：① 预警消息去重
 * advisory 锁——8 并发确认同一出库单异常（confirmAbnormal 事务内
 * 即时评估 ORDER_EXCEPTION_DROPSHIP 同一事实），本场景规则下该
 * 单据未处理消息恰一条；② 余额预警去重 advisory 锁——阈值拉满
 * 后 8 并发充值审核过账（BalanceLedgerService 过账即评估），
 * 演示客户未处理 BALANCE 预警恰一条。收尾处置异常单、处理预警、
 * 恢复原阈值；规则由 warning 卷 After 钩子统一删除。
 */
const seed = loadSeedEnv();
const A = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;
const RUN = Date.now().toString(36).toUpperCase();

Then('并发确认异常预警去重语义正确', { timeout: 120_000 }, async function (this: FleexWorld) {
  const ruleRes = await this.client.createWarningRule({
    name: `R140去重规则-${RUN}`,
    remindType: 'SYSTEM_NOTICE',
    conditions: [{ code: 'ORDER_EXCEPTION_DROPSHIP' }],
  });
  assert.equal(ruleRes.status, 200, `建规则 HTTP ${ruleRes.status}：${JSON.stringify(ruleRes.body)}`);
  const ruleId = ruleRes.body.data.id as number;
  this.warnRuleIds.push(ruleId);

  const created = await this.client.createOutboundOrder(A, CID, seed.PRODUCT_ID_SKU, 1);
  assert.equal(created.status, 200, `建出库单 HTTP ${created.status}：${JSON.stringify(created.body)}`);
  const orderId = created.body.data.id as number;
  const sub = await this.client.submitOutboundOrder(A, orderId);
  assert.equal(sub.status, 200, `提交出库单 HTTP ${sub.status}：${JSON.stringify(sub.body)}`);
  const view = await this.client.wmsOrderView(orderId);
  const docNo = view.body.data.order.docNo as string;
  const wave = await this.client.manualWave([orderId]);
  assert.equal(wave.status, 200, `手工建波次 HTTP ${wave.status}：${JSON.stringify(wave.body)}`);
  const marked = await this.client.markAbnormalInWave(orderId);
  assert.equal(marked.status, 200, `标记异常 HTTP ${marked.status}：${JSON.stringify(marked.body)}`);

  const results = await Promise.all(
    Array.from({ length: 8 }, () => this.client.confirmAbnormal(orderId, `R140并发确认-${RUN}`)),
  );
  const successes = results.filter((r) => r.status === 200);
  assert.ok(successes.length >= 1, `并发确认至少一成，实际 ${results.map((r) => r.status).join(',')}`);
  for (const r of results) {
    assert.notEqual(r.status, 500, `并发确认不得 500：${JSON.stringify(r.body)}`);
  }
  try {
    const msgsRes = await this.client.listWarningMessages({
      ruleId,
      docNo,
      warningType: 'ORDER_EXCEPTION_DROPSHIP',
    });
    assert.equal(msgsRes.status, 200, `预警消息查询 HTTP ${msgsRes.status}`);
    const msgs = msgsRes.body.data as any[];
    assert.equal(
      msgs.length,
      1,
      `并发同事实只落一条预警消息，实际 ${msgs.length} 条：${JSON.stringify(msgs.map((m) => m.id))}`,
    );
    assert.equal(msgs[0].status, 'PENDING', '唯一消息应为未处理');
    assert.equal(msgs[0].handledAt, null, '唯一消息处理时间应为空');
  } finally {
    for (const r of successes) {
      await this.client.disposeException(r.body.data.id, 'RELEASE_AND_CANCEL').catch(() => undefined);
    }
  }
});

Then('并发充值审核余额预警去重语义正确', { timeout: 120_000 }, async function (this: FleexWorld) {
  const detail = await this.client.getCustomer(CID);
  assert.equal(detail.status, 200, `客户详情 HTTP ${detail.status}`);
  const originalThreshold = (detail.body.data as any).warningBalance ?? null;
  const handleAll = async () => {
    const res = await this.client.listWarnings({
      customerId: CID,
      warningType: 'BALANCE',
      handled: false,
    });
    assert.equal(res.status, 200, `预警列表 HTTP ${res.status}`);
    for (const w of res.body.data as any[]) {
      const h = await this.client.handleWarning(w.id);
      assert.equal(h.status, 200, `处理预警 HTTP ${h.status}`);
    }
  };
  try {
    await handleAll();
    const set = await this.client.setWarningBalance(CID, 999999);
    assert.equal(set.status, 200, `设预警余额 HTTP ${set.status}：${JSON.stringify(set.body)}`);

    const rechargeIds: number[] = [];
    for (let i = 0; i < 8; i++) {
      const serialNo = `R140-TOPUP-${RUN}-${i}`;
      const sub = await this.client.submitRecharge(A, CID, {
        currency: 'USD',
        amount: 1,
        serialNo,
      });
      assert.equal(sub.status, 200, `提交充值 HTTP ${sub.status}：${JSON.stringify(sub.body)}`);
      let rid = (sub.body.data as any)?.id as number | undefined;
      if (!rid) {
        const pend = await this.client.pendingRecharges();
        const row = (pend.body.data as any[]).find((r) => r.serialNo === serialNo);
        assert.ok(row, '待审核列表应含本笔充值');
        rid = row.id;
      }
      rechargeIds.push(rid!);
    }
    const approvals = await Promise.all(rechargeIds.map((id) => this.client.approveRecharge(id)));
    for (const [i, r] of approvals.entries()) {
      assert.equal(r.status, 200, `并发审核 #${i} HTTP ${r.status}：${JSON.stringify(r.body)}`);
    }
    const res = await this.client.listWarnings({
      customerId: CID,
      warningType: 'BALANCE',
      handled: false,
    });
    assert.equal(res.status, 200, `预警列表 HTTP ${res.status}`);
    const open = res.body.data as any[];
    assert.equal(
      open.length,
      1,
      `并发余额评估只落一条未处理预警，实际 ${open.length} 条：${JSON.stringify(open.map((w) => w.id))}`,
    );
  } finally {
    await handleAll().catch(() => undefined);
    await this.client.setWarningBalance(CID, originalThreshold).catch(() => undefined);
  }
});
