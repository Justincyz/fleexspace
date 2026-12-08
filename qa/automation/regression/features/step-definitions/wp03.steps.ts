import { When, Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import {
  insertInventoryFixtureRow,
  deleteInventoryFixtureRow,
} from '../../../lib/db';
import type { FleexWorld } from '../support/world';

/**
 * WP-03 库存内核 step 定义（B4 批次落地 TC-WP03-001~012；第 25 轮补转
 * 008 并把全部回读切换 REST）。
 * 调用与回读全走 lib/api-client.ts 共享层：账本行 = 库位库存列表
 * （GET /api/wms/inventory/location-stock）、流水 = 库存流水列表
 * （GET /api/wms/inventory/transactions）、盘点行 = 盘点单详情
 * （GET /api/wms/inventory/stocktakes/{id}）——B4 时期的 DbTool 只读
 * 代偿已随目录/查询端点补齐（backend/README §35/§36）全部退役。
 * 唯一保留的 DbTool 用途是 008 的守卫夹具（零量幽灵行 / 他租户行，
 * REST 不可造景；登记见 lib/db.ts 与 feature 头部）。
 * 造数：每场景 OMS 新建 + WMS 维护一个专用产品，经入库链上架入账，
 * 与种子产品和其他卷隔离；断言相对场景基线或场景内定量。
 * 基线字段（stockBase / feeCountBase / baseProductId / baseCustomerId）
 * 与 wp06 同口径落位，复用其「该产品库存与基线一致」「客户费用单数量
 * 与基线一致」「该产品锁定库存较基线增加」等 Then，不另写一套。
 */
const seed = loadSeedEnv();
const A = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;
const WH = seed.WAREHOUSE_ID;
const TENANT = seed.TENANT_ID;

/**
 * 步超时放宽：流水/行列表回读要翻页聚合、DbTool 夹具步要冷启 JVM
 * 进程，负载高时单次可超 Cucumber 默认 5s（第 24 轮同款环境现象）——
 * 凡聚合回读与夹具类 step 一律放宽到 90s，断言口径不变。
 */
const DB_TIMEOUT_MS = 90_000;

const SEED_PRODUCTS: Record<string, number> = {
  'DEV-SKU-001': seed.PRODUCT_ID_SKU,
  'DEV-SKU-HEAVY': seed.PRODUCT_ID_HEAVY,
  'DEV-SKU-DEFECT': seed.PRODUCT_ID_DEFECT!,
};

/** 账本行（由库位库存列表的 Inventory 实体映射，字段口径与原 DbTool 行一致）。 */
interface InvRow {
  id: number;
  locationId: number;
  batchNo: string;
  quality: string;
  total: number;
  available: number;
  locked: number;
  inTransit: number;
  stocktakeId: number | null;
}

/** 流水行（由库存流水列表的 InventoryTransaction 实体映射）。 */
interface InvTx {
  id: number;
  inventoryId: number;
  type: string;
  deltaTotal: number;
  deltaAvailable: number;
  deltaLocked: number;
  docNo: string | null;
}

async function summary(world: FleexWorld, productId: number) {
  const res = await world.client.stockSummary(CID, productId);
  assert.equal(res.status, 200, `库存汇总 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  return res.body.data as FleexWorld['stockBase'] & object;
}

/** 分页拉全集（列表端点 page 0 起、size 上限 200，id 序由端点保证）。 */
async function pageAll<T>(
  fetchPage: (page: number, size: number) => Promise<{ items: T[]; total: number }>,
): Promise<T[]> {
  const size = 200;
  const out: T[] = [];
  for (let page = 0; ; page++) {
    const { items, total } = await fetchPage(page, size);
    out.push(...items);
    if (out.length >= total || items.length === 0) return out;
  }
}

/** 某客户 × 仓 × 产品的全部账本行（库位库存列表回读，按 id 升序）。 */
async function rowsOf(
  world: FleexWorld,
  productId: number,
  warehouseId: number = WH,
): Promise<InvRow[]> {
  const items = await pageAll<any>(async (page, size) => {
    const res = await world.client.locationStock(warehouseId, {
      customerId: CID,
      productId,
      page,
      size,
    });
    assert.equal(res.status, 200, `库位库存列表 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    return res.body.data as { items: any[]; total: number };
  });
  return items
    .map((r) => ({
      id: r.id,
      locationId: r.locationId,
      batchNo: r.batchNo,
      quality: r.quality,
      total: r.qtyTotal,
      available: r.qtyAvailable,
      locked: r.qtyLocked,
      inTransit: r.qtyInTransit,
      stocktakeId: r.stocktakeId ?? null,
    }))
    .sort((a, b) => a.id - b.id);
}

/** 某客户 × 种子仓 × 产品的全部流水（流水列表回读：按 customerId 过滤、id 升序）。 */
async function txsOf(world: FleexWorld, productId: number): Promise<InvTx[]> {
  const items = await pageAll<any>(async (page, size) => {
    const res = await world.client.inventoryTransactionsList(WH, { productId, page, size });
    assert.equal(res.status, 200, `库存流水列表 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    return res.body.data as { items: any[]; total: number };
  });
  return items
    .filter((t) => t.customerId === CID)
    .map((t) => ({
      id: t.id,
      inventoryId: t.inventoryId,
      type: t.type,
      deltaTotal: t.deltaTotal,
      deltaAvailable: t.deltaAvailable,
      deltaLocked: t.deltaLocked,
      docNo: t.docNo ?? null,
    }))
    .sort((a, b) => a.id - b.id);
}

/** 记录某产品全部流水按类型聚合的基线（笔数 / ΣdeltaTotal / ΣdeltaLocked）。 */
async function recordTxBase(world: FleexWorld, productId: number) {
  const txs = await txsOf(world, productId);
  const base: NonNullable<FleexWorld['txBase']> = {};
  for (const t of txs) {
    const cur = (base[t.type] ??= { count: 0, deltaTotal: 0, deltaLocked: 0 });
    cur.count += 1;
    cur.deltaTotal += t.deltaTotal;
    cur.deltaLocked += t.deltaLocked;
  }
  world.txBase = base;
}

/** 某类型流水相对基线的增量（笔数 / ΣdeltaTotal / ΣdeltaLocked）。 */
async function txDelta(world: FleexWorld, productId: number, type: string) {
  const txs = await txsOf(world, productId);
  const now = { count: 0, deltaTotal: 0, deltaLocked: 0 };
  for (const t of txs.filter((x) => x.type === type)) {
    now.count += 1;
    now.deltaTotal += t.deltaTotal;
    now.deltaLocked += t.deltaLocked;
  }
  const base = world.txBase?.[type] ?? { count: 0, deltaTotal: 0, deltaLocked: 0 };
  return {
    count: now.count - base.count,
    deltaTotal: now.deltaTotal - base.deltaTotal,
    deltaLocked: now.deltaLocked - base.deltaLocked,
    newTxs: txs.filter((x) => x.type === type).slice(base.count),
  };
}

async function feeCount(world: FleexWorld) {
  const res = await world.client.feeDocuments(CID);
  assert.equal(res.status, 200, `费用单列表 HTTP ${res.status}`);
  return (res.body.data as any[]).length;
}

// ---------------------------------------------------------- 造数：专用产品 + 入库上架

When(
  '演示客户新建库存产品 {string} 并完成新品维护',
  async function (this: FleexWorld, sku: string) {
    const res = await this.client.createOmsProduct(A, CID, {
      sku,
      name: `WP-03 自动化产品 ${sku}`,
      lengthCm: 10,
      widthCm: 8,
      heightCm: 5,
      weightKg: 0.5,
    });
    assert.equal(res.status, 200, `建产品 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    this.wp03ProductId = res.body.data.id;
    const m = await this.client.maintainProduct(this.wp03ProductId!, {
      lengthCm: 10,
      widthCm: 8,
      heightCm: 5,
      weightKg: 0.5,
    });
    assert.equal(m.status, 200, `新品维护 HTTP ${m.status}：${JSON.stringify(m.body)}`);
  },
);

/** 入库链全程（预报 → 提交 → 审核 → 收货 → 结束收货 → 上架至指定库位）。 */
async function putawayTo(world: FleexWorld, qty: number, locationId: number, warehouseId: number = WH) {
  const tracking = `WP03-IN-${world.wp03ProductId}-${locationId}-${Date.now()}`;
  const created = await world.client.createInboundOrder(A, {
    customerId: CID,
    warehouseId,
    arrivalType: 'CARTON',
    trackingNo: tracking,
    lines: [{ productId: world.wp03ProductId!, forecastQty: qty }],
  });
  assert.equal(created.status, 200, `建入库单 HTTP ${created.status}：${JSON.stringify(created.body)}`);
  const inboundId = created.body.data.id as number;
  const sub = await world.client.submitInboundOrder(A, inboundId);
  assert.equal(sub.status, 200, `提交入库单 HTTP ${sub.status}`);
  const ap = await world.client.approveInbound(inboundId);
  assert.equal(ap.status, 200, `审核入库单 HTTP ${ap.status}：${JSON.stringify(ap.body)}`);
  const detail = await world.client.wmsInboundDetailIn(inboundId, warehouseId);
  assert.equal(detail.status, 200, `入库详情 HTTP ${detail.status}`);
  const lineId = (detail.body.data as any).lines[0].id as number;
  const recv = await world.client.receiveInbound(inboundId, [{ lineId, qty }]);
  assert.equal(recv.status, 200, `收货 HTTP ${recv.status}：${JSON.stringify(recv.body)}`);
  const fin = await world.client.finishReceiving(inboundId);
  assert.equal(fin.status, 200, `结束收货 HTTP ${fin.status}：${JSON.stringify(fin.body)}`);
  const pos = await world.client.putawayOrders(inboundId);
  assert.equal(pos.status, 200, `上架单列表 HTTP ${pos.status}`);
  for (const po of pos.body.data as any[]) {
    const lines = await world.client.putawayLines(po.id);
    for (const line of lines.body.data as any[]) {
      const rest = line.plannedQty - line.doneQty;
      if (rest > 0) {
        const comp = await world.client.completePutawayLine(po.id, line.id, locationId, rest);
        assert.equal(comp.status, 200, `完成上架 HTTP ${comp.status}：${JSON.stringify(comp.body)}`);
      }
    }
  }
}

When('该产品入库上架 {int} 件至正品区种子库位', async function (this: FleexWorld, qty: number) {
  const loc = await this.client.seedPositiveLocationId();
  await putawayTo(this, qty, loc);
});

When('该产品入库上架 {int} 件至隔离仓库库位甲', async function (this: FleexWorld, qty: number) {
  assert.ok(this.wp03WarehouseId && this.wp03LocationId, '应先建隔离仓库与库位甲');
  await putawayTo(this, qty, this.wp03LocationId!, this.wp03WarehouseId!);
});

When('该产品入库上架 {int} 件至隔离仓库库位乙', async function (this: FleexWorld, qty: number) {
  assert.ok(this.wp03WarehouseId && this.wp03LocationId2, '应先建隔离仓库与库位乙');
  await putawayTo(this, qty, this.wp03LocationId2!, this.wp03WarehouseId!);
});

When(
  '新建隔离仓库 {string}，含正品库区与库位甲 {string}、库位乙 {string}',
  async function (this: FleexWorld, whCode: string, locA: string, locB: string) {
    const w = await this.client.createWarehouse({
      code: whCode,
      name: `WP-03 隔离仓库 ${whCode}`,
      currency: 'USD',
      timezone: 'America/Los_Angeles',
      address: '1 Auto Way',
    });
    assert.equal(w.status, 200, `建仓库 HTTP ${w.status}：${JSON.stringify(w.body)}`);
    this.wp03WarehouseId = w.body.data.id;
    const z = await this.client.createZone(this.wp03WarehouseId!, `${whCode}-ZP`, 'POSITIVE');
    assert.equal(z.status, 200, `建库区 HTTP ${z.status}：${JSON.stringify(z.body)}`);
    this.wp03ZoneId = z.body.data.id;
    const la = await this.client.createLocation(this.wp03ZoneId!, locA);
    assert.equal(la.status, 200, `建库位甲 HTTP ${la.status}：${JSON.stringify(la.body)}`);
    this.wp03LocationId = la.body.data.id;
    const lb = await this.client.createLocation(this.wp03ZoneId!, locB);
    assert.equal(lb.status, 200, `建库位乙 HTTP ${lb.status}：${JSON.stringify(lb.body)}`);
    this.wp03LocationId2 = lb.body.data.id;
  },
);

// ---------------------------------------------------------- 基线

When('记录该产品库存与客户费用单基线', async function (this: FleexWorld) {
  this.baseProductId = this.wp03ProductId!;
  this.baseCustomerId = CID;
  this.stockBase = await summary(this, this.wp03ProductId!);
  this.feeCountBase = await feeCount(this);
});

When('记录该产品流水基线', { timeout: DB_TIMEOUT_MS }, async function (this: FleexWorld) {
  await recordTxBase(this, this.wp03ProductId!);
});

When(
  '记录种子产品 {string} 的库存与流水基线',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld, sku: string) {
    const pid = SEED_PRODUCTS[sku];
    assert.ok(pid, `未知种子产品 ${sku}`);
    this.baseProductId = pid;
    this.baseCustomerId = CID;
    this.stockBase = await summary(this, pid);
    await recordTxBase(this, pid);
  },
);

// ---------------------------------------------------------- 出库单（建单 / 提交 / 尝试）

async function createOrder(world: FleexWorld, productId: number, qty: number) {
  const res = await world.client.createOutboundOrder(A, CID, productId, qty);
  assert.equal(res.status, 200, `建出库单 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  const orderId = res.body.data.id as number;
  world.createdOrderId = orderId;
  world.wp03OrderIds.push(orderId);
  const view = await world.client.omsOrderView(A, orderId);
  assert.equal(view.status, 200, `出库单视图 HTTP ${view.status}`);
  world.wp03OrderDocNo = (view.body.data as any).order.docNo;
  return orderId;
}

When(
  '演示客户为该产品建出库单 {int} 件但不提交',
  async function (this: FleexWorld, qty: number) {
    await createOrder(this, this.wp03ProductId!, qty);
  },
);

When('提交该出库单', async function (this: FleexWorld) {
  const res = await this.client.submitOutboundOrder(A, this.createdOrderId!);
  assert.equal(res.status, 200, `提交出库单 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.submitResult = res;
});

When('演示客户提交该产品出库单 {int} 件', async function (this: FleexWorld, qty: number) {
  const orderId = await createOrder(this, this.wp03ProductId!, qty);
  const res = await this.client.submitOutboundOrder(A, orderId);
  assert.equal(res.status, 200, `提交出库单 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.submitResult = res;
});

When('演示客户再提交该产品出库单 {int} 件', async function (this: FleexWorld, qty: number) {
  const orderId = await createOrder(this, this.wp03ProductId!, qty);
  const res = await this.client.submitOutboundOrder(A, orderId);
  assert.equal(res.status, 200, `再提交出库单 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.submitResult = res;
});

When('演示客户尝试提交该产品出库单 {int} 件', async function (this: FleexWorld, qty: number) {
  const orderId = await createOrder(this, this.wp03ProductId!, qty);
  this.submitResult = await this.client.submitOutboundOrder(A, orderId);
});

When(
  '演示客户尝试为仅次品产品提交出库单 {int} 件',
  async function (this: FleexWorld, qty: number) {
    const orderId = await createOrder(this, seed.PRODUCT_ID_DEFECT!, qty);
    this.submitResult = await this.client.submitOutboundOrder(A, orderId);
  },
);

When('确认截断后再次提交该订单', async function (this: FleexWorld) {
  const conf = await this.client.confirmTruncation(A, this.createdOrderId!);
  assert.equal(conf.status, 200, `确认截断 HTTP ${conf.status}：${JSON.stringify(conf.body)}`);
  this.submitResult = await this.client.submitOutboundOrder(A, this.createdOrderId!);
});

/** 隔离仓库建单 + 提交（TC-WP03-004 专用：出库单体 warehouseId 指向隔离仓）。 */
async function createOrderInWh(world: FleexWorld, qty: number) {
  const res = await world.client.createOutboundOrderIn(
    A,
    CID,
    world.wp03WarehouseId!,
    world.wp03ProductId!,
    qty,
  );
  assert.equal(res.status, 200, `建隔离仓出库单 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  const orderId = res.body.data.id as number;
  world.createdOrderId = orderId;
  world.wp03OrderIds.push(orderId);
  const sub = await world.client.submitOutboundOrder(A, orderId);
  assert.equal(sub.status, 200, `提交隔离仓出库单 HTTP ${sub.status}：${JSON.stringify(sub.body)}`);
  world.submitResult = sub;
  return orderId;
}

When(
  '演示客户提交该产品隔离仓库出库单 {int} 件',
  async function (this: FleexWorld, qty: number) {
    await createOrderInWh(this, qty);
  },
);

When(
  '演示客户再提交该产品隔离仓库出库单 {int} 件',
  async function (this: FleexWorld, qty: number) {
    await createOrderInWh(this, qty);
  },
);

When('取消该草稿单', async function (this: FleexWorld) {
  const res = await this.client.cancelOutboundOrder(A, this.createdOrderId!);
  assert.equal(res.status, 200, `取消草稿单 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

Then(
  '提交结果为截断确认要求，申请量 {int}、可用量 {int} 均明示',
  function (this: FleexWorld, requested: number, available: number) {
    const data = this.submitResult?.body.data as any;
    assert.ok(data, '应有提交结果');
    assert.equal(data.outcome, 'TRUNCATION_CONFIRMATION_REQUIRED', `提交 outcome 实际 ${data.outcome}`);
    const t = (data.truncations as any[])?.[0];
    assert.ok(t, '截断明细应明示');
    assert.equal(t.requestedQty, requested, `申请量实际 ${t.requestedQty}`);
    assert.equal(t.availableQty, available, `可用量实际 ${t.availableQty}`);
  },
);

Then(
  '最近一次提交被拦截，错误码 {string}',
  function (this: FleexWorld, code: string) {
    const r = this.submitResult;
    assert.ok(r, '应有最近一次提交结果');
    assert.equal(r.body.code, code, `错误码实际 ${r.body.code}：${JSON.stringify(r.body)}`);
  },
);

// ---------------------------------------------------------- 出库完成链（003 扣减时点）

When('完成该订单波次拣货复核与打包', async function (this: FleexWorld) {
  const wave = await this.client.manualWave([this.createdOrderId!]);
  assert.equal(wave.status, 200, `建波次 HTTP ${wave.status}：${JSON.stringify(wave.body)}`);
  const picked = await this.client.completePicking(wave.body.data.id);
  assert.equal(picked.status, 200, `完成拣货 HTTP ${picked.status}：${JSON.stringify(picked.body)}`);
  const insp = await this.client.inspectOrder(this.createdOrderId!);
  assert.equal(insp.status, 200, `整单复核 HTTP ${insp.status}：${JSON.stringify(insp.body)}`);
  const packed = await this.client.packOrder(this.createdOrderId!, [
    { weightKg: 0.5, lengthCm: 10, widthCm: 8, heightCm: 5 },
  ]);
  assert.equal(packed.status, 200, `打包 HTTP ${packed.status}：${JSON.stringify(packed.body)}`);
});

When('完成该订单出库', async function (this: FleexWorld) {
  const res = await this.client.completeOutbound(this.createdOrderId!);
  assert.equal(res.status, 200, `完成出库 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

// ---------------------------------------------------------- 库存汇总断言

Then(
  '库存汇总为总量 {int}、可用 {int}、锁定 {int}',
  async function (this: FleexWorld, total: number, available: number, locked: number) {
    const s = await summary(this, this.wp03ProductId!);
    assert.equal(s.total, total, `总量实际 ${s.total}`);
    assert.equal(s.available, available, `可用实际 ${s.available}`);
    assert.equal(s.locked, locked, `锁定实际 ${s.locked}`);
  },
);

Then(
  '库存汇总为总量 {int}、可用 {int}、锁定 {int}、在途 {int}，且总量等于可用加锁定',
  async function (this: FleexWorld, total: number, available: number, locked: number, inTransit: number) {
    const s = await summary(this, this.wp03ProductId!);
    assert.equal(s.total, total, `总量实际 ${s.total}`);
    assert.equal(s.available, available, `可用实际 ${s.available}`);
    assert.equal(s.locked, locked, `锁定实际 ${s.locked}`);
    assert.equal(s.inTransit, inTransit, `在途实际 ${s.inTransit}`);
    assert.equal(s.total, s.available + s.locked, '恒等式 总 = 可用 + 锁定（不含在途）');
  },
);

Then(
  '库存汇总为总量 {int}、可用 {int}、锁定 {int}，其中正品总量 {int}、次品总量 {int}',
  async function (
    this: FleexWorld,
    total: number,
    available: number,
    locked: number,
    posTotal: number,
    defTotal: number,
  ) {
    const s = await summary(this, this.wp03ProductId!);
    assert.equal(s.total, total, `总量实际 ${s.total}`);
    assert.equal(s.available, available, `可用实际 ${s.available}`);
    assert.equal(s.locked, locked, `锁定实际 ${s.locked}`);
    assert.equal(s.positiveTotal, posTotal, `正品总量实际 ${s.positiveTotal}`);
    assert.equal(s.defectiveTotal, defTotal, `次品总量实际 ${s.defectiveTotal}`);
  },
);

Then('库存汇总锁定为 {int}', async function (this: FleexWorld, locked: number) {
  const s = await summary(this, this.wp03ProductId!);
  assert.equal(s.locked, locked, `锁定实际 ${s.locked}`);
});

Then('库存汇总总量为 {int}', async function (this: FleexWorld, total: number) {
  const s = await summary(this, this.wp03ProductId!);
  assert.equal(s.total, total, `总量实际 ${s.total}（盘点差异应提交即时可见）`);
});

Then('仅次品产品库存汇总锁定为 {int}', async function (this: FleexWorld, locked: number) {
  const s = await summary(this, seed.PRODUCT_ID_DEFECT!);
  assert.equal(s.locked, locked, `仅次品产品锁定实际 ${s.locked}（次品行不可被锁定）`);
});

Then(
  '另一客户查该产品库存汇总为零，另一仓库查该产品库存汇总为零',
  async function (this: FleexWorld) {
    const otherCustomer = await this.client.stockSummary(seed.CUSTOMER2_ID, this.wp03ProductId!);
    assert.equal(otherCustomer.status, 200);
    assert.equal(otherCustomer.body.data.total, 0, '按客户独立记账：他客户同产品应为零');
    const otherWarehouse = await this.client.empGet(
      `/api/wms/inventory/stock?customerId=${CID}&warehouseId=999999&productId=${this.wp03ProductId}`,
    );
    assert.equal(otherWarehouse.status, 200);
    assert.equal(otherWarehouse.body.data.total, 0, '按仓独立记账：他仓同产品应为零');
  },
);

Then(
  '库存汇总正品总量较基线减少 {int}，次品总量较基线增加 {int}，总量与基线一致',
  async function (this: FleexWorld, posDelta: number, defDelta: number) {
    const s = await summary(this, this.wp03ProductId!);
    assert.equal(s.positiveTotal, this.stockBase!.positiveTotal - posDelta, `正品总量实际 ${s.positiveTotal}`);
    assert.equal(s.defectiveTotal, this.stockBase!.defectiveTotal + defDelta, `次品总量实际 ${s.defectiveTotal}`);
    assert.equal(s.total, this.stockBase!.total, `总量实际 ${s.total}（移库守恒）`);
  },
);

Then('次品可用较基线增加 {int}', async function (this: FleexWorld, delta: number) {
  const s = await summary(this, this.baseProductId!);
  assert.equal(
    s.defectiveAvailable,
    this.stockBase!.defectiveAvailable + delta,
    `次品可用实际 ${s.defectiveAvailable}`,
  );
});

Then('次品总量较基线净增 {int}', async function (this: FleexWorld, delta: number) {
  const s = await summary(this, this.baseProductId!);
  assert.equal(s.defectiveTotal, this.stockBase!.defectiveTotal + delta, `次品总量实际 ${s.defectiveTotal}`);
});

// ---------------------------------------------------------- 账本行 / 流水重演断言

Then(
  '账本行合计与库存汇总一致，且每行流水重演等于行账面',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld) {
    const s = await summary(this, this.wp03ProductId!);
    const rows = await rowsOf(this, this.wp03ProductId!);
    assert.ok(rows.length > 0, '应有账本行');
    const sum = (f: (r: InvRow) => number) => rows.reduce((a, r) => a + f(r), 0);
    assert.equal(sum((r) => r.total), s.total, '账本行总量合计应与汇总一致');
    assert.equal(sum((r) => r.available), s.available, '账本行可用合计应与汇总一致');
    assert.equal(sum((r) => r.locked), s.locked, '账本行锁定合计应与汇总一致');
    for (const r of rows) {
      assert.equal(r.total, r.available + r.locked, `行 ${r.id} 恒等式`);
      const replay = await this.client.replayTotal(r.id);
      assert.equal(replay.status, 200, `流水重演 HTTP ${replay.status}`);
      assert.equal(
        Number(replay.body.data),
        r.total,
        `行 ${r.id} 流水重演应等于账面总量（流水与账本同源）`,
      );
    }
  },
);

Then(
  '该产品全部账本行流水重演等于行账面且账面不为负',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld) {
    const rows = await rowsOf(this, this.baseProductId!);
    assert.ok(rows.length > 0, '应有账本行');
    for (const r of rows) {
      assert.ok(r.total >= 0, `行 ${r.id} 期末账面不得为负，实际 ${r.total}`);
      const replay = await this.client.replayTotal(r.id);
      assert.equal(replay.status, 200);
      assert.equal(Number(replay.body.data), r.total, `行 ${r.id} 流水重演应等于账面`);
    }
  },
);

Then(
  '隔离仓库账本行锁定量为：库位甲 {int} 件、库位乙 {int} 件',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld, locALocked: number, locBLocked: number) {
    const rows = await rowsOf(this, this.wp03ProductId!, this.wp03WarehouseId!);
    const at = (loc: number) =>
      rows.filter((r) => r.locationId === loc).reduce((a, r) => a + r.locked, 0);
    assert.equal(at(this.wp03LocationId!), locALocked, `库位甲行锁定实际 ${at(this.wp03LocationId!)}`);
    assert.equal(at(this.wp03LocationId2!), locBLocked, `库位乙行锁定实际 ${at(this.wp03LocationId2!)}`);
  },
);

Then(
  '该产品隔离仓库全部账本行锁定合计为 {int}',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld, locked: number) {
    const rows = await rowsOf(this, this.wp03ProductId!, this.wp03WarehouseId!);
    assert.equal(
      rows.reduce((a, r) => a + r.locked, 0),
      locked,
      '隔离仓库全部账本行锁定合计',
    );
  },
);

Then('该产品全部账本行锁定合计为 {int}', { timeout: DB_TIMEOUT_MS }, async function (this: FleexWorld, locked: number) {
  const rows = await rowsOf(this, this.wp03ProductId!);
  assert.equal(
    rows.reduce((a, r) => a + r.locked, 0),
    locked,
    '全部账本行锁定合计',
  );
});

Then('账本行均被该盘点单冻结', { timeout: DB_TIMEOUT_MS }, async function (this: FleexWorld) {
  const rows = await rowsOf(this, this.wp03ProductId!);
  assert.ok(rows.length > 0, '应有账本行');
  for (const r of rows) {
    assert.equal(r.stocktakeId, this.stocktakeId, `行 ${r.id} 应被本盘点单冻结`);
  }
});

Then('账本行冻结全部解除', { timeout: DB_TIMEOUT_MS }, async function (this: FleexWorld) {
  const rows = await rowsOf(this, this.wp03ProductId!);
  for (const r of rows) {
    assert.equal(r.stocktakeId, null, `行 ${r.id} 冻结应解除`);
  }
});

// ---------------------------------------------------------- 流水断言（相对基线）

Then('{string} 流水相对基线无新增', { timeout: DB_TIMEOUT_MS }, async function (this: FleexWorld, type: string) {
  const pid = this.wp03ProductId ?? this.baseProductId!;
  const d = await txDelta(this, pid, type);
  assert.equal(d.count, 0, `${type} 流水不应新增，实际新增 ${d.count} 笔`);
});

Then(
  '{string} 流水相对基线新增 {int} 笔，总量变动合计 {int}',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld, type: string, count: number, deltaTotal: number) {
    const pid = this.wp03ProductId ?? this.baseProductId!;
    const d = await txDelta(this, pid, type);
    assert.equal(d.count, count, `${type} 流水新增笔数实际 ${d.count}`);
    assert.equal(d.deltaTotal, deltaTotal, `${type} 流水 ΣdeltaTotal 实际 ${d.deltaTotal}`);
  },
);

Then(
  '{string} 流水相对基线新增，总量变动合计 {int}',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld, type: string, deltaTotal: number) {
    const pid = this.wp03ProductId ?? this.baseProductId!;
    const d = await txDelta(this, pid, type);
    assert.ok(d.count >= 1, `${type} 流水应有新增，实际 ${d.count} 笔`);
    assert.equal(d.deltaTotal, deltaTotal, `${type} 流水 ΣdeltaTotal 实际 ${d.deltaTotal}`);
  },
);

Then(
  '{string} 流水相对基线新增 {int} 笔，锁定变动合计 {int}',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld, type: string, count: number, deltaLocked: number) {
    const pid = this.wp03ProductId ?? this.baseProductId!;
    const d = await txDelta(this, pid, type);
    assert.equal(d.count, count, `${type} 流水新增笔数实际 ${d.count}`);
    assert.equal(d.deltaLocked, deltaLocked, `${type} 流水 ΣdeltaLocked 实际 ${d.deltaLocked}`);
  },
);

Then(
  '{string} 流水新增笔的来源单号为该出库单单号',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld, type: string) {
    const d = await txDelta(this, this.wp03ProductId!, type);
    assert.ok(d.newTxs.length > 0, `${type} 应有新增流水`);
    for (const t of d.newTxs) {
      assert.equal(t.docNo, this.wp03OrderDocNo, `${type} 流水来源单号应为出库单单号`);
    }
  },
);

Then(
  '{string} 流水新增笔的来源单号为该盘点单号',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld, type: string) {
    const d = await txDelta(this, this.wp03ProductId!, type);
    assert.ok(d.newTxs.length > 0, `${type} 应有新增流水`);
    for (const t of d.newTxs) {
      assert.equal(t.docNo, `ST-${this.stocktakeId}`, `${type} 流水来源单号应为盘点单号`);
    }
  },
);

// ---------------------------------------------------------- 移库

When(
  '对种子库位行发起移库 {int} 件至次品区种子库位',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld, qty: number) {
    const seedLoc = await this.client.seedPositiveLocationId();
    const rows = await rowsOf(this, this.wp03ProductId!);
    const source = rows.find((r) => r.locationId === seedLoc && r.quality === 'POSITIVE');
    assert.ok(source, '种子库位应有正品账本行');
    const target = await this.client.seedDefectiveLocationId();
    const res = await this.client.createTransfer(source.id, target, qty);
    assert.equal(res.status, 200, `建移库单 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    this.transferId = res.body.data.id;
    this.transferResult = res;
  },
);

When('完成该移库单', async function (this: FleexWorld) {
  const res = await this.client.completeTransfer(this.transferId!);
  assert.equal(res.status, 200, `完成移库 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.transferResult = res;
});

Then('移库单状态为 {string}', function (this: FleexWorld, status: string) {
  assert.equal(
    (this.transferResult?.body.data as any)?.status,
    status,
    `移库单状态实际 ${(this.transferResult?.body.data as any)?.status}`,
  );
});

// ---------------------------------------------------------- 盘点

When('以产品范围对该产品发起盘点', async function (this: FleexWorld) {
  const res = await this.client.startStocktake(CID, 'PRODUCT', this.wp03ProductId!);
  assert.equal(res.status, 200, `发起盘点 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.stocktakeId = res.body.data.id;
  this.stocktakeResult = res;
});

Then('盘点单状态为 {string}', function (this: FleexWorld, status: string) {
  assert.equal(
    (this.stocktakeResult?.body.data as any)?.status,
    status,
    `盘点单状态实际 ${(this.stocktakeResult?.body.data as any)?.status}`,
  );
});

/** 盘点行留痕经盘点单详情端点回读（第 25 轮切换 REST，替代 DbTool 只读解析）。 */
async function stocktakeLinesOf(world: FleexWorld) {
  const res = await world.client.stocktakeDetail(world.stocktakeId!);
  assert.equal(res.status, 200, `盘点单详情 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  return (res.body.data as any).lines as {
    inventoryId: number;
    bookQty: number;
    countedQty: number | null;
    diffQty: number | null;
  }[];
}

When(
  '按实盘数提交盘点：全部账面行实盘为账面减 {int}',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld, diff: number) {
    const lines = await stocktakeLinesOf(this);
    assert.ok(lines.length > 0, '盘点行应存在');
    const counted: Record<number, number> = {};
    for (const l of lines) counted[l.inventoryId] = l.bookQty - diff;
    const res = await this.client.submitStocktake(this.stocktakeId!, counted);
    assert.equal(res.status, 200, `提交盘点 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    this.stocktakeResult = res;
  },
);

When('取消该盘点单', async function (this: FleexWorld) {
  const res = await this.client.cancelStocktake(this.stocktakeId!);
  assert.equal(res.status, 200, `取消盘点 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

Then(
  '盘点行留痕合计：账面 {int}、实盘 {int}、差异 {int}',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld, book: number, countedSum: number, diffSum: number) {
    const lines = await stocktakeLinesOf(this);
    const sum = (f: (l: (typeof lines)[number]) => number) => lines.reduce((a, l) => a + f(l), 0);
    assert.equal(sum((l) => l.bookQty), book, '盘点行账面合计');
    assert.equal(sum((l) => l.countedQty ?? 0), countedSum, '盘点行实盘合计');
    assert.equal(sum((l) => l.diffQty ?? 0), diffSum, '盘点行差异合计（差异留痕）');
  },
);

// ---------------------------------------------------------- 截单清理（004 双单 / 010 首张单）

async function interceptConfirm(world: FleexWorld, orderId: number) {
  const req = await world.client.requestInterception(orderId, 'WP-03 自动化回归清理');
  assert.equal(req.status, 200, `发起截单 HTTP ${req.status}：${JSON.stringify(req.body)}`);
  const done = await world.client.confirmInterception(req.body.data.id);
  assert.equal(done.status, 200, `确认截单 HTTP ${done.status}：${JSON.stringify(done.body)}`);
}

When('对两张出库单逐一截单确认释放锁定', async function (this: FleexWorld) {
  assert.equal(this.wp03OrderIds.length, 2, '本场景应恰有两张出库单');
  for (const id of this.wp03OrderIds) await interceptConfirm(this, id);
});

When('对首张出库单截单确认释放锁定', async function (this: FleexWorld) {
  assert.ok(this.wp03OrderIds.length >= 1, '应有首张出库单');
  await interceptConfirm(this, this.wp03OrderIds[0]);
});

// ---------------------------------------------------------- 库存调整（008，第 25 轮补转）

/** 解析场景产品在种子正品库位的账本行 id（经库位库存列表，坐标走 REST）。 */
async function resolveSeedRow(world: FleexWorld) {
  const loc = await world.client.seedPositiveLocationId();
  const rows = await rowsOf(world, world.wp03ProductId!);
  const row = rows.find((r) => r.locationId === loc && r.quality === 'POSITIVE');
  assert.ok(row, '种子正品库位应有场景产品账本行');
  world.wp03RowId = row.id;
  return row;
}

When(
  '解析该产品种子库位账本行',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld) {
    await resolveSeedRow(this);
  },
);

When(
  '对该账本行调整库存 {int} 件，单号 {string}',
  async function (this: FleexWorld, delta: number, docNo: string) {
    const res = await this.client.adjustInventory(this.wp03RowId!, delta, docNo);
    assert.equal(res.status, 200, `库存调整 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    this.adjustResult = res;
  },
);

When(
  '尝试对该账本行调整库存 {int} 件，单号 {string}',
  async function (this: FleexWorld, delta: number, docNo: string) {
    this.adjustResult = await this.client.adjustInventory(this.wp03RowId!, delta, docNo);
  },
);

Then(
  '调整后账本行为总量 {int}、可用 {int}',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld, total: number, available: number) {
    const data = this.adjustResult?.body.data as any;
    assert.ok(data, '应有调整结果');
    assert.equal(data.qtyTotal, total, `调整响应行总量实际 ${data.qtyTotal}`);
    assert.equal(data.qtyAvailable, available, `调整响应行可用实际 ${data.qtyAvailable}`);
    const rows = await rowsOf(this, this.wp03ProductId!);
    const row = rows.find((r) => r.id === this.wp03RowId);
    assert.ok(row, '账本行应可回读');
    assert.equal(row.total, total, `回读行总量实际 ${row.total}（调整应即时生效）`);
    assert.equal(row.available, available, `回读行可用实际 ${row.available}`);
  },
);

Then(
  '调整记录按单号 {string} 回查命中 {int} 笔，总量变动合计 {int}',
  async function (this: FleexWorld, docNo: string, count: number, deltaTotal: number) {
    const res = await this.client.listAdjustments(WH, { docNo });
    assert.equal(res.status, 200, `调整记录列表 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    const data = res.body.data as any;
    assert.equal(data.total, count, `单号 ${docNo} 调整记录笔数实际 ${data.total}`);
    const sum = (data.items as any[]).reduce((a, t) => a + t.deltaTotal, 0);
    assert.equal(sum, deltaTotal, `单号 ${docNo} ΣdeltaTotal 实际 ${sum}`);
    for (const t of data.items as any[]) {
      assert.equal(t.type, 'ADJUST', '调整记录流水类型应为 ADJUST');
    }
  },
);

Then(
  '调整被拦截，状态码 {int}，错误码 {string}，文案含 {string}',
  function (this: FleexWorld, status: number, code: string, fragment: string) {
    const r = this.adjustResult;
    assert.ok(r, '应有最近一次调整结果');
    assert.equal(r.status, status, `调整 HTTP 状态实际 ${r.status}：${JSON.stringify(r.body)}`);
    assert.equal(r.body.code, code, `调整错误码实际 ${r.body.code}`);
    assert.ok(
      (r.body.message ?? '').includes(fragment),
      `调整文案应含「${fragment}」，实际「${r.body.message}」`,
    );
  },
);

/** 夹具批次日：与真实上架行（仓时区当日）错开 +30/+45 天，避免撞账本唯一键。 */
function fixtureBatch(daysAhead: number): string {
  const d = new Date(Date.now() + daysAhead * 86_400_000);
  return d.toISOString().slice(0, 10);
}

When(
  '经 DbTool 为该产品落本租户零量幽灵行夹具',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld) {
    const loc = await this.client.seedPositiveLocationId();
    this.wp03GhostRowId = await insertInventoryFixtureRow({
      tenantId: TENANT,
      customerId: CID,
      warehouseId: WH,
      productId: this.wp03ProductId!,
      locationId: loc,
      batchNo: fixtureBatch(30),
      quality: 'POSITIVE',
    });
  },
);

When(
  '经 DbTool 为该产品落他租户零量行夹具',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld) {
    const loc = await this.client.seedPositiveLocationId();
    this.wp03ForeignRowId = await insertInventoryFixtureRow({
      tenantId: TENANT + 900_000,
      customerId: CID,
      warehouseId: WH,
      productId: this.wp03ProductId!,
      locationId: loc,
      batchNo: fixtureBatch(45),
      quality: 'POSITIVE',
    });
  },
);

When('尝试对幽灵行调整库存 {int} 件', async function (this: FleexWorld, delta: number) {
  assert.ok(this.wp03GhostRowId, '应先落幽灵行夹具');
  this.adjustResult = await this.client.adjustInventory(this.wp03GhostRowId!, delta, 'WP03-008-GHOST');
});

When('尝试对他租户行调整库存 {int} 件', async function (this: FleexWorld, delta: number) {
  assert.ok(this.wp03ForeignRowId, '应先落他租户行夹具');
  this.adjustResult = await this.client.adjustInventory(this.wp03ForeignRowId!, delta, 'WP03-008-FOREIGN');
});

Then(
  '调整夹具行已清理',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld) {
    for (const id of [this.wp03GhostRowId, this.wp03ForeignRowId]) {
      if (id !== undefined) await deleteInventoryFixtureRow(id);
    }
    this.wp03GhostRowId = undefined;
    this.wp03ForeignRowId = undefined;
  },
);

// ---------------------------------------------------------- 可选品目录（012）

Then('OMS 可选品目录不含仅次品产品，且每行可用量大于 0', async function (this: FleexWorld) {
  const res = await this.client.selectableProducts(A, CID);
  assert.equal(res.status, 200, `可选品目录 HTTP ${res.status}`);
  const list = res.body.data as any[];
  assert.ok(
    !list.some((p) => p.productId === seed.PRODUCT_ID_DEFECT),
    '仅次品产品不得出现在可选品目录（选择器仅正品行）',
  );
  for (const p of list) {
    assert.ok(p.availableQty > 0, `可选品行 ${p.sku} 可用量应大于 0`);
  }
});
