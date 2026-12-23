import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import type { FleexWorld } from '../support/world';
import { loadSeedEnv } from '../../../lib/seed-env';
import { mustOk } from './wp07.steps';

/**
 * 第 109 轮 · WMS 工作站页接线黑盒 REST 面（backend §139 四面真列表，
 * frontend §109 四页改走真列表）。造景全走 REST 隔离仓：入库上架
 * 备货后建出库单入波、标记异常摘单使波次消散成空波次，验真列表
 * 仍可见且 orderCount=0（派生口径下不可见）；认领单双仓各一验
 * 本仓定界/关键字大小写不敏感/状态筛选；上架单按仓列表验
 * inboundDocNo/customerId 回填与他仓不入列；产品目录验维护尺寸
 * 重量回读与未维护产品四字段 null 不造数。
 */
const seed = loadSeedEnv();
const A = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;
const RUN = Date.now().toString(36).toUpperCase();
let seq = 0;

interface IsoCtx {
  warehouseId: number;
  otherWarehouseId: number;
  posLoc: number;
}

async function buildIso(world: FleexWorld, tag: string): Promise<IsoCtx> {
  seq += 1;
  const code = `R109${tag}${RUN}${seq}`;
  const mk = async (suffix: string) => {
    const w = await world.client.createWarehouse({
      code: `${code}${suffix}`,
      name: `R109 隔离仓 ${code}${suffix}`,
      currency: 'USD',
      timezone: 'America/Los_Angeles',
      address: '1 Auto Way',
    });
    mustOk(w, '建 R109 隔离仓');
    return w.body.data.id as number;
  };
  const warehouseId = await mk('');
  const otherWarehouseId = await mk('B');
  const zp = await world.client.createZone(warehouseId, `${code}-ZP`, 'POSITIVE');
  mustOk(zp, '建正品区');
  const lp = await world.client.createLocation(zp.body.data.id, `${code}-KW01`);
  mustOk(lp, '建正品位');
  return { warehouseId, otherWarehouseId, posLoc: lp.body.data.id };
}

async function buildProduct(
  world: FleexWorld,
  sku: string,
  dims?: { weightKg: number; lengthCm: number; widthCm: number; heightCm: number },
): Promise<number> {
  const res = await world.client.createOmsProduct(A, CID, {
    sku,
    name: `R109 产品 ${sku}`,
    ...(dims ?? {}),
  });
  mustOk(res, `建产品 ${sku}`);
  const pid = res.body.data.id as number;
  if (dims) mustOk(await world.client.maintainProduct(pid, dims), `维护产品 ${sku}`);
  return pid;
}

/** 入库→收货→上架备货，返回入库单 id/docNo 与上架单 id 集。 */
async function inboundStock(
  world: FleexWorld,
  ctx: IsoCtx,
  pid: number,
  qty: number,
): Promise<{ inboundId: number; putawayIds: number[] }> {
  const created = await world.client.createInboundOrder(A, {
    customerId: CID,
    warehouseId: ctx.warehouseId,
    arrivalType: 'CARTON',
    trackingNo: `R109-IN-${RUN}-${++seq}`,
    lines: [{ productId: pid, forecastQty: qty }],
  });
  mustOk(created, '建入库单');
  const inboundId = created.body.data.id as number;
  mustOk(await world.client.submitInboundOrder(A, inboundId), '提交入库单');
  mustOk(await world.client.approveInbound(inboundId), '审核入库单');
  const detail = await world.client.wmsInboundDetailIn(inboundId, ctx.warehouseId);
  mustOk(detail, '入库详情');
  const lineId = (detail.body.data as any).lines[0].id as number;
  mustOk(await world.client.receiveInbound(inboundId, [{ lineId, qty }]), '收货');
  mustOk(await world.client.finishReceiving(inboundId), '结束收货');
  const pos = await world.client.putawayOrders(inboundId);
  mustOk(pos, '入库单上架单列表');
  const putawayIds: number[] = [];
  for (const po of pos.body.data as any[]) {
    putawayIds.push(po.id);
    const lines = await world.client.putawayLines(po.id);
    mustOk(lines, '上架行');
    for (const line of lines.body.data as any[]) {
      const rest = line.plannedQty - line.doneQty;
      if (rest > 0) {
        mustOk(
          await world.client.completePutawayLine(po.id, line.id, ctx.posLoc, rest),
          '完成上架',
        );
      }
    }
  }
  return { inboundId, putawayIds };
}

Then('波次真列表语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const ctx = await buildIso(this, 'W');
  const pid = await buildProduct(this, `R109-SKU-W-${RUN}`, {
    weightKg: 0.1,
    lengthCm: 10,
    widthCm: 10,
    heightCm: 10,
  });
  await inboundStock(this, ctx, pid, 5);
  const created = await this.client.createOutboundOrderBody(A, {
    ...this.client.outboundOrderBody(CID, pid, 2),
    warehouseId: ctx.warehouseId,
  });
  mustOk(created, '建出库单');
  const oid = created.body.data.id as number;
  const sub = await this.client.submitOutboundOrder(A, oid);
  assert.equal((sub.body.data as any)?.outcome, 'SUBMITTED', `提交应成功：${JSON.stringify(sub.body)}`);
  const wave = await this.client.manualWave([oid]);
  mustOk(wave, '手动波次');
  const waveId = wave.body.data.id as number;

  const open = await this.client.listWmsWaves(ctx.warehouseId, 'OPEN');
  mustOk(open, '波次真列表 OPEN');
  const openRow = (open.body.data as any[]).find((r) => r.wave.id === waveId);
  assert.ok(openRow, 'OPEN 波次应在真列表');
  assert.equal(openRow.orderCount, 1, '波内一单 orderCount=1');

  // 标记异常摘走唯一订单 → 波次消散成空波次，真列表仍可见（§139 核心）
  mustOk(await this.client.markAbnormalInWave(oid), '标记异常摘单');
  const all = await this.client.listWmsWaves(ctx.warehouseId);
  mustOk(all, '波次真列表全量');
  const emptyRow = (all.body.data as any[]).find((r) => r.wave.id === waveId);
  assert.ok(emptyRow, '空波次应在真列表可见（派生口径下不可见）');
  assert.equal(emptyRow.orderCount, 0, '空波次 orderCount 如实 0');
  assert.equal(emptyRow.wave.status, 'DISSOLVED', '摘空后波次消散');

  const other = await this.client.listWmsWaves(ctx.otherWarehouseId);
  mustOk(other, '他仓波次列表');
  assert.ok(
    !(other.body.data as any[]).some((r) => r.wave.id === waveId),
    '他仓列表不得含本仓波次',
  );
});

Then('认领单真列表语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const ctx = await buildIso(this, 'C');
  const track = `R109-TRACK-${RUN}`;
  mustOk(
    await this.client.createClaim({
      warehouseId: ctx.warehouseId,
      trackingNo: track,
      stagingLocationId: ctx.posLoc,
    }),
    '建本仓认领单',
  );
  mustOk(
    await this.client.createClaim({
      warehouseId: ctx.otherWarehouseId,
      trackingNo: `${track}-B`,
      stagingLocationId: ctx.posLoc,
    }),
    '建他仓认领单',
  );

  const page = await this.client.listWmsClaims({ warehouseId: ctx.warehouseId, page: 0, size: 50 });
  mustOk(page, '认领真列表');
  const items = page.body.data.items as any[];
  assert.ok(items.some((i) => i.trackingNo === track), '本仓认领单应在列表');
  assert.ok(!items.some((i) => i.trackingNo === `${track}-B`), '他仓认领单不得入列');

  const kw = await this.client.listWmsClaims({
    warehouseId: ctx.warehouseId,
    keyword: track.toLowerCase(),
  });
  mustOk(kw, '认领关键字列表');
  assert.equal(kw.body.data.total, 1, '关键字大小写不敏感恰命中一单');

  const none = await this.client.listWmsClaims({
    warehouseId: ctx.warehouseId,
    status: 'EXPIRED',
    keyword: track,
  });
  mustOk(none, '认领状态筛选');
  assert.equal(none.body.data.total, 0, '未失效认领单不入 EXPIRED 筛选');
});

Then('按仓上架单真列表语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const ctx = await buildIso(this, 'P');
  const pid = await buildProduct(this, `R109-SKU-P-${RUN}`, {
    weightKg: 0.2,
    lengthCm: 12,
    widthCm: 9,
    heightCm: 6,
  });
  const { inboundId, putawayIds } = await inboundStock(this, ctx, pid, 3);
  assert.ok(putawayIds.length > 0, '收货应生成上架单');

  const list = await this.client.listWmsPutawayOrdersByWarehouse(ctx.warehouseId);
  mustOk(list, '按仓上架真列表');
  const rows = (list.body.data as any[]).filter((r) => putawayIds.includes(r.putawayOrder.id));
  assert.equal(rows.length, putawayIds.length, '本仓上架单全数入列');
  for (const row of rows) {
    assert.equal(row.putawayOrder.inboundOrderId, inboundId, '行回填入库单 id');
    assert.ok(row.inboundDocNo, '行回填入库单号 inboundDocNo');
    assert.equal(row.customerId, CID, '行回填客户 id');
  }

  const other = await this.client.listWmsPutawayOrdersByWarehouse(ctx.otherWarehouseId);
  mustOk(other, '他仓上架列表');
  assert.ok(
    !(other.body.data as any[]).some((r) => putawayIds.includes(r.putawayOrder.id)),
    '他仓列表不得含本仓上架单',
  );
});

Then('产品目录尺寸重量语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const ctx = await buildIso(this, 'D');
  const dims = { weightKg: 0.35, lengthCm: 21, widthCm: 14, heightCm: 7 };
  const maintainedSku = `R109-SKU-D1-${RUN}`;
  const rawSku = `R109-SKU-D2-${RUN}`;
  await buildProduct(this, maintainedSku, dims);
  // 尺寸重量为必填主数据：无尺寸建产品保存期 400 明示拦截、不落库，
  // 故目录 null 行仅存量/自动建档可达（backend 单测已钉 null 回读，
  // 本轮登记不冒充黑盒造景）。
  const rejected = await this.client.createOmsProduct(A, CID, {
    sku: rawSku,
    name: `R109 产品 ${rawSku}`,
  });
  assert.equal(rejected.status, 400, `无尺寸建产品应 400 拦截：${JSON.stringify(rejected.body)}`);

  // 目录按仓可见客户定界：种子客户可用仓为种子仓，隔离仓回空列属正确口径
  void ctx;
  const dir = await this.client.wmsProductDirectory(seed.WAREHOUSE_ID, CID);
  mustOk(dir, '产品目录');
  const entries = dir.body.data as any[];
  const maintained = entries.find((e) => e.sku === maintainedSku);
  assert.ok(maintained, '已维护产品应在目录');
  assert.equal(Number(maintained.lengthCm), dims.lengthCm, '目录回读长');
  assert.equal(Number(maintained.widthCm), dims.widthCm, '目录回读宽');
  assert.equal(Number(maintained.heightCm), dims.heightCm, '目录回读高');
  assert.equal(Number(maintained.weightKg), dims.weightKg, '目录回读重量');

  assert.ok(!entries.some((e) => e.sku === rawSku), '被拦截产品不得落目录');
});
