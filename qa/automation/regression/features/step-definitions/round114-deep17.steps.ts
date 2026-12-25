import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import type { FleexWorld } from '../support/world';
import { loadSeedEnv } from '../../../lib/seed-env';
import { mustOk } from './wp07.steps';

/**
 * 第 114 轮 · 深挖十七轮黑盒 REST 面（backend/README §143）。
 * 造景全走 REST：隔离仓（正品双库位/次品区位）+ 场景产品：
 * ① 上架 7 移库 3 后取消：源行恢复 7、目标无行、状态
 *    CANCELLED；再取消/完成均明示拒绝。
 * ② 新建在途单 olderThanHours=0 含本单、=1 不含、负值 400。
 * ③ 产品范围盘点期间：源行移库取消拒绝（在途量不退）、
 *    整箱上架拒绝且箱库存不落；取消盘点后两者均可完成。
 */
const seed = loadSeedEnv();
const A = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;
const RUN = Date.now().toString(36).toUpperCase();
let seq = 0;
function assert400(res: any, what: string) {
  assert.equal(res.status, 400, `${what} 应 400，实际 ${res.status}：${JSON.stringify(res.body)}`);
  assert.ok(String(res.body?.message ?? '').length > 0, `${what} 应带拦截原因`);
}
interface IsoCtx { warehouseId: number; posLoc: number; posLoc2: number; defLoc: number; planId?: number; }
async function stockRows(world: FleexWorld, ctx: IsoCtx, pid: number, loc: number) {
  const res = await world.client.locationStock(ctx.warehouseId, { customerId: CID, productId: pid, locationId: loc });
  mustOk(res, '库位库存行');
  return ((res.body.data as any).items ?? res.body.data) as any[];
}
function daysFromNow(n: number): string { const d = new Date(); d.setDate(d.getDate() + n); return d.toISOString().slice(0, 10); }
const qtyOf = (rows: any[]) => rows.reduce((n, r) => n + Number(r.qtyTotal ?? r.qty ?? 0), 0);

async function buildIso(
  world: FleexWorld,
  tag: string,
  opts: { plan?: boolean; currency?: string } = {},
): Promise<IsoCtx> {
  seq += 1;
  const code = `R114${tag}${RUN}${seq}`;
  const w = await world.client.createWarehouse({
    code,
    name: `R114 隔离仓 ${code}`,
    currency: opts.currency ?? 'USD',
    timezone: 'America/Los_Angeles',
    address: '1 Auto Way',
  });
  mustOk(w, '建 R114 隔离仓');
  const warehouseId = w.body.data.id as number;
  if (opts.currency) {
    assert.equal(w.body.data.currency, 'USD', `仓库币种应规范化 USD，实际 ${w.body.data.currency}`);
  }
  const zp = await world.client.createZone(warehouseId, `${code}-ZP`, 'POSITIVE');
  mustOk(zp, '建正品区');
  const lp = await world.client.createLocation(zp.body.data.id, `${code}-KW01`);
  mustOk(lp, '建正品位一');
  const lp2 = await world.client.createLocation(zp.body.data.id, `${code}-KW02`);
  mustOk(lp2, '建正品位二');
  const zd = await world.client.createZone(warehouseId, `${code}-ZD`, 'DEFECTIVE');
  mustOk(zd, '建次品区');
  const ld = await world.client.createLocation(zd.body.data.id, `${code}-KW03`);
  mustOk(ld, '建次品位');
  const ctx: IsoCtx = {
    warehouseId,
    posLoc: lp.body.data.id,
    posLoc2: lp2.body.data.id,
    defLoc: ld.body.data.id,
  };
  if (opts.plan) {
    const plan = await world.client.createPricingPlan({
      code: `QS-R114-${tag}-${RUN}-${seq}`,
      name: `R114 方案 ${tag}`,
      type: 'RECEIVABLE',
      customerId: CID,
      warehouseId,
      currency: opts.currency ?? 'USD',
      validFrom: daysFromNow(-1),
      validTo: daysFromNow(30),
    });
    mustOk(plan, '建 R114 方案');
    ctx.planId = plan.body.data.id as number;
    if (opts.currency) {
      assert.equal(plan.body.data.currency, 'USD', `方案币种应规范化 USD，实际 ${plan.body.data.currency}`);
    }
    // 入库按件费 0.5/件（自设输入，金额断言为场景内定量）
    const item = await world.client.createFeeItem({
      name: `R114入库件费-${tag}-${RUN}-${seq}`,
      category: 'INBOUND_OPERATION',
      calcVariable: 'QTY',
      pricingMode: 'PER_UNIT',
      applicableChannels: ['ALL_CHANNELS'],
      rules: [{ conditions: [], tiers: [{ rangeFrom: null, rangeTo: null, unitPrice: 0.5 }] }],
    });
    mustOk(item, '建 R114 入库件费');
    mustOk(
      await world.client.attachPlanFeeItem(ctx.planId, {
        feeItemId: (item.body.data as any).id,
        confirmed: true,
      }),
      '方案挂入库件费',
    );
    mustOk(await world.client.approvePricingPlan(ctx.planId), '审核 R114 方案');
  }
  return ctx;
}

async function buildProduct(world: FleexWorld, sku: string): Promise<number> {
  const dims = { weightKg: 0.1, lengthCm: 10, widthCm: 10, heightCm: 10 };
  const res = await world.client.createOmsProduct(A, CID, { sku, name: `R114 产品 ${sku}`, ...dims });
  mustOk(res, `建产品 ${sku}`);
  const pid = res.body.data.id as number;
  mustOk(await world.client.maintainProduct(pid, dims), `维护产品 ${sku}`);
  return pid;
}

async function approvedInbound(
  world: FleexWorld,
  ctx: IsoCtx,
  pid: number,
  forecastQty: number,
): Promise<{ inboundId: number; lineId: number }> {
  const created = await world.client.createInboundOrder(A, {
    customerId: CID,
    warehouseId: ctx.warehouseId,
    arrivalType: 'CARTON',
    trackingNo: `R114-IN-${RUN}-${++seq}`,
    lines: [{ productId: pid, forecastQty }],
  });
  mustOk(created, '建入库单');
  const inboundId = created.body.data.id as number;
  mustOk(await world.client.submitInboundOrder(A, inboundId), '提交入库单');
  mustOk(await world.client.approveInbound(inboundId), '审核入库单');
  const detail = await world.client.wmsInboundDetailIn(inboundId, ctx.warehouseId);
  mustOk(detail, '入库详情');
  return { inboundId, lineId: (detail.body.data as any).lines[0].id as number };
}

/** 完成一张上架单的全部未完成行（落指定库位），返回计划总量。 */
async function completePutawayOrder(
  world: FleexWorld,
  putawayId: number,
  locationId: number,
): Promise<number> {
  const lines = await world.client.putawayLines(putawayId);
  mustOk(lines, '上架行');
  let planned = 0;
  for (const line of lines.body.data as any[]) {
    planned += line.plannedQty;
    const rest = line.plannedQty - line.doneQty;
    if (rest > 0) {
      mustOk(await world.client.completePutawayLine(putawayId, line.id, locationId, rest), '完成上架');
    }
  }
  return planned;
}

async function finishAndPutawayAll(
  world: FleexWorld,
  ctx: IsoCtx,
  inboundId: number,
  locationId = ctx.posLoc,
): Promise<number> {
  mustOk(await world.client.finishReceiving(inboundId), '结束收货');
  const pos = await world.client.putawayOrders(inboundId);
  mustOk(pos, '上架单列表');
  let planned = 0;
  for (const po of pos.body.data as any[]) {
    planned += await completePutawayOrder(world, po.id, locationId);
  }
  return planned;
}

async function stockPutaway(world: FleexWorld, ctx: IsoCtx, pid: number, qty: number) {
  const { inboundId, lineId } = await approvedInbound(world, ctx, pid, qty);
  mustOk(await world.client.receiveInbound(inboundId, [{ lineId, qty }]), '收货');
  const planned = await finishAndPutawayAll(world, ctx, inboundId);
  assert.equal(planned, qty, `上架计划应恰 ${qty}`);
  return inboundId;
}

Then('移库取消语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const ctx = await buildIso(this, 'A');
  const pid = await buildProduct(this, `R114-SKU-A-${RUN}`);
  await stockPutaway(this, ctx, pid, 7);
  const rows = await stockRows(this, ctx, pid, ctx.posLoc);
  const created = await this.client.createTransfer(rows[0].id, ctx.posLoc2, 3, `R114-TF-A-${RUN}`);
  mustOk(created, '建移库单');
  const tid = (created.body.data as any).id as number;
  assert.equal(qtyOf(await stockRows(this, ctx, pid, ctx.posLoc)), 4, '建单后源行应扣至 4');

  const cancelled = await this.client.cancelTransfer(tid);
  mustOk(cancelled, '取消移库');
  assert.equal((cancelled.body.data as any).status, 'CANCELLED');
  assert.equal(qtyOf(await stockRows(this, ctx, pid, ctx.posLoc)), 7, '取消后源行全量恢复 7');
  assert.equal(qtyOf(await stockRows(this, ctx, pid, ctx.posLoc2)), 0, '目标库位不得落行');
  const list = await this.client.listTransfers(ctx.warehouseId, 'CANCELLED');
  mustOk(list, 'CANCELLED 列表');
  assert.ok((list.body.data as any[]).some((t) => Number(t.id) === tid), 'CANCELLED 列表含本单');
  const againCancel = await this.client.cancelTransfer(tid);
  assert.equal(againCancel.status, 409, `终态再取消应 409，实际 ${againCancel.status}`);
  assert.ok(String(againCancel.body?.message ?? '').includes('CANCELLED'), '终态再取消应明示当前状态');
  const againComplete = await this.client.completeTransfer(tid);
  assert.ok(againComplete.status >= 400, `终态再完成应拒绝，实际 ${againComplete.status}`);
});

Then('移库滞留语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const ctx = await buildIso(this, 'B');
  const pid = await buildProduct(this, `R114-SKU-B-${RUN}`);
  await stockPutaway(this, ctx, pid, 5);
  const rows = await stockRows(this, ctx, pid, ctx.posLoc);
  const created = await this.client.createTransfer(rows[0].id, ctx.posLoc2, 2, `R114-TF-B-${RUN}`);
  mustOk(created, '建移库单');
  const tid = (created.body.data as any).id as number;

  const zero = await this.client.listTransfers(ctx.warehouseId, 'IN_TRANSIT', 0);
  mustOk(zero, 'olderThanHours=0 列表');
  assert.ok((zero.body.data as any[]).some((t) => Number(t.id) === tid), 'olderThanHours=0 应含刚建在途单');
  const one = await this.client.listTransfers(ctx.warehouseId, 'IN_TRANSIT', 1);
  mustOk(one, 'olderThanHours=1 列表');
  assert.ok(!(one.body.data as any[]).some((t) => Number(t.id) === tid), 'olderThanHours=1 不得含刚建单');
  assert400(await this.client.listTransfers(ctx.warehouseId, 'IN_TRANSIT', -1), 'olderThanHours 负值');
  mustOk(await this.client.cancelTransfer(tid), '收尾取消移库');
});

Then('冻结取消箱上架语义正确', { timeout: 240000 }, async function (this: FleexWorld) {
  const ctx = await buildIso(this, 'C');
  const pid = await buildProduct(this, `R114-SKU-C-${RUN}`);
  await stockPutaway(this, ctx, pid, 10);
  const rows = await stockRows(this, ctx, pid, ctx.posLoc);
  const created = await this.client.createTransfer(rows[0].id, ctx.posLoc2, 3, `R114-TF-C-${RUN}`);
  mustOk(created, '建移库单');
  const tid = (created.body.data as any).id as number;

  // 整箱入库待上架（asBox 分箱收货）
  const boxInbound = await approvedInbound(this, ctx, pid, 10);
  mustOk(await this.client.receiveBox(boxInbound.inboundId, `R114-BOX-${RUN}`, pid, 10, { asBox: true }), '整箱分箱收货');
  mustOk(await this.client.finishReceiving(boxInbound.inboundId), '整箱结束收货');
  const pos = await this.client.putawayOrders(boxInbound.inboundId);
  mustOk(pos, '整箱上架单');
  const po = (pos.body.data as any[])[0];
  const lines = await this.client.putawayLines(po.id);
  mustOk(lines, '整箱上架行');
  const line = (lines.body.data as any[])[0];

  const st = await this.client.startStocktakeIn(CID, ctx.warehouseId, 'PRODUCT', pid);
  mustOk(st, '发起产品范围盘点');
  const stId = (st.body.data as any).id as number;

  assert400(await this.client.cancelTransfer(tid), '冻结期移库取消');
  assert.equal(qtyOf(await stockRows(this, ctx, pid, ctx.posLoc)), 7, '冻结期取消被拒在途量不退回');
  const blocked = await this.client.completePutawayLine(po.id, line.id, ctx.posLoc2, line.plannedQty - line.doneQty);
  assert.ok(blocked.status >= 400, `冻结期箱上架应拒绝，实际 ${blocked.status}：${JSON.stringify(blocked.body)}`);

  mustOk(await this.client.cancelStocktake(stId), '取消盘点');
  mustOk(await this.client.cancelTransfer(tid), '解冻后取消移库');
  assert.equal(qtyOf(await stockRows(this, ctx, pid, ctx.posLoc)), 10, '解冻取消后源行恢复 10');
  assert.equal(await completePutawayOrder(this, po.id, ctx.posLoc2), 10, '解冻后箱上架完成');
});
