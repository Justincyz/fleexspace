import { Given, When, Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import type { FleexWorld } from '../support/world';

/**
 * 第 34 轮 · OMS 入库 real 全链转化 step 定义。
 * 依据：契约 OMS v1.0.14 + backend/README §55（客户维度列表 / 行级详情 /
 * 差异客户确认三端点）+ frontend/README §30（OMS 入库页 real 升级）。
 * 建单/提交/审核/收货/上架等造链 step 复用 wp04.steps.ts 既有原文
 * （「演示客户预报入库 …，并经审核通过」「仓库实收 … 并结束收货」
 * 「仓库完成本单全部上架」），本文件只补三端点的回读与断言面。
 * 断言口径：列表断言一律以场景专属关键字（跟踪号前缀）隔离后取
 * 服务端 total/命中项，不依赖种子存量单据的绝对计数；行三量以
 * 本场景单据的预报/实收/上架实数断言。
 */
const seed = loadSeedEnv();
const A = seed.OMS_ACCOUNT;
const A2 = seed.OMS_ACCOUNT2;
const CID = seed.CUSTOMER_ID;
const WH = seed.WAREHOUSE_ID;
const SKU_ID = seed.PRODUCT_ID_SKU;

/** 回读本单 OMS 行级详情并落 world（断言 200）。 */
async function readDetail(world: FleexWorld, account = A) {
  const res = await world.client.omsInboundDetail(account, world.inboundId!);
  assert.equal(res.status, 200, `OMS 入库详情 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.code, '0');
  world.r34Detail = res.body.data;
  return world.r34Detail;
}

/** 经 OMS 详情定位本单待确认差异 id（确认动作的前置，落 world）。 */
async function locateDiscrepancy(world: FleexWorld) {
  const detail = await readDetail(world);
  const rows = (detail.discrepancies ?? []) as any[];
  assert.equal(rows.length, 1, `本单差异应恰 1 条，实际 ${rows.length}`);
  world.r34DiscrepancyId = rows[0].id;
  return rows[0];
}

// ---------------------------------------------------------- 详情回读

When('回读本单 OMS 入库详情', async function (this: FleexWorld) {
  await readDetail(this);
});

Then(
  'OMS 详情状态为 {string}，行量预报 {int} 实收 {int} 已上架 {int}',
  function (this: FleexWorld, status: string, forecast: number, received: number, putaway: number) {
    const d = this.r34Detail;
    assert.ok(d, '应先回读 OMS 入库详情');
    assert.equal(d.order.id, this.inboundId);
    assert.equal(d.order.status, status, `OMS 详情状态实际 ${d.order.status}`);
    const lines = (d.lines ?? []) as any[];
    assert.equal(lines.length, 1, `详情行应恰 1 行，实际 ${lines.length}`);
    const line = lines.find((l) => l.productId === SKU_ID) ?? lines[0];
    assert.equal(line.forecastQty, forecast, '行预报量');
    assert.equal(line.receivedQty, received, '行实收量');
    assert.equal(line.putawayQty, putaway, '行已上架量');
    assert.ok(Array.isArray(d.boxes), '详情应含箱明细数组');
  },
);

Then(
  'OMS 详情差异恰 1 条：类型 {string} 差 {int} 状态 {string}',
  function (this: FleexWorld, type: string, diff: number, status: string) {
    const d = this.r34Detail;
    assert.ok(d, '应先回读 OMS 入库详情');
    const rows = (d.discrepancies ?? []) as any[];
    assert.equal(rows.length, 1, `详情差异应恰 1 条，实际 ${rows.length}`);
    assert.equal(rows[0].type, type);
    assert.equal(rows[0].diffQty, diff);
    assert.equal(rows[0].status, status);
    this.r34DiscrepancyId = rows[0].id;
  },
);

Then(
  'OMS 详情差异状态为 {string}',
  function (this: FleexWorld, status: string) {
    const d = this.r34Detail;
    assert.ok(d, '应先回读 OMS 入库详情');
    const rows = (d.discrepancies ?? []) as any[];
    assert.equal(rows.length, 1, `详情差异应恰 1 条，实际 ${rows.length}`);
    assert.equal(rows[0].status, status, `差异状态实际 ${rows[0].status}`);
  },
);

// ---------------------------------------------------------- 差异确认

When('客户经 OMS 确认本单差异', async function (this: FleexWorld) {
  if (!this.r34DiscrepancyId) await locateDiscrepancy(this);
  const res = await this.client.omsConfirmDiscrepancy(A, this.r34DiscrepancyId!);
  assert.equal(res.status, 200, `差异确认 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.data.status, 'CONFIRMED', '确认回执状态应为 CONFIRMED');
  this.r34ConfirmResult = res;
});

When('客户再次确认同一差异', async function (this: FleexWorld) {
  assert.ok(this.r34DiscrepancyId, '应先定位本单差异');
  this.r34ConfirmResult = await this.client.omsConfirmDiscrepancy(A, this.r34DiscrepancyId!);
});

Then(
  '再次确认被以 {int} 与错误码 {string} 拒绝且文案含 {string}',
  function (this: FleexWorld, status: number, code: string, fragment: string) {
    const r = this.r34ConfirmResult;
    assert.ok(r, '应先有一次确认尝试');
    assert.equal(r.status, status, `HTTP 实际 ${r.status}：${JSON.stringify(r.body)}`);
    assert.equal(r.body.code, code);
    assert.ok(
      (r.body.message ?? '').includes(fragment),
      `文案应含「${fragment}」，实际「${r.body.message}」`,
    );
  },
);

// ---------------------------------------------------------- 列表筛选

Given(
  '演示客户建两张筛选隔离入库单：甲单提交待审核、乙单保持草稿',
  async function (this: FleexWorld) {
    const mk = async (tracking: string, qty: number) => {
      const created = await this.client.createInboundOrder(A, {
        customerId: CID,
        warehouseId: WH,
        arrivalType: 'CARTON',
        trackingNo: tracking,
        lines: [{ productId: SKU_ID, forecastQty: qty }],
      });
      assert.equal(created.status, 200, `建入库单 HTTP ${created.status}：${JSON.stringify(created.body)}`);
      return created.body.data as any;
    };
    const a = await mk('R34-FLT-A1', 3);
    const sub = await this.client.submitInboundOrder(A, a.id);
    assert.equal(sub.status, 200, `提交甲单 HTTP ${sub.status}：${JSON.stringify(sub.body)}`);
    const b = await mk('R34-FLT-A2', 2);
    this.r34Orders = {
      idA: a.id,
      docNoA: a.docNo,
      trackingA: 'R34-FLT-A1',
      idB: b.id,
      docNoB: b.docNo,
      trackingB: 'R34-FLT-A2',
    };
  },
);

async function listAs(
  world: FleexWorld,
  account: string,
  params: Parameters<FleexWorld['client']['omsInboundList']>[1],
) {
  const res = await world.client.omsInboundList(account, params);
  assert.equal(res.status, 200, `OMS 入库列表 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.code, '0');
  return res.body.data as any;
}

Then(
  'OMS 列表关键字 {string} 查询总数为 {int}',
  async function (this: FleexWorld, keyword: string, total: number) {
    const data = await listAs(this, A, { keyword, size: 50 });
    assert.equal(data.total, total, `关键字 ${keyword} 列表总数实际 ${data.total}`);
  },
);

Then(
  'OMS 列表关键字 {string} 状态 {string} 查询总数为 {int} 且命中跟踪号 {string}',
  async function (this: FleexWorld, keyword: string, status: string, total: number, tracking: string) {
    const data = await listAs(this, A, { keyword, status, size: 50 });
    assert.equal(data.total, total, `状态 ${status} 筛选总数实际 ${data.total}`);
    const hit = (data.items as any[]).find((o) => o.trackingNo === tracking);
    assert.ok(hit, `筛选结果应命中跟踪号 ${tracking}`);
    assert.equal(hit.status, status);
  },
);

Then(
  'OMS 列表关键字 {string} 种子仓查询总数为 {int}，不存在仓库查询总数为 {int}',
  async function (this: FleexWorld, keyword: string, totalSeed: number, totalNone: number) {
    const inSeed = await listAs(this, A, { keyword, warehouseId: WH, size: 50 });
    assert.equal(inSeed.total, totalSeed, `种子仓筛选总数实际 ${inSeed.total}`);
    const inNone = await listAs(this, A, { keyword, warehouseId: WH + 999999, size: 50 });
    assert.equal(inNone.total, totalNone, `不存在仓库筛选总数实际 ${inNone.total}`);
  },
);

Then(
  'OMS 列表关键字 {string} 当前时间窗查询总数为 {int}，历史时间窗查询总数为 {int}',
  async function (this: FleexWorld, keyword: string, totalNow: number, totalPast: number) {
    const now = Date.now();
    const inNow = await listAs(this, A, {
      keyword,
      createdFrom: new Date(now - 3600_000).toISOString(),
      createdTo: new Date(now + 3600_000).toISOString(),
      size: 50,
    });
    assert.equal(inNow.total, totalNow, `当前时间窗总数实际 ${inNow.total}`);
    const inPast = await listAs(this, A, {
      keyword,
      createdFrom: '2020-01-01T00:00:00.000Z',
      createdTo: '2020-01-02T00:00:00.000Z',
      size: 50,
    });
    assert.equal(inPast.total, totalPast, `历史时间窗总数实际 ${inPast.total}`);
  },
);

Then(
  'OMS 列表关键字 {string} 每页 {int} 条分页：两页各 {int} 条且单据不同，总数为 {int}',
  async function (this: FleexWorld, keyword: string, size: number, perPage: number, total: number) {
    const p0 = await listAs(this, A, { keyword, page: 0, size });
    const p1 = await listAs(this, A, { keyword, page: 1, size });
    assert.equal(p0.total, total);
    assert.equal(p1.total, total);
    assert.equal((p0.items as any[]).length, perPage, '第 0 页条数');
    assert.equal((p1.items as any[]).length, perPage, '第 1 页条数');
    assert.notEqual(p0.items[0].id, p1.items[0].id, '两页应为不同单据（服务端真分页）');
    const ids = new Set([p0.items[0].id, p1.items[0].id]);
    assert.ok(ids.has(this.r34Orders!.idA) && ids.has(this.r34Orders!.idB), '两页合集应恰为甲乙两单');
  },
);

Then('OMS 列表以甲单单号为关键字查询总数为 {int}', async function (this: FleexWorld, total: number) {
  assert.ok(this.r34Orders, '应先建筛选隔离双单');
  const data = await listAs(this, A, { keyword: this.r34Orders!.docNoA, size: 50 });
  assert.equal(data.total, total, `单号关键字总数实际 ${data.total}`);
  assert.equal(data.items[0].id, this.r34Orders!.idA);
});

// ---------------------------------------------------------- 越权面

Then(
  '他客户 OMS 列表关键字 {string} 查询总数为 {int}',
  async function (this: FleexWorld, keyword: string, total: number) {
    const data = await listAs(this, A2, { keyword, size: 50 });
    assert.equal(data.total, total, `他客户列表总数实际 ${data.total}（范围应由其账号归属定死）`);
  },
);

Then(
  '他客户自报演示客户 ID 并以关键字 {string} 查询被守卫以 403 拒绝',
  async function (this: FleexWorld, keyword: string) {
    // 第 87 轮口径同步（backend §121）：自报他客户 customerId 由
    // 「服务端忽略不扩围」改 TokenAuthFilter 先行 403 FORBIDDEN，
    // 更早拦截、断言未放宽。
    const res = await this.client.omsInboundList(A2, {
      keyword, size: 50, extra: { customerId: CID },
    });
    assert.equal(res.status, 403,
      `自报他客户 customerId 应 403，实际 ${res.status}：${JSON.stringify(res.body)}`);
    assert.equal(res.body.code, 'FORBIDDEN');
  },
);

Then(
  '他客户查本单 OMS 详情被以 {int} 与错误码 {string} 拒绝且文案含 {string}',
  async function (this: FleexWorld, status: number, code: string, fragment: string) {
    const res = await this.client.omsInboundDetail(A2, this.inboundId!);
    assert.equal(res.status, status, `HTTP 实际 ${res.status}：${JSON.stringify(res.body)}`);
    assert.equal(res.body.code, code);
    assert.ok((res.body.message ?? '').includes(fragment), `文案应含「${fragment}」，实际「${res.body.message}」`);
  },
);

When('他客户尝试确认本单差异', async function (this: FleexWorld) {
  if (!this.r34DiscrepancyId) await locateDiscrepancy(this);
  this.r34ConfirmResult = await this.client.omsConfirmDiscrepancy(A2, this.r34DiscrepancyId!);
});

Then(
  '他客户确认被以 {int} 与错误码 {string} 拒绝且文案含 {string}',
  function (this: FleexWorld, status: number, code: string, fragment: string) {
    const r = this.r34ConfirmResult;
    assert.ok(r, '应先有他客户确认尝试');
    assert.equal(r.status, status, `HTTP 实际 ${r.status}：${JSON.stringify(r.body)}`);
    assert.equal(r.body.code, code);
    assert.ok((r.body.message ?? '').includes(fragment), `文案应含「${fragment}」，实际「${r.body.message}」`);
  },
);

Then(
  '演示客户查不存在入库单详情被以 {int} 与错误码 {string} 拒绝',
  async function (this: FleexWorld, status: number, code: string) {
    const res = await this.client.omsInboundDetail(A, 999999999);
    assert.equal(res.status, status, `HTTP 实际 ${res.status}：${JSON.stringify(res.body)}`);
    assert.equal(res.body.code, code);
  },
);
