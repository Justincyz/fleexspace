import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import type { FleexWorld } from '../support/world';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import { backdateClaimExpiry } from '../../../lib/db';
import { DEMO_CREDENTIALS } from '../../../fixtures/scenarios';
import { mustOk } from './wp07.steps';

/**
 * 第 112 轮 · 深挖十六轮黑盒 REST 面（backend/README §142）。
 * 造景全走 REST：隔离仓（正品双库位/次品区位）+ 场景产品，
 * 断言均为场景内定量（非黄金值）：
 * ① 预报 5 实收 3 结束收货，主上架未完成时补收 2 并完成补收
 *    上架，再完成主上架：入库费两单合计恰 5 件×0.5=2.5。
 * ② 同箱唛同参数重复分箱收货回同一箱行、实收不增；同箱唛
 *    不同件数 400 冲突；上架计划恰实收 10。
 * ③ 认领失效日过去/+31 天均 400；同仓同跟踪号大小写空格
 *    变体活跃单重复 400；失效日回拨昨日（DbTool 夹具，REST
 *    已不可直造）后 OMS 认领被拒。
 * ④ 退件清点正品 6：换标完成 4 后再建计划 3 累计超清点
 *    400、计划 2 放行完成，累计达 6 后再建 1 仍 400。
 * ⑤ 波次内订单发起截单后标记异常确认，异常 OPEN 时确认截单
 *    被拦；RELEASE_AND_CANCEL 处置后截单队列无残留、订单
 *    截单位清零。
 * ⑥ 移库建单后按仓 IN_TRANSIT 列表含本单、他仓不含；完成
 *    后 IN_TRANSIT 消失、全量列表含 COMPLETED 本单。
 * ⑦ 产品范围盘点期间同产品换库位上架 400 冻结、他产品
 *    放行；库位范围盘点期间新产品入该库位 400、入他库位
 *    放行。盘点均取消收尾，被拦上架随后完成不留孤儿。
 * ⑧ 仓库/方案币种 ' usd ' 规范化 USD 落库；授信 usd→USD
 *    同一行覆盖不拆行；看板参数负 windowDays/未知参数/非法
 *    feeCaliber 保存 400、合法 windowDays 保存回读；费用单
 *    手动调整 +12.5 后出账，看板已结算增额含调整（15 而非
 *    计费时点 2.5）。
 */
const seed = loadSeedEnv();
const A = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;
const RUN = Date.now().toString(36).toUpperCase();
let seq = 0;

const iso = (d: Date) => d.toISOString().slice(0, 10);
function daysFromNow(n: number): string {
  const d = new Date();
  d.setDate(d.getDate() + n);
  return iso(d);
}
/** 仓时区（America/Los_Angeles）今日 +N 天，YYYY-MM-DD。 */
function warehouseDatePlus(days: number): string {
  const parts = new Intl.DateTimeFormat('en-CA', {
    timeZone: 'America/Los_Angeles',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  }).formatToParts(new Date());
  const get = (t: string) => Number(parts.find((p) => p.type === t)?.value);
  const base = new Date(Date.UTC(get('year'), get('month') - 1, get('day') + days));
  return base.toISOString().slice(0, 10);
}
function approx(actual: unknown, expected: number, what: string) {
  assert.ok(
    Math.abs(Number(actual) - expected) < 1e-9,
    `${what}应为 ${expected}，实际 ${actual}`,
  );
}
function assert400(res: any, what: string) {
  assert.equal(res.status, 400, `${what} 应 400，实际 ${res.status}：${JSON.stringify(res.body)}`);
  assert.ok(String(res.body?.message ?? '').length > 0, `${what} 应带拦截原因`);
}

interface IsoCtx {
  warehouseId: number;
  posLoc: number;
  posLoc2: number;
  defLoc: number;
  planId?: number;
}

async function buildIso(
  world: FleexWorld,
  tag: string,
  opts: { plan?: boolean; currency?: string } = {},
): Promise<IsoCtx> {
  seq += 1;
  const code = `R112${tag}${RUN}${seq}`;
  const w = await world.client.createWarehouse({
    code,
    name: `R112 隔离仓 ${code}`,
    currency: opts.currency ?? 'USD',
    timezone: 'America/Los_Angeles',
    address: '1 Auto Way',
  });
  mustOk(w, '建 R112 隔离仓');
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
      code: `QS-R112-${tag}-${RUN}-${seq}`,
      name: `R112 方案 ${tag}`,
      type: 'RECEIVABLE',
      customerId: CID,
      warehouseId,
      currency: opts.currency ?? 'USD',
      validFrom: daysFromNow(-1),
      validTo: daysFromNow(30),
    });
    mustOk(plan, '建 R112 方案');
    ctx.planId = plan.body.data.id as number;
    if (opts.currency) {
      assert.equal(plan.body.data.currency, 'USD', `方案币种应规范化 USD，实际 ${plan.body.data.currency}`);
    }
    // 入库按件费 0.5/件（自设输入，金额断言为场景内定量）
    const item = await world.client.createFeeItem({
      name: `R112入库件费-${tag}-${RUN}-${seq}`,
      category: 'INBOUND_OPERATION',
      calcVariable: 'QTY',
      pricingMode: 'PER_UNIT',
      applicableChannels: ['ALL_CHANNELS'],
      rules: [{ conditions: [], tiers: [{ rangeFrom: null, rangeTo: null, unitPrice: 0.5 }] }],
    });
    mustOk(item, '建 R112 入库件费');
    mustOk(
      await world.client.attachPlanFeeItem(ctx.planId, {
        feeItemId: (item.body.data as any).id,
        confirmed: true,
      }),
      '方案挂入库件费',
    );
    mustOk(await world.client.approvePricingPlan(ctx.planId), '审核 R112 方案');
  }
  return ctx;
}

async function buildProduct(world: FleexWorld, sku: string): Promise<number> {
  const dims = { weightKg: 0.1, lengthCm: 10, widthCm: 10, heightCm: 10 };
  const res = await world.client.createOmsProduct(A, CID, { sku, name: `R112 产品 ${sku}`, ...dims });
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
    trackingNo: `R112-IN-${RUN}-${++seq}`,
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

Then('补收计费语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const ctx = await buildIso(this, 'A', { plan: true });
  const pid = await buildProduct(this, `R112-SKU-A-${RUN}`);
  const { inboundId, lineId } = await approvedInbound(this, ctx, pid, 5);
  mustOk(await this.client.receiveInbound(inboundId, [{ lineId, qty: 3 }]), '首收 3');
  mustOk(await this.client.finishReceiving(inboundId), '结束收货（少收差异落点）');
  const mains = await this.client.putawayOrders(inboundId);
  mustOk(mains, '主上架单列表');
  assert.equal((mains.body.data as any[]).length, 1, '主上架单应恰 1 张');
  const mainId = (mains.body.data as any[])[0].id as number;

  // 主上架未完成时补收 2 并先完成补收上架
  const topup = await this.client.receiveTopup(inboundId, lineId, 2);
  mustOk(topup, '补收 2');
  const topupId = (topup.body.data as any).id as number;
  assert.equal(await completePutawayOrder(this, topupId, ctx.posLoc), 2, '补收上架计划恰 2');
  assert.equal(await completePutawayOrder(this, mainId, ctx.posLoc), 3, '主上架计划恰 3');

  const list = await this.client.feeDocuments(CID);
  mustOk(list, '费用单列表');
  const docs = (list.body.data as any[]).filter(
    (d) => d.sourceType === 'INBOUND' && Number(d.sourceId) === inboundId,
  );
  assert.equal(docs.length, 2, `入库费单应恰 2 张（主+补），实际 ${docs.length}`);
  const total = docs.reduce((n, d) => n + Number(d.totalAmount), 0);
  approx(total, 2.5, '主单+补充单计费合计（实收 5 件×0.5，补收量不双收）');
});

Then('箱唛幂等语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const ctx = await buildIso(this, 'B');
  const pid = await buildProduct(this, `R112-SKU-B-${RUN}`);
  const { inboundId } = await approvedInbound(this, ctx, pid, 20);
  const mark = `R112-BOX-${RUN}`;

  const first = await this.client.receiveBox(inboundId, mark, pid, 10, {
    boxBarcode: `R112-BOXBC-${RUN}`,
  });
  mustOk(first, '首次分箱收货');
  const again = await this.client.receiveBox(inboundId, mark, pid, 10, {
    boxBarcode: `R112-BOXBC-${RUN}`,
  });
  mustOk(again, '同箱唛同参数重复提交');
  assert.equal(
    (again.body.data as any).id,
    (first.body.data as any).id,
    '重复提交须幂等回同一箱行',
  );
  const detail = await this.client.wmsInboundDetailIn(inboundId, ctx.warehouseId);
  mustOk(detail, '重复提交后入库详情');
  assert.equal(
    (detail.body.data as any).lines[0].receivedQty,
    10,
    '重复提交不得重复增实收',
  );

  const conflict = await this.client.receiveBox(inboundId, mark, pid, 5, {
    boxBarcode: `R112-BOXBC-${RUN}`,
  });
  assert400(conflict, '同箱唛不同件数');

  const planned = await finishAndPutawayAll(this, ctx, inboundId);
  assert.equal(planned, 10, `上架计划应恰 10，实际 ${planned}`);
});

Then('认领校验查重语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const ctx = await buildIso(this, 'C');
  const track = `R112-CLM-${RUN}`;

  assert400(
    await this.client.createClaim({
      warehouseId: ctx.warehouseId,
      trackingNo: `${track}-PAST`,
      stagingLocationId: ctx.posLoc,
      expiryDate: warehouseDatePlus(-1),
    }),
    '认领失效日为过去',
  );
  assert400(
    await this.client.createClaim({
      warehouseId: ctx.warehouseId,
      trackingNo: `${track}-FAR`,
      stagingLocationId: ctx.posLoc,
      expiryDate: warehouseDatePlus(31),
    }),
    '认领失效日超 +30 天',
  );

  const created = await this.client.createClaim({
    warehouseId: ctx.warehouseId,
    trackingNo: track,
    stagingLocationId: ctx.posLoc,
  });
  mustOk(created, '建认领单');
  const claimId = (created.body.data as any).id as number;

  const dup = await this.client.createClaim({
    warehouseId: ctx.warehouseId,
    trackingNo: ` ${track.toLowerCase()} `,
    stagingLocationId: ctx.posLoc,
  });
  assert400(dup, '同仓同跟踪号活跃单重复建单');

  // 已过失效日（到期任务未跑）不可认领：REST 已不可直造过期单，
  // 回拨自建单失效日模拟时间流逝，认领拦截走 REST 断言。
  await backdateClaimExpiry(claimId, warehouseDatePlus(-1));
  const claimAttempt = await this.client.omsClaimParcel(A, claimId, CID);
  assert.ok(
    claimAttempt.status >= 400,
    `已过失效日认领应被拒，实际 ${claimAttempt.status}：${JSON.stringify(claimAttempt.body)}`,
  );
  const back = await this.client.getClaim(claimId);
  mustOk(back, '拒认领后认领单回读');
  assert.equal((back.body.data as any).status, 'PENDING_CLAIM', '被拒认领不得推进状态');
});

Then('换标累计语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const ctx = await buildIso(this, 'D');
  const pid = await buildProduct(this, `R112-SKU-D-${RUN}`);
  const created = await this.client.createReturnOrder(A, {
    type: 'BUYER',
    customerId: CID,
    warehouseId: ctx.warehouseId,
    trackingNo: `R112-RT-${RUN}-${++seq}`,
    fba: false,
    lines: [{ productId: pid, forecastQty: 6 }],
  });
  mustOk(created, '建退件单');
  const returnId = created.body.data.id as number;
  const lines = await this.client.omsReturnLines(A, returnId);
  mustOk(lines, '退件行');
  const lineId = (lines.body.data as any[])[0].id as number;
  mustOk(await this.client.registerReturnArrival(returnId), '登记到仓');
  mustOk(await this.client.countReturn(returnId, lineId, 6, 0), '清点正品 6');
  mustOk(await this.client.closeReturnCounting(returnId, true), '结束清点');

  const runRelabel = async (plannedQty: number) => {
    const rec = await this.client.createRelabelWork({
      returnOrderId: returnId,
      returnLineId: lineId,
      plannedQty,
      newFnsku: `R112-FNSKU-${RUN}`,
      newFnskuBarcode: `R112-FNSKUBC-${RUN}`,
    });
    mustOk(rec, `建换标作业计划 ${plannedQty}`);
    const id = (rec.body.data as any).id as number;
    mustOk(await this.client.startRelabel(id), '开始换标');
    mustOk(await this.client.pickRelabel(id), '换标拣货');
    mustOk(await this.client.completeRelabel(id, plannedQty), '完成换标');
    return id;
  };
  await runRelabel(4);

  // 累计 4 + 计划 3 = 7 > 清点正品 6
  assert400(
    await this.client.createRelabelWork({
      returnOrderId: returnId,
      returnLineId: lineId,
      plannedQty: 3,
      newFnsku: `R112-FNSKU-${RUN}`,
      newFnskuBarcode: `R112-FNSKUBC-${RUN}`,
    }),
    '换标累计超清点',
  );
  await runRelabel(2);
  // 累计已达清点数，再建任意计划均拒绝
  assert400(
    await this.client.createRelabelWork({
      returnOrderId: returnId,
      returnLineId: lineId,
      plannedQty: 1,
      newFnsku: `R112-FNSKU-${RUN}`,
      newFnskuBarcode: `R112-FNSKUBC-${RUN}`,
    }),
    '换标累计已达清点后再建',
  );
});

Then('截单收口语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const ctx = await buildIso(this, 'E');
  const pid = await buildProduct(this, `R112-SKU-E-${RUN}`);
  await stockPutaway(this, ctx, pid, 5);
  const created = await this.client.createOutboundOrderIn(A, CID, ctx.warehouseId, pid, 2);
  mustOk(created, '建出库单');
  const orderId = created.body.data.id as number;
  const submitted = await this.client.submitOutboundOrder(A, orderId);
  mustOk(submitted, '提交出库单');
  assert.equal((submitted.body.data as any).outcome, 'SUBMITTED', '出库单应成单');
  mustOk(await this.client.manualWave([orderId]), '建手动波次');

  const req = await this.client.requestInterception(orderId, 'R112 客户取消');
  mustOk(req, '发起截单');
  const requestId = (req.body.data as any).id as number;
  mustOk(await this.client.markAbnormalInWave(orderId), '波次内标记异常');
  const exc = await this.client.confirmAbnormal(orderId, 'R112 库位无货');
  mustOk(exc, '确认异常');
  const exceptionId = (exc.body.data as any).id as number;

  const blocked = await this.client.confirmInterception(requestId);
  assert.ok(
    blocked.status >= 400,
    `异常 OPEN 时确认截单应被拦，实际 ${blocked.status}：${JSON.stringify(blocked.body)}`,
  );

  mustOk(await this.client.disposeException(exceptionId, 'RELEASE_AND_CANCEL'), '异常处置释放取消');
  const queue = await this.client.interceptionQueue(ctx.warehouseId);
  mustOk(queue, '截单队列回读');
  assert.ok(
    !(queue.body.data as any[]).some((r) => Number(r.id) === requestId),
    '处置后截单队列不得残留孤儿截单单',
  );
  const view = await this.client.omsOrderView(A, orderId);
  mustOk(view, '出库单视图');
  const order = (view.body.data as any).order ?? view.body.data;
  assert.equal(order.interceptionStatus, 'NONE', `订单截单位应清零，实际 ${order.interceptionStatus}`);
});

Then('移库列表语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const ctx = await buildIso(this, 'F');
  const other = await buildIso(this, 'G');
  const pid = await buildProduct(this, `R112-SKU-F-${RUN}`);
  await stockPutaway(this, ctx, pid, 7);
  const stock = await this.client.locationStock(ctx.warehouseId, {
    customerId: CID,
    productId: pid,
    locationId: ctx.posLoc,
  });
  mustOk(stock, '源库位库存行');
  const rows = ((stock.body.data as any).items ?? stock.body.data) as any[];
  assert.ok(rows.length > 0, '源库位应有库存行');
  const created = await this.client.createTransfer(rows[0].id, ctx.posLoc2, 3, `R112-TF-${RUN}`);
  mustOk(created, '建移库单');
  const transferId = (created.body.data as any).id as number;
  assert.equal((created.body.data as any).status, 'IN_TRANSIT');

  const inTransit = await this.client.listTransfers(ctx.warehouseId, 'IN_TRANSIT');
  mustOk(inTransit, '本仓在途移库列表');
  assert.ok(
    (inTransit.body.data as any[]).some((t) => Number(t.id) === transferId),
    '在途移库单须可按仓列表找回',
  );
  const otherList = await this.client.listTransfers(other.warehouseId, 'IN_TRANSIT');
  mustOk(otherList, '他仓在途移库列表');
  assert.ok(
    !(otherList.body.data as any[]).some((t) => Number(t.id) === transferId),
    '他仓列表不得含本仓移库单',
  );

  mustOk(await this.client.completeTransfer(transferId), '完成移库');
  const afterTransit = await this.client.listTransfers(ctx.warehouseId, 'IN_TRANSIT');
  mustOk(afterTransit, '完成后在途列表');
  assert.ok(
    !(afterTransit.body.data as any[]).some((t) => Number(t.id) === transferId),
    '完成后不得仍在在途列表',
  );
  const all = await this.client.listTransfers(ctx.warehouseId);
  mustOk(all, '本仓移库全量列表');
  const mine = (all.body.data as any[]).find((t) => Number(t.id) === transferId);
  assert.ok(mine, '全量列表应含本移库单');
  assert.equal(mine.status, 'COMPLETED', `移库单状态应 COMPLETED，实际 ${mine.status}`);
});

Then('盘点范围冻结语义正确', { timeout: 240000 }, async function (this: FleexWorld) {
  const ctx = await buildIso(this, 'H');
  const pid = await buildProduct(this, `R112-SKU-H-${RUN}`);
  const otherPid = await buildProduct(this, `R112-SKU-H2-${RUN}`);
  await stockPutaway(this, ctx, pid, 10);

  // 产品范围盘点：同产品换库位新粒度行上架须冻结拦截，他产品放行
  const st1 = await this.client.startStocktakeIn(CID, ctx.warehouseId, 'PRODUCT', pid);
  mustOk(st1, '发起产品范围盘点');
  const st1Id = (st1.body.data as any).id as number;
  const inbound1 = await approvedInbound(this, ctx, pid, 5);
  mustOk(await this.client.receiveInbound(inbound1.inboundId, [{ lineId: inbound1.lineId, qty: 5 }]), '盘点中同产品收货');
  mustOk(await this.client.finishReceiving(inbound1.inboundId), '盘点中同产品结束收货');
  const pos1 = await this.client.putawayOrders(inbound1.inboundId);
  mustOk(pos1, '盘点中上架单');
  const po1 = (pos1.body.data as any[])[0];
  const lines1 = await this.client.putawayLines(po1.id);
  mustOk(lines1, '盘点中上架行');
  const blocked1 = await this.client.completePutawayLine(
    po1.id,
    (lines1.body.data as any[])[0].id,
    ctx.posLoc2,
    5,
  );
  assert.ok(
    blocked1.status >= 400,
    `产品范围盘点期间同产品换库位上架应被冻结拦截，实际 ${blocked1.status}：${JSON.stringify(blocked1.body)}`,
  );
  await stockPutaway(this, ctx, otherPid, 5);
  mustOk(await this.client.cancelStocktake(st1Id), '取消产品范围盘点');
  assert.equal(await completePutawayOrder(this, po1.id, ctx.posLoc2), 5, '解冻后被拦上架完成');

  // 库位范围盘点：新产品入该库位拦截、入他库位放行
  const pid3 = await buildProduct(this, `R112-SKU-H3-${RUN}`);
  const st2 = await this.client.startStocktakeIn(CID, ctx.warehouseId, 'LOCATION', undefined, ctx.posLoc);
  mustOk(st2, '发起库位范围盘点');
  const st2Id = (st2.body.data as any).id as number;
  const inbound2 = await approvedInbound(this, ctx, pid3, 4);
  mustOk(await this.client.receiveInbound(inbound2.inboundId, [{ lineId: inbound2.lineId, qty: 4 }]), '库位盘点中新产品收货');
  mustOk(await this.client.finishReceiving(inbound2.inboundId), '库位盘点中新产品结束收货');
  const pos2 = await this.client.putawayOrders(inbound2.inboundId);
  mustOk(pos2, '库位盘点中上架单');
  const po2 = (pos2.body.data as any[])[0];
  const lines2 = await this.client.putawayLines(po2.id);
  mustOk(lines2, '库位盘点中上架行');
  const blocked2 = await this.client.completePutawayLine(
    po2.id,
    (lines2.body.data as any[])[0].id,
    ctx.posLoc,
    4,
  );
  assert.ok(
    blocked2.status >= 400,
    `库位范围盘点期间新产品入该库位应被冻结拦截，实际 ${blocked2.status}：${JSON.stringify(blocked2.body)}`,
  );
  assert.equal(
    await completePutawayOrder(this, po2.id, ctx.posLoc2),
    4,
    '库位盘点期间入他库位放行',
  );
  mustOk(await this.client.cancelStocktake(st2Id), '取消库位范围盘点');
});

async function dashboardSettledUsd(world: FleexWorld): Promise<number> {
  const res = await world.client.request(
    'GET',
    '/api/omp/dashboard/values?keys=fee_settled_by_currency',
    undefined,
    await employeeToken(),
  );
  mustOk(res, 'OMP 看板已结算');
  const value = ((res.body.data as any).values as any[]).find(
    (v) => v.key === 'fee_settled_by_currency',
  );
  assert.ok(value, '看板应含 fee_settled_by_currency');
  const row = ((value.valuesByCurrency ?? []) as any[]).find((r) => r.currency === 'USD');
  return row ? Number(row.amount) : 0;
}

Then('币种看板语义正确', { timeout: 240000 }, async function (this: FleexWorld) {
  // 仓库/方案币种小写带空格规范化（buildIso 内断言 USD 落库）
  const ctx = await buildIso(this, 'I', { plan: true, currency: ' usd ' });

  // 授信 usd → USD 同一行覆盖不拆行（隔离客户）
  const admin = `r112adm${RUN.toLowerCase()}`;
  const cust = await this.client.createCustomer({
    name: `R112隔离客户-${RUN}`,
    adminAccount: admin,
    adminPassword: DEMO_CREDENTIALS.omsPassword,
    email: `${admin}@example.com`,
    phone: '13900000000',
    overseasWarehouseCustomer: true,
    usableWarehouseIds: [ctx.warehouseId],
  });
  mustOk(cust, '建 R112 隔离客户');
  const custId = (cust.body.data as any).id as number;
  mustOk(await this.client.setCustomerStatus(custId, 'ACTIVE'), '激活隔离客户');
  mustOk(
    await this.client.setCreditLimit(custId, { currency: 'usd', limitAmount: 500 }),
    '设 usd 授信',
  );
  mustOk(
    await this.client.setCreditLimit(custId, { currency: 'USD', limitAmount: 800 }),
    '设 USD 授信覆盖',
  );
  const limits = await this.client.getCreditLimits(custId);
  mustOk(limits, '授信列表回读');
  const rows = limits.body.data as any[];
  assert.equal(rows.length, 1, `授信 usd/USD 不得拆两行，实际 ${JSON.stringify(rows)}`);
  assert.equal(rows[0].currency, 'USD');
  approx(rows[0].limitAmount, 800, '授信覆盖后额度');

  // 看板参数校验：非法保存 400、合法 windowDays 保存回读，终恢复原配置
  const token = await employeeToken();
  const before = await this.client.request('GET', '/api/omp/dashboard/config', undefined, token);
  mustOk(before, '读 OMP 看板配置');
  const defaultItems = before.body.data.items as any[];
  try {
    for (const [label, items] of [
      ['负 windowDays', [{ key: 'inventory_turnover_rate', visible: true, sortOrder: 1, params: { windowDays: -1 } }]],
      ['未知参数', [{ key: 'inventory_turnover_rate', visible: true, sortOrder: 1, params: { bogusParam: 1 } }]],
      ['非法 feeCaliber', [{ key: 'fee_incurred_by_currency', visible: true, sortOrder: 1, params: { feeCaliber: 'MAYBE' } }]],
      ['windowDays 超界', [{ key: 'outbound_deducted_qty', visible: true, sortOrder: 1, params: { windowDays: 367 } }]],
    ] as Array<[string, unknown]>) {
      const res = await this.client.request(
        'PUT',
        '/api/omp/dashboard/config',
        { items },
        token,
      );
      assert400(res, `看板参数 ${label}`);
    }
    const okPut = await this.client.request(
      'PUT',
      '/api/omp/dashboard/config',
      { items: [{ key: 'outbound_deducted_qty', visible: true, sortOrder: 1, params: { windowDays: 30 } }] },
      token,
    );
    mustOk(okPut, '保存合法 windowDays');
    const back = await this.client.request('GET', '/api/omp/dashboard/config', undefined, token);
    mustOk(back, '回读看板配置');
    const item = (back.body.data.items as any[]).find((i) => i.key === 'outbound_deducted_qty');
    assert.equal(item?.params?.windowDays, 30, 'windowDays 应持久回读 30');
  } finally {
    await this.client.request('PUT', '/api/omp/dashboard/config', { items: defaultItems }, token);
  }

  // 已结算含手动调整：入库 5 件费 2.5，调整 +12.5 后出账，
  // 看板已结算 USD 增额恰 15（账单总额口径，非计费时点 2.5）
  const pid = await buildProduct(this, `R112-SKU-I-${RUN}`);
  const settledBefore = await dashboardSettledUsd(this);
  const inboundId = await stockPutaway(this, ctx, pid, 5);
  const list = await this.client.feeDocuments(CID);
  mustOk(list, '费用单列表');
  const doc = (list.body.data as any[]).find(
    (d) => d.sourceType === 'INBOUND' && Number(d.sourceId) === inboundId,
  );
  assert.ok(doc, '应有本入库费用单');
  approx(doc.totalAmount, 2.5, '调整前入库费（5 件×0.5）');
  mustOk(
    await this.client.adjustFeeDocument(doc.id, { name: `R112手动调整-${RUN}`, amount: 12.5 }),
    '费用单手动调整 +12.5',
  );
  const bill = await this.client.createBill(CID, [doc.id]);
  mustOk(bill, '生成账单出账');
  approx((bill.body.data as any).totalAmount, 15, '账单总额含手动调整');
  const settledAfter = await dashboardSettledUsd(this);
  approx(settledAfter - settledBefore, 15, '看板已结算增额含手动调整');
});
