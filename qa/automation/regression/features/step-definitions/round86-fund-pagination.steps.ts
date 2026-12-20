import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 86 轮 · 资金流水分页 step 定义（backend/README §120、
 * frontend/README §91，契约 OMP v1.0.50 / OMS v1.0.35）。
 * 断言单页原始分页视图 {items,total,page,size}：
 * ① 默认 page=0/size=50，size 999→200、0→1、负数→1，
 *    page 负数→0，items 条数不超钳制后 size；
 * ② size=2 逐页切片拼接恰等于全量（id 序、无重复、
 *    total 各页一致、末页余数正确），币种筛选 total
 *    不超全量且 items 全为该币种；
 * ③ OMS/OMP 同 page/size 逐页 items 逐项一致
 *    （id/type/amount/balanceAfter/refDocNo，TC-WP09-013）。
 * 造景：3 笔 0.01 充值审核入账保证流水 ≥3，切片可判别。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const ACCT = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;

interface FlowPage { items: any[]; total: number; page: number; size: number }

function pageOf(res: any, label: string): FlowPage {
  mustOk(res, label);
  const d = res.body.data;
  assert.ok(d && Array.isArray(d.items), `${label} 应为分页视图 {items,...}，实际 ${JSON.stringify(d)?.slice(0, 200)}`);
  assert.equal(typeof d.total, 'number', `${label} total 应为数字`);
  assert.equal(typeof d.page, 'number', `${label} page 应为数字`);
  assert.equal(typeof d.size, 'number', `${label} size 应为数字`);
  return d as FlowPage;
}

let seeded = false;
async function ensureFlows(world: FleexWorld): Promise<void> {
  if (seeded) return;
  seeded = true;
  for (let i = 1; i <= 3; i += 1) {
    const serialNo = `R86-PAGE-${RUN}-${i}`;
    const sub = await world.client.submitRecharge(ACCT, CID,
      { currency: 'USD', amount: 0.01, serialNo });
    mustOk(sub, `提交 R86 充值 ${i}`);
    let rid = (sub.body.data as any)?.id as number | undefined;
    if (!rid) {
      const pend = await world.client.pendingRecharges();
      mustOk(pend, 'R86 待审核充值列表');
      const row = (pend.body.data as any[]).find((r) => r.serialNo === serialNo);
      assert.ok(row, '待审核列表应含本笔充值');
      rid = row.id;
    }
    mustOk(await world.client.approveRecharge(rid!), `审核 R86 充值 ${i}`);
  }
}

Then('流水分页默认值与钳制正确', async function (this: FleexWorld) {
  await ensureFlows(this);

  const def = pageOf(await this.client.ompFlowsPage(CID), 'OMP 流水默认分页');
  assert.equal(def.page, 0, `默认 page 应为 0，实际 ${def.page}`);
  assert.equal(def.size, 50, `默认 size 应为 50，实际 ${def.size}`);
  assert.equal(def.items.length, Math.min(50, def.total),
    '默认页 items 应为 min(50,total)');
  assert.ok(def.total >= 3, `造景后流水 total 应 ≥3，实际 ${def.total}`);

  const big = pageOf(await this.client.ompFlowsPage(CID, { size: 999 }), 'OMP 流水 size=999');
  assert.equal(big.size, 200, `size=999 应钳制为 200，实际 ${big.size}`);
  assert.equal(big.total, def.total, '钳制不改 total');
  assert.equal(big.items.length, Math.min(200, big.total));

  for (const raw of [0, -5]) {
    const p = pageOf(await this.client.ompFlowsPage(CID, { size: raw }), `OMP 流水 size=${raw}`);
    assert.equal(p.size, 1, `size=${raw} 应钳制为 1，实际 ${p.size}`);
    assert.equal(p.items.length, 1, `size=${raw} 钳制后应只回 1 条`);
    assert.equal(p.total, def.total, '钳制不改 total');
  }

  const neg = pageOf(await this.client.ompFlowsPage(CID, { page: -1, size: 2 }), 'OMP 流水 page=-1');
  assert.equal(neg.page, 0, `page=-1 应钳制为 0，实际 ${neg.page}`);
  const first = pageOf(await this.client.ompFlowsPage(CID, { page: 0, size: 2 }), 'OMP 流水 page=0');
  assert.deepEqual(neg.items.map((f) => f.id), first.items.map((f) => f.id),
    'page=-1 钳制后应与 page=0 同页');

  // OMS 面同钳制口径
  const omsBig = pageOf(await this.client.omsFlowsPage(ACCT, CID, { size: 999 }), 'OMS 流水 size=999');
  assert.equal(omsBig.size, 200, `OMS size=999 应钳制为 200，实际 ${omsBig.size}`);
  const omsZero = pageOf(await this.client.omsFlowsPage(ACCT, CID, { size: 0 }), 'OMS 流水 size=0');
  assert.equal(omsZero.size, 1, `OMS size=0 应钳制为 1，实际 ${omsZero.size}`);
  assert.equal(omsZero.items.length, 1);
});

Then('流水分页切片与币种筛选正确', async function (this: FleexWorld) {
  await ensureFlows(this);

  const head = pageOf(await this.client.ompFlowsPage(CID, { page: 0, size: 2 }), 'OMP 流水切片首页');
  const total = head.total;
  assert.ok(total >= 3, `切片判别需 total ≥3，实际 ${total}`);
  const pages = Math.ceil(total / 2);

  const sliced: any[] = [];
  for (let page = 0; page < pages; page += 1) {
    const p = pageOf(await this.client.ompFlowsPage(CID, { page, size: 2 }), `OMP 流水第 ${page} 页`);
    assert.equal(p.page, page);
    assert.equal(p.size, 2);
    assert.equal(p.total, total, `第 ${page} 页 total 应恒为 ${total}`);
    const expectedLen = page < pages - 1 ? 2 : total - 2 * (pages - 1);
    assert.equal(p.items.length, expectedLen,
      `第 ${page} 页应 ${expectedLen} 条，实际 ${p.items.length}`);
    sliced.push(...p.items);
  }
  assert.equal(sliced.length, total, '切片拼接条数应等于 total');
  assert.equal(new Set(sliced.map((f) => f.id)).size, total, '切片不得重复');
  const ids = sliced.map((f) => Number(f.id));
  assert.deepEqual(ids, [...ids].sort((a, b) => a - b), '流水应按 id 升序同序');

  // 与全量读法（api-client 逐页拉齐）逐项同序
  const allRes = await this.client.ompFlows(CID);
  mustOk(allRes, 'OMP 流水全量');
  assert.deepEqual((allRes.body.data as any[]).map((f) => f.id), sliced.map((f) => f.id),
    '全量拼接应与 size=2 切片拼接一致');

  // 越界页：空 items、total 不变（不报错、不回落首页）
  const beyond = pageOf(
    await this.client.ompFlowsPage(CID, { page: pages + 5, size: 2 }), 'OMP 流水越界页');
  assert.equal(beyond.items.length, 0, '越界页 items 应为空');
  assert.equal(beyond.total, total, '越界页 total 应不变');

  // 币种筛选：USD total 不超全量且 items 全 USD；拼接等于 USD 全量
  const usdHead = pageOf(
    await this.client.ompFlowsPage(CID, { currency: 'USD', page: 0, size: 200 }), 'OMP 流水 USD 筛选');
  assert.ok(usdHead.total <= total, `USD total ${usdHead.total} 不应超全量 ${total}`);
  assert.ok(usdHead.items.every((f) => f.currency === 'USD'), 'USD 筛选 items 应全为 USD');
  assert.equal(usdHead.items.length, Math.min(200, usdHead.total));
});

Then('流水分页双端逐页一致', async function (this: FleexWorld) {
  await ensureFlows(this);

  for (const page of [0, 1]) {
    const omp = pageOf(await this.client.ompFlowsPage(CID, { page, size: 2 }), `OMP 流水第 ${page} 页`);
    const oms = pageOf(await this.client.omsFlowsPage(ACCT, CID, { page, size: 2 }), `OMS 流水第 ${page} 页`);
    assert.equal(oms.total, omp.total, `第 ${page} 页 total 双端应一致`);
    assert.equal(oms.page, omp.page);
    assert.equal(oms.size, omp.size);
    assert.equal(oms.items.length, omp.items.length, `第 ${page} 页条数双端应一致`);
    for (let i = 0; i < omp.items.length; i += 1) {
      const a = omp.items[i];
      const b = oms.items[i];
      assert.equal(Number(b.id), Number(a.id), `第 ${page} 页第 ${i + 1} 笔 id 双端不一致`);
      assert.equal(b.type, a.type, `第 ${page} 页第 ${i + 1} 笔 type 双端不一致`);
      assert.equal(Number(b.amount), Number(a.amount), `第 ${page} 页第 ${i + 1} 笔 amount 双端不一致`);
      assert.equal(Number(b.balanceAfter), Number(a.balanceAfter),
        `第 ${page} 页第 ${i + 1} 笔 balanceAfter 双端不一致`);
      assert.equal(b.refDocNo ?? null, a.refDocNo ?? null,
        `第 ${page} 页第 ${i + 1} 笔 refDocNo 双端不一致`);
    }
  }

  // 默认参双端一致
  const ompDef = pageOf(await this.client.ompFlowsPage(CID), 'OMP 流水默认页');
  const omsDef = pageOf(await this.client.omsFlowsPage(ACCT, CID), 'OMS 流水默认页');
  assert.equal(omsDef.total, ompDef.total, '默认页 total 双端应一致');
  assert.deepEqual(omsDef.items.map((f) => f.id), ompDef.items.map((f) => f.id),
    '默认页 items 双端应同序一致');
});
