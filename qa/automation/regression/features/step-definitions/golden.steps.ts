import { When, Then } from '@cucumber/cucumber';
import { expect } from '@playwright/test';
import assert from 'node:assert/strict';
import * as fs from 'node:fs';
import * as path from 'node:path';
import { FleexWorld } from '../support/world';
import { loadSeedEnv } from '../../../lib/seed-env';
import { mustOk, feeDocOf } from './wp07.steps';

// 黄金数据集（机制版）v0.1.0 金额钉入卷 step（2026-12-08 用户批准生效后落地）。
//
// 纪律（仓库根 AGENTS.md §7.2 第 3/5 条）：
// - 期望值一律运行时读取 database/golden-dataset/mechanisms/<卷>/expected-results.json，
//   按用例 ID 逐条比对，测试代码不硬编码任何预期金额；
// - 场景内的配置数值（段价/费率/档价）是 source-data.json 的输入参数（造景输入），
//   与引擎算出的行金额是两回事——断言只比对引擎输出 vs expected-results；
// - 一个场景钉一条用例（场景名以 GDS ID 开头，cucumber 报告即逐条清单）。
// 造景沿既有口径：场景自建隔离仓库 + 场景方案（演示客户），试算面为主、
// 行为类用例（ZONE-002 / BW-002）走隔离仓真实提交链。

const seed = loadSeedEnv();
const A = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;

const DS_DIR = path.resolve(__dirname, '../../../../../database/golden-dataset/mechanisms');

interface DsVolume {
  src: Map<string, any>;
  exp: Map<string, any>;
}
const volumeCache = new Map<string, DsVolume>();

function volumeOf(id: string): DsVolume {
  const vol = id.split('-')[2]?.toLowerCase();
  assert.ok(vol, `黄金用例 ID 形态非法：${id}`);
  let v = volumeCache.get(vol);
  if (!v) {
    const read = (f: string) =>
      JSON.parse(fs.readFileSync(path.join(DS_DIR, vol, f), 'utf8')) as any;
    const src = new Map<string, any>((read('source-data.json').entries as any[]).map((e) => [e.id, e]));
    const exp = new Map<string, any>(
      (read('expected-results.json').entries as any[]).map((e) => [e.id, e]),
    );
    v = { src, exp };
    volumeCache.set(vol, v);
  }
  return v;
}

function dsExpected(id: string): any {
  const e = volumeOf(id).exp.get(id);
  assert.ok(e, `数据集 expected-results.json 中应有用例 ${id}`);
  return e;
}

/** 金额逐字比对（数据集口径：偏差容忍度 0；两侧同为十进制字面量解析，浮点表示一致）。 */
function assertAmount(actual: unknown, expectedStr: string, what: string) {
  expect(
    Number(actual),
    `${what} 应为数据集预期 ${expectedStr}，实际 ${actual}`,
  ).toBe(Number(expectedStr));
}

// ------------------------------------------------------------ 场景状态

interface GState {
  warehouseId?: number;
  orderId?: number;
  submitResult?: any;
  stockBase?: { available: number; locked: number };
  stockProductId?: number;
}
const gstates = new WeakMap<FleexWorld, GState>();
function gs(w: FleexWorld): GState {
  let s = gstates.get(w);
  if (!s) {
    s = {};
    gstates.set(w, s);
  }
  return s;
}

const isoDate = (d: Date) => d.toISOString().slice(0, 10);
const today = () => isoDate(new Date());
function addDays(dateStr: string, n: number): string {
  const d = new Date(`${dateStr}T00:00:00Z`);
  d.setUTCDate(d.getUTCDate() + n);
  return isoDate(d);
}

// ------------------------------------------------------------ 隔离仓库 / 方案（币种参数化）

When(
  '黄金卷新建仓库 {string}（币种 {string}，时区 {string}）',
  async function (this: FleexWorld, code: string, currency: string, timezone: string) {
    const w = await this.client.createWarehouse({
      code,
      name: `黄金卷隔离仓库 ${code}`,
      currency,
      timezone,
      address: '1 Golden Way',
    });
    mustOk(w, '建黄金卷隔离仓库');
    const warehouseId = (w.body.data as any).id as number;
    const z = await this.client.createZone(warehouseId, `${code}-ZP`, 'POSITIVE');
    mustOk(z, '建正品库区');
    const loc = await this.client.createLocation((z.body.data as any).id, `${code}-KW01`);
    mustOk(loc, '建库位');
    const locationId = (loc.body.data as any).id as number;
    gs(this).warehouseId = warehouseId;
    // 同步登记 wp07/wp08 坐标：复用两卷既有 step（试算/入库上架/挂费用项）。
    this.wp08WarehouseId = warehouseId;
    this.wp08LocationId = locationId;
    this.wp07WarehouseId = warehouseId;
    this.wp07LocationId = locationId;
  },
);

async function createGoldenPlan(
  world: FleexWorld,
  code: string,
  currency: string,
  fuelPct?: number,
) {
  const res = await world.client.createPricingPlan({
    code,
    name: `黄金卷自动化方案 ${code}`,
    type: 'RECEIVABLE',
    customerId: CID,
    warehouseId: gs(world).warehouseId!,
    currency,
    // 相对日期（QA177）：须今日生效，禁止写死日历日期跨年过期。
    validFrom: addDays(today(), -3650),
    validTo: addDays(today(), 1825),
    ...(fuelPct !== undefined ? { fuelPct } : {}),
  });
  mustOk(res, `建黄金卷方案 ${code}`);
  const id = (res.body.data as any).id as number;
  world.wp08Plans[code] = id;
  world.wp07Plans[code] = id;
  mustOk(await world.client.approvePricingPlan(id), `审核黄金卷方案 ${code}`);
}

When(
  '黄金卷为演示客户建方案 {string}（币种 {string}）并审核通过',
  async function (this: FleexWorld, code: string, currency: string) {
    assert.ok(gs(this).warehouseId, '应先建黄金卷仓库');
    await createGoldenPlan(this, code, currency);
  },
);

When(
  '黄金卷为演示客户建方案 {string}（币种 {string}，方案级燃油 {float}%）并审核通过',
  async function (this: FleexWorld, code: string, currency: string, fuelPct: number) {
    assert.ok(gs(this).warehouseId, '应先建黄金卷仓库');
    await createGoldenPlan(this, code, currency, fuelPct);
  },
);

// ------------------------------------------------------------ 附加费（绝对日期窗）

When(
  '运营为物流费 {string} 保存固定附加费 {string}（金额 {float}），生效窗 {string} 至 {string}',
  async function (
    this: FleexWorld,
    alias: string,
    name: string,
    amount: number,
    fromDate: string,
    toDate: string,
  ) {
    const res = await this.client.saveSurcharge({
      freightId: this.wp08Freights[alias],
      name: `GDS-${name}`,
      category: 'GENERAL',
      calcType: 'FIXED',
      amount,
      windows: [{ fromDate, toDate }],
    });
    mustOk(res, `保存带窗附加费 ${name}`);
    this.wp08Result = res;
  },
);

// ------------------------------------------------------------ 试算（黄金卷仓库）

async function goldenTrial(world: FleexWorld, body: Record<string, unknown>) {
  const res = await world.client.trialOutbound({
    customerId: CID,
    warehouseId: gs(world).warehouseId ?? world.wp08WarehouseId!,
    businessDate: today(),
    recipientCountry: 'US',
    qty: 1,
    ...body,
  });
  mustOk(res, '黄金卷试算');
  world.wp08Trial = res.body.data as any;
}

When(
  /^黄金试算：渠道 "([^"]+)"，实重 ([\d.]+) kg，邮编 "([^"]+)"$/,
  async function (this: FleexWorld, channel: string, weight: string, zip: string) {
    await goldenTrial(this, {
      channelCode: channel,
      actualWeightKg: Number(weight),
      recipientZip: zip,
    });
  },
);

When(
  /^黄金试算：渠道 "([^"]+)"，实重 ([\d.]+) kg，尺寸 (\d+)×(\d+)×(\d+) cm，邮编 "([^"]+)"$/,
  async function (
    this: FleexWorld,
    channel: string,
    weight: string,
    l: string,
    w: string,
    h: string,
    zip: string,
  ) {
    await goldenTrial(this, {
      channelCode: channel,
      actualWeightKg: Number(weight),
      lengthCm: Number(l),
      widthCm: Number(w),
      heightCm: Number(h),
      recipientZip: zip,
    });
  },
);

When(
  /^黄金试算：渠道 "([^"]+)"，实重 ([\d.]+) kg，邮编 "([^"]+)"，业务日期 "([^"]+)"$/,
  async function (this: FleexWorld, channel: string, weight: string, zip: string, date: string) {
    await goldenTrial(this, {
      channelCode: channel,
      actualWeightKg: Number(weight),
      recipientZip: zip,
      businessDate: date,
    });
  },
);

When(
  /^黄金试算：渠道 "([^"]+)"，实重 ([\d.]+) kg，邮编 "([^"]+)"，地址类型 "([^"]+)"$/,
  async function (this: FleexWorld, channel: string, weight: string, zip: string, addrType: string) {
    await goldenTrial(this, {
      channelCode: channel,
      actualWeightKg: Number(weight),
      recipientZip: zip,
      addressType: addrType,
    });
  },
);

// ------------------------------------------------------------ 试算金额断言（期望取数据集）

function trialLine(world: FleexWorld, kind: string, namePart?: string): any {
  return ((world.wp08Trial?.lines as any[]) ?? []).find(
    (l) => l.kind === kind && (namePart === undefined || String(l.name).includes(namePart)),
  );
}

function allTrace(world: FleexWorld): string {
  const lines = ((world.wp08Trial?.lines as any[]) ?? []).map((l) => String(l.calcTrace ?? ''));
  return [String(world.wp08Trial?.trace ?? ''), ...lines].join('\n');
}

Then(
  '黄金用例 {string}：试算物流费行金额与数据集预期一致',
  function (this: FleexWorld, id: string) {
    const line = trialLine(this, 'FREIGHT');
    expect(line, `试算应含物流费行：${JSON.stringify(this.wp08Trial?.lines)}`).toBeTruthy();
    assertAmount(line!.amount, dsExpected(id).breakdown.freight, `${id} 物流费行金额`);
  },
);

Then(
  '黄金用例 {string}：试算燃油行金额与数据集预期一致',
  function (this: FleexWorld, id: string) {
    const line = trialLine(this, 'FUEL');
    expect(line, `试算应含燃油行：${JSON.stringify(this.wp08Trial?.lines)}`).toBeTruthy();
    assertAmount(line!.amount, dsExpected(id).breakdown.fuelSurcharge, `${id} 燃油行金额`);
  },
);

Then(
  '黄金用例 {string}：试算附加费行 {string} 金额与数据集预期一致',
  function (this: FleexWorld, id: string, name: string) {
    const line = trialLine(this, 'SURCHARGE', name);
    expect(line, `试算应含附加费行「${name}」：${JSON.stringify(this.wp08Trial?.lines)}`).toBeTruthy();
    assertAmount(line!.amount, dsExpected(id).breakdown.surcharge, `${id} 附加费行「${name}」金额`);
  },
);

Then(
  '黄金用例 {string}：试算操作费行 {string} 金额与数据集预期一致',
  function (this: FleexWorld, id: string, name: string) {
    const line = trialLine(this, 'OPERATION_FEE', name);
    expect(line, `试算应含操作费行「${name}」：${JSON.stringify(this.wp08Trial?.lines)}`).toBeTruthy();
    assertAmount(line!.amount, dsExpected(id).breakdown.handlingFee, `${id} 操作费行「${name}」金额`);
  },
);

Then(
  '黄金用例 {string}：试算无操作费行 {string}，且物流费行存在',
  function (this: FleexWorld, id: string, name: string) {
    // 数据集口径：该费用项对本渠道不计费（handlingFee = 0），同票运费分量正常计。
    assertAmount(0, dsExpected(id).breakdown.handlingFee, `${id} 处理费预期应为 0`);
    expect(
      trialLine(this, 'OPERATION_FEE', name),
      `试算不应含操作费行「${name}」：${JSON.stringify(this.wp08Trial?.lines)}`,
    ).toBeFalsy();
    const freight = trialLine(this, 'FREIGHT');
    expect(freight, '同票物流费行应存在（运费分量正常计）').toBeTruthy();
    expect(Number(freight!.amount), '物流费行金额应大于 0').toBeGreaterThan(0);
  },
);

Then(
  '黄金用例 {string}：试算无附加费行 {string}，且痕迹含 {string}',
  function (this: FleexWorld, id: string, name: string, fragment: string) {
    assertAmount(0, dsExpected(id).breakdown.surcharge, `${id} 附加费预期应为 0`);
    expect(
      trialLine(this, 'SURCHARGE', name),
      `试算不应含附加费行「${name}」：${JSON.stringify(this.wp08Trial?.lines)}`,
    ).toBeFalsy();
    expect(allTrace(this), `试算痕迹应含「${fragment}」`).toContain(fragment);
  },
);

Then(
  '黄金用例 {string}：试算命中分区与数据集预期一致',
  function (this: FleexWorld, id: string) {
    const zone = dsExpected(id).hitZone as string;
    expect(allTrace(this), `试算痕迹应含命中分区 ${zone}`).toContain(`命中分区 ${zone}`);
  },
);

Then(
  '黄金用例 {string}：试算计费重与数据集预期一致',
  function (this: FleexWorld, id: string) {
    const m = allTrace(this).match(/→ 计费重 ([\d.]+)/);
    assert.ok(m, `试算痕迹应含计费重管线结果，实际痕迹：${allTrace(this).slice(0, 800)}`);
    expect(
      Number(m![1]),
      `${id} 计费重应为数据集预期 ${dsExpected(id).billingWeightKg}，实际 ${m![1]}`,
    ).toBe(Number(dsExpected(id).billingWeightKg));
  },
);

Then(
  '黄金用例 {string}：试算预警含未匹配到分区且物流费为 0',
  function (this: FleexWorld, id: string) {
    void id;
    const warnings = (this.wp08Trial?.warnings ?? []) as string[];
    expect(
      warnings.some((w) => w.includes('未匹配到分区')),
      `试算预警应含「未匹配到分区」，实际：${JSON.stringify(warnings)}`,
    ).toBeTruthy();
    const line = trialLine(this, 'FREIGHT');
    expect(
      line === undefined || Number(line.amount) === 0,
      `未分区试算物流费应为 0，实际行：${JSON.stringify(line)}`,
    ).toBeTruthy();
  },
);

// ------------------------------------------------------------ 行为腿（ZONE-002 / BW-002 提交链）

async function recordStockBase(world: FleexWorld, productId: number) {
  const res = await world.client.stockSummaryIn(CID, gs(world).warehouseId!, productId);
  mustOk(res, '黄金卷库存基线查询');
  const d = res.body.data as any;
  gs(world).stockBase = { available: Number(d.available), locked: Number(d.locked) };
  gs(world).stockProductId = productId;
}

When('记录黄金隔离仓种子产品库存基线', async function (this: FleexWorld) {
  await recordStockBase(this, seed.PRODUCT_ID_SKU);
});

When('记录黄金隔离仓产品 {string} 库存基线', async function (this: FleexWorld, sku: string) {
  await recordStockBase(this, this.wp07Products[sku]);
});

async function createAndSubmitGolden(
  world: FleexWorld,
  productId: number,
  zip: string,
) {
  const body = {
    ...world.client.outboundOrderBody(CID, productId, 1, zip),
    warehouseId: gs(world).warehouseId!,
  };
  const created = await world.client.createOutboundOrderBody(A, body);
  mustOk(created, '黄金卷建出库单');
  const orderId = (created.body.data as any).id as number;
  gs(world).orderId = orderId;
  world.createdOrderId = orderId;
  gs(world).submitResult = await world.client.submitOutboundOrder(A, orderId);
}

When(
  '演示客户在黄金隔离仓以邮编 {string} 为种子产品建单并提交',
  async function (this: FleexWorld, zip: string) {
    await createAndSubmitGolden(this, seed.PRODUCT_ID_SKU, zip);
  },
);

When(
  '演示客户在黄金隔离仓为产品 {string} 建单并提交',
  async function (this: FleexWorld, sku: string) {
    await createAndSubmitGolden(this, this.wp07Products[sku], '90210');
  },
);

Then(
  '黄金用例 {string}：提交落异常，原因含 {string}',
  async function (this: FleexWorld, id: string, fragment: string) {
    void id;
    const r = gs(this).submitResult;
    assert.equal(r?.status, 200, `提交 HTTP ${r?.status}`);
    assert.equal(
      r?.body.data?.outcome,
      'VALIDATION_FAILED_ABNORMAL',
      `提交结果应落异常：${JSON.stringify(r?.body)}`,
    );
    const message = String(r?.body.data?.message ?? '');
    assert.ok(message.includes(fragment), `异常原因应含「${fragment}」，实际：${message}`);
    const res = await this.client.omsOpenExceptions(A, CID);
    mustOk(res, 'OMS 异常队列');
    const exc = (res.body.data as any[]).find(
      (e) => e.outboundOrderId === gs(this).orderId && e.status === 'OPEN',
    );
    assert.ok(exc, `订单 ${gs(this).orderId} 应在 OMS 异常队列中有 OPEN 异常`);
    assert.equal(exc.type, 'ZONE_WEIGH_VALIDATION', `异常类型实际 ${exc.type}`);
  },
);

Then(
  '黄金用例 {string}：该订单无费用单且库存未锁定',
  async function (this: FleexWorld, id: string) {
    void id;
    const list = await this.client.feeDocuments(CID);
    mustOk(list, '费用单列表');
    const mine = (list.body.data as any[]).filter((d) => d.sourceId === gs(this).orderId);
    assert.equal(mine.length, 0, `异常订单不应生成费用单，实际 ${mine.length} 张`);
    const base = gs(this).stockBase;
    assert.ok(base, '应先记录库存基线');
    const res = await this.client.stockSummaryIn(
      CID,
      gs(this).warehouseId!,
      gs(this).stockProductId!,
    );
    mustOk(res, '库存复查');
    const d = res.body.data as any;
    assert.equal(Number(d.available), base!.available, `可用库存应与基线一致，实际 ${d.available}`);
    assert.equal(Number(d.locked), base!.locked, `锁定库存应与基线一致，实际 ${d.locked}`);
  },
);

// ------------------------------------------------------------ FEE-001 入库费用单断言

Then(
  '黄金用例 {string}：最近入库单费用单中费用项 {string} 行金额与数据集预期一致',
  async function (this: FleexWorld, id: string, itemName: string) {
    const iid = this.wp07InboundIds[this.wp07InboundIds.length - 1];
    assert.ok(iid, '应先完成入库上架');
    const doc = await feeDocOf(this, CID, 'INBOUND', iid);
    const line = (doc.lines as any[]).find(
      (l) => l.feeItemId === this.wp07FeeItems[itemName] && l.side === 'RECEIVABLE',
    );
    assert.ok(line, `入库费用单应含费用项「${itemName}」应收行，实际行：${JSON.stringify((doc.lines as any[]).map((l) => l.feeItemName))}`);
    assertAmount(line.amount, dsExpected(id).breakdown.inboundOperationFee, `${id} 入库操作费行金额`);
  },
);

// ------------------------------------------------------------ 仓租断言（RENT-001/002）

async function rentDocOfGolden(world: FleexWorld, rentDate: string) {
  const list = await world.client.feeDocuments(CID);
  mustOk(list, '费用单列表');
  const mine = (list.body.data as any[]).filter(
    (d) =>
      d.sourceType === 'RENT' && d.warehouseId === world.wp07WarehouseId && d.businessDate === rentDate,
  );
  assert.equal(mine.length, 1, `隔离仓 ${rentDate} 仓租单应恰 1 张，实际 ${mine.length}`);
  const detail = await world.client.feeDocumentDetail(mine[0].id);
  mustOk(detail, '仓租单详情');
  return detail.body.data as any;
}

Then(
  '黄金用例 {string}：批次日第 1 至 6 天仓租单总额逐日与数据集预期一致',
  async function (this: FleexWorld, id: string) {
    assert.ok(this.wp07BatchDate, '应先记录批次日期');
    const daily = dsExpected(id).dailyAmounts as Record<string, string>;
    for (let day = 1; day <= 6; day++) {
      const rentDate = addDays(this.wp07BatchDate!, day - 1);
      const doc = await rentDocOfGolden(this, rentDate);
      assertAmount(doc.totalAmount, daily[`day${day}`], `${id} 第 ${day} 天（${rentDate}）仓租单总额`);
    }
  },
);

Then(
  '黄金用例 {string}：{string} 的仓租单总额与数据集预期一致且痕迹含 {string}',
  async function (this: FleexWorld, id: string, rentDate: string, fragment: string) {
    const doc = await rentDocOfGolden(this, rentDate);
    assertAmount(doc.totalAmount, dsExpected(id).breakdown.rent, `${id} 仓租单总额`);
    const line = (doc.lines as any[]).find((l) => l.side === 'RECEIVABLE');
    assert.ok(line, '仓租单应有应收行');
    assert.ok(
      String(line.calcTrace).includes(fragment),
      `仓租单计费痕迹应含「${fragment}」，实际：${line.calcTrace}`,
    );
  },
);
