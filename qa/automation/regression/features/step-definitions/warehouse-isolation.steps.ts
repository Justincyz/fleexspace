import { When, Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { omsToken } from '../../../lib/auth';
import { trustDeviceForAccountId, deleteTrustedDeviceFixture } from '../../../lib/db';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 43 轮 · WMS 仓库隔离六面 + 转运建单门授权矩阵转化 step 定义。
 * 依据：backend/README §68 + frontend/README §47/§48/§49（细节与夹具
 * 登记见 feature 文件头）。断言口径：两仓均为场景自建隔离仓、列表
 * 空集起步，故各面以「恰 1 条且为本仓单据」绝对口径钉两仓互斥；
 * 跨仓详情读逐字钉服务层 NOT_FOUND 原文（InboundQueryService /
 * TransshipmentService.getViewForWarehouse 实读）。建单门矩阵以服务
 * 端装配面（/api/oms/auth/me 权限集 + /api/oms/auth/menus 装配集）
 * 为黑盒落点——门本体是前端对装配集的谓词（frontend §47），REST
 * 侧断「授权集差异 → 装配集差异」即其黑盒可达全集。
 */
const seed = loadSeedEnv();
const A = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;
const DEVICE = seed.OMS_DEVICE_ID || 'dev-automation-device';
const SUB_PW = 'R43Sub!2345';
const RUN = Date.now().toString(36).toUpperCase();

type Wh = { id: number; locationId: number };

function whOf(world: FleexWorld, which: '甲' | '乙'): Wh {
  const wh = which === '甲' ? world.r43WhA : world.r43WhB;
  assert.ok(wh, `应先自建隔离仓${which}`);
  return wh!;
}

function rowsOf(data: unknown): any[] {
  if (Array.isArray(data)) return data;
  const items = (data as any)?.items;
  assert.ok(Array.isArray(items), `列表响应应为数组或分页形，实际 ${JSON.stringify(data)}`);
  return items;
}

// ------------------------------------------------------------ 两仓造景

let whSeq = 0;

async function buildWarehouse(world: FleexWorld, tag: '甲' | '乙'): Promise<Wh> {
  // RUN 为模块加载时刻、同轮多场景共用，仓编码须再加进程内序号逐次唯一
  // （同第 41 轮子账号命名教训：仅 RUN 后缀会同轮重名 409）。
  whSeq += 1;
  const code = `R43${tag === '甲' ? 'A' : 'B'}${RUN}${whSeq}`;
  const w = await world.client.createWarehouse({
    code,
    name: `第43轮隔离仓${tag} ${code}`,
    currency: 'USD',
    timezone: 'America/Los_Angeles',
    address: '1 Auto Way',
  });
  mustOk(w, `建隔离仓${tag}`);
  const warehouseId = (w.body.data as any).id as number;
  const z = await world.client.createZone(warehouseId, `${code}-ZP`, 'POSITIVE');
  mustOk(z, `建隔离仓${tag}正品库区`);
  const loc = await world.client.createLocation((z.body.data as any).id, `${code}-KW01`);
  mustOk(loc, `建隔离仓${tag}库位`);
  return { id: warehouseId, locationId: (loc.body.data as any).id as number };
}

When('本场景自建隔离仓甲与隔离仓乙', async function (this: FleexWorld) {
  this.r43WhA = await buildWarehouse(this, '甲');
  this.r43WhB = await buildWarehouse(this, '乙');
});

// ------------------------------------------------------------ 换标面

/** 指定仓退件全链至换标作业建立：建退件单 → 行 → 到仓 → 清点 → 关清点 → 建作业。 */
async function relabelIn(
  world: FleexWorld,
  wh: Wh,
  tracking: string,
  counted: number,
  planned: number,
): Promise<number> {
  assert.ok(world.r43ProductId ?? world.wp03ProductId, '应先新建场景产品');
  const productId = (world.r43ProductId ?? world.wp03ProductId)!;
  const res = await world.client.createReturnOrder(A, {
    type: 'BUYER',
    customerId: CID,
    warehouseId: wh.id,
    trackingNo: tracking,
    fba: false,
    lines: [{ productId, forecastQty: counted }],
  });
  mustOk(res, '建退件单');
  const returnId = (res.body.data as any).id as number;
  const lines = await world.client.omsReturnLines(A, returnId);
  mustOk(lines, '退件行回读');
  const lineId = (lines.body.data as any[])[0].id as number;
  mustOk(await world.client.registerReturnArrival(returnId), '登记到仓');
  mustOk(await world.client.countReturn(returnId, lineId, counted, 0), '清点正品');
  mustOk(await world.client.closeReturnCounting(returnId, true), '关闭清点');
  const rec = await world.client.createRelabelWork({
    returnOrderId: returnId,
    returnLineId: lineId,
    plannedQty: planned,
    newFnsku: 'R43-NEW-FNSKU',
    newFnskuBarcode: 'R43-NEW-BC',
  });
  mustOk(rec, '建立换标作业');
  return (rec.body.data as any).id as number;
}

When(
  '甲仓为场景产品建买家退件单、清点正品 {int} 件并建立换标作业，计划 {int} 件',
  async function (this: FleexWorld, counted: number, planned: number) {
    this.r43RelabelA = await relabelIn(this, whOf(this, '甲'), `R43-TRK-A-${RUN}`, counted, planned);
  },
);

When(
  '乙仓为场景产品建买家退件单、清点正品 {int} 件并建立换标作业，计划 {int} 件，且推进至处理中',
  async function (this: FleexWorld, counted: number, planned: number) {
    this.r43RelabelB = await relabelIn(this, whOf(this, '乙'), `R43-TRK-B-${RUN}`, counted, planned);
    mustOk(await this.client.startRelabel(this.r43RelabelB), '乙仓作业开始处理');
    mustOk(await this.client.pickRelabel(this.r43RelabelB), '乙仓作业拣货确认');
  },
);

Then(
  '甲仓换标队列恰 1 条且为甲仓作业，乙仓换标队列恰 1 条且为乙仓作业',
  async function (this: FleexWorld) {
    const qa = await this.client.relabelQueue(whOf(this, '甲').id);
    mustOk(qa, '甲仓换标队列');
    const rowsA = rowsOf(qa.body.data);
    assert.equal(rowsA.length, 1, `甲仓队列应恰 1 条，实际 ${rowsA.length}`);
    assert.equal(rowsA[0].id, this.r43RelabelA, '甲仓队列唯一行应为甲仓作业');
    const qb = await this.client.relabelQueue(whOf(this, '乙').id);
    mustOk(qb, '乙仓换标队列');
    const rowsB = rowsOf(qb.body.data);
    assert.equal(rowsB.length, 1, `乙仓队列应恰 1 条，实际 ${rowsB.length}`);
    assert.equal(rowsB[0].id, this.r43RelabelB, '乙仓队列唯一行应为乙仓作业');
  },
);

Then(
  '甲仓换标队列 PENDING 页签含甲仓作业、PROCESSING 页签为空',
  async function (this: FleexWorld) {
    const wh = whOf(this, '甲');
    const pend = await this.client.relabelQueue(wh.id, 'PENDING');
    mustOk(pend, '甲仓 PENDING 页签');
    assert.ok(
      rowsOf(pend.body.data).some((r) => r.id === this.r43RelabelA),
      '甲仓 PENDING 页签应含甲仓作业',
    );
    const proc = await this.client.relabelQueue(wh.id, 'PROCESSING');
    mustOk(proc, '甲仓 PROCESSING 页签');
    assert.equal(rowsOf(proc.body.data).length, 0, '甲仓 PROCESSING 页签应为空（乙仓作业不得串入）');
  },
);

Then(
  '乙仓换标队列 PROCESSING 页签含乙仓作业、PENDING 页签为空',
  async function (this: FleexWorld) {
    const wh = whOf(this, '乙');
    const proc = await this.client.relabelQueue(wh.id, 'PROCESSING');
    mustOk(proc, '乙仓 PROCESSING 页签');
    assert.ok(
      rowsOf(proc.body.data).some((r) => r.id === this.r43RelabelB),
      '乙仓 PROCESSING 页签应含乙仓作业',
    );
    const pend = await this.client.relabelQueue(wh.id, 'PENDING');
    mustOk(pend, '乙仓 PENDING 页签');
    assert.equal(rowsOf(pend.body.data).length, 0, '乙仓 PENDING 页签应为空（甲仓作业不得串入）');
  },
);

// ------------------------------------------------------------ 入库面

async function inboundSubmitted(world: FleexWorld, wh: Wh, tracking: string): Promise<number> {
  const productId = (world.r43ProductId ?? world.wp03ProductId)!;
  assert.ok(productId, '应先新建场景产品');
  const created = await world.client.createInboundOrder(A, {
    customerId: CID,
    warehouseId: wh.id,
    arrivalType: 'CARTON',
    trackingNo: tracking,
    lines: [{ productId, forecastQty: 6 }],
  });
  mustOk(created, '建入库单');
  const id = (created.body.data as any).id as number;
  mustOk(await world.client.submitInboundOrder(A, id), '提交入库单');
  return id;
}

When('甲仓建入库单并提交，乙仓建入库单并提交', async function (this: FleexWorld) {
  this.r43InboundA = await inboundSubmitted(this, whOf(this, '甲'), `R43-IN-A-${RUN}`);
  this.r43InboundB = await inboundSubmitted(this, whOf(this, '乙'), `R43-IN-B-${RUN}`);
});

Then(
  '甲仓入库列表恰 1 条且为甲仓入库单，乙仓入库列表恰 1 条且为乙仓入库单',
  async function (this: FleexWorld) {
    const la = await this.client.wmsInboundList(whOf(this, '甲').id);
    mustOk(la, '甲仓入库列表');
    const rowsA = rowsOf(la.body.data);
    assert.equal(rowsA.length, 1, `甲仓入库列表应恰 1 条，实际 ${rowsA.length}`);
    assert.equal(rowsA[0].id, this.r43InboundA, '甲仓列表唯一行应为甲仓入库单');
    const lb = await this.client.wmsInboundList(whOf(this, '乙').id);
    mustOk(lb, '乙仓入库列表');
    const rowsB = rowsOf(lb.body.data);
    assert.equal(rowsB.length, 1, `乙仓入库列表应恰 1 条，实际 ${rowsB.length}`);
    assert.equal(rowsB[0].id, this.r43InboundB, '乙仓列表唯一行应为乙仓入库单');
  },
);

When('以甲仓维度读取乙仓入库单详情', async function (this: FleexWorld) {
  this.r43Attempt = await this.client.wmsInboundDetailIn(this.r43InboundB!, whOf(this, '甲').id);
});

When('以乙仓维度读取乙仓入库单详情', async function (this: FleexWorld) {
  this.r43Attempt = await this.client.wmsInboundDetailIn(this.r43InboundB!, whOf(this, '乙').id);
});

Then('跨仓详情尝试成功且单据为乙仓入库单', function (this: FleexWorld) {
  const att = this.r43Attempt;
  assert.ok(att, '应先有一次详情读尝试');
  assert.equal(att.status, 200, `本仓详情读应成功，实际 ${att.status}：${JSON.stringify(att.body)}`);
  assert.equal((att.body.data as any)?.order?.id, this.r43InboundB, '详情单据应为乙仓入库单');
});

// ------------------------------------------------------------ 出库队列 + 库存汇总

/** 指定仓入库上架全程（预报 → 提交 → 审核 → 收货 → 结束收货 → 上架本仓库位）。 */
async function putawayIn(world: FleexWorld, wh: Wh, qty: number, tracking: string) {
  const productId = (world.r43ProductId ?? world.wp03ProductId)!;
  const created = await world.client.createInboundOrder(A, {
    customerId: CID,
    warehouseId: wh.id,
    arrivalType: 'CARTON',
    trackingNo: tracking,
    lines: [{ productId, forecastQty: qty }],
  });
  mustOk(created, '建入库单（上架造景）');
  const inboundId = (created.body.data as any).id as number;
  mustOk(await world.client.submitInboundOrder(A, inboundId), '提交入库单');
  mustOk(await world.client.approveInbound(inboundId), '审核入库单');
  const detail = await world.client.wmsInboundDetailIn(inboundId, wh.id);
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
        mustOk(
          await world.client.completePutawayLine(po.id, line.id, wh.locationId, rest),
          '完成上架',
        );
      }
    }
  }
}

async function outboundSubmitted(world: FleexWorld, wh: Wh, qty: number): Promise<number> {
  const productId = (world.r43ProductId ?? world.wp03ProductId)!;
  const created = await world.client.createOutboundOrderIn(A, CID, wh.id, productId, qty);
  mustOk(created, '建出库单');
  const id = (created.body.data as any).id as number;
  mustOk(await world.client.submitOutboundOrder(A, id), '提交出库单');
  return id;
}

When(
  '甲仓入库上架 {int} 件并提交出库单 {int} 件，乙仓入库上架 {int} 件并提交出库单 {int} 件',
  async function (this: FleexWorld, qtyA: number, outA: number, qtyB: number, outB: number) {
    const whA = whOf(this, '甲');
    const whB = whOf(this, '乙');
    await putawayIn(this, whA, qtyA, `R43-PUT-A-${RUN}`);
    this.r43OutboundA = await outboundSubmitted(this, whA, outA);
    await putawayIn(this, whB, qtyB, `R43-PUT-B-${RUN}`);
    this.r43OutboundB = await outboundSubmitted(this, whB, outB);
  },
);

Then(
  '甲仓出库处理队列恰 1 条且为甲仓出库单，乙仓出库处理队列恰 1 条且为乙仓出库单',
  async function (this: FleexWorld) {
    const qa = await this.client.processingQueueIn(whOf(this, '甲').id);
    mustOk(qa, '甲仓出库处理队列');
    const rowsA = rowsOf(qa.body.data);
    assert.equal(rowsA.length, 1, `甲仓处理队列应恰 1 条，实际 ${rowsA.length}`);
    assert.equal(rowsA[0].order?.id, this.r43OutboundA, '甲仓队列唯一行应为甲仓出库单');
    const qb = await this.client.processingQueueIn(whOf(this, '乙').id);
    mustOk(qb, '乙仓出库处理队列');
    const rowsB = rowsOf(qb.body.data);
    assert.equal(rowsB.length, 1, `乙仓处理队列应恰 1 条，实际 ${rowsB.length}`);
    assert.equal(rowsB[0].order?.id, this.r43OutboundB, '乙仓队列唯一行应为乙仓出库单');
  },
);

Then(
  '甲仓场景产品库存汇总总量 {int}、可用 {int}、锁定 {int}',
  async function (this: FleexWorld, total: number, available: number, locked: number) {
    const res = await this.client.stockSummaryIn(CID, whOf(this, '甲').id, (this.r43ProductId ?? this.wp03ProductId)!);
    mustOk(res, '甲仓库存汇总');
    const d = res.body.data as any;
    assert.equal(d.total, total, `甲仓总量实际 ${d.total}`);
    assert.equal(d.available, available, `甲仓可用实际 ${d.available}`);
    assert.equal(d.locked, locked, `甲仓锁定实际 ${d.locked}`);
  },
);

Then(
  '乙仓场景产品库存汇总总量 {int}、可用 {int}、锁定 {int}',
  async function (this: FleexWorld, total: number, available: number, locked: number) {
    const res = await this.client.stockSummaryIn(CID, whOf(this, '乙').id, (this.r43ProductId ?? this.wp03ProductId)!);
    mustOk(res, '乙仓库存汇总');
    const d = res.body.data as any;
    assert.equal(d.total, total, `乙仓总量实际 ${d.total}`);
    assert.equal(d.available, available, `乙仓可用实际 ${d.available}`);
    assert.equal(d.locked, locked, `乙仓锁定实际 ${d.locked}`);
  },
);

// ------------------------------------------------------------ 异常件面

async function registerExcIn(world: FleexWorld, wh: Wh, tracking: string): Promise<number> {
  const productId = seed.PRODUCT_ID_SKU;
  const res = await world.client.registerExceptionParcel({
    warehouseId: wh.id,
    type: 'DAMAGED',
    trackingNo: tracking,
    customerId: CID,
    productId,
    qty: 1,
    locationId: wh.locationId,
    remark: '第 43 轮仓库隔离转化造景',
  });
  mustOk(res, '登记异常件');
  return (res.body.data as any).id as number;
}

When('甲仓登记破损异常件 1 件，乙仓登记破损异常件 1 件', async function (this: FleexWorld) {
  this.r43ExcA = await registerExcIn(this, whOf(this, '甲'), `R43-EXC-A-${RUN}`);
  this.r43ExcB = await registerExcIn(this, whOf(this, '乙'), `R43-EXC-B-${RUN}`);
});

Then(
  '甲仓异常件队列恰 1 条且为甲仓异常件，乙仓异常件队列恰 1 条且为乙仓异常件',
  async function (this: FleexWorld) {
    // 队列行为统一队列 QueueItem 形（source/sourceId 寻址，无顶层 id 字段，
    // ExceptionParcelService.QueueItem 实读）：现场异常件以 sourceId = 登记回 id 钉。
    const qa = await this.client.exceptionParcelQueue(whOf(this, '甲').id);
    mustOk(qa, '甲仓异常件队列');
    const rowsA = rowsOf(qa.body.data);
    assert.equal(rowsA.length, 1, `甲仓异常件队列应恰 1 条，实际 ${rowsA.length}`);
    assert.equal(rowsA[0].sourceId, this.r43ExcA, '甲仓队列唯一行应为甲仓异常件');
    assert.equal(rowsA[0].trackingNo, `R43-EXC-A-${RUN}`, '甲仓队列行跟踪号应为甲仓登记件');
    const qb = await this.client.exceptionParcelQueue(whOf(this, '乙').id);
    mustOk(qb, '乙仓异常件队列');
    const rowsB = rowsOf(qb.body.data);
    assert.equal(rowsB.length, 1, `乙仓异常件队列应恰 1 条，实际 ${rowsB.length}`);
    assert.equal(rowsB[0].sourceId, this.r43ExcB, '乙仓队列唯一行应为乙仓异常件');
    assert.equal(rowsB[0].trackingNo, `R43-EXC-B-${RUN}`, '乙仓队列行跟踪号应为乙仓登记件');
  },
);

// ------------------------------------------------------------ 转运面

async function transshipmentIn(world: FleexWorld, wh: Wh): Promise<number> {
  const created = await world.client.createTransshipmentOrder(A, {
    customerId: CID,
    warehouseId: wh.id,
    destinationType: 'OTHER',
    attachmentCount: 0,
    lines: [{ productId: seed.PRODUCT_ID_SKU, boxWeightsKg: [2] }],
  });
  mustOk(created, '建转运单');
  return (created.body.data as any).id as number;
}

When('甲仓建转运单，乙仓建转运单', async function (this: FleexWorld) {
  this.r43TransA = await transshipmentIn(this, whOf(this, '甲'));
  this.r43TransB = await transshipmentIn(this, whOf(this, '乙'));
});

Then(
  '甲仓转运台账恰 1 条且为甲仓转运单，乙仓转运台账恰 1 条且为乙仓转运单',
  async function (this: FleexWorld) {
    const la = await this.client.wmsTransshipmentList(whOf(this, '甲').id);
    mustOk(la, '甲仓转运台账');
    const rowsA = rowsOf(la.body.data);
    assert.equal(rowsA.length, 1, `甲仓转运台账应恰 1 条，实际 ${rowsA.length}`);
    assert.equal(rowsA[0].id, this.r43TransA, '甲仓台账唯一行应为甲仓转运单');
    const lb = await this.client.wmsTransshipmentList(whOf(this, '乙').id);
    mustOk(lb, '乙仓转运台账');
    const rowsB = rowsOf(lb.body.data);
    assert.equal(rowsB.length, 1, `乙仓转运台账应恰 1 条，实际 ${rowsB.length}`);
    assert.equal(rowsB[0].id, this.r43TransB, '乙仓台账唯一行应为乙仓转运单');
  },
);

When('以甲仓维度读取乙仓转运单详情', async function (this: FleexWorld) {
  this.r43Attempt = await this.client.wmsTransshipmentViewIn(this.r43TransB!, whOf(this, '甲').id);
});

When('以乙仓维度读取乙仓转运单详情', async function (this: FleexWorld) {
  this.r43Attempt = await this.client.wmsTransshipmentViewIn(this.r43TransB!, whOf(this, '乙').id);
});

Then('跨仓详情尝试成功且单据为乙仓转运单', function (this: FleexWorld) {
  const att = this.r43Attempt;
  assert.ok(att, '应先有一次详情读尝试');
  assert.equal(att.status, 200, `本仓详情读应成功，实际 ${att.status}：${JSON.stringify(att.body)}`);
  assert.equal((att.body.data as any)?.order?.id, this.r43TransB, '详情单据应为乙仓转运单');
});

// ------------------------------------------------------------ 跨仓守卫断言（共用）

Then(
  '跨仓详情尝试被以 {int} 与错误码 {string} 拒绝，文案含 {string}',
  function (this: FleexWorld, status: number, code: string, fragment: string) {
    const att = this.r43Attempt;
    assert.ok(att, '应先有一次跨仓详情读尝试');
    assert.equal(att.status, status, `HTTP 实际 ${att.status}：${JSON.stringify(att.body)}`);
    assert.equal((att.body as any).code, code, `错误码实际 ${(att.body as any).code}`);
    assert.ok(
      String((att.body as any).message ?? '').includes(fragment),
      `文案应含「${fragment}」，实际 ${(att.body as any).message}`,
    );
  },
);

// ------------------------------------------------------------ 转运建单门授权矩阵

let subSeq = 0;

function collectMenuCodes(nodes: any[]): string[] {
  const out: string[] = [];
  for (const n of nodes ?? []) {
    out.push(n.code as string);
    out.push(...collectMenuCodes(n.children ?? []));
  }
  return out;
}

async function loadAssembly(world: FleexWorld, token: string) {
  const me = await world.client.omsMeWithToken(token);
  mustOk(me, '/me 装配回读');
  const menus = await world.client.omsMenusWithToken(token);
  mustOk(menus, '菜单装配回读');
  return {
    me: me.body.data as any,
    menuCodes: collectMenuCodes((menus.body.data as any)?.menus ?? []),
  };
}

When(
  '为客户一建门矩阵子账号 {string} 并登录，角色菜单权限为 {string}',
  { timeout: 120000 },
  async function (this: FleexWorld, alias: string, grants: string) {
    subSeq += 1;
    const roleRes = await this.client.omsCreateRole(A, {
      name: `R43门矩阵角色-${RUN}-${subSeq}`,
      menuPermissions: [grants],
    });
    mustOk(roleRes, '建 OMS 角色（门矩阵用）');
    const roleId = (roleRes.body.data as any).id as number;
    const account = `r43sub${RUN.toLowerCase()}${subSeq}`;
    const accRes = await this.client.omsCreateAccount(A, {
      account,
      password: SUB_PW,
      omsRoleId: roleId,
      email: `${account}@example.com`,
    });
    mustOk(accRes, '建客户一子账号');
    const accountId = (accRes.body.data as any).id as number;
    // 设备信任夹具：REST 建号不在种子信任名单（见 feature 头登记）
    await trustDeviceForAccountId({ tenantId: seed.TENANT_ID, accountId, deviceId: DEVICE });
    this.r43TrustedAccountIds.push(accountId);
    const login = await this.client.omsLoginWithPassword(account, SUB_PW, DEVICE);
    mustOk(login, '子账号登录');
    const data = login.body.data as any;
    assert.equal(data?.stage, 'SUCCESS', `子账号登录应直达 SUCCESS，实际 ${JSON.stringify(data)}`);
    const token = data.token as string;
    const asm = await loadAssembly(this, token);
    this.r43Subs[alias] = { account, token, me: asm.me, menuCodes: asm.menuCodes };
  },
);

Then('客户一管理员装配菜单集含转运节点', async function (this: FleexWorld) {
  const asm = await loadAssembly(this, await omsToken(A));
  assert.equal(asm.me?.type, 'ADMIN', `管理员 /me type 实际 ${asm.me?.type}`);
  assert.ok(
    asm.menuCodes.includes('oms.transshipment'),
    `管理员装配集应直通含转运节点，实际 ${JSON.stringify(asm.menuCodes)}`,
  );
});

Then(
  '子账号 {string} 的 \\/me 权限集为 {string} 且装配菜单集含转运节点',
  function (this: FleexWorld, alias: string, grants: string) {
    const sub = this.r43Subs[alias];
    assert.ok(sub, `应先建门矩阵子账号「${alias}」`);
    assert.deepEqual(
      [...(sub.me?.permissions ?? [])].sort(),
      [grants],
      `「${alias}」/me 权限集实际 ${JSON.stringify(sub.me?.permissions)}`,
    );
    assert.ok(
      (sub.menuCodes ?? []).includes('oms.transshipment'),
      `「${alias}」装配集应含转运节点（建单门开），实际 ${JSON.stringify(sub.menuCodes)}`,
    );
  },
);

Then(
  '子账号 {string} 的 \\/me 权限集为 {string} 且装配菜单集不含转运节点',
  function (this: FleexWorld, alias: string, grants: string) {
    const sub = this.r43Subs[alias];
    assert.ok(sub, `应先建门矩阵子账号「${alias}」`);
    assert.deepEqual(
      [...(sub.me?.permissions ?? [])].sort(),
      [grants],
      `「${alias}」/me 权限集实际 ${JSON.stringify(sub.me?.permissions)}`,
    );
    assert.ok(
      !(sub.menuCodes ?? []).includes('oms.transshipment'),
      `「${alias}」装配集不应含转运节点（建单门关），实际 ${JSON.stringify(sub.menuCodes)}`,
    );
  },
);

Then(
  '子账号 {string} 的装配菜单集恰为首页与库存子树',
  function (this: FleexWorld, alias: string) {
    const sub = this.r43Subs[alias];
    assert.ok(sub, `应先建门矩阵子账号「${alias}」`);
    assert.deepEqual(
      [...(sub.menuCodes ?? [])].sort(),
      ['oms.home', 'oms.inventory', 'oms.inventory.products'].sort(),
      `「${alias}」装配集实际 ${JSON.stringify(sub.menuCodes)}`,
    );
  },
);

// ------------------------------------------------------------ 清理

After({ tags: '@warehouse-isolation', timeout: 60_000 }, async function (this: FleexWorld) {
  // 设备信任夹具行逐条删除（子账号/角色为留存配置，同第 41 轮口径不回滚）。
  for (const accountId of this.r43TrustedAccountIds) {
    try {
      await deleteTrustedDeviceFixture(accountId);
    } catch {
      // 清理尽力而为：单条失败不掩盖场景断言结果
    }
  }
  // 未完成的换标记录会挡住其退件行上架：一律推进至 COMPLETED（实际 0 件）出清。
  for (const id of [this.r43RelabelA, this.r43RelabelB]) {
    if (!id) continue;
    try {
      const detail = await this.client.relabelDetail(id);
      let status = (detail.body.data as any)?.status as string;
      if (status === 'PENDING') {
        await this.client.startRelabel(id);
        status = 'TO_PICK';
      }
      if (status === 'TO_PICK') {
        await this.client.pickRelabel(id);
        status = 'PROCESSING';
      }
      if (status === 'PROCESSING') {
        await this.client.completeRelabel(id, 0);
      }
    } catch {
      // 清理尽力而为
    }
  }
});
