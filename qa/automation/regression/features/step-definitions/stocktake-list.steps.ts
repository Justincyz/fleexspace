import { Given, When, Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import type { FleexWorld } from '../support/world';

/**
 * 第 37 轮 · 盘点单列表转化 step 定义。
 * 依据：契约 WMS v1.0.19 + backend/README §59（GET /api/wms/inventory/
 * stocktakes 仓库维度分页列表）+ frontend/README §35（StockView real
 * 列表接线）。造景 step（建产品 / 入库上架 / 建隔离仓）复用 wp03.steps.ts
 * 既有原文，本文件只补列表端点的造单（发起/提交/取消）与回读断言面。
 * 断言口径：列表无关键字筛选，一律以「种子仓 + 演示客户 + 场景时间窗
 * [起点, 当前+5 分钟]」圈定本场景单据后逐 id 比对（全套串行执行，窗外
 * 为他场景历史单据），不依赖种子仓存量盘点单绝对计数；提交一律实盘=
 * 账面（齐数），不产生盘盈盘亏、不动库存量。
 */
const seed = loadSeedEnv();
const CID = seed.CUSTOMER_ID;
const CID2 = seed.CUSTOMER2_ID;
const WH = seed.WAREHOUSE_ID;

const LONG_MS = 90_000;

/** 场景时间窗上界（当前 + 5 分钟，容时钟与执行耗时）。 */
function windowTo(): string {
  return new Date(Date.now() + 300_000).toISOString();
}

/** 圈定本场景的列表回读（种子仓 + 演示客户 + 场景时间窗），断言 200 后回 data。 */
async function listInWindow(
  world: FleexWorld,
  opts: Parameters<FleexWorld['client']['listStocktakes']>[1] = {},
) {
  assert.ok(world.r37WindowFrom, '应先记录本场景时间窗起点');
  const res = await world.client.listStocktakes(WH, {
    customerId: CID,
    from: world.r37WindowFrom,
    to: windowTo(),
    size: 200,
    ...opts,
  });
  assert.equal(res.status, 200, `盘点列表 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.code, '0');
  return res.body.data as any;
}

/** 发起盘点并提交齐数（实盘=账面，零差异落终态 COMPLETED），回盘点单 id。 */
async function startAndComplete(
  world: FleexWorld,
  scopeType: 'PRODUCT' | 'LOCATION',
  productId?: number,
  locationId?: number,
  warehouseId: number = WH,
): Promise<number> {
  const started =
    warehouseId === WH
      ? await world.client.startStocktake(CID, scopeType, productId, locationId)
      : await world.client.startStocktakeIn(CID, warehouseId, scopeType, productId, locationId);
  assert.equal(started.status, 200, `发起盘点 HTTP ${started.status}：${JSON.stringify(started.body)}`);
  const id = started.body.data.id as number;
  const detail = await world.client.stocktakeDetail(id);
  assert.equal(detail.status, 200, `盘点详情 HTTP ${detail.status}：${JSON.stringify(detail.body)}`);
  const lines = (detail.body.data as any).lines as any[];
  assert.ok(lines.length > 0, '盘点行应存在');
  const counted: Record<number, number> = {};
  for (const l of lines) counted[l.inventoryId] = l.bookQty;
  const submitted = await world.client.submitStocktake(id, counted);
  assert.equal(submitted.status, 200, `提交盘点 HTTP ${submitted.status}：${JSON.stringify(submitted.body)}`);
  assert.equal(submitted.body.data.status, 'COMPLETED', '提交齐数后状态应为 COMPLETED');
  return id;
}

// ---------------------------------------------------------- 时间窗与造单

Given('记录本场景时间窗起点', function (this: FleexWorld) {
  // 起点取记录当刻、不回拨（同机同时钟、全套串行）：回拨 60 秒与 1 秒
  // 均曾使上一场景尾部单据落入本窗（第 37 轮首跑实证：总数 6/5、
  // 隔离场景种子仓总数 1），故以当刻为界——本场景单据都在记录后
  // 数秒才建成（产品/入库链在前），他场景单据都在记录前落终态
  this.r37WindowFrom = new Date(Date.now()).toISOString();
  this.r37StkIds = [];
});

When(
  '本场景依次落三张盘点单（产品完成、产品取消、库位完成）',
  { timeout: LONG_MS },
  async function (this: FleexWorld) {
    assert.ok(this.wp03ProductId, '应先新建场景产品并上架');
    const done = await startAndComplete(this, 'PRODUCT', this.wp03ProductId);
    this.r37StkIds.push(done);
    const started = await this.client.startStocktake(CID, 'PRODUCT', this.wp03ProductId);
    assert.equal(started.status, 200, `发起盘点 HTTP ${started.status}：${JSON.stringify(started.body)}`);
    const cancelledId = started.body.data.id as number;
    const cancelled = await this.client.cancelStocktake(cancelledId);
    assert.equal(cancelled.status, 200, `取消盘点 HTTP ${cancelled.status}：${JSON.stringify(cancelled.body)}`);
    assert.equal(cancelled.body.data.status, 'CANCELLED', '取消后状态应为 CANCELLED');
    this.r37StkIds.push(cancelledId);
    const seedLoc = await this.client.seedPositiveLocationId();
    const byLocation = await startAndComplete(this, 'LOCATION', undefined, seedLoc);
    this.r37StkIds.push(byLocation);
  },
);

When(
  '本场景落一张已完成盘点单',
  { timeout: LONG_MS },
  async function (this: FleexWorld) {
    assert.ok(this.wp03ProductId, '应先新建场景产品并上架');
    const id = await startAndComplete(this, 'PRODUCT', this.wp03ProductId);
    this.r37StkIds.push(id);
  },
);

// ---------------------------------------------------------- 全量回读 + 筛选断言

Then(
  '盘点列表（种子仓、演示客户、场景时间窗）总数为 {int} 且 id 降序恰为本场景三单、单头无行明细',
  async function (this: FleexWorld, total: number) {
    const data = await listInWindow(this);
    assert.equal(data.total, total, `列表总数实际 ${data.total}`);
    const items = data.items as any[];
    assert.equal(items.length, total);
    const expected = [...this.r37StkIds].reverse();
    assert.deepEqual(
      items.map((i) => i.id),
      expected,
      '列表应恰为本场景三单且 id 降序',
    );
    const seedLoc = await this.client.seedPositiveLocationId();
    for (const item of items) {
      assert.ok(!('lines' in item), '列表单头不得携带行明细 lines');
      assert.equal(item.customerId, CID);
      assert.equal(item.warehouseId, WH);
      assert.ok(item.createdAt, '单头应含创建时间');
    }
    assert.equal(items[0].scopeType, 'LOCATION', '最新单为库位盘点');
    assert.equal(items[0].locationId, seedLoc);
    assert.equal(items[0].status, 'COMPLETED');
    assert.equal(items[1].scopeType, 'PRODUCT');
    assert.equal(items[1].status, 'CANCELLED');
    assert.equal(items[2].scopeType, 'PRODUCT');
    assert.equal(items[2].status, 'COMPLETED');
    assert.equal(items[2].productId, this.wp03ProductId);
  },
);

Then(
  '盘点列表状态筛选 {string} 总数为 {int}',
  async function (this: FleexWorld, status: string, total: number) {
    const data = await listInWindow(this, { status });
    assert.equal(data.total, total, `状态 ${status} 筛选总数实际 ${data.total}`);
    for (const item of data.items as any[]) assert.equal(item.status, status);
  },
);

Then(
  '盘点列表范围筛选 {string} 总数为 {int}',
  async function (this: FleexWorld, scopeType: string, total: number) {
    const data = await listInWindow(this, { scopeType });
    assert.equal(data.total, total, `范围 ${scopeType} 筛选总数实际 ${data.total}`);
    for (const item of data.items as any[]) assert.equal(item.scopeType, scopeType);
  },
);

Then('盘点列表按客户二筛选总数为 {int}', async function (this: FleexWorld, total: number) {
  const data = await listInWindow(this, { customerId: CID2 });
  assert.equal(data.total, total, `客户二筛选总数实际 ${data.total}（本场景单据均为演示客户）`);
});

Then(
  '盘点列表组合筛选（状态 {string} + 范围 {string}）总数为 {int} 且命中本场景第 {int} 单',
  async function (this: FleexWorld, status: string, scopeType: string, total: number, nth: number) {
    const data = await listInWindow(this, { status, scopeType });
    assert.equal(data.total, total, `组合筛选总数实际 ${data.total}`);
    assert.equal((data.items as any[])[0].id, this.r37StkIds[nth - 1], '组合筛选应命中本场景指定单');
  },
);

// ---------------------------------------------------------- 分页断言

Then(
  '盘点列表每页 {int} 条分页：首页 {int} 条、次页 {int} 条，两页合集恰为本场景三单且总数恒为 {int}',
  async function (this: FleexWorld, size: number, first: number, second: number, total: number) {
    const p0 = await listInWindow(this, { page: 0, size });
    const p1 = await listInWindow(this, { page: 1, size });
    assert.equal(p0.total, total);
    assert.equal(p1.total, total, '两页 total 应恒等（服务端真分页）');
    assert.equal(p0.page, 0);
    assert.equal(p0.size, size);
    assert.equal((p0.items as any[]).length, first, '首页条数');
    assert.equal((p1.items as any[]).length, second, '次页条数');
    const ids = [...(p0.items as any[]), ...(p1.items as any[])].map((i) => i.id);
    assert.deepEqual(ids, [...this.r37StkIds].reverse(), '两页合集应恰为本场景三单（id 降序）');
  },
);

// ---------------------------------------------------------- 时间窗边界断言

/** 在未加时间窗的客户列表中定位本场景单（取其 createdAt 为窄窗锚）。 */
async function myStocktakeItem(world: FleexWorld) {
  const res = await world.client.listStocktakes(WH, { customerId: CID, size: 200 });
  assert.equal(res.status, 200, `盘点列表 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  const id = world.r37StkIds[world.r37StkIds.length - 1];
  const item = (res.body.data.items as any[]).find((i) => i.id === id);
  assert.ok(item, `客户列表应含本场景盘点单 ${id}`);
  return item;
}

Then('以本单创建时间前后 1 小时的窄窗查询命中本单', async function (this: FleexWorld) {
  const mine = await myStocktakeItem(this);
  const created = new Date(mine.createdAt as string).getTime();
  const data = await listInWindow(this, {
    from: new Date(created - 3600_000).toISOString(),
    to: new Date(created + 3600_000).toISOString(),
  });
  assert.ok(
    (data.items as any[]).some((i) => i.id === mine.id),
    '以本单 createdAt 为锚的双闭窄窗应命中本单',
  );
});

Then('以未来时间窗查询盘点列表总数为 {int}', async function (this: FleexWorld, total: number) {
  const now = Date.now();
  const data = await listInWindow(this, {
    from: new Date(now + 3600_000).toISOString(),
    to: new Date(now + 7200_000).toISOString(),
  });
  assert.equal(data.total, total, `未来时间窗总数实际 ${data.total}`);
});

Then('以历史时间窗查询盘点列表总数为 {int}', async function (this: FleexWorld, total: number) {
  const data = await listInWindow(this, {
    from: '2020-01-01T00:00:00.000Z',
    to: '2020-01-02T00:00:00.000Z',
  });
  assert.equal(data.total, total, `历史时间窗总数实际 ${data.total}`);
});

Then(
  '仅给窗起点（本场景窗起点）查询命中本单、仅给窗终点（当前时刻）查询命中本单',
  async function (this: FleexWorld) {
    const mine = await myStocktakeItem(this);
    const fromOnly = await this.client.listStocktakes(WH, {
      customerId: CID,
      from: this.r37WindowFrom,
      size: 200,
    });
    assert.equal(fromOnly.status, 200);
    assert.ok(
      (fromOnly.body.data.items as any[]).some((i) => i.id === mine.id),
      '仅给 from（未给一端哨兵收口）应命中本单',
    );
    const toOnly = await this.client.listStocktakes(WH, {
      customerId: CID,
      to: new Date().toISOString(),
      size: 200,
    });
    assert.equal(toOnly.status, 200);
    assert.ok(
      (toOnly.body.data.items as any[]).some((i) => i.id === mine.id),
      '仅给 to（未给一端哨兵收口）应命中本单',
    );
  },
);

// ---------------------------------------------------------- 仓库隔离

When(
  '在隔离仓对场景产品发起盘点并保持进行中',
  { timeout: LONG_MS },
  async function (this: FleexWorld) {
    assert.ok(this.wp03WarehouseId && this.wp03ProductId, '应先建隔离仓并上架场景产品');
    const res = await this.client.startStocktakeIn(
      CID,
      this.wp03WarehouseId!,
      'PRODUCT',
      this.wp03ProductId!,
    );
    assert.equal(res.status, 200, `隔离仓发起盘点 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    assert.equal(res.body.data.status, 'IN_PROGRESS');
    this.r37StkIsoId = res.body.data.id as number;
  },
);

Then(
  '种子仓盘点列表（演示客户、场景时间窗）总数为 {int}',
  async function (this: FleexWorld, total: number) {
    const data = await listInWindow(this);
    assert.equal(data.total, total, `种子仓列表总数实际 ${data.total}（隔离仓单不得混入）`);
    assert.ok(
      !(data.items as any[]).some((i) => i.id === this.r37StkIsoId),
      '种子仓列表不得含隔离仓盘点单',
    );
  },
);

Then(
  '隔离仓盘点列表总数为 {int} 且唯一单为本场景隔离仓盘点单、状态 {string}',
  async function (this: FleexWorld, total: number, status: string) {
    const res = await this.client.listStocktakes(this.wp03WarehouseId!, { size: 200 });
    assert.equal(res.status, 200, `隔离仓盘点列表 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    const data = res.body.data as any;
    assert.equal(data.total, total, `隔离仓列表总数实际 ${data.total}`);
    assert.equal((data.items as any[])[0].id, this.r37StkIsoId);
    assert.equal((data.items as any[])[0].status, status);
    assert.equal((data.items as any[])[0].warehouseId, this.wp03WarehouseId);
  },
);

When('取消隔离仓进行中盘点单', async function (this: FleexWorld) {
  assert.ok(this.r37StkIsoId, '应先在隔离仓发起盘点');
  const res = await this.client.cancelStocktake(this.r37StkIsoId!);
  assert.equal(res.status, 200, `取消隔离仓盘点 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.data.status, 'CANCELLED');
});

Then(
  '隔离仓盘点列表状态筛选 {string} 总数为 {int}',
  async function (this: FleexWorld, status: string, total: number) {
    const res = await this.client.listStocktakes(this.wp03WarehouseId!, { status, size: 200 });
    assert.equal(res.status, 200);
    assert.equal((res.body.data as any).total, total, `隔离仓状态 ${status} 筛选总数实际 ${(res.body.data as any).total}`);
  },
);

// ---------------------------------------------------------- 空集与分页守卫

Then('以不存在仓库查询盘点列表总数为 {int}', async function (this: FleexWorld, total: number) {
  const res = await this.client.listStocktakes(WH + 999999, { size: 200 });
  assert.equal(res.status, 200, `不存在仓库列表 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal((res.body.data as any).total, total, '不存在仓库应回空集（仓库维度过滤）');
});

When('尝试不带仓库参数查询盘点列表', async function (this: FleexWorld) {
  this.r37StkAttempt = await this.client.listStocktakesRaw('');
});

When('尝试以每页 {int} 条查询盘点列表', async function (this: FleexWorld, size: number) {
  this.r37StkAttempt = await this.client.listStocktakesRaw(`?warehouseId=${WH}&size=${size}`);
});

When('尝试以页码 {int} 查询盘点列表', async function (this: FleexWorld, page: number) {
  this.r37StkAttempt = await this.client.listStocktakesRaw(`?warehouseId=${WH}&page=${page}`);
});

Then('盘点列表尝试被以 {int} 拒绝', function (this: FleexWorld, status: number) {
  const r = this.r37StkAttempt;
  assert.ok(r, '应先有一次列表尝试');
  assert.equal(r.status, status, `HTTP 实际 ${r.status}：${JSON.stringify(r.body)}`);
});

Then(
  '盘点列表尝试被以 {int} 与错误码 {string} 拒绝且文案含 {string}',
  function (this: FleexWorld, status: number, code: string, fragment: string) {
    const r = this.r37StkAttempt;
    assert.ok(r, '应先有一次列表尝试');
    assert.equal(r.status, status, `HTTP 实际 ${r.status}：${JSON.stringify(r.body)}`);
    assert.equal(r.body.code, code);
    assert.ok(
      (r.body.message ?? '').includes(fragment),
      `文案应含「${fragment}」，实际「${r.body.message}」`,
    );
  },
);

// ---------------------------------------------------------- 清理钩子（兜底：进行中单据全部取消，不留冻结行）

After({ tags: '@stocktake-list' }, async function (this: FleexWorld) {
  const ids = [...this.r37StkIds, ...(this.r37StkIsoId ? [this.r37StkIsoId] : [])];
  for (const id of ids) {
    const res = await this.client.stocktakeDetail(id);
    if (res.status !== 200) continue;
    const data = res.body.data as any;
    const status = data?.order?.status ?? data?.status;
    if (status === 'IN_PROGRESS') {
      await this.client.cancelStocktake(id);
    }
  }
});
