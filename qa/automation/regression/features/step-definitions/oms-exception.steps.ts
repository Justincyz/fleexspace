import { Given, When, Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import type { FleexWorld } from '../support/world';

/**
 * 第 37 轮 · OMS 异常件只读可见面转化 step 定义。
 * 依据：契约 OMS v1.0.16 + backend/README §60（客户维度列表 / 详情
 * 两只读端点）+ frontend/README §36（OMS 异常件只读页）。
 * 造景全走 WMS 既有端点（登记 / 移入异常区 / 确认处置），断言只走
 * OMS 只读面。断言口径：账号定界 + 场景时间窗圈定本场景单据后逐
 * sourceId 比对；落点逐行断言 locationId/locationCode 非空（异常必
 * 有落点），移异常区件的落点以种子仓系统虚拟库位 id/编码实读比对，
 * 不硬编码。清理：After 钩子把本场景待处理件逐件 EXC_RESTORED
 * 关闭出清（WMS 队列不留本卷待处理件）。
 */
const seed = loadSeedEnv();
const A = seed.OMS_ACCOUNT;
const A2 = seed.OMS_ACCOUNT2;
const CID = seed.CUSTOMER_ID;
const CID2 = seed.CUSTOMER2_ID;
const WH = seed.WAREHOUSE_ID;
const SKU_ID = seed.PRODUCT_ID_SKU;

const LONG_MS = 90_000;

/** 本场景五件的登记序索引（造景 step 固定顺序）。 */
const IDX = { a1: 0, a2: 1, a3: 2, b1: 3, ownerless: 4 } as const;

function windowTo(): string {
  return new Date(Date.now() + 300_000).toISOString();
}

/** 圈定本场景的 OMS 列表回读（账号 + 场景时间窗），断言 200 后回 data。 */
async function listInWindow(
  world: FleexWorld,
  account: string,
  opts: Parameters<FleexWorld['client']['omsExceptionParcels']>[1] = {},
) {
  assert.ok(world.r37WindowFrom, '应先登记本场景异常件（内含时间窗起点）');
  const res = await world.client.omsExceptionParcels(account, {
    createdFrom: world.r37WindowFrom,
    createdTo: windowTo(),
    size: 200,
    ...opts,
  });
  assert.equal(res.status, 200, `OMS 异常件列表 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.code, '0');
  return res.body.data as any;
}

/** 种子仓系统虚拟库位（异常区落点）实读：{ id, code }。 */
async function virtualLocation(world: FleexWorld) {
  const res = await world.client.wmsLocations(WH);
  assert.equal(res.status, 200, `WMS 库位目录 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  const loc = (res.body.data as any[]).find((l) => l.systemVirtual);
  assert.ok(loc, '种子仓应有系统虚拟库位');
  return loc as { id: number; code: string };
}

/** 经 WMS 登记一件异常件（跟踪号带场景前缀），回 id 并登记入 world。 */
async function registerOne(
  world: FleexWorld,
  customerId: number | undefined,
  type: 'DAMAGED' | 'SHORTAGE',
  qty: number,
): Promise<number> {
  const locationId = await world.client.seedWarehouseLocationId();
  const res = await world.client.registerExceptionParcel({
    warehouseId: WH,
    type,
    trackingNo: `${world.r37ExcPrefix}-${world.r37ExcIds.length + 1}`,
    ...(customerId !== undefined ? { customerId } : {}),
    // 深挖四十六轮产品归属校验后：种子产品属客户一，客户二件不得挂他客户
    // 产品（会被明示拒绝），改不挂产品造景；本卷断言不依赖产品字段。
    ...(customerId === CID2 ? {} : { productId: SKU_ID }),
    qty,
    locationId,
    remark: '第 37 轮转化造景',
  });
  assert.equal(res.status, 200, `登记异常件 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  const id = res.body.data.id as number;
  world.r37ExcIds.push(id);
  return id;
}

// ---------------------------------------------------------- 造景

Given(
  '本场景登记异常件五件（客户一待处理破损、客户一少货移异常区、客户一破损处置关闭、客户二破损、无主破损）',
  { timeout: LONG_MS },
  async function (this: FleexWorld) {
    this.r37WindowFrom = new Date(Date.now()).toISOString();
    this.r37ExcIds = [];
    this.r37ExcPrefix = `R37-EXC-${Date.now()}`;
    await registerOne(this, CID, 'DAMAGED', 2); // a1 待处理破损
    const a2 = await registerOne(this, CID, 'SHORTAGE', 1); // a2 少货 → 移异常区
    const moved = await this.client.moveExceptionParcelToAbnormalZone(a2, '移入异常区');
    assert.equal(moved.status, 200, `移入异常区 HTTP ${moved.status}：${JSON.stringify(moved.body)}`);
    const a3 = await registerOne(this, CID, 'DAMAGED', 1); // a3 破损 → 处置关闭
    const closed = await this.client.confirmExceptionDisposition(a3, {
      dispositionCode: 'EXC_RESTORED',
    });
    assert.equal(closed.status, 200, `确认处置 HTTP ${closed.status}：${JSON.stringify(closed.body)}`);
    assert.equal(closed.body.data.status, 'CLOSED', '处置确认后状态应为 CLOSED');
    await registerOne(this, CID2, 'DAMAGED', 1); // b1 客户二破损
    await registerOne(this, undefined, 'DAMAGED', 1); // 无主破损
    assert.equal(this.r37ExcIds.length, 5);
  },
);

Given(
  '本场景登记异常件一件（演示客户待处理破损）',
  { timeout: LONG_MS },
  async function (this: FleexWorld) {
    this.r37WindowFrom = new Date(Date.now()).toISOString();
    this.r37ExcIds = [];
    this.r37ExcPrefix = `R37-EXC-${Date.now()}`;
    await registerOne(this, CID, 'DAMAGED', 1);
  },
);

// ---------------------------------------------------------- 列表断言（客户定界 / 全形 / 筛选 / 分页）

Then(
  '演示客户 OMS 异常件列表（场景时间窗）总数为 {int} 且 id 降序恰为本场景客户一三件',
  async function (this: FleexWorld, total: number) {
    const data = await listInWindow(this, A);
    assert.equal(data.total, total, `演示客户列表总数实际 ${data.total}（他客户与无主件不得出现）`);
    const items = data.items as any[];
    assert.equal(items.length, total);
    const expected = [this.r37ExcIds[IDX.a3], this.r37ExcIds[IDX.a2], this.r37ExcIds[IDX.a1]];
    assert.deepEqual(
      items.map((i) => i.sourceId),
      expected,
      '列表应恰为客户一三件且 id 降序',
    );
  },
);

Then(
  'OMS 异常件列表逐行落点非空且来源为现场件、责任队列为仓库异常队列',
  async function (this: FleexWorld) {
    const data = await listInWindow(this, A);
    for (const item of data.items as any[]) {
      assert.equal(item.source, 'SITE_PARCEL', '来源应为现场登记件');
      assert.equal(item.queue, 'WMS_EXCEPTION', '责任队列应为仓库异常队列');
      assert.equal(item.customerId, CID);
      assert.ok(item.locationId, `行 ${item.sourceId} 落点 locationId 不得为空`);
      assert.ok(item.locationCode, `行 ${item.sourceId} 落点 locationCode 不得为空`);
      assert.ok(item.docNo, '行应含单号');
      assert.ok(item.registeredAt, '行应含登记时间');
    }
  },
);

Then('移入异常区件在 OMS 列表中的落点为系统虚拟库位', async function (this: FleexWorld) {
  const data = await listInWindow(this, A);
  const a2 = (data.items as any[]).find((i) => i.sourceId === this.r37ExcIds[IDX.a2]);
  assert.ok(a2, '列表应含移异常区件');
  const virtual = await virtualLocation(this);
  assert.equal(a2.locationId, virtual.id, '移异常区后落点应为系统虚拟库位');
  assert.equal(a2.locationCode, virtual.code);
  assert.equal(a2.status, 'PENDING', '移异常区后状态仍为待处理');
});

Then(
  '客户二 OMS 异常件列表（场景时间窗）总数为 {int} 且唯一件为本场景客户二件',
  async function (this: FleexWorld, total: number) {
    const data = await listInWindow(this, A2);
    assert.equal(data.total, total, `客户二列表总数实际 ${data.total}`);
    assert.equal((data.items as any[])[0].sourceId, this.r37ExcIds[IDX.b1]);
    assert.equal((data.items as any[])[0].customerId, CID2);
  },
);

Then(
  'OMS 异常件状态筛选 {string} 总数为 {int}',
  async function (this: FleexWorld, status: string, total: number) {
    const data = await listInWindow(this, A, { status });
    assert.equal(data.total, total, `状态 ${status} 筛选总数实际 ${data.total}`);
    for (const item of data.items as any[]) assert.equal(item.status, status);
  },
);

Then(
  'OMS 异常件状态筛选 {string} 总数为 {int} 且命中处置关闭件、处置代码为 {string}',
  async function (this: FleexWorld, status: string, total: number, code: string) {
    const data = await listInWindow(this, A, { status });
    assert.equal(data.total, total, `状态 ${status} 筛选总数实际 ${data.total}`);
    const item = (data.items as any[])[0];
    assert.equal(item.sourceId, this.r37ExcIds[IDX.a3]);
    assert.equal(item.dispositionCode, code, '已关闭行应回处置代码');
  },
);

Then(
  'OMS 异常件类型筛选 {string} 总数为 {int}',
  async function (this: FleexWorld, type: string, total: number) {
    const data = await listInWindow(this, A, { type });
    assert.equal(data.total, total, `类型 ${type} 筛选总数实际 ${data.total}`);
    for (const item of data.items as any[]) assert.equal(item.type, type);
  },
);

Then(
  'OMS 异常件按种子仓筛选总数为 {int}、按不存在仓库筛选总数为 {int}',
  async function (this: FleexWorld, totalSeed: number, totalNone: number) {
    const inSeed = await listInWindow(this, A, { warehouseId: WH });
    assert.equal(inSeed.total, totalSeed, `种子仓筛选总数实际 ${inSeed.total}`);
    const inNone = await listInWindow(this, A, { warehouseId: WH + 999999 });
    assert.equal(inNone.total, totalNone, `不存在仓库筛选总数实际 ${inNone.total}`);
  },
);

Then(
  'OMS 异常件列表每页 {int} 条分页：两页合集恰为客户一三件且总数恒为 {int}',
  async function (this: FleexWorld, size: number, total: number) {
    const p0 = await listInWindow(this, A, { page: 0, size });
    const p1 = await listInWindow(this, A, { page: 1, size });
    assert.equal(p0.total, total);
    assert.equal(p1.total, total, '两页 total 应恒等（服务端真分页）');
    assert.equal((p0.items as any[]).length, 2, '首页条数');
    assert.equal((p1.items as any[]).length, 1, '次页条数');
    const ids = [...(p0.items as any[]), ...(p1.items as any[])].map((i) => i.sourceId);
    const expected = [this.r37ExcIds[IDX.a3], this.r37ExcIds[IDX.a2], this.r37ExcIds[IDX.a1]];
    assert.deepEqual(ids, expected, '两页合集应恰为客户一三件（id 降序）');
  },
);

Then('OMS 异常件以未来时间窗查询总数为 {int}', async function (this: FleexWorld, total: number) {
  const now = Date.now();
  const data = await listInWindow(this, A, {
    createdFrom: new Date(now + 3600_000).toISOString(),
    createdTo: new Date(now + 7200_000).toISOString(),
  });
  assert.equal(data.total, total, `未来时间窗总数实际 ${data.total}`);
});

// ---------------------------------------------------------- 守卫尝试（倒置窗 / 分页非法）

When('尝试以起止倒置时间窗查询 OMS 异常件列表', async function (this: FleexWorld) {
  const now = Date.now();
  this.r37ExcAttempt = await this.client.omsExceptionParcels(A, {
    createdFrom: new Date(now + 3600_000).toISOString(),
    createdTo: new Date(now - 3600_000).toISOString(),
  });
});

When('尝试以每页 {int} 条查询 OMS 异常件列表', async function (this: FleexWorld, size: number) {
  this.r37ExcAttempt = await this.client.omsExceptionParcels(A, { size });
});

Then(
  'OMS 异常件尝试被以 {int} 与错误码 {string} 拒绝',
  function (this: FleexWorld, status: number, code: string) {
    const r = this.r37ExcAttempt;
    assert.ok(r, '应先有一次 OMS 异常件尝试');
    assert.equal(r.status, status, `HTTP 实际 ${r.status}：${JSON.stringify(r.body)}`);
    assert.equal(r.body.code, code);
  },
);

// ---------------------------------------------------------- 详情断言（留痕 / 落点）

When('回读客户一少货件 OMS 异常件详情', async function (this: FleexWorld) {
  const res = await this.client.omsExceptionParcelDetail(A, this.r37ExcIds[IDX.a2]);
  assert.equal(res.status, 200, `OMS 异常件详情 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.r37ExcDetail = res.body.data;
});

Then(
  'OMS 异常件详情落点为系统虚拟库位且留痕恰 {int} 行（登记、移入异常区）',
  async function (this: FleexWorld, count: number) {
    const d = this.r37ExcDetail;
    assert.ok(d, '应先回读 OMS 异常件详情');
    const virtual = await virtualLocation(this);
    assert.equal(d.parcel.id, this.r37ExcIds[IDX.a2]);
    assert.equal(d.parcel.locationId, virtual.id, '详情落点应为系统虚拟库位');
    assert.equal(d.locationCode, virtual.code, '详情落点编码应直传虚拟库位编码');
    const actions = d.actions as any[];
    assert.equal(actions.length, count, `留痕应恰 ${count} 行，实际 ${actions.length}`);
    assert.equal(actions[0].action, 'REGISTER');
    assert.equal(actions[1].action, 'MOVE_TO_ABNORMAL_ZONE');
  },
);

When('回读客户一处置关闭件 OMS 异常件详情', async function (this: FleexWorld) {
  const res = await this.client.omsExceptionParcelDetail(A, this.r37ExcIds[IDX.a3]);
  assert.equal(res.status, 200, `OMS 异常件详情 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.r37ExcDetail = res.body.data;
});

Then(
  'OMS 异常件详情状态为 {string}、处置代码为 {string} 且含关闭留痕与关闭时间',
  function (this: FleexWorld, status: string, code: string) {
    const d = this.r37ExcDetail;
    assert.ok(d, '应先回读 OMS 异常件详情');
    assert.equal(d.parcel.status, status);
    assert.equal(d.parcel.dispositionCode, code);
    assert.ok(d.parcel.closedAt, '已关闭件应含关闭时间');
    assert.ok(d.locationCode, '详情落点编码不得为空');
    const actions = d.actions as any[];
    assert.ok(actions.length >= 2, '关闭件留痕应含登记与确认处置两行');
    assert.equal(actions[actions.length - 1].action, 'CONFIRM_DISPOSITION');
  },
);

// ---------------------------------------------------------- 越权 404

async function expectDetail404(
  world: FleexWorld,
  account: string,
  id: number,
  status: number,
  code: string,
  fragment?: string,
) {
  const res = await world.client.omsExceptionParcelDetail(account, id);
  assert.equal(res.status, status, `HTTP 实际 ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.code, code);
  if (fragment) {
    assert.ok(
      (res.body.message ?? '').includes(fragment),
      `文案应含「${fragment}」，实际「${res.body.message}」`,
    );
  }
}

Then(
  '客户二查客户一待处理件详情被以 {int} 与错误码 {string} 拒绝且文案含 {string}',
  async function (this: FleexWorld, status: number, code: string, fragment: string) {
    await expectDetail404(this, A2, this.r37ExcIds[IDX.a1], status, code, fragment);
  },
);

Then(
  '演示客户查无主件详情被以 {int} 与错误码 {string} 拒绝且文案含 {string}',
  async function (this: FleexWorld, status: number, code: string, fragment: string) {
    await expectDetail404(this, A, this.r37ExcIds[IDX.ownerless], status, code, fragment);
  },
);

Then(
  '演示客户查客户二件详情被以 {int} 与错误码 {string} 拒绝且文案含 {string}',
  async function (this: FleexWorld, status: number, code: string, fragment: string) {
    await expectDetail404(this, A, this.r37ExcIds[IDX.b1], status, code, fragment);
  },
);

Then(
  '演示客户查不存在异常件详情被以 {int} 与错误码 {string} 拒绝且文案含 {string}',
  async function (this: FleexWorld, status: number, code: string, fragment: string) {
    await expectDetail404(this, A, 999999999, status, code, fragment);
  },
);

// ---------------------------------------------------------- 只读面 405

Then('OMS 异常件列表 POST 被以 {int} 拒绝', async function (this: FleexWorld, status: number) {
  const res = await this.client.omsExceptionParcelWrite(A, 'POST');
  assert.equal(res.status, status, `列表 POST HTTP 实际 ${res.status}：${JSON.stringify(res.body)}`);
});

Then('OMS 异常件详情 POST 被以 {int} 拒绝', async function (this: FleexWorld, status: number) {
  const res = await this.client.omsExceptionParcelWrite(A, 'POST', this.r37ExcIds[0]);
  assert.equal(res.status, status, `详情 POST HTTP 实际 ${res.status}：${JSON.stringify(res.body)}`);
});

Then('OMS 异常件详情 PUT 被以 {int} 拒绝', async function (this: FleexWorld, status: number) {
  const res = await this.client.omsExceptionParcelWrite(A, 'PUT', this.r37ExcIds[0]);
  assert.equal(res.status, status, `详情 PUT HTTP 实际 ${res.status}：${JSON.stringify(res.body)}`);
});

Then('OMS 异常件详情 DELETE 被以 {int} 拒绝', async function (this: FleexWorld, status: number) {
  const res = await this.client.omsExceptionParcelWrite(A, 'DELETE', this.r37ExcIds[0]);
  assert.equal(res.status, status, `详情 DELETE HTTP 实际 ${res.status}：${JSON.stringify(res.body)}`);
});

// ---------------------------------------------------------- 清理钩子（待处理件逐件关闭出清）

After({ tags: '@oms-exception-parcels' }, async function (this: FleexWorld) {
  for (const id of this.r37ExcIds) {
    const res = await this.client.exceptionParcelDetail(id);
    if (res.status !== 200) continue;
    const parcel = (res.body.data as any)?.parcel as any;
    if (parcel?.status === 'PENDING') {
      await this.client.confirmExceptionDisposition(id, { dispositionCode: 'EXC_RESTORED' });
    }
  }
});
