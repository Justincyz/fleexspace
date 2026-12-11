import { When, Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { insertDirectOutboundOrderFixture } from '../../../lib/db';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 44 轮 · OMS 出库多行建单转化 step 定义（自建核验卷，用例库无
 * 专属 TC；依据 = backend/README §69 + frontend/README §50 + 契约
 * OMS v1.0.23）。底本 = 本包后端 8 例 + 真后端抽查 15 项，本文件以
 * 独立复断落地：多行全链（种子仓两产品）/ 重复行拦截 / 行数上限
 * 两腿 / 截断聚合两腿（隔离仓 + DbTool 直造同品两行，夹具登记见
 * feature 文件头）。调用一律走 lib/api-client.ts 共享层；库存断言
 * 一律相对场景基线（种子仓）或隔离仓绝对量（场景自有产品、空集
 * 起步）。提交结果复用 world.submitResult / attemptResult 字段，以
 * 复用 d0007 / wp05 的既有断言 step（提交成功、通用尝试拦截）。
 */
const seed = loadSeedEnv();
const A = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;
const RUN = Date.now().toString(36).toUpperCase();

const SEED_PRODUCTS: Record<string, number> = {
  'DEV-SKU-001': seed.PRODUCT_ID_SKU,
  'DEV-SKU-HEAVY': seed.PRODUCT_ID_HEAVY,
};

function seedProductId(sku: string): number {
  const id = SEED_PRODUCTS[sku];
  assert.ok(id, `种子产品坐标缺失：${sku}`);
  return id;
}

async function stockOfSeed(world: FleexWorld, productId: number) {
  const res = await world.client.stockSummary(CID, productId);
  assert.equal(res.status, 200, `种子仓库存查询 HTTP ${res.status}`);
  return res.body.data as { total: number; available: number; locked: number };
}

async function stockOfIn(world: FleexWorld, warehouseId: number, productId: number) {
  const res = await world.client.stockSummaryIn(CID, warehouseId, productId);
  assert.equal(res.status, 200, `隔离仓库存查询 HTTP ${res.status}`);
  return res.body.data as { total: number; available: number; locked: number };
}

async function feeCount(world: FleexWorld): Promise<number> {
  const res = await world.client.feeDocuments(CID);
  assert.equal(res.status, 200, `费用单查询 HTTP ${res.status}`);
  return (res.body.data as unknown[]).length;
}

async function omsView(world: FleexWorld, orderId: number) {
  const res = await world.client.omsOrderView(A, orderId);
  assert.equal(res.status, 200, `OMS 视图 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  return res.body.data as any;
}

// 建单请求体以 api-client 既有 outboundOrderBody 为基（同口径收件人/
// 渠道/种子仓），仅替换 lines 为多行数组。
function multiLineBody(world: FleexWorld, lines: { productId: number; qty: number }[]) {
  return { ...world.client.outboundOrderBody(CID, seed.PRODUCT_ID_SKU, 1), lines };
}

// ------------------------------------------------------------ 多行全链

When(
  '记录多行基线：产品 {string} 与产品 {string} 的库存与费用单数量',
  async function (this: FleexWorld, skuA: string, skuB: string) {
    this.r44StockBase = {};
    for (const sku of [skuA, skuB]) {
      const pid = seedProductId(sku);
      const s = await stockOfSeed(this, pid);
      this.r44StockBase[pid] = { total: s.total, available: s.available, locked: s.locked };
    }
    this.feeCountBase = await feeCount(this);
  },
);

When(
  '演示客户建多行出库单：产品 {string} 数量 {int} 与产品 {string} 数量 {int}',
  async function (this: FleexWorld, skuA: string, qtyA: number, skuB: string, qtyB: number) {
    const created = await this.client.createOutboundOrderBody(
      A,
      multiLineBody(this, [
        { productId: seedProductId(skuA), qty: qtyA },
        { productId: seedProductId(skuB), qty: qtyB },
      ]),
    );
    assert.equal(created.status, 200, `多行建单 HTTP ${created.status}：${JSON.stringify(created.body)}`);
    assert.equal(created.body.code, '0');
    this.r44OrderId = created.body.data.id;
  },
);

Then(
  'OMS 详情中该多行单恰两行且两行 SKU 与申请量依次为 {string} {int} 与 {string} {int}',
  async function (this: FleexWorld, skuA: string, qtyA: number, skuB: string, qtyB: number) {
    const view = await omsView(this, this.r44OrderId!);
    const lines = view.lines as any[];
    assert.equal(lines.length, 2, `详情应恰两行，实际 ${lines.length}`);
    assert.equal(lines[0].sku, skuA, `行一 SKU 实际 ${lines[0].sku}`);
    assert.equal(lines[0].requestedQty, qtyA, `行一申请量实际 ${lines[0].requestedQty}`);
    assert.equal(lines[1].sku, skuB, `行二 SKU 实际 ${lines[1].sku}`);
    assert.equal(lines[1].requestedQty, qtyB, `行二申请量实际 ${lines[1].requestedQty}`);
  },
);

When('提交该多行单', async function (this: FleexWorld) {
  this.submitResult = await this.client.submitOutboundOrder(A, this.r44OrderId!);
});

Then(
  '两产品锁定按行勾稽：产品 {string} 可用减 {int} 锁定增 {int}，产品 {string} 可用减 {int} 锁定增 {int}',
  async function (
    this: FleexWorld,
    skuA: string,
    decA: number,
    incA: number,
    skuB: string,
    decB: number,
    incB: number,
  ) {
    for (const [sku, dec, inc] of [
      [skuA, decA, incA],
      [skuB, decB, incB],
    ] as [string, number, number][]) {
      const pid = seedProductId(sku);
      const base = this.r44StockBase[pid];
      assert.ok(base, `应先记录 ${sku} 基线`);
      const now = await stockOfSeed(this, pid);
      assert.equal(now.available, base.available - dec, `${sku} 可用实际 ${now.available}（基线 ${base.available}）`);
      assert.equal(now.locked, base.locked + inc, `${sku} 锁定实际 ${now.locked}（基线 ${base.locked}）`);
      assert.equal(now.total, base.total, `${sku} 总量实际 ${now.total}（提交只锁定不扣减）`);
    }
  },
);

When('将该多行单手工建波次并完成拣货', async function (this: FleexWorld) {
  const wave = await this.client.manualWave([this.r44OrderId!]);
  assert.equal(wave.status, 200, `手工建波次 HTTP ${wave.status}：${JSON.stringify(wave.body)}`);
  const picked = await this.client.completePicking(wave.body.data.id);
  assert.equal(picked.status, 200, `完成拣货 HTTP ${picked.status}：${JSON.stringify(picked.body)}`);
});

Then('该多行单 WMS 状态为 {string}', async function (this: FleexWorld, status: string) {
  const res = await this.client.wmsOrderView(this.r44OrderId!);
  assert.equal(res.status, 200, `WMS 视图 HTTP ${res.status}`);
  assert.equal((res.body.data as any).order.wmsStatus, status, `WMS 状态实际 ${(res.body.data as any).order.wmsStatus}`);
});

When(
  '逐行复核扫码：产品 {string} 扫 {int} 件、产品 {string} 扫 {int} 件',
  async function (this: FleexWorld, skuA: string, nA: number, skuB: string, nB: number) {
    for (const [sku, n] of [
      [skuA, nA],
      [skuB, nB],
    ] as [string, number][]) {
      for (let i = 0; i < n; i++) {
        const scan = await this.client.reviewScan(this.r44OrderId!, sku);
        assert.equal(scan.status, 200, `复核扫码 ${sku} 第 ${i + 1} 件 HTTP ${scan.status}：${JSON.stringify(scan.body)}`);
      }
    }
  },
);

When('对该多行单打包一箱并完成出库', async function (this: FleexWorld) {
  const packed = await this.client.packOrder(this.r44OrderId!, [
    { weightKg: 2.5, lengthCm: 10, widthCm: 8, heightCm: 5 },
  ]);
  assert.equal(packed.status, 200, `打包 HTTP ${packed.status}：${JSON.stringify(packed.body)}`);
  const done = await this.client.completeOutbound(this.r44OrderId!);
  assert.equal(done.status, 200, `完成出库 HTTP ${done.status}：${JSON.stringify(done.body)}`);
});

Then('OMS 视图中该多行单状态为 {string}', async function (this: FleexWorld, status: string) {
  const view = await omsView(this, this.r44OrderId!);
  assert.equal(view.order.omsStatus, status, `OMS 状态实际 ${view.order.omsStatus}`);
});

Then(
  '两产品按行扣减勾稽：产品 {string} 总量减 {int} 且锁定回基线，产品 {string} 总量减 {int} 且锁定回基线',
  async function (this: FleexWorld, skuA: string, decA: number, skuB: string, decB: number) {
    for (const [sku, dec] of [
      [skuA, decA],
      [skuB, decB],
    ] as [string, number][]) {
      const pid = seedProductId(sku);
      const base = this.r44StockBase[pid];
      assert.ok(base, `应先记录 ${sku} 基线`);
      const now = await stockOfSeed(this, pid);
      assert.equal(now.total, base.total - dec, `${sku} 总量实际 ${now.total}（基线 ${base.total}）`);
      assert.equal(now.available, base.available - dec, `${sku} 可用实际 ${now.available}`);
      assert.equal(now.locked, base.locked, `${sku} 锁定实际 ${now.locked}（扣减后应回基线）`);
    }
  },
);

Then(
  '该多行单费用单恰 1 张，操作费行量 {int} 金额 {string}，且总额等于各行金额之和',
  async function (this: FleexWorld, opQty: number, opAmount: string) {
    const list = await this.client.feeDocuments(CID);
    assert.equal(list.status, 200, `费用单列表 HTTP ${list.status}`);
    const mine = (list.body.data as any[]).filter(
      (d) => d.sourceType === 'OUTBOUND' && d.sourceId === this.r44OrderId,
    );
    assert.equal(mine.length, 1, `本单出库费用单应恰 1 张，实际 ${mine.length}`);
    const detail = await this.client.feeDocumentDetail(mine[0].id);
    assert.equal(detail.status, 200, `费用单详情 HTTP ${detail.status}`);
    const doc = detail.body.data as any;
    const opLine = (doc.lines as any[]).find((l) => l.feeItemName === '出库操作费');
    assert.ok(opLine, `费用单应含出库操作费行，实际行：${JSON.stringify(doc.lines)}`);
    assert.equal(Number(opLine.qty), opQty, `操作费计费量实际 ${opLine.qty}（应为全行件数合计）`);
    assert.equal(Number(opLine.amount).toFixed(4), opAmount, `操作费金额实际 ${opLine.amount}`);
    // 总额勾稽（D0008）：总额 = 各行金额之和，按 4 位小数定点求和避免浮点漂移
    const sum4 = (doc.lines as any[]).reduce((acc, l) => acc + Math.round(Number(l.amount) * 10000), 0);
    assert.equal(
      Math.round(Number(doc.totalAmount) * 10000),
      sum4,
      `费用单总额 ${doc.totalAmount} 应等于各行金额之和 ${sum4 / 10000}`,
    );
  },
);

// ------------------------------------------------------------ 重复行拦截

When('记录演示客户出库单数量基线', async function (this: FleexWorld) {
  const res = await this.client.omsOutboundList(A);
  assert.equal(res.status, 200, `出库单列表 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.r44OrderCountBase = (res.body.data as unknown[]).length;
});

When(
  '尝试以重复行建多行单：产品 {string} 数量 {int}、产品 {string} 数量 {int}、产品 {string} 数量 {int}',
  async function (this: FleexWorld, skuA: string, qtyA: number, skuB: string, qtyB: number, skuC: string, qtyC: number) {
    this.attemptResult = await this.client.createOutboundOrderBody(
      A,
      multiLineBody(this, [
        { productId: seedProductId(skuA), qty: qtyA },
        { productId: seedProductId(skuB), qty: qtyB },
        { productId: seedProductId(skuC), qty: qtyC },
      ]),
    );
  },
);

Then('演示客户出库单数量与基线一致', async function (this: FleexWorld) {
  const res = await this.client.omsOutboundList(A);
  assert.equal(res.status, 200, `出库单列表 HTTP ${res.status}`);
  assert.equal(
    (res.body.data as unknown[]).length,
    this.r44OrderCountBase,
    '重复行拦截后客户名下出库单数量不得增加（整单不落）',
  );
});

Then('两产品库存与多行基线一致', async function (this: FleexWorld) {
  for (const [pidStr, base] of Object.entries(this.r44StockBase)) {
    const now = await stockOfSeed(this, Number(pidStr));
    assert.deepEqual(
      { total: now.total, available: now.available, locked: now.locked },
      base,
      `产品 ${pidStr} 库存应与基线一致（拦截后零变动）`,
    );
  }
});

// ------------------------------------------------------------ 行数上限

When(
  '尝试以同一产品 {string} 共 {int} 行建多行单',
  async function (this: FleexWorld, sku: string, rows: number) {
    const pid = seedProductId(sku);
    const lines = Array.from({ length: rows }, () => ({ productId: pid, qty: 1 }));
    this.attemptResult = await this.client.createOutboundOrderBody(A, multiLineBody(this, lines));
  },
);

When('演示客户新建 {int} 个多行场景产品', { timeout: 180_000 }, async function (this: FleexWorld, n: number) {
  this.r44BulkProductIds = [];
  for (let i = 1; i <= n; i++) {
    const sku = `R44-ML-${RUN}-${i}`;
    const res = await this.client.createOmsProduct(A, CID, {
      sku,
      name: `第44轮多行产品 ${sku}`,
      lengthCm: 10,
      widthCm: 8,
      heightCm: 5,
      weightKg: 0.5,
    });
    assert.equal(res.status, 200, `建产品 ${sku} HTTP ${res.status}：${JSON.stringify(res.body)}`);
    this.r44BulkProductIds.push(res.body.data.id);
  }
});

When('以这 {int} 个产品各 1 件建多行单', async function (this: FleexWorld, n: number) {
  assert.equal(this.r44BulkProductIds.length, n, '应先批量新建场景产品');
  const lines = this.r44BulkProductIds.map((productId) => ({ productId, qty: 1 }));
  const created = await this.client.createOutboundOrderBody(A, multiLineBody(this, lines));
  assert.equal(created.status, 200, `100 行建单 HTTP ${created.status}：${JSON.stringify(created.body)}`);
  this.r44OrderId = created.body.data.id;
});

Then('OMS 详情中该多行单恰 {int} 行', async function (this: FleexWorld, n: number) {
  const view = await omsView(this, this.r44OrderId!);
  assert.equal((view.lines as unknown[]).length, n, `详情行数实际 ${(view.lines as unknown[]).length}`);
});

When('取消该多行草稿单', async function (this: FleexWorld) {
  const res = await this.client.cancelOutboundOrder(A, this.r44OrderId!);
  assert.equal(res.status, 200, `取消草稿 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

// ------------------------------------------------------------ 截断聚合（隔离仓 + 直造夹具）

let whSeq = 0;

When('本场景自建多行隔离仓', async function (this: FleexWorld) {
  whSeq += 1;
  const code = `R44WH${RUN}${whSeq}`;
  const w = await this.client.createWarehouse({
    code,
    name: `第44轮多行隔离仓 ${code}`,
    currency: 'USD',
    timezone: 'America/Los_Angeles',
    address: '1 Auto Way',
  });
  mustOk(w, '建多行隔离仓');
  this.r44WhId = (w.body.data as any).id as number;
  const z = await this.client.createZone(this.r44WhId, `${code}-ZP`, 'POSITIVE');
  mustOk(z, '建隔离仓正品库区');
  const loc = await this.client.createLocation((z.body.data as any).id, `${code}-KW01`);
  mustOk(loc, '建隔离仓库位');
  this.r44WhLocationId = (loc.body.data as any).id as number;
});

/** 隔离仓入库上架全程（预报 → 提交 → 审核 → 收货 → 结束收货 → 上架本仓库位）。 */
async function putawayInIsolated(world: FleexWorld, qty: number, tracking: string) {
  const productId = world.wp03ProductId;
  assert.ok(productId, '应先经 wp03 step 新建场景产品');
  assert.ok(world.r44WhId && world.r44WhLocationId, '应先自建多行隔离仓');
  const created = await world.client.createInboundOrder(A, {
    customerId: CID,
    warehouseId: world.r44WhId,
    arrivalType: 'CARTON',
    trackingNo: tracking,
    lines: [{ productId, forecastQty: qty }],
  });
  mustOk(created, '建入库单（隔离仓上架造景）');
  const inboundId = (created.body.data as any).id as number;
  mustOk(await world.client.submitInboundOrder(A, inboundId), '提交入库单');
  mustOk(await world.client.approveInbound(inboundId), '审核入库单');
  const detail = await world.client.wmsInboundDetailIn(inboundId, world.r44WhId);
  mustOk(detail, '入库详情');
  const lineId = (detail.body.data as any).lines[0].id as number;
  mustOk(await world.client.receiveInbound(inboundId, [{ lineId, qty }]), '收货');
  mustOk(await world.client.finishReceiving(inboundId), '结束收货');
  const pos = await world.client.putawayOrders(inboundId);
  mustOk(pos, '上架单列表');
  for (const po of pos.body.data as any[]) {
    const lines = await world.client.putawayLines(po.id);
    mustOk(lines, '上架行');
    for (const line of lines.body.data as any[]) {
      const rest = line.plannedQty - line.doneQty;
      if (rest > 0) {
        mustOk(await world.client.completePutawayLine(po.id, line.id, world.r44WhLocationId, rest), '完成上架');
      }
    }
  }
}

When(
  '在多行隔离仓为聚合场景产品入库上架 {int} 件',
  { timeout: 60_000 },
  async function (this: FleexWorld, qty: number) {
    this.r44AggProductId = this.wp03ProductId;
    // SKU 字面与 feature 中 wp03 建品 step 入参一致（夹具行 sku 列原文）
    this.r44DirectSku = 'R44-ML-AGG';
    await putawayInIsolated(this, qty, `R44-IN-AGG-${RUN}`);
  },
);

When(
  '在多行隔离仓为零分配场景产品入库上架 {int} 件',
  { timeout: 60_000 },
  async function (this: FleexWorld, qty: number) {
    this.r44ZeroProductId = this.wp03ProductId;
    this.r44DirectSku = 'R44-ML-ZERO';
    await putawayInIsolated(this, qty, `R44-IN-ZERO-${RUN}`);
  },
);

let directSeq = 0;

When(
  '经 DbTool 直造同品两行出库单：两行申请量 {int} 与 {int}',
  { timeout: 60_000 },
  async function (this: FleexWorld, qtyA: number, qtyB: number) {
    const productId = this.r44AggProductId ?? this.r44ZeroProductId;
    assert.ok(productId, '应先完成隔离仓上架造景');
    assert.ok(this.r44WhId, '应先自建多行隔离仓');
    assert.ok(this.r44DirectSku, '应先经上架造景步登记场景产品 SKU');
    directSeq += 1;
    this.r44DirectOrderId = await insertDirectOutboundOrderFixture({
      tenantId: seed.TENANT_ID,
      customerId: CID,
      warehouseId: this.r44WhId!,
      productId: productId!,
      sku: this.r44DirectSku!,
      docNo: `R44ML-${RUN}-${directSeq}`,
      lineQtys: [qtyA, qtyB],
    });
    this.r44DirectProductId = productId;
  },
);

When('提交该直造出库单', async function (this: FleexWorld) {
  this.submitResult = await this.client.submitOutboundOrder(A, this.r44DirectOrderId!);
});

Then(
  '提交结果为截断确认要求，截断明细恰一笔：申请 {int}、可用 {int}',
  function (this: FleexWorld, requested: number, available: number) {
    assert.equal(this.submitResult?.status, 200, `提交 HTTP ${this.submitResult?.status}：${JSON.stringify(this.submitResult?.body)}`);
    const data = this.submitResult?.body.data as any;
    assert.equal(data?.outcome, 'TRUNCATION_CONFIRMATION_REQUIRED', JSON.stringify(data));
    assert.equal((data?.truncations as unknown[]).length, 1, '截断明细应按产品聚合为恰一笔（非逐行两笔）');
    const t = data.truncations[0];
    assert.equal(t.productId, this.r44DirectProductId, '截断明细应指向直造产品');
    assert.equal(t.requestedQty, requested, `截断明细申请量应为两行合计 ${requested}，实际 ${t.requestedQty}`);
    assert.equal(t.availableQty, available, `截断明细可用量实际 ${t.availableQty}`);
  },
);

Then(
  '隔离仓聚合场景产品库存总量 {int}、可用 {int}、锁定 {int}',
  async function (this: FleexWorld, total: number, available: number, locked: number) {
    const now = await stockOfIn(this, this.r44WhId!, this.r44AggProductId!);
    assert.equal(now.total, total, `总量实际 ${now.total}`);
    assert.equal(now.available, available, `可用实际 ${now.available}`);
    assert.equal(now.locked, locked, `锁定实际 ${now.locked}`);
  },
);

Then(
  '隔离仓零分配场景产品库存总量 {int}、可用 {int}、锁定 {int}',
  async function (this: FleexWorld, total: number, available: number, locked: number) {
    const now = await stockOfIn(this, this.r44WhId!, this.r44ZeroProductId!);
    assert.equal(now.total, total, `总量实际 ${now.total}`);
    assert.equal(now.available, available, `可用实际 ${now.available}`);
    assert.equal(now.locked, locked, `锁定实际 ${now.locked}`);
  },
);

When('确认该直造单截断并重新提交', async function (this: FleexWorld) {
  const confirmed = await this.client.confirmTruncation(A, this.r44DirectOrderId!);
  assert.equal(confirmed.status, 200, `确认截断 HTTP ${confirmed.status}：${JSON.stringify(confirmed.body)}`);
  this.submitResult = await this.client.submitOutboundOrder(A, this.r44DirectOrderId!);
});

Then(
  'OMS 详情中该直造单两行成单量依次为 {int} 与 {int}',
  async function (this: FleexWorld, qtyA: number, qtyB: number) {
    const view = await omsView(this, this.r44DirectOrderId!);
    const lines = view.lines as any[];
    assert.equal(lines.length, 2, `详情应恰两行，实际 ${lines.length}`);
    assert.equal(lines[0].confirmedQty, qtyA, `行一成单量实际 ${lines[0].confirmedQty}（按行序先分配）`);
    assert.equal(lines[1].confirmedQty, qtyB, `行二成单量实际 ${lines[1].confirmedQty}（余量分配）`);
  },
);

Then(
  '重提被 {string} 明示拦截，文案含 {string}',
  function (this: FleexWorld, code: string, fragment: string) {
    assert.equal(
      this.submitResult?.status,
      400,
      `重提 HTTP 应为 400，实际 ${this.submitResult?.status}：${JSON.stringify(this.submitResult?.body)}`,
    );
    assert.equal(this.submitResult?.body.code, code, `重提错误码实际 ${this.submitResult?.body.code}`);
    const message = this.submitResult?.body.message ?? '';
    assert.ok(message.includes(fragment), `重提文案应含「${fragment}」，实际：${message}`);
  },
);

Then('OMS 详情中该直造单状态为 {string}', async function (this: FleexWorld, status: string) {
  const view = await omsView(this, this.r44DirectOrderId!);
  assert.equal(view.order.omsStatus, status, `直造单 OMS 状态实际 ${view.order.omsStatus}（整单未成单）`);
});
