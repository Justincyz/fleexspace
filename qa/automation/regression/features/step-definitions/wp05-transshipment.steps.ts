import { When, Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import type { FleexWorld } from '../support/world';

/**
 * WP-05 转运全链 step 定义（第 22 轮收官补转，TC-WP05-012/013/014）。
 * 端点接法见 backend/README §30.2（契约 OMS v1.0.8 / WMS v1.0.9）：
 * OMS 建单（账号定归属）/ OMS·WMS 详情 TransshipmentView / WMS 逐箱
 * 收货 / WMS 按行出库。转运不占出库库存账（预报箱直收直转），库存
 * 断言不涉及；费用断言走「全程零费用单」相对基线口径（转运服务层
 * 红线：不生成费用单，计费只经详情 feeTraceNote 留痕）。
 * TC-WP05-012 的费用金额构成受机制版黄金数据集批准门约束（AGENTS.md
 * §7.3）：本文件只断可达性、留痕存在与基数（逐箱重量/散箱箱数/实际
 * 换标件数），不断任何金额。
 */
const seed = loadSeedEnv();

const PRODUCTS: Record<string, number> = {
  'DEV-SKU-001': seed.PRODUCT_ID_SKU,
  'DEV-SKU-HEAVY': seed.PRODUCT_ID_HEAVY,
};

function productIdOf(sku: string): number {
  const id = PRODUCTS[sku];
  assert.ok(id, `未知产品 ${sku}（仅种子演示产品可建转运单）`);
  return id;
}

async function wmsTransView(world: FleexWorld) {
  const res = await world.client.wmsTransshipmentView(world.transOrderId!);
  assert.equal(res.status, 200, `WMS 转运详情 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  return res.body.data as any;
}

async function omsTransView(world: FleexWorld) {
  const res = await world.client.omsTransshipmentView(seed.OMS_ACCOUNT, world.transOrderId!);
  assert.equal(res.status, 200, `OMS 转运详情 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  return res.body.data as any;
}

/** 建单后回读 WMS 详情，把行 id 按视图行序落 world.transLineIds。 */
async function captureLineIds(world: FleexWorld) {
  const view = await wmsTransView(world);
  world.transLineIds = (view.lines as any[]).map((l) => l.line.id as number);
  assert.ok(world.transLineIds.length > 0, '转运单应至少一行');
  return view;
}

// ---------------------------------------------------------- 建单

When(
  '演示客户建转运单：一行产品 {string} 两箱箱重 {float} 与 {float}',
  async function (this: FleexWorld, sku: string, w1: number, w2: number) {
    const created = await this.client.createTransshipmentOrder(seed.OMS_ACCOUNT, {
      customerId: seed.CUSTOMER_ID,
      warehouseId: seed.WAREHOUSE_ID,
      destinationType: 'OTHER',
      attachmentCount: 0,
      lines: [{ productId: productIdOf(sku), boxWeightsKg: [w1, w2] }],
    });
    assert.equal(created.status, 200, `建转运单 HTTP ${created.status}：${JSON.stringify(created.body)}`);
    assert.equal(created.body.code, '0');
    this.transOrderId = created.body.data.id;
    await captureLineIds(this);
  },
);

When(
  '演示客户建转运单：两行产品 {string} 与 {string} 各一箱',
  async function (this: FleexWorld, skuA: string, skuB: string) {
    const created = await this.client.createTransshipmentOrder(seed.OMS_ACCOUNT, {
      customerId: seed.CUSTOMER_ID,
      warehouseId: seed.WAREHOUSE_ID,
      destinationType: 'OTHER',
      attachmentCount: 0,
      lines: [
        { productId: productIdOf(skuA), boxWeightsKg: [2] },
        { productId: productIdOf(skuB), boxWeightsKg: [3] },
      ],
    });
    assert.equal(created.status, 200, `建转运单 HTTP ${created.status}：${JSON.stringify(created.body)}`);
    assert.equal(created.body.code, '0');
    this.transOrderId = created.body.data.id;
    await captureLineIds(this);
  },
);

// ---------------------------------------------------------- 状态/行断言

Then('转运单状态为 {string}', async function (this: FleexWorld, status: string) {
  const view = await wmsTransView(this);
  assert.equal(view.order.status, status, `转运单状态实际 ${view.order.status}`);
});

Then(
  '转运单状态为 {string} 且该行箱数为 {int} 已收 {int}',
  async function (this: FleexWorld, status: string, boxCount: number, received: number) {
    const view = await wmsTransView(this);
    assert.equal(view.order.status, status, `转运单状态实际 ${view.order.status}`);
    assert.equal((view.lines as unknown[]).length, 1, '应恰一行');
    assert.equal(view.lines[0].line.boxCount, boxCount, '行箱数');
    assert.equal(view.lines[0].line.receivedBoxCount, received, '行已收箱数');
    assert.equal((view.lines[0].boxes as unknown[]).length, boxCount, '逐箱明细数应等于箱数');
  },
);

Then(
  '转运单状态为 {string} 且该行已收 {int} 箱',
  async function (this: FleexWorld, status: string, received: number) {
    const view = await wmsTransView(this);
    assert.equal(view.order.status, status, `转运单状态实际 ${view.order.status}`);
    assert.equal(view.lines[0].line.receivedBoxCount, received, '行已收箱数');
  },
);

Then(
  '转运单状态为 {string} 且共 {int} 行',
  async function (this: FleexWorld, status: string, lineCount: number) {
    const view = await wmsTransView(this);
    assert.equal(view.order.status, status, `转运单状态实际 ${view.order.status}`);
    assert.equal((view.lines as unknown[]).length, lineCount, '转运单行数');
  },
);

Then('第 {int} 行状态为 {string}', async function (this: FleexWorld, idx: number, status: string) {
  const view = await wmsTransView(this);
  const line = (view.lines as any[])[idx - 1];
  assert.ok(line, `应存在第 ${idx} 行`);
  assert.equal(line.line.status, status, `第 ${idx} 行状态实际 ${line.line.status}`);
});

Then(
  '转运单状态为 {string} 且留痕含 {string}',
  async function (this: FleexWorld, status: string, action: string) {
    const view = await wmsTransView(this);
    assert.equal(view.order.status, status, `转运单状态实际 ${view.order.status}`);
    const actions = (view.traces as any[]).map((t) => t.action);
    assert.ok(
      actions.includes(action),
      `留痕应含 ${action}（拦截须独立事务落痕、不随回滚消失），实际 ${JSON.stringify(actions)}`,
    );
  },
);

Then('转运单留痕含 {string}', async function (this: FleexWorld, action: string) {
  const view = await wmsTransView(this);
  const actions = (view.traces as any[]).map((t) => t.action);
  assert.ok(actions.includes(action), `留痕应含 ${action}，实际 ${JSON.stringify(actions)}`);
});

// ---------------------------------------------------------- 收货 / 出库

When('仓库对该行收货 {int} 箱', async function (this: FleexWorld, boxCount: number) {
  const res = await this.client.receiveTransshipmentBoxes(
    this.transOrderId!,
    this.transLineIds[0],
    boxCount,
  );
  assert.equal(res.status, 200, `逐箱收货 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

When('仓库对该行补收 {int} 箱', async function (this: FleexWorld, boxCount: number) {
  const res = await this.client.receiveTransshipmentBoxes(
    this.transOrderId!,
    this.transLineIds[0],
    boxCount,
  );
  assert.equal(res.status, 200, `补收 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

When('仓库对两行各收货 {int} 箱', async function (this: FleexWorld, boxCount: number) {
  assert.equal(this.transLineIds.length, 2, '本 step 仅用于两行转运单');
  for (const lineId of this.transLineIds) {
    const res = await this.client.receiveTransshipmentBoxes(this.transOrderId!, lineId, boxCount);
    assert.equal(res.status, 200, `逐箱收货 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  }
});

When('尝试对该行出库', async function (this: FleexWorld) {
  this.attemptResult = await this.client.shipTransshipmentLine(
    this.transOrderId!,
    this.transLineIds[0],
    0,
  );
});

When('对该行出库，换标件数 {int}', async function (this: FleexWorld, relabelQty: number) {
  const res = await this.client.shipTransshipmentLine(
    this.transOrderId!,
    this.transLineIds[0],
    relabelQty,
  );
  assert.equal(res.status, 200, `按行出库 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

When(
  '对第 {int} 行出库，换标件数 {int}',
  async function (this: FleexWorld, idx: number, relabelQty: number) {
    const res = await this.client.shipTransshipmentLine(
      this.transOrderId!,
      this.transLineIds[idx - 1],
      relabelQty,
    );
    assert.equal(res.status, 200, `按行出库 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  },
);

// ---------------------------------------------------------- TC-WP05-012 计费留痕（只断结构与基数）

Then(
  'OMS 详情中该行计费留痕含箱重基数与实际换标件数 {int}',
  async function (this: FleexWorld, relabelQty: number) {
    const view = await omsTransView(this);
    assert.equal((view.lines as unknown[]).length, 1, '应恰一行');
    const line = view.lines[0].line;
    assert.equal(line.status, 'SHIPPED', `行状态实际 ${line.status}`);
    assert.equal(line.relabelQty, relabelQty, '行实际换标件数应落库');
    const note = line.feeTraceNote as string;
    assert.ok(note, '出库后行 feeTraceNote 不得为空（计费留痕须经详情下发）');
    // 基数逐项：逐箱重量（建单箱重 1.814 / 27.216）+ 散箱箱数 + 实际换标件数。
    // 金额构成不在此断言——受机制版黄金数据集批准门（AGENTS.md §7.3）。
    assert.ok(note.includes('1.814'), `留痕应含箱重基数 1.814，实际：${note}`);
    assert.ok(note.includes('27.216'), `留痕应含箱重基数 27.216，实际：${note}`);
    assert.ok(note.includes('散箱出库=2箱'), `留痕应含散箱箱数基数，实际：${note}`);
    assert.ok(
      note.includes(`实际换标件数=${relabelQty}`),
      `留痕应含实际换标件数基数，实际：${note}`,
    );
  },
);
