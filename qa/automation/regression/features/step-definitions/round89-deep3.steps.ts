import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { omsToken } from '../../../lib/auth';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 89 轮 · 深挖三轮黑盒腿（backend/README §122）。
 * ① 跨客户 id：演示客户建入库/出库草稿，客户二令牌以 path id
 *    操作状态/提交/取消/改邮编一律 404（修复前 200 可操作他客户
 *    单据），随后本客户状态/取消正常证明单据未被动过。
 * ② 充值幂等：同键同载荷重试回原单、列表按流水号恰一单；
 *    同键异载荷 409 DUPLICATE_CODE；未携带两次各落一单。
 * ③ 并发同键五路：全回同一 id、列表恰一单（客户行锁+唯一索引）。
 * 造景充值单收尾 OMP 驳回清理，不入账不污染余额。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const A = seed.OMS_ACCOUNT;
const A2 = seed.OMS_ACCOUNT2;
const CID = seed.CUSTOMER_ID;
const WH = seed.WAREHOUSE_ID;
const SKU_ID = seed.PRODUCT_ID_SKU;

function assert404(res: { status: number; body: any }, label: string): void {
  assert.equal(res.status, 404,
    `${label} 应 404 不泄露存在性，实际 ${res.status}：${JSON.stringify(res.body)}`);
}

async function rechargeRows(world: FleexWorld, serialNo: string): Promise<any[]> {
  const res = await world.client.get(
    `/api/oms/billing/recharges?customerId=${CID}`, await omsToken(A));
  mustOk(res, 'OMS 充值列表回查');
  return (res.body.data as any[]).filter((r) => r.serialNo === serialNo);
}

async function rejectQuietly(world: FleexWorld, ids: number[]): Promise<void> {
  for (const id of [...new Set(ids)]) {
    await world.client.rejectRecharge(id).catch(() => undefined);
  }
}

Then('OMS 跨客户 id 操作一律 404', async function (this: FleexWorld) {
  // 本客户造入库草稿 + 出库草稿
  const inbound = await this.client.createInboundOrder(A, {
    customerId: CID, warehouseId: WH, arrivalType: 'CARTON',
    trackingNo: `R89-ID-${RUN}`,
    lines: [{ productId: SKU_ID, forecastQty: 1 }],
  });
  mustOk(inbound, '本客户建入库草稿');
  const inboundId = (inbound.body.data as any).id as number;
  const outbound = await this.client.createOutboundOrder(A, CID, SKU_ID, 1);
  mustOk(outbound, '本客户建出库草稿');
  const outboundId = (outbound.body.data as any).id as number;

  try {
    // 客户二令牌以 path id 操作他客户单据：六动作面一律 404
    assert404(await this.client.omsInboundStatus(A2, inboundId), '他客户查入库状态');
    assert404(await this.client.submitInboundOrder(A2, inboundId), '他客户提交入库单');
    assert404(await this.client.cancelInboundOrderOms(A2, inboundId), '他客户取消入库单');
    assert404(await this.client.submitOutboundOrder(A2, outboundId), '他客户提交出库单');
    assert404(await this.client.cancelOutboundOrder(A2, outboundId), '他客户取消出库单');
    assert404(await this.client.changeOutboundZip(A2, outboundId, '10001'), '他客户改出库邮编');

    // 单据未被动过：本客户状态可查、两单仍可正常取消（草稿态）
    const ownStatus = await this.client.omsInboundStatus(A, inboundId);
    mustOk(ownStatus, '本客户查入库状态（account 必填新口径）');
  } finally {
    mustOk(await this.client.cancelInboundOrderOms(A, inboundId), '清理本客户入库草稿');
    mustOk(await this.client.cancelOutboundOrder(A, outboundId), '清理本客户出库草稿');
  }
});

Then('OMS 充值幂等键语义正确', async function (this: FleexWorld) {
  const serialNo = `R89-IDEM-${RUN}`;
  const key = `r89-${RUN.toLowerCase()}`;
  const payload = { currency: 'USD', amount: 0.01, serialNo };
  const ids: number[] = [];
  try {
    const first = await this.client.submitRechargeIdempotent(A, CID, payload, key);
    mustOk(first, '首次带键充值');
    const firstId = (first.body.data as any).id as number;
    ids.push(firstId);

    // 重试同键同载荷：回原单、列表恰一单
    const retry = await this.client.submitRechargeIdempotent(A, CID, payload, key);
    mustOk(retry, '同键同载荷重试充值');
    assert.equal((retry.body.data as any).id, firstId, '重试应回原单 id');
    assert.equal((await rechargeRows(this, serialNo)).length, 1,
      '同键重试后按流水号应恰一单');

    // 同键异载荷：409 DUPLICATE_CODE，不静默改单
    const conflict = await this.client.submitRechargeIdempotent(
      A, CID, { ...payload, amount: 0.02 }, key);
    assert.equal(conflict.status, 409,
      `同键异载荷应 409，实际 ${conflict.status}：${JSON.stringify(conflict.body)}`);
    assert.equal(conflict.body.code, 'DUPLICATE_CODE', '同键异载荷错误码应 DUPLICATE_CODE');
    assert.equal((await rechargeRows(this, serialNo)).length, 1,
      '异载荷冲突后仍应恰一单');

    // 未携带幂等键：两次各落一单（原口径不变）
    const noKeySerial = `R89-NOKEY-${RUN}`;
    const n1 = await this.client.submitRechargeIdempotent(
      A, CID, { currency: 'USD', amount: 0.01, serialNo: noKeySerial });
    mustOk(n1, '未带键充值一');
    const n2 = await this.client.submitRechargeIdempotent(
      A, CID, { currency: 'USD', amount: 0.01, serialNo: noKeySerial });
    mustOk(n2, '未带键充值二');
    ids.push((n1.body.data as any).id, (n2.body.data as any).id);
    assert.notEqual((n1.body.data as any).id, (n2.body.data as any).id,
      '未带键两次应各落一单');
    assert.equal((await rechargeRows(this, noKeySerial)).length, 2,
      '未带键按流水号应恰两单');
  } finally {
    await rejectQuietly(this, ids);
  }
});

Then('OMS 并发同键充值只落一单', async function (this: FleexWorld) {
  const serialNo = `R89-CONC-${RUN}`;
  const key = `r89-conc-${RUN.toLowerCase()}`;
  const payload = { currency: 'USD', amount: 0.01, serialNo };
  const results = await Promise.all(
    Array.from({ length: 5 }, () =>
      this.client.submitRechargeIdempotent(A, CID, payload, key)),
  );
  const ids = results.map((r, i) => {
    mustOk(r, `并发同键充值第 ${i + 1} 路`);
    return (r.body.data as any).id as number;
  });
  try {
    assert.equal(new Set(ids).size, 1,
      `并发同键五路应全回同一 id，实际 ${ids.join(',')}`);
    assert.equal((await rechargeRows(this, serialNo)).length, 1,
      '并发同键后按流水号应恰一单');
  } finally {
    await rejectQuietly(this, ids);
  }
});
