import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import type { FleexWorld } from '../support/world';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import { mustOk } from './wp07.steps';

/**
 * 第 107 轮 · 深挖十二轮黑盒（backend/README §137）。
 * 造景全走 REST：隔离仓（正品/次品区位）+ 隔离方案 + 场景产品
 * （10×10×10cm = 0.001 CBM/件）；正品散件入库上架、整箱入库
 * 上架（只入箱库存）、退件清点次品处置入次品区，三类库存各
 * 10 件同仓同客户。仓租日结取次日（批次日=上架日，库龄档
 * 1 天起命中），费率全月 1.0 自设输入，金额逐额断言为场景
 * 内定量（非黄金值）。配置边界逐项 400 + 不落库回读。平台
 * 异常落点以未授权 Shopify 连接手动拉单整轮失败触发（同第
 * 64 轮守卫面），异常队列按店铺标识圈定、同因去重计数。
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
function allMonths(rate: number): Record<string, number> {
  const out: Record<string, number> = {};
  for (let m = 1; m <= 12; m++) out[String(m)] = rate;
  return out;
}
function approx(actual: unknown, expected: number, what: string) {
  assert.ok(
    Math.abs(Number(actual) - expected) < 1e-9,
    `${what}应为 ${expected}，实际 ${actual}`,
  );
}

interface IsoCtx {
  warehouseId: number;
  posLoc: number;
  defLoc: number;
  planId: number;
}

async function buildIso(world: FleexWorld, tag: string): Promise<IsoCtx> {
  seq += 1;
  const code = `R107${tag}${RUN}${seq}`;
  const w = await world.client.createWarehouse({
    code,
    name: `R107 隔离仓 ${code}`,
    currency: 'USD',
    timezone: 'America/Los_Angeles',
    address: '1 Auto Way',
  });
  mustOk(w, '建 R107 隔离仓');
  const warehouseId = w.body.data.id as number;
  const zp = await world.client.createZone(warehouseId, `${code}-ZP`, 'POSITIVE');
  mustOk(zp, '建正品区');
  const lp = await world.client.createLocation(zp.body.data.id, `${code}-KW01`);
  mustOk(lp, '建正品位');
  const zd = await world.client.createZone(warehouseId, `${code}-ZD`, 'DEFECTIVE');
  mustOk(zd, '建次品区');
  const ld = await world.client.createLocation(zd.body.data.id, `${code}-KW02`);
  mustOk(ld, '建次品位');
  const plan = await world.client.createPricingPlan({
    code: `QS-R107-${tag}-${RUN}-${seq}`,
    name: `R107 方案 ${tag}`,
    type: 'RECEIVABLE',
    customerId: CID,
    warehouseId,
    currency: 'USD',
    validFrom: daysFromNow(-1),
    validTo: daysFromNow(30),
  });
  mustOk(plan, '建 R107 方案');
  const planId = plan.body.data.id as number;
  mustOk(await world.client.approvePricingPlan(planId), '审核 R107 方案');
  return { warehouseId, posLoc: lp.body.data.id, defLoc: ld.body.data.id, planId };
}

async function buildProduct(world: FleexWorld, sku: string): Promise<number> {
  const dims = { weightKg: 0.1, lengthCm: 10, widthCm: 10, heightCm: 10 };
  const res = await world.client.createOmsProduct(A, CID, { sku, name: `R107 产品 ${sku}`, ...dims });
  mustOk(res, `建产品 ${sku}`);
  const pid = res.body.data.id as number;
  mustOk(await world.client.maintainProduct(pid, dims), `维护产品 ${sku}`);
  return pid;
}

async function inboundPutaway(
  world: FleexWorld,
  ctx: IsoCtx,
  pid: number,
  qty: number,
  boxes?: { count: number; perBox: number },
) {
  const total = boxes ? boxes.count * boxes.perBox : qty;
  const created = await world.client.createInboundOrder(A, {
    customerId: CID,
    warehouseId: ctx.warehouseId,
    arrivalType: 'CARTON',
    trackingNo: `R107-IN-${RUN}-${++seq}`,
    lines: [{ productId: pid, forecastQty: total }],
  });
  mustOk(created, '建入库单');
  const inboundId = created.body.data.id as number;
  mustOk(await world.client.submitInboundOrder(A, inboundId), '提交入库单');
  mustOk(await world.client.approveInbound(inboundId), '审核入库单');
  if (boxes) {
    for (let i = 0; i < boxes.count; i++) {
      mustOk(
        await world.client.receiveBox(inboundId, `R107-BOX-${RUN}-${seq}-${i}`, pid, boxes.perBox, {
          asBox: true,
          boxBarcode: `R107-BOXBC-${RUN}-${seq}-${i}`,
        }),
        '整箱分箱收货（asBox 落箱库存）',
      );
    }
  } else {
    const detail = await world.client.wmsInboundDetailIn(inboundId, ctx.warehouseId);
    mustOk(detail, '入库详情');
    const lineId = (detail.body.data as any).lines[0].id as number;
    mustOk(await world.client.receiveInbound(inboundId, [{ lineId, qty }]), '收货');
  }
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
          await world.client.completePutawayLine(po.id, line.id, ctx.posLoc, rest),
          '完成上架',
        );
      }
    }
  }
}

async function defectiveStock(world: FleexWorld, ctx: IsoCtx, pid: number, qty: number) {
  const created = await world.client.createReturnOrder(A, {
    type: 'BUYER',
    customerId: CID,
    warehouseId: ctx.warehouseId,
    trackingNo: `R107-RT-${RUN}-${++seq}`,
    fba: false,
    lines: [{ productId: pid, forecastQty: qty }],
  });
  mustOk(created, '建退件单');
  const returnId = created.body.data.id as number;
  const lines = await world.client.omsReturnLines(A, returnId);
  mustOk(lines, '退件行');
  const lineId = (lines.body.data as any[])[0].id as number;
  mustOk(await world.client.registerReturnArrival(returnId), '退件到仓');
  mustOk(await world.client.countReturn(returnId, lineId, 0, qty), '退件清点全次品');
  mustOk(await world.client.closeReturnCounting(returnId, true), '结束清点');
  // 次品入库处置状态（D0010 数据化，幂等保证启用态，同 report-f4 口径）
  const list = await world.client.listDispositionStates();
  mustOk(list, '处置状态列表');
  const found = (list.body.data as any[]).find((s) => s.code === 'DEFECTIVE_STOCK');
  if (!found) {
    mustOk(
      await world.client.createDispositionState({
        code: 'DEFECTIVE_STOCK',
        name: '次品入库',
        actionType: 'PUTAWAY_DEFECTIVE',
        targetPart: 'DEFECTIVE',
        destinationRequired: false,
        sortOrder: 20,
      }),
      '建次品入库状态',
    );
  } else if (!found.enabled) {
    mustOk(await world.client.updateDispositionState(found.id, { enabled: true }), '启用次品入库状态');
  }
  mustOk(
    await world.client.processReturnDefective(returnId, lineId, 'DEFECTIVE_STOCK', {
      locationId: ctx.defLoc,
    }),
    '次品处置入次品区',
  );
}

async function rentDocs(world: FleexWorld, ctx: IsoCtx, rentDate: string) {
  const list = await world.client.feeDocuments(CID);
  mustOk(list, '费用单列表');
  return (list.body.data as any[]).filter(
    (d) =>
      d.sourceType === 'RENT' &&
      Number(d.warehouseId) === ctx.warehouseId &&
      String(d.businessDate) === rentDate,
  );
}

Then('仓租三类分账语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const ctx = await buildIso(this, 'A');
  for (const type of ['PRODUCT', 'BOX', 'RETURN']) {
    mustOk(
      await this.client.saveRentTable(ctx.planId, {
        inventoryType: type,
        tiers: [{ fromAgeDays: 1, toAgeDays: null, monthlyRates: allMonths(1) }],
      }),
      `保存 ${type} 仓租表`,
    );
  }
  const pid = await buildProduct(this, `R107-SKU-A-${RUN}`);
  await inboundPutaway(this, ctx, pid, 10);
  await inboundPutaway(this, ctx, pid, 0, { count: 2, perBox: 5 });
  await defectiveStock(this, ctx, pid, 10);

  const rentDate = daysFromNow(0); // §144 未来日拒绝：当日结算（库龄 1 天同档同额）
  mustOk(await this.client.runRentSettlement(rentDate), '仓租日结');
  const docs = await rentDocs(this, ctx, rentDate);
  assert.equal(docs.length, 3, `三类仓租单应恰 3 张，实际 ${docs.length}：${JSON.stringify(docs.map((d) => [d.sourceRef, d.totalAmount]))}`);
  for (const type of ['PRODUCT', 'BOX', 'RETURN']) {
    const doc = docs.find((d) => String(d.sourceRef ?? '').endsWith(`#${type}`));
    assert.ok(doc, `应有 ${type} 仓租单，sourceRef 集：${docs.map((d) => d.sourceRef)}`);
    approx(doc.totalAmount, 0.01, `${type} 仓租（只收自身 10 件）`);
  }
});

Then('最小计费体积当日合计语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const ctx = await buildIso(this, 'B');
  mustOk(
    await this.client.saveRentTable(ctx.planId, {
      inventoryType: 'PRODUCT',
      minBillableVolumeCbm: 0.1,
      tiers: [{ fromAgeDays: 1, toAgeDays: null, monthlyRates: allMonths(1) }],
    }),
    '保存带最小体积仓租表',
  );
  const p1 = await buildProduct(this, `R107-SKU-B1-${RUN}`);
  const p2 = await buildProduct(this, `R107-SKU-B2-${RUN}`);
  await inboundPutaway(this, ctx, p1, 10);
  await inboundPutaway(this, ctx, p2, 10);

  const rentDate = daysFromNow(0); // §144 未来日拒绝：当日结算（库龄 1 天同档同额）
  mustOk(await this.client.runRentSettlement(rentDate), '仓租日结');
  const docs = await rentDocs(this, ctx, rentDate);
  assert.equal(docs.length, 1, `仓租单应恰 1 张，实际 ${docs.length}`);
  approx(docs[0].totalAmount, 0.1, '最小体积当日合计抬升一次（两批次各 0.01 合计 0.02→0.1）');
});

function assert400(res: any, what: string) {
  assert.equal(res.status, 400, `${what} 应 400 明示拦截，原文 ${JSON.stringify(res.body)}`);
  assert.ok(String(res.body?.message ?? '').length > 0, `${what} 应带拦截原因`);
}

Then('计费配置边界拦截语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const ctx = await buildIso(this, 'C');
  const rentCases: Array<[string, Record<string, unknown>]> = [
    ['档区间重叠', { tiers: [
      { fromAgeDays: 1, toAgeDays: 45, monthlyRates: allMonths(0) },
      { fromAgeDays: 30, toAgeDays: 90, monthlyRates: allMonths(0.5) },
    ] }],
    ['起始天数<1', { tiers: [{ fromAgeDays: 0, toAgeDays: 45, monthlyRates: allMonths(0) }] }],
    ['区间倒置', { tiers: [{ fromAgeDays: 46, toAgeDays: 45, monthlyRates: allMonths(0) }] }],
    ['负费率', { tiers: [{ fromAgeDays: 1, toAgeDays: null, monthlyRates: allMonths(-1) }] }],
    ['负最小体积', { minBillableVolumeCbm: -0.1, tiers: [{ fromAgeDays: 1, toAgeDays: null, monthlyRates: allMonths(1) }] }],
    ['月份键越界', { tiers: [{ fromAgeDays: 1, toAgeDays: null, monthlyRates: { ...allMonths(1), '13': 1 } }] }],
  ];
  for (const [name, body] of rentCases) {
    assert400(
      await this.client.saveRentTable(ctx.planId, { inventoryType: 'PRODUCT', ...body }),
      `仓租表${name}`,
    );
  }
  // 六类非法均未落库：方案仍无 PRODUCT 仓租表（404 明示）
  const noTable = await this.client.getRentTable(ctx.planId, 'PRODUCT');
  assert.equal(noTable.status, 404, `非法仓租表不得落库，回读应 404，原文 ${JSON.stringify(noTable.body)}`);

  const feeBase = {
    category: 'INBOUND_OPERATION',
    calcVariable: 'QTY',
    pricingMode: 'PER_UNIT',
    rules: [{ tiers: [{ rangeFrom: null, rangeTo: null, unitPrice: 1 }] }],
    applicableChannels: ['ALL_CHANNELS'],
  };
  const feeCases: Array<[string, Record<string, unknown>]> = [
    ['小数免费量', { freeQty: 0.5 }],
    ['负免费量', { freeQty: -1 }],
    ['负单价', { rules: [{ tiers: [{ rangeFrom: null, rangeTo: null, unitPrice: -1 }] }] }],
    ['保底超封顶', { minCharge: 10, maxCharge: 5 }],
    ['体积重除数零', { category: 'OUTBOUND_OPERATION', calcVariable: 'TICKET_WEIGHT', pricingMode: 'FLAT_PER_TICKET', dimDivisor: 0 }],
    ['分档区间倒置', { rules: [{ tiers: [{ rangeFrom: 10, rangeTo: 5, unitPrice: 1 }] }] }],
  ];
  const names: string[] = [];
  for (const [name, extra] of feeCases) {
    const itemName = `R107非法-${name}-${RUN}`;
    names.push(itemName);
    assert400(
      await this.client.createFeeItem({ name: itemName, ...feeBase, ...extra }),
      `费用项${name}`,
    );
  }
  const items = await this.client.listFeeItems();
  mustOk(items, '费用项列表');
  const persisted = (items.body.data as any[]).filter((i) => names.includes(i.name));
  assert.equal(persisted.length, 0, `非法费用项不得落库，实际落库 ${JSON.stringify(persisted.map((i) => i.name))}`);
});

let platToken: string | undefined;
async function platformToken(world: FleexWorld): Promise<string> {
  if (platToken) return platToken;
  seq += 1;
  const admin = await employeeToken();
  const roleRes = await world.client.request(
    'POST', '/api/omp/roles',
    { name: `R107平台角色-${RUN}-${seq}`, ompPermissions: ['OMP-11.7'], wmsPermissions: [] },
    admin,
  );
  mustOk(roleRes, '建 R107 平台角色');
  const account = `r107plat${RUN.toLowerCase()}${seq}`;
  const password = 'R107Emp!2345';
  mustOk(
    await world.client.request(
      'POST', '/api/omp/employees',
      { account, name: 'R107平台员工', password, roleId: (roleRes.body.data as any).id },
      admin,
    ),
    '建 R107 平台员工',
  );
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R107 员工登录 HTTP ${login.status} ${JSON.stringify(body)}`);
  platToken = body.data.token as string;
  return platToken;
}

Then('平台整轮失败异常落点语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const tok = await platformToken(this);
  const shop = `r107-${RUN.toLowerCase()}-${++seq}.myshopify.com`;
  const connRes = await this.client.request(
    'POST', '/api/omp/integration/platform-connections',
    {
      customerId: CID,
      platformCode: 'shopify',
      shopCode: shop,
      shopName: 'R107 shopify',
      warehouseIds: [seed.WAREHOUSE_ID],
      directRelease: false,
      defaultChannelCode: 'USPS',
    },
    tok,
  );
  mustOk(connRes, '登记 R107 平台连接');
  const connId = (connRes.body.data as any).id as number;
  const base = `/api/omp/integration/platform-connections/${connId}`;

  const openForShop = async () => {
    const res = await this.client.request(
      'GET', '/api/omp/integration/exceptions?status=OPEN', undefined, tok,
    );
    mustOk(res, '接口异常列表');
    return (res.body.data as any[]).filter((e) => String(e.reason ?? '').includes(shop));
  };

  // 未授权拉单整轮失败：同步记录 FAILED + 异常队列 OPEN 落点
  const pull = await this.client.request('POST', `${base}/pull-orders`, undefined, tok);
  mustOk(pull, '手动拉单触发');
  assert.equal((pull.body.data as any).status, 'FAILED', JSON.stringify(pull.body.data));
  const afterFirst = await openForShop();
  assert.equal(afterFirst.length, 1, `整轮失败应绑恰 1 条 OPEN 异常，实际 ${afterFirst.length}：${JSON.stringify(afterFirst)}`);
  assert.equal(afterFirst[0].type, 'CALLBACK_FAILED', `异常类型实际 ${afterFirst[0].type}`);
  assert.ok(
    String(afterFirst[0].reason).includes('平台订单拉取失败'),
    `异常 reason 应明示拉取失败，实际 ${afterFirst[0].reason}`,
  );

  // 同因重复触发：去重不刷屏，仍恰 1 条
  const pull2 = await this.client.request('POST', `${base}/pull-orders`, undefined, tok);
  mustOk(pull2, '重复拉单触发');
  assert.equal((pull2.body.data as any).status, 'FAILED');
  const afterSecond = await openForShop();
  assert.equal(afterSecond.length, 1, `同因重复失败应去重仍恰 1 条，实际 ${afterSecond.length}`);

  // 收尾解绑至终态（异常行留队列待运营出清，同既有卷口径）
  mustOk(await this.client.request('POST', `${base}/disconnect`, undefined, tok), '解绑 R107 连接');
});
