import { When, Then } from '@cucumber/cucumber';
import { expect } from '@playwright/test';
import assert from 'node:assert/strict';
import { FleexWorld } from '../support/world';
import { loadSeedEnv } from '../../../lib/seed-env';
import { omsToken } from '../../../lib/auth';
import { mustOk, feeDocOf } from './wp07.steps';

// WP-09 费用单与一单到底端到端收口卷（B7 批次，TC-WP09-001~015）。
//
// 造景口径（沿 B5/B6 纪律）：
// - 需场景方案驱动的场景一律自建隔离仓库 + 场景方案（演示客户、已审核、
//   宽有效期），不在种子仓新建库区/库位；账单/核销/调整等收口动作的
//   费用单优先取隔离仓场景单据，余额断言一律相对场景基线。
// - 计费金额受机制版黄金数据集批准门：不钉试算/实扣绝对金额；钉的是
//   收口恒等与状态——试算总额 = 费用单结算金额 = 余额扣减额（三端同源）、
//   行金额 4 位舍入后三值恒等（D0008）、账单总额 = 所含费用单结算之和、
//   核销金额回读一致、余额流水逐笔可复算。场景自设输入（段价/费率/
//   调整额/核销额/充值额）为配置输入，其回显与增量照常断言。
// - 账单状态机枚举（Bill.Status）：UNRECONCILED 未对账 / RECONCILING
//   对账中 / RECONCILED 已对账 / WRITTEN_OFF 已核销 / DISCARDED 已废弃；
//   核销进度 writeOffState：NONE / PARTIAL / FULL（账单本体派生回显）。

const seed = loadSeedEnv();
const A = seed.OMS_ACCOUNT;
const A3 = seed.OMS_ACCOUNT3!;
const CID = seed.CUSTOMER_ID;
const CID3 = seed.CUSTOMER3_ID!;
const WH = seed.WAREHOUSE_ID;

const isoDate = (d: Date) => d.toISOString().slice(0, 10);
function daysFromNow(n: number): string {
  const d = new Date();
  d.setDate(d.getDate() + n);
  return isoDate(d);
}
const today = () => isoDate(new Date());
const approx = (a: number, b: number) => Math.abs(a - b) < 1e-9;

// ------------------------------------------------------------ 隔离仓 / 方案 / 产品

async function buildIsoWarehouse(world: FleexWorld, code: string) {
  const w = await world.client.createWarehouse({
    code,
    name: `WP-09 隔离收口仓库 ${code}`,
    currency: 'USD',
    timezone: 'America/Los_Angeles',
    address: '1 Auto Way',
  });
  mustOk(w, '建隔离仓库');
  const warehouseId = (w.body.data as any).id as number;
  const z = await world.client.createZone(warehouseId, `${code}-ZP`, 'POSITIVE');
  mustOk(z, '建正品库区');
  const loc = await world.client.createLocation((z.body.data as any).id, `${code}-KW01`);
  mustOk(loc, '建库位');
  return { warehouseId, locationId: (loc.body.data as any).id as number };
}

When('新建 WP-09 隔离收口仓库 {string}', async function (this: FleexWorld, code: string) {
  const r = await buildIsoWarehouse(this, code);
  this.wp09WarehouseId = r.warehouseId;
  this.wp09LocationId = r.locationId;
});

async function createWp09Plan(
  world: FleexWorld,
  alias: string,
  code: string,
  type: 'RECEIVABLE' | 'PAYABLE',
  fuelPct?: number,
) {
  assert.ok(world.wp09WarehouseId, '应先建 WP-09 隔离仓库');
  const res = await world.client.createPricingPlan({
    code,
    name: `WP-09 自动化${type === 'PAYABLE' ? '应付' : '应收'}方案 ${code}`,
    type,
    customerId: CID,
    warehouseId: world.wp09WarehouseId!,
    currency: 'USD',
    validFrom: daysFromNow(-30),
    validTo: daysFromNow(400),
    ...(fuelPct !== undefined ? { fuelPct } : {}),
  });
  mustOk(res, `建方案 ${code}`);
  const id = (res.body.data as any).id as number;
  world.wp09Plans[alias] = id;
  // 同步登记 wp07Plans / wp08Plans：复用 wp07 挂费用项 step 与 wp08-gaps 挂载物流费 step。
  world.wp07Plans[code] = id;
  world.wp08Plans[code] = id;
  mustOk(await world.client.approvePricingPlan(id), `审核方案 ${code}`);
}

When(
  '为演示客户在 WP-09 隔离仓新建应收方案 {string} 并审核通过',
  async function (this: FleexWorld, code: string) {
    await createWp09Plan(this, '应收', code, 'RECEIVABLE');
  },
);

When(
  '为演示客户在 WP-09 隔离仓新建应收方案 {string}（燃油比例 {float}）并审核通过',
  async function (this: FleexWorld, code: string, fuelPct: number) {
    await createWp09Plan(this, '应收', code, 'RECEIVABLE', fuelPct);
  },
);

When(
  '为演示客户在 WP-09 隔离仓新建应付方案 {string} 并审核通过',
  async function (this: FleexWorld, code: string) {
    await createWp09Plan(this, '应付', code, 'PAYABLE');
  },
);

When(
  'WP-09 演示客户新建产品 {string} 并维护，参数如下：',
  async function (this: FleexWorld, sku: string, table: any) {
    const p = table.rowsHash();
    const dims = {
      weightKg: Number(p.weightKg),
      lengthCm: Number(p.lengthCm),
      widthCm: Number(p.widthCm),
      heightCm: Number(p.heightCm),
    };
    const res = await this.client.createOmsProduct(A, CID, {
      sku,
      name: `WP-09 自动化产品 ${sku}`,
      ...dims,
    });
    mustOk(res, `建产品 ${sku}`);
    const pid = (res.body.data as any).id as number;
    mustOk(await this.client.maintainProduct(pid, dims), `维护产品 ${sku}`);
    this.wp09Products[sku] = pid;
    this.wp09Dims[sku] = dims;
  },
);

// ------------------------------------------------------------ 入库 / 出库全链（隔离仓）

async function stockInWp09(world: FleexWorld, sku: string, qty: number): Promise<number> {
  const pid = world.wp09Products[sku];
  const created = await world.client.createInboundOrder(A, {
    customerId: CID,
    warehouseId: world.wp09WarehouseId!,
    arrivalType: 'CARTON',
    trackingNo: `WP09-IN-${sku}-${Date.now()}`,
    lines: [{ productId: pid, forecastQty: qty }],
  });
  mustOk(created, '建入库单');
  const inboundId = (created.body.data as any).id as number;
  mustOk(await world.client.submitInboundOrder(A, inboundId), '提交入库单');
  mustOk(await world.client.approveInbound(inboundId), '审核入库单');
  const detail = await world.client.wmsInboundDetailIn(inboundId, world.wp09WarehouseId!);
  mustOk(detail, '入库详情');
  const lineId = ((detail.body.data as any).lines[0] as any).id as number;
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
          await world.client.completePutawayLine(po.id, line.id, world.wp09LocationId!, rest),
          '完成上架',
        );
      }
    }
  }
  return inboundId;
}

When(
  'WP-09 产品 {string} 入库上架 {int} 件至隔离仓库位',
  async function (this: FleexWorld, sku: string, qty: number) {
    const inboundId = await stockInWp09(this, sku, qty);
    this.wp09InboundFeeDoc = await feeDocOf(this, CID, 'INBOUND', inboundId);
  },
);

async function outboundCompleteWp09(world: FleexWorld, sku: string, qty: number): Promise<any> {
  const pid = world.wp09Products[sku];
  const dims = world.wp09Dims[sku];
  const created = await world.client.createOutboundOrderBody(A, {
    customerId: CID,
    warehouseId: world.wp09WarehouseId!,
    channelCode: 'USPS',
    channelType: 'WAREHOUSE_LABEL',
    recipientName: 'Tom',
    recipientCountry: 'US',
    recipientState: 'CA',
    recipientCity: 'Los Angeles',
    recipientAddress: '1 Main St',
    recipientZip: '90210',
    currency: 'USD',
    lines: [{ productId: pid, qty }],
  });
  mustOk(created, '建出库单');
  const oid = (created.body.data as any).id as number;
  const sub = await world.client.submitOutboundOrder(A, oid);
  assert.equal(
    (sub.body.data as any)?.outcome,
    'SUBMITTED',
    `提交出库单应成功，实际：${JSON.stringify(sub.body)}`,
  );
  const wave = await world.client.manualWave([oid]);
  mustOk(wave, '手动波次');
  mustOk(await world.client.completePicking((wave.body.data as any).id), '完成拣货');
  mustOk(await world.client.inspectOrder(oid), '验货');
  mustOk(
    await world.client.packOrder(oid, [
      { weightKg: dims.weightKg * qty, lengthCm: dims.lengthCm, widthCm: dims.widthCm, heightCm: dims.heightCm },
    ]),
    '打包称重',
  );
  mustOk(await world.client.completeOutbound(oid), '完成出库');
  const doc = await feeDocOf(world, CID, 'OUTBOUND', oid);
  world.wp09OutboundFeeDoc = doc;
  return doc;
}

When(
  'WP-09 演示客户在隔离仓完成产品 {string} 出库单 {int} 件',
  async function (this: FleexWorld, sku: string, qty: number) {
    await outboundCompleteWp09(this, sku, qty);
  },
);

/** 种子仓出库全链（TC-WP09-002 续重锚的实扣腿；构成复用种子方案）。 */
When(
  'WP-09 演示客户在种子仓完成出库单（重货产品 {int} 件）',
  async function (this: FleexWorld, qty: number) {
    const created = await this.client.createOutboundOrder(A, CID, seed.PRODUCT_ID_HEAVY, qty);
    mustOk(created, '建种子仓出库单');
    const oid = (created.body.data as any).id as number;
    const sub = await this.client.submitOutboundOrder(A, oid);
    assert.equal(
      (sub.body.data as any)?.outcome,
      'SUBMITTED',
      `提交出库单应成功，实际：${JSON.stringify(sub.body)}`,
    );
    const wave = await this.client.manualWave([oid]);
    mustOk(wave, '手动波次');
    mustOk(await this.client.completePicking((wave.body.data as any).id), '完成拣货');
    mustOk(await this.client.inspectOrder(oid), '验货');
    mustOk(
      await this.client.packOrder(oid, [
        { weightKg: 35 * qty, lengthCm: 50, widthCm: 40, heightCm: 30 },
      ]),
      '打包称重',
    );
    mustOk(await this.client.completeOutbound(oid), '完成出库');
    this.wp09OutboundFeeDoc = await feeDocOf(this, CID, 'OUTBOUND', oid);
  },
);

// ------------------------------------------------------------ 试算（与实扣同源）

When(
  'WP-09 试算隔离仓出库（产品 {string} {int} 件）',
  async function (this: FleexWorld, sku: string, qty: number) {
    const dims = this.wp09Dims[sku];
    const res = await this.client.trialOutbound({
      customerId: CID,
      warehouseId: this.wp09WarehouseId!,
      channelCode: 'USPS',
      businessDate: today(),
      actualWeightKg: dims.weightKg * qty,
      lengthCm: dims.lengthCm,
      widthCm: dims.widthCm,
      heightCm: dims.heightCm,
      recipientZip: '90210',
      recipientCountry: 'US',
      recipientState: 'CA',
      qty,
    });
    mustOk(res, '费用试算');
    this.wp09Trial = res.body.data;
  },
);

When(
  'WP-09 试算种子仓重货出库（{int} 件）',
  async function (this: FleexWorld, qty: number) {
    const res = await this.client.trialOutbound({
      customerId: CID,
      warehouseId: WH,
      channelCode: 'USPS',
      businessDate: today(),
      actualWeightKg: 35 * qty,
      lengthCm: 50,
      widthCm: 40,
      heightCm: 30,
      recipientZip: '90210',
      recipientCountry: 'US',
      recipientState: 'CA',
      qty,
    });
    mustOk(res, '费用试算');
    this.wp09Trial = res.body.data;
  },
);

// ------------------------------------------------------------ 费用单断言

function receivableLines(doc: any): any[] {
  return (doc.lines as any[]).filter((l) => (l.side ?? 'RECEIVABLE') === 'RECEIVABLE');
}

Then(
  '最近入库费用单状态为 {string}，含费用项 {string} 的应收行',
  function (this: FleexWorld, status: string, itemName: string) {
    const doc = this.wp09InboundFeeDoc;
    assert.ok(doc, '应先生成入库费用单');
    assert.equal(doc.status, status, `入库费用单状态实际 ${doc.status}`);
    expect(
      receivableLines(doc).some((l) => l.feeItemName === itemName),
      `入库费用单应含费用项「${itemName}」应收行，实际：${JSON.stringify(receivableLines(doc).map((l) => l.feeItemName))}`,
    ).toBeTruthy();
  },
);

Then(
  '最近出库费用单行构成含物流费行 {string}、燃油行与操作费行 {string}',
  function (this: FleexWorld, freightName: string, opItemName: string) {
    const doc = this.wp09OutboundFeeDoc;
    assert.ok(doc, '应先生成出库费用单');
    const names = receivableLines(doc).map((l) => String(l.feeItemName ?? ''));
    expect(names, `行构成缺物流费行：${names}`).toContain(freightName);
    expect(
      names.some((n) => n.includes('燃油')),
      `行构成缺燃油行：${names}`,
    ).toBeTruthy();
    expect(names, `行构成缺操作费行：${names}`).toContain(opItemName);
  },
);

Then('试算总额与最近出库费用单结算金额一致', function (this: FleexWorld) {
  assert.ok(this.wp09Trial, '应先试算');
  const doc = this.wp09OutboundFeeDoc;
  assert.ok(doc, '应先生成出库费用单');
  expect(
    approx(Number(this.wp09Trial.total), Number(doc.settlementAmount)),
    `试算总额 ${this.wp09Trial.total} 应等于实扣结算 ${doc.settlementAmount}（试算=实扣）`,
  ).toBeTruthy();
});

/** 费用单的 FEE_CHARGE 过账流水（余额扣减的台账落点）。
 *  关联键用 refDocNo：服务层过账幂等键即费用单号（postFeeCharge 按
 *  refDocNo 判重）；实测部分过账路径 refId 为空、refDocNo 恒有值，
 *  以单号关联为准（观察项已登记 FEATURE-MAP B7 批次注）。 */
async function feeChargeFlow(world: FleexWorld, customerId: number, doc: any) {
  const res = await world.client.ompFlows(customerId);
  mustOk(res, 'OMP 资金流水');
  const flow = (res.body.data as any[]).find(
    (f) => f.type === 'FEE_CHARGE' && f.refDocNo === doc.docNo,
  );
  assert.ok(flow, `费用单 ${doc.docNo} 应有 FEE_CHARGE 过账流水`);
  return flow;
}

Then('最近出库费用单结算金额与余额扣减额一致', async function (this: FleexWorld) {
  const doc = this.wp09OutboundFeeDoc;
  const flow = await feeChargeFlow(this, CID, doc);
  expect(
    approx(Number(flow.amount), -Number(doc.settlementAmount)),
    `FEE_CHARGE 流水金额 ${flow.amount} 应为结算金额的反向（扣减）`,
  ).toBeTruthy();
});

// ------------------------------------------------------------ 余额基线

async function balanceOf(world: FleexWorld, customerId: number): Promise<number> {
  const res = await world.client.ompBalance(customerId);
  mustOk(res, 'OMP 余额');
  return Number(res.body.data);
}

When('记录演示客户当前余额为 WP-09 基线', async function (this: FleexWorld) {
  this.wp09BalanceBase = await balanceOf(this, CID);
});

Then(
  '演示客户余额相对 WP-09 基线变动 {float}',
  async function (this: FleexWorld, delta: number) {
    assert.ok(this.wp09BalanceBase !== undefined, '应先记录余额基线');
    const now = await balanceOf(this, CID);
    expect(
      approx(now - this.wp09BalanceBase!, delta),
      `余额变动应为 ${delta}，实际 ${now - this.wp09BalanceBase!}（基线 ${this.wp09BalanceBase} → 当前 ${now}）`,
    ).toBeTruthy();
  },
);

Then('演示客户余额相对 WP-09 基线不变', async function (this: FleexWorld) {
  assert.ok(this.wp09BalanceBase !== undefined, '应先记录余额基线');
  const now = await balanceOf(this, CID);
  expect(
    approx(now, this.wp09BalanceBase!),
    `余额应不变，实际 ${this.wp09BalanceBase} → ${now}`,
  ).toBeTruthy();
});

// ------------------------------------------------------------ 账单全链（003/004/005）

When(
  '运营按最近出库费用单生成账单并记为 {string}',
  async function (this: FleexWorld, alias: string) {
    const doc = this.wp09OutboundFeeDoc;
    assert.ok(doc, '应先生成出库费用单');
    const res = await this.client.createBill(CID, [doc.id]);
    mustOk(res, '生成账单');
    this.wp09Bills[alias] = (res.body.data as any).id as number;
  },
);

// 账单生成日期腿（QA 第 57 轮转化，契约 OMP v1.0.29 / backend §80 /
// 规格 §9.1）：generateDate 选今日/过去日落库、详情与列表双读面回读
// 一致；未来日 400 拒绝且不生成。日期按服务端 LocalDate.now() 同机
// 本地日计算（与后端同口径，不用 UTC 日）。
const localIsoOffset = (n: number) => {
  const d = new Date();
  d.setDate(d.getDate() + n);
  const p = (x: number) => String(x).padStart(2, '0');
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`;
};

When(
  '运营按最近出库费用单以生成日期偏移 {int} 天生成账单并记为 {string}',
  async function (this: FleexWorld, offset: number, alias: string) {
    const doc = this.wp09OutboundFeeDoc;
    assert.ok(doc, '应先生成出库费用单');
    const res = await this.client.createBill(CID, [doc.id], localIsoOffset(offset));
    mustOk(res, '带生成日期生成账单');
    this.wp09Bills[alias] = (res.body.data as any).id as number;
    assert.equal(
      (res.body.data as any).generateDate,
      localIsoOffset(offset),
      `生成响应 generateDate 实际 ${(res.body.data as any).generateDate}`,
    );
  },
);

When(
  '运营尝试按最近出库费用单以生成日期偏移 {int} 天生成账单',
  async function (this: FleexWorld, offset: number) {
    const doc = this.wp09OutboundFeeDoc;
    assert.ok(doc, '应先生成出库费用单');
    this.wp09BillResult = await this.client.createBill(CID, [doc.id], localIsoOffset(offset));
  },
);

Then(
  '账单 {string} 生成日期为偏移 {int} 天且列表回读一致',
  async function (this: FleexWorld, alias: string, offset: number) {
    const expected = localIsoOffset(offset);
    const detail = await this.client.getBill(this.wp09Bills[alias]);
    mustOk(detail, '账单详情');
    assert.equal(
      (detail.body.data as any).generateDate,
      expected,
      `详情 generateDate 实际 ${(detail.body.data as any).generateDate}，期望 ${expected}`,
    );
    const list = await this.client.listBillsOmp(CID);
    mustOk(list, 'OMP 账单列表');
    const row = ((list.body.data as any).items ?? list.body.data).find(
      (b: any) => b.id === this.wp09Bills[alias],
    );
    assert.ok(row, 'OMP 账单列表应含该账单');
    assert.equal(row.generateDate, expected, `列表 generateDate 实际 ${row.generateDate}`);
  },
);

Then(
  '该账单生成被拒，HTTP 状态码为 {int} 且文案含 {string}',
  function (this: FleexWorld, status: number, text: string) {
    assert.ok(this.wp09BillResult, '应先有账单生成尝试结果');
    assert.equal(this.wp09BillResult.status, status, JSON.stringify(this.wp09BillResult.body));
    assert.ok(
      String(this.wp09BillResult.body.message ?? '').includes(text),
      `文案实际 ${this.wp09BillResult.body.message}`,
    );
  },
);

Then(
  '最近出库费用单出账状态为 {string}',
  async function (this: FleexWorld, status: string) {
    const doc = this.wp09OutboundFeeDoc;
    const detail = await this.client.feeDocumentDetail(doc.id);
    mustOk(detail, '费用单详情');
    assert.equal(
      (detail.body.data as any).status,
      status,
      `费用单状态实际 ${(detail.body.data as any).status}（账单生成时点即出账口径）`,
    );
  },
);

Then('账单 {string} 状态为 {string}', async function (this: FleexWorld, alias: string, status: string) {
  const res = await this.client.getBill(this.wp09Bills[alias]);
  mustOk(res, '账单详情');
  assert.equal((res.body.data as any).status, status, `账单状态实际 ${(res.body.data as any).status}`);
});

Then(
  '账单 {string} 总额等于最近出库费用单结算金额',
  async function (this: FleexWorld, alias: string) {
    const res = await this.client.getBill(this.wp09Bills[alias]);
    mustOk(res, '账单详情');
    expect(
      approx(Number((res.body.data as any).totalAmount), Number(this.wp09OutboundFeeDoc.settlementAmount)),
      `账单总额 ${(res.body.data as any).totalAmount} 应等于费用单结算 ${this.wp09OutboundFeeDoc.settlementAmount}`,
    ).toBeTruthy();
  },
);

Then('OMS 账单列表中账单 {string} 不可见', async function (this: FleexWorld, alias: string) {
  const res = await this.client.omsListBills(A, CID);
  mustOk(res, 'OMS 账单列表');
  expect(
    (res.body.data as any[]).some((b) => Number(b.id) === Number(this.wp09Bills[alias])),
    'OMS 在 OMP 审核前不应看到该账单',
  ).toBeFalsy();
});

Then(
  'OMS 账单列表中账单 {string} 状态为 {string}',
  async function (this: FleexWorld, alias: string, status: string) {
    const res = await this.client.omsListBills(A, CID);
    mustOk(res, 'OMS 账单列表');
    const row = (res.body.data as any[]).find((b) => Number(b.id) === Number(this.wp09Bills[alias]));
    assert.ok(row, 'OMS 账单列表应含该账单');
    assert.equal(row.status, status, `OMS 账单状态实际 ${row.status}（核销状态须同步 OMS）`);
  },
);

Then(
  'OMS 账单 {string} 的核销金额与核销进度与 OMP 详情一致',
  async function (this: FleexWorld, alias: string) {
    const omp = await this.client.getBill(this.wp09Bills[alias]);
    mustOk(omp, '账单详情');
    const res = await this.client.omsListBills(A, CID);
    mustOk(res, 'OMS 账单列表');
    const row = (res.body.data as any[]).find((b) => Number(b.id) === Number(this.wp09Bills[alias]));
    assert.ok(row, 'OMS 账单列表应含该账单');
    const o = omp.body.data as any;
    expect(
      approx(Number(row.writtenOffAmount), Number(o.writtenOffAmount)),
      `OMS 已核销 ${row.writtenOffAmount} 应与 OMP ${o.writtenOffAmount} 一致`,
    ).toBeTruthy();
    assert.equal(row.writeOffState, o.writeOffState, `核销进度 OMS ${row.writeOffState} vs OMP ${o.writeOffState}`);
    assert.equal(row.status, o.status, `状态 OMS ${row.status} vs OMP ${o.status}`);
  },
);

When('运营审核账单 {string}', async function (this: FleexWorld, alias: string) {
  mustOk(await this.client.auditBill(this.wp09Bills[alias]), '审核账单');
});

When('OMS 确认账单 {string}', async function (this: FleexWorld, alias: string) {
  mustOk(await this.client.omsConfirmBill(A, this.wp09Bills[alias]), 'OMS 确认账单');
});

When('OMS 尝试再次确认账单 {string}', async function (this: FleexWorld, alias: string) {
  this.wp09BillResult = await this.client.omsConfirmBill(A, this.wp09Bills[alias]);
});

When(
  '运营核销账单 {string} 金额 {float}',
  async function (this: FleexWorld, alias: string, amount: number) {
    mustOk(await this.client.writeOffBill(this.wp09Bills[alias], amount), '核销账单');
  },
);

When('运营核销账单 {string} 全额', async function (this: FleexWorld, alias: string) {
  const res = await this.client.getBill(this.wp09Bills[alias]);
  mustOk(res, '账单详情');
  const total = Number((res.body.data as any).totalAmount);
  mustOk(await this.client.writeOffBill(this.wp09Bills[alias], total), '全额核销');
});

When(
  '运营尝试核销账单 {string} 超额金额',
  async function (this: FleexWorld, alias: string) {
    const res = await this.client.getBill(this.wp09Bills[alias]);
    mustOk(res, '账单详情');
    const total = Number((res.body.data as any).totalAmount);
    this.wp09BillResult = await this.client.writeOffBill(this.wp09Bills[alias], total + 100);
  },
);

Then('该账单动作被拒，HTTP 状态码为 {int}', function (this: FleexWorld, status: number) {
  assert.ok(this.wp09BillResult, '应先有账单动作结果');
  assert.equal(
    this.wp09BillResult!.status,
    status,
    `HTTP 实际 ${this.wp09BillResult!.status}：${JSON.stringify(this.wp09BillResult!.body)}`,
  );
});

When('运营废弃账单 {string}', async function (this: FleexWorld, alias: string) {
  mustOk(await this.client.discardBill(this.wp09Bills[alias]), '废弃账单');
});

Then(
  '账单 {string} 内费用单恰 {int} 张，总额等于各单结算金额之和，账期为各单业务日期的起止',
  async function (this: FleexWorld, alias: string, count: number) {
    const bill = await this.client.getBill(this.wp09Bills[alias]);
    mustOk(bill, '账单详情');
    const docs = await this.client.billDocuments(this.wp09Bills[alias]);
    mustOk(docs, '账单内费用单');
    const rows = docs.body.data as any[];
    assert.equal(rows.length, count, `账单内费用单应 ${count} 张，实际 ${rows.length}`);
    const sum = rows.reduce((s, d) => s + Number(d.settlementAmount), 0);
    const b = bill.body.data as any;
    expect(
      approx(Number(b.totalAmount), sum),
      `账单总额 ${b.totalAmount} 应等于各单结算之和 ${sum}（分类合计同源勾稽）`,
    ).toBeTruthy();
    const dates = rows.map((d) => String(d.businessDate)).sort();
    assert.equal(String(b.periodStart), dates[0], `账期起应为最早业务日期 ${dates[0]}，实际 ${b.periodStart}`);
    assert.equal(
      String(b.periodEnd),
      dates[dates.length - 1],
      `账期止应为最晚业务日期 ${dates[dates.length - 1]}，实际 ${b.periodEnd}`,
    );
    // 分类合计：账单内费用单行金额按费用项名分组求和，与账单总额同源一致。
    let lineSum = 0;
    for (const d of rows) {
      const detail = await this.client.feeDocumentDetail(d.id);
      mustOk(detail, '费用单详情');
      lineSum += receivableLines(detail.body.data as any).reduce((s, l) => s + Number(l.amount), 0);
    }
    expect(
      approx(Number(b.totalAmount), lineSum),
      `账单总额 ${b.totalAmount} 应等于内含费用单行金额合计 ${lineSum}`,
    ).toBeTruthy();
  },
);

Then('可出账费用单列表不含最近出库费用单', async function (this: FleexWorld) {
  const res = await this.client.billableDocuments(CID);
  mustOk(res, '可出账费用单');
  expect(
    (res.body.data as any[]).some((d) => Number(d.id) === Number(this.wp09OutboundFeeDoc.id)),
    '已出账费用单不应再出现在可出账列表',
  ).toBeFalsy();
});

// ------------------------------------------------------------ 导出与任务中心（006/015）

When('运营导出账单 {string}', async function (this: FleexWorld, alias: string) {
  const res = await this.client.exportBill(this.wp09Bills[alias]);
  mustOk(res, '导出账单');
  this.wp09Task = res.body.data as any;
});

When('运营尝试导出不存在的账单', async function (this: FleexWorld) {
  const res = await this.client.exportBill(999999999);
  mustOk(res, '导出不存在账单（失败落任务记录口径）');
  this.wp09Task = res.body.data as any;
});

Then('导出任务为 BILL_EXPORT 且状态为 {string}', function (this: FleexWorld, status: string) {
  assert.ok(this.wp09Task, '应先有导出任务');
  assert.equal(this.wp09Task.type, 'BILL_EXPORT', `任务类型实际 ${this.wp09Task.type}`);
  assert.equal(this.wp09Task.status, status, `任务状态实际 ${this.wp09Task.status}`);
});

Then('导出任务文件名符合账单导出口径且文件内容为 xlsx 字节', function (this: FleexWorld) {
  assert.ok(this.wp09Task?.fileName, '导出任务应有文件名');
  expect(
    /^Bill_.+_\d{4}-\d{2}-\d{2}~\d{4}-\d{2}-\d{2}_\d{14}\.xlsx$/.test(String(this.wp09Task.fileName)),
    `文件名应为 Bill_<客户代码>_<账期起~止>_<时间戳>.xlsx，实际 ${this.wp09Task.fileName}`,
  ).toBeTruthy();
  const bytes = Buffer.from(String(this.wp09Task.fileContent ?? ''), 'base64');
  expect(bytes.length > 0 && bytes[0] === 0x50 && bytes[1] === 0x4b, '文件内容应为可下载的 xlsx（PK 头）').toBeTruthy();
});

Then('导出任务失败原因非空', function (this: FleexWorld) {
  assert.ok(this.wp09Task, '应先有导出任务');
  expect(String(this.wp09Task.failureReason ?? '').length > 0, '失败任务必须留失败原因').toBeTruthy();
});

Then('任务中心列表含本场景导出任务且字段结构完整', async function (this: FleexWorld) {
  const res = await this.client.listTasks('BILL_EXPORT');
  mustOk(res, '任务列表');
  const row = (res.body.data as any[]).find((t) => Number(t.id) === Number(this.wp09Task.id));
  assert.ok(row, '任务中心列表应含本场景导出任务');
  for (const f of ['id', 'type', 'status', 'dataSource', 'docCount', 'successCount', 'failureCount', 'createdAt']) {
    expect(row[f] !== undefined && row[f] !== null, `任务记录字段 ${f} 应在册`).toBeTruthy();
  }
});

// ------------------------------------------------------------ 充值全链（007）

When(
  '演示客户提交充值 {float} 元（流水号前缀 {string}）并记为 {string}',
  async function (this: FleexWorld, amount: number, serialPrefix: string, alias: string) {
    // 流水号带时间戳后缀防跨轮重跑撞号（沿 wp07 充值 helper 口径）；有效流水号存 world 供回读比对。
    const serialNo = `${serialPrefix}-${Date.now()}`;
    const sub = await this.client.submitRecharge(A, CID, { currency: 'USD', amount, serialNo });
    mustOk(sub, '提交充值');
    let rid = (sub.body.data as any)?.id as number | undefined;
    if (!rid) {
      const pend = await this.client.pendingRecharges();
      mustOk(pend, '待审核充值列表');
      const row = (pend.body.data as any[]).find((r) => r.serialNo === serialNo);
      assert.ok(row, '待审核列表应含本笔充值');
      rid = row.id;
    }
    this.wp09Recharges[alias] = rid!;
    this.wp09Serials[alias] = serialNo;
  },
);

When('演示客户尝试提交未选币种的充值', async function (this: FleexWorld) {
  this.wp09RechargeResult = await this.client.submitRecharge(A, CID, {
    amount: 10,
    serialNo: `WP09-NOCUR-${Date.now()}`,
  });
});

Then('充值提交被拒，HTTP 状态码为 {int}', function (this: FleexWorld, status: number) {
  assert.ok(this.wp09RechargeResult, '应先有充值提交结果');
  assert.equal(
    this.wp09RechargeResult!.status,
    status,
    `HTTP 实际 ${this.wp09RechargeResult!.status}：${JSON.stringify(this.wp09RechargeResult!.body)}`,
  );
});

When(
  '运营更正充值 {string} 金额为 {float}、流水号前缀改 {string}',
  async function (this: FleexWorld, alias: string, amount: number, serialPrefix: string) {
    const serialNo = `${serialPrefix}-${Date.now()}`;
    mustOk(
      await this.client.correctRecharge(this.wp09Recharges[alias], { amount, serialNo }),
      '更正充值',
    );
    this.wp09Serials[alias] = serialNo;
  },
);

When('运营审核通过充值 {string}', async function (this: FleexWorld, alias: string) {
  mustOk(await this.client.approveRecharge(this.wp09Recharges[alias]), '审核通过充值');
});

When('运营驳回充值 {string}', async function (this: FleexWorld, alias: string) {
  mustOk(await this.client.rejectRecharge(this.wp09Recharges[alias]), '驳回充值');
});

Then(
  'OMS 充值列表中充值 {string} 状态为 {string}，金额为 {float}，流水号为已登记流水号',
  async function (this: FleexWorld, alias: string, status: string, amount: number) {
    const res = await this.client.get(
      `/api/oms/billing/recharges?customerId=${CID}`,
      await omsToken(A),
    );
    mustOk(res, 'OMS 充值列表');
    const row = (res.body.data as any[]).find((r) => Number(r.id) === Number(this.wp09Recharges[alias]));
    assert.ok(row, 'OMS 充值列表应含本笔充值');
    assert.equal(row.status, status, `充值状态实际 ${row.status}`);
    expect(approx(Number(row.amount), amount), `充值金额应为更正后 ${amount}，实际 ${row.amount}`).toBeTruthy();
    assert.equal(row.serialNo, this.wp09Serials[alias], `流水号应为更正后登记值，实际 ${row.serialNo}`);
    assert.equal(row.currency, 'USD', `币种实际 ${row.currency}`);
  },
);

Then(
  '充值 {string} 入账流水为 RECHARGE_CREDIT 且金额为 {float}',
  async function (this: FleexWorld, alias: string, amount: number) {
    const res = await this.client.ompFlows(CID);
    mustOk(res, 'OMP 资金流水');
    const flow = (res.body.data as any[]).find(
      (f) => f.type === 'RECHARGE_CREDIT' && Number(f.refId) === Number(this.wp09Recharges[alias]),
    );
    assert.ok(flow, '审核通过应有 RECHARGE_CREDIT 入账流水');
    expect(approx(Number(flow.amount), amount), `入账金额应为 ${amount}，实际 ${flow.amount}`).toBeTruthy();
  },
);

// ------------------------------------------------------------ 手动调整（008）

When(
  '运营为最近出库费用单添加人工调整行 {string} 金额 {float}',
  async function (this: FleexWorld, name: string, amount: number) {
    const res = await this.client.adjustFeeDocument(this.wp09OutboundFeeDoc.id, { name, amount });
    mustOk(res, '添加人工调整行');
    this.wp09Task = res.body.data as any;
  },
);

When(
  '运营为最近出库费用单勾选增值服务项 {string} 调整金额 {float}',
  async function (this: FleexWorld, itemName: string, amount: number) {
    const res = await this.client.adjustFeeDocument(this.wp09OutboundFeeDoc.id, {
      feeItemId: this.wp07FeeItems[itemName],
      name: itemName,
      amount,
    });
    mustOk(res, '勾选增值服务项调整');
    this.wp09Task = res.body.data as any;
  },
);

Then('调整返回明示 {string}', function (this: FleexWorld, text: string) {
  expect(
    JSON.stringify(this.wp09Task ?? {}),
    `调整返回应明示「${text}」`,
  ).toContain(text);
});

// TC-WP09-008 操作日志腿（B8/B9 补转销项）：审计查询端点落地后
// （backend/README §41，GET /api/omp/audit-logs）改走真实 REST 回读——
// 调整动作 FEE_DOCUMENT_ADJUSTED 以费用单单号为 targetId 留痕，与
// TC-WP01-015 的审计腿为同一端点面（合并销项）。
Then(
  '费用单调整动作已在操作日志留痕（审计查询端点回读）',
  async function (this: FleexWorld) {
    const doc = this.wp09OutboundFeeDoc;
    assert.ok(doc?.docNo, '最近出库费用单应有单号');
    const res = await this.client.listAuditLogs({
      targetType: 'FEE_DOCUMENT',
      targetId: doc.docNo,
      action: 'FEE_DOCUMENT_ADJUSTED',
    });
    mustOk(res, '审计查询费用单调整留痕');
    const page = res.body.data as any;
    assert.ok(
      page.total >= 2,
      `两笔调整应各留一条审计，实际 total=${page.total}`,
    );
    for (const item of (page.items ?? []) as any[]) {
      assert.equal(item.action, 'FEE_DOCUMENT_ADJUSTED');
      assert.equal(String(item.targetId), String(doc.docNo));
      assert.ok(item.actorAccount, '审计条目应带操作者账号');
    }
  },
);

Then(
  '调整后费用单显示总额相对调整前增加 {float}，且新增行均为调整行',
  async function (this: FleexWorld, delta: number) {
    const before = this.wp09OutboundFeeDoc;
    const detail = await this.client.feeDocumentDetail(before.id);
    mustOk(detail, '费用单详情');
    const after = detail.body.data as any;
    expect(
      approx(Number(after.totalAmount) - Number(before.totalAmount), delta),
      `显示总额增量应为 ${delta}，实际 ${Number(after.totalAmount) - Number(before.totalAmount)}`,
    ).toBeTruthy();
    const adj = receivableLines(after).filter((l) => l.adjustment === true);
    expect(adj.length >= 1, '调整行应落单且标记 adjustment=true').toBeTruthy();
    const adjSum = adj.reduce((s, l) => s + Number(l.amount), 0);
    expect(approx(adjSum, delta), `调整行合计 ${adjSum} 应等于增量 ${delta}`).toBeTruthy();
    this.wp09OutboundFeeDoc = after;
  },
);

Then('出账后调整金额经 ADJUSTMENT_CHARGE 流水合并扣减 {float}', async function (this: FleexWorld, amount: number) {
  // 调整过账流水的关联对象是账单（refId=账单 id、refDocNo=账单号，出账时点过账）。
  const billRes = await this.client.getBill(this.wp09Bills['主']);
  mustOk(billRes, '账单详情');
  const billDocNo = (billRes.body.data as any).docNo;
  const res = await this.client.ompFlows(CID);
  mustOk(res, 'OMP 资金流水');
  const flow = (res.body.data as any[]).find(
    (f) => f.type === 'ADJUSTMENT_CHARGE' && f.refDocNo === billDocNo,
  );
  assert.ok(flow, '出账时应有 ADJUSTMENT_CHARGE 合并过账流水（调整金额出账时才扣）');
  expect(
    approx(Number(flow.amount), -amount),
    `调整过账金额应为 -${amount}，实际 ${flow.amount}`,
  ).toBeTruthy();
  // OMS 侧同源：同一流水在 OMS 流水列表逐项可见（费用补收口径同源）。
  const oms = await this.client.omsFlows(A, CID);
  mustOk(oms, 'OMS 资金流水');
  const oFlow = (oms.body.data as any[]).find((f) => Number(f.id) === Number(flow.id));
  assert.ok(oFlow, 'OMS 流水应含同一条 ADJUSTMENT_CHARGE');
  expect(approx(Number(oFlow.amount), Number(flow.amount)), 'OMS/OMP 调整流水金额应一致').toBeTruthy();
});

// ------------------------------------------------------------ 成本双面（009/010）

Then('最近出库费用单成本状态为 {string}', function (this: FleexWorld, status: string) {
  const doc = this.wp09OutboundFeeDoc;
  assert.ok(doc, '应先生成出库费用单');
  assert.equal(doc.costStatus, status, `成本状态实际 ${doc.costStatus}`);
});

Then('最近出库费用单含成本行 {string}', function (this: FleexWorld, itemName: string) {
  const doc = this.wp09OutboundFeeDoc;
  const costLines = (doc.lines as any[]).filter((l) => l.side === 'COST');
  expect(
    costLines.some((l) => l.feeItemName === itemName),
    `费用单应含成本行「${itemName}」，实际成本行：${JSON.stringify(costLines.map((l) => l.feeItemName))}`,
  ).toBeTruthy();
});

Then('最近出库费用单含成本侧物流费重放行', function (this: FleexWorld) {
  const doc = this.wp09OutboundFeeDoc;
  const costLines = (doc.lines as any[]).filter((l) => l.side === 'COST');
  expect(
    costLines.some((l) => String(l.calcTrace ?? '').includes('成本侧物流费重放')),
    `成本行应含物流费重放行，实际痕迹：${JSON.stringify(costLines.map((l) => l.calcTrace))}`,
  ).toBeTruthy();
});

Then('最近出库费用单成本合计等于成本行金额之和且为正', function (this: FleexWorld) {
  const doc = this.wp09OutboundFeeDoc;
  const costLines = (doc.lines as any[]).filter((l) => l.side === 'COST');
  const sum = costLines.reduce((s, l) => s + Number(l.amount), 0);
  expect(Number(doc.costTotalAmount) > 0, `成本合计应为正，实际 ${doc.costTotalAmount}`).toBeTruthy();
  expect(
    approx(Number(doc.costTotalAmount), sum),
    `成本合计 ${doc.costTotalAmount} 应等于成本行之和 ${sum}（一票双面同单勾稽）`,
  ).toBeTruthy();
});

Then('最近出库费用单成本合计为空且成本标注含 {string}', function (this: FleexWorld, text: string) {
  const doc = this.wp09OutboundFeeDoc;
  assert.ok(doc, '应先生成出库费用单');
  expect(
    doc.costTotalAmount === null || doc.costTotalAmount === undefined,
    `无应付方案时成本合计应为空（不得以收入充利润），实际 ${doc.costTotalAmount}`,
  ).toBeTruthy();
  expect(String(doc.costNote ?? ''), `成本标注应含「${text}」`).toContain(text);
});

// ------------------------------------------------------------ 夹具客户三无方案单（011/015）

async function stockInCustomer3(world: FleexWorld, qty: number): Promise<number> {
  const locId = await world.client.seedPositiveLocationId();
  const created = await world.client.createInboundOrder(A3, {
    customerId: CID3,
    warehouseId: WH,
    arrivalType: 'CARTON',
    trackingNo: `WP09-C3-${Date.now()}`,
    lines: [{ productId: seed.PRODUCT_ID_SKU3!, forecastQty: qty }],
  });
  mustOk(created, '夹具客户三建入库单');
  const inboundId = (created.body.data as any).id as number;
  mustOk(await world.client.submitInboundOrder(A3, inboundId), '提交入库单');
  mustOk(await world.client.approveInbound(inboundId), '审核入库单');
  const detail = await world.client.wmsInboundDetail(inboundId);
  mustOk(detail, '入库详情');
  const lineId = ((detail.body.data as any).lines[0] as any).id as number;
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
        mustOk(await world.client.completePutawayLine(po.id, line.id, locId, rest), '完成上架');
      }
    }
  }
  return inboundId;
}

When(
  '夹具客户三在种子仓完成入库上架 {int} 件（夹具产品）',
  async function (this: FleexWorld, qty: number) {
    const inboundId = await stockInCustomer3(this, qty);
    this.wp09InboundFeeDoc = await feeDocOf(this, CID3, 'INBOUND', inboundId);
  },
);

Then(
  '夹具客户三最近入库费用单状态为 {string} 且结算金额为空',
  function (this: FleexWorld, status: string) {
    const doc = this.wp09InboundFeeDoc;
    assert.ok(doc, '应先生成入库费用单');
    assert.equal(doc.status, status, `费用单状态实际 ${doc.status}（无方案须显性未计费、不得静默不出单）`);
    expect(
      doc.settlementAmount === null || doc.settlementAmount === undefined,
      `无方案费用单结算金额应为空，实际 ${doc.settlementAmount}`,
    ).toBeTruthy();
  },
);

Then(
  '夹具客户三 OMS 费用单列表含该单且状态为 {string}',
  async function (this: FleexWorld, status: string) {
    const res = await this.client.omsFeeDocuments(A3, CID3);
    mustOk(res, 'OMS 费用单列表');
    const row = (res.body.data as any[]).find((d) => Number(d.id) === Number(this.wp09InboundFeeDoc.id));
    assert.ok(row, 'OMS 费用单列表应显性含无方案费用单（不得静默缺席）');
    assert.equal(row.status, status, `OMS 侧状态实际 ${row.status}`);
  },
);

Then(
  '夹具客户三最近入库费用单重读状态为 {string}',
  async function (this: FleexWorld, status: string) {
    const detail = await this.client.feeDocumentDetail(this.wp09InboundFeeDoc.id);
    mustOk(detail, '费用单详情');
    assert.equal(
      (detail.body.data as any).status,
      status,
      `费用单状态实际 ${(detail.body.data as any).status}`,
    );
  },
);

// ------------------------------------------------------------ 重新计费任务（008/015）

When('运营重新计费最近出库费用单', async function (this: FleexWorld) {
  const res = await this.client.recalculateFeeDocument(this.wp09OutboundFeeDoc.id);
  mustOk(res, '触发重新计费');
  this.wp09Task = res.body.data as any;
});

When('运营重新计费夹具客户三最近入库费用单', async function (this: FleexWorld) {
  const res = await this.client.recalculateFeeDocument(this.wp09InboundFeeDoc.id);
  mustOk(res, '触发重新计费');
  this.wp09Task = res.body.data as any;
});

Then(
  '最近任务为 RECALCULATION 且状态为 {string}',
  function (this: FleexWorld, status: string) {
    assert.ok(this.wp09Task, '应先有任务记录');
    assert.equal(this.wp09Task.type, 'RECALCULATION', `任务类型实际 ${this.wp09Task.type}`);
    assert.equal(this.wp09Task.status, status, `任务状态实际 ${this.wp09Task.status}`);
    if (status === 'FAILED') {
      expect(
        String(this.wp09Task.failureReason ?? '').length > 0,
        '失败任务必须在任务中心留失败原因',
      ).toBeTruthy();
    }
  },
);

Then('任务中心列表含 BILL_EXPORT 与 RECALCULATION 两类任务', async function (this: FleexWorld) {
  const res = await this.client.listTasks();
  mustOk(res, '任务列表');
  const types = new Set((res.body.data as any[]).map((t) => t.type));
  expect(types.has('BILL_EXPORT'), `任务中心应含账单导出页签数据，实际类型：${[...types]}`).toBeTruthy();
  expect(types.has('RECALCULATION'), `任务中心应含重新计费页签数据，实际类型：${[...types]}`).toBeTruthy();
});

// ------------------------------------------------------------ 舍入恒等（012）

Then(
  '最近出库费用单每行金额小数位不超过 {int} 位',
  function (this: FleexWorld, digits: number) {
    const doc = this.wp09OutboundFeeDoc;
    for (const l of receivableLines(doc)) {
      const scaled = Number(l.amount) * 10 ** digits;
      expect(
        Math.abs(scaled - Math.round(scaled)) < 1e-6,
        `行「${l.feeItemName}」金额 ${l.amount} 小数位应 ≤ ${digits}（D0008 行级舍入）`,
      ).toBeTruthy();
    }
  },
);

Then(
  '最近出库费用单行金额合计等于显示总额、结算金额与余额扣减额',
  async function (this: FleexWorld) {
    const doc = this.wp09OutboundFeeDoc;
    const sum = receivableLines(doc).reduce((s, l) => s + Number(l.amount), 0);
    expect(
      approx(sum, Number(doc.totalAmount)),
      `行合计 ${sum} 应等于显示总额 ${doc.totalAmount}（D0008 三值恒等）`,
    ).toBeTruthy();
    expect(
      approx(Number(doc.totalAmount), Number(doc.settlementAmount)),
      `显示总额 ${doc.totalAmount} 应等于结算金额 ${doc.settlementAmount}`,
    ).toBeTruthy();
    const flow = await feeChargeFlow(this, CID, doc);
    expect(
      approx(Math.abs(Number(flow.amount)), Number(doc.settlementAmount)),
      `余额扣减 ${flow.amount} 应等于结算金额 ${doc.settlementAmount}（显示=结算=实扣）`,
    ).toBeTruthy();
  },
);

// ------------------------------------------------------------ 余额流水链（013）

When(
  'WP-09 演示客户在种子仓完成出库单（种子产品 {int} 件）',
  async function (this: FleexWorld, qty: number) {
    const created = await this.client.createOutboundOrder(A, CID, seed.PRODUCT_ID_SKU, qty);
    mustOk(created, '建种子仓出库单');
    const oid = (created.body.data as any).id as number;
    const sub = await this.client.submitOutboundOrder(A, oid);
    assert.equal(
      (sub.body.data as any)?.outcome,
      'SUBMITTED',
      `提交出库单应成功，实际：${JSON.stringify(sub.body)}`,
    );
    const wave = await this.client.manualWave([oid]);
    mustOk(wave, '手动波次');
    mustOk(await this.client.completePicking((wave.body.data as any).id), '完成拣货');
    mustOk(await this.client.inspectOrder(oid), '验货');
    mustOk(
      await this.client.packOrder(oid, [
        { weightKg: 0.5 * qty, lengthCm: 10, widthCm: 8, heightCm: 5 },
      ]),
      '打包称重',
    );
    mustOk(await this.client.completeOutbound(oid), '完成出库');
    this.wp09OutboundFeeDoc = await feeDocOf(this, CID, 'OUTBOUND', oid);
  },
);

Then(
  '余额流水末三笔依次为充值入账、费用扣减与调整扣减，逐笔可复算且末笔余额等于当前余额',
  async function (this: FleexWorld) {
    const res = await this.client.ompFlows(CID);
    mustOk(res, 'OMP 资金流水');
    const flows = res.body.data as any[];
    assert.ok(flows.length >= 3, '流水应至少 3 笔');
    const last3 = flows.slice(-3);
    assert.deepEqual(
      last3.map((f) => f.type),
      ['RECHARGE_CREDIT', 'FEE_CHARGE', 'ADJUSTMENT_CHARGE'],
      `末三笔类型实际 ${JSON.stringify(last3.map((f) => f.type))}`,
    );
    for (let i = 1; i < last3.length; i++) {
      expect(
        approx(Number(last3[i - 1].balanceAfter) + Number(last3[i].amount), Number(last3[i].balanceAfter)),
        `第 ${i + 1} 笔不可复算：${last3[i - 1].balanceAfter} + ${last3[i].amount} ≠ ${last3[i].balanceAfter}`,
      ).toBeTruthy();
    }
    const bal = await balanceOf(this, CID);
    expect(
      approx(Number(last3[2].balanceAfter), bal),
      `末笔 balanceAfter ${last3[2].balanceAfter} 应等于当前余额 ${bal}`,
    ).toBeTruthy();
  },
);

Then('OMS 流水与 OMP 流水逐项一致', async function (this: FleexWorld) {
  const omp = await this.client.ompFlows(CID);
  mustOk(omp, 'OMP 资金流水');
  const oms = await this.client.omsFlows(A, CID);
  mustOk(oms, 'OMS 资金流水');
  const a = omp.body.data as any[];
  const b = oms.body.data as any[];
  assert.equal(b.length, a.length, `流水笔数 OMS ${b.length} vs OMP ${a.length}`);
  for (let i = 0; i < a.length; i++) {
    assert.equal(b[i].type, a[i].type, `第 ${i + 1} 笔类型不一致`);
    expect(approx(Number(b[i].amount), Number(a[i].amount)), `第 ${i + 1} 笔金额不一致`).toBeTruthy();
    expect(
      approx(Number(b[i].balanceAfter), Number(a[i].balanceAfter)),
      `第 ${i + 1} 笔 balanceAfter 不一致`,
    ).toBeTruthy();
    assert.equal(b[i].refDocNo ?? null, a[i].refDocNo ?? null, `第 ${i + 1} 笔关联单号不一致`);
  }
});

// ------------------------------------------------------------ 仓租费用单（014）

When(
  'WP-09 保存方案 {string} 仓租表（单档 1 天起不限，结算次月费率 {float}）',
  async function (this: FleexWorld, planCode: string, rate: number) {
    const tomorrow = new Date();
    tomorrow.setDate(tomorrow.getDate() + 1);
    const month = tomorrow.getMonth() + 1;
    const res = await this.client.saveRentTable(this.wp07Plans[planCode], {
      inventoryType: 'PRODUCT',
      tiers: [{ fromAgeDays: 1, toAgeDays: null, monthlyRates: { [String(month)]: rate } }],
    });
    mustOk(res, '保存仓租表');
  },
);

When('运营触发次日仓租结算', async function (this: FleexWorld) {
  const tomorrow = new Date();
  tomorrow.setDate(tomorrow.getDate() + 1);
  this.wp09RentDate = isoDate(tomorrow);
  mustOk(await this.client.runRentSettlement(this.wp09RentDate), '触发仓租结算');
});

Then(
  '隔离仓次日仓租费用单已生成：来源 RENT、状态 {string}、业务日期为结算日，且在可出账列表内',
  async function (this: FleexWorld, status: string) {
    const res = await this.client.feeDocuments(CID);
    mustOk(res, '费用单列表');
    const doc = (res.body.data as any[]).find(
      (d) =>
        d.sourceType === 'RENT' &&
        Number(d.warehouseId) === Number(this.wp09WarehouseId) &&
        String(d.businessDate) === this.wp09RentDate,
    );
    assert.ok(doc, `应生成隔离仓 ${this.wp09RentDate} 仓租费用单`);
    assert.equal(doc.status, status, `仓租费用单状态实际 ${doc.status}（生成即已计费、未出账口径）`);
    const billable = await this.client.billableDocuments(CID);
    mustOk(billable, '可出账费用单');
    expect(
      (billable.body.data as any[]).some((d) => Number(d.id) === Number(doc.id)),
      '仓租费用单应进入可出账集合（账单生成的取数面）',
    ).toBeTruthy();
  },
);

// ------------------------------------------------------------ 账单补充动作（004/005）

When('运营核销账单 {string} 一半金额', async function (this: FleexWorld, alias: string) {
  const res = await this.client.getBill(this.wp09Bills[alias]);
  mustOk(res, '账单详情');
  const total = Number((res.body.data as any).totalAmount);
  mustOk(await this.client.writeOffBill(this.wp09Bills[alias], total / 2), '部分核销（一半）');
});

When('运营核销账单 {string} 剩余全额', async function (this: FleexWorld, alias: string) {
  const res = await this.client.getBill(this.wp09Bills[alias]);
  mustOk(res, '账单详情');
  const b = res.body.data as any;
  const rest = Number(b.totalAmount) - Number(b.writtenOffAmount);
  mustOk(await this.client.writeOffBill(this.wp09Bills[alias], rest), '核销剩余全额');
});

When(
  '运营按隔离仓全部已计费出库费用单生成账单并记为 {string}',
  async function (this: FleexWorld, alias: string) {
    const res = await this.client.billableDocuments(CID);
    mustOk(res, '可出账费用单');
    const docs = (res.body.data as any[]).filter(
      (d) => d.sourceType === 'OUTBOUND' && Number(d.warehouseId) === Number(this.wp09WarehouseId),
    );
    assert.ok(docs.length >= 1, '隔离仓应有可出账出库费用单');
    const created = await this.client.createBill(
      CID,
      docs.map((d) => d.id),
    );
    mustOk(created, '按勾选生成账单');
    this.wp09Bills[alias] = (created.body.data as any).id as number;
  },
);

Then('可出账费用单列表含最近出库费用单', async function (this: FleexWorld) {
  const res = await this.client.billableDocuments(CID);
  mustOk(res, '可出账费用单');
  expect(
    (res.body.data as any[]).some((d) => Number(d.id) === Number(this.wp09OutboundFeeDoc.id)),
    '未被勾选生成的费用单应仍在可出账列表（按勾选生成口径）',
  ).toBeTruthy();
});

// ------------------------------------------------------------ 015 客户三隔离仓腿
// 种子仓内客户三的应收方案时段已被 B5 各场景占满（2026-03/05/07/08/10/11 月）
// 且方案重叠校验含未审核单，故 015 的「补方案后重计」腿改在 WP-09 隔离仓内
// 自建（客户三在该仓无任何方案，业务日期口径与种子仓等价、互不污染）。

When(
  '夹具客户三在 WP-09 隔离仓完成入库上架 {int} 件（夹具产品）',
  async function (this: FleexWorld, qty: number) {
    assert.ok(this.wp09WarehouseId && this.wp09LocationId, '应先建 WP-09 隔离仓库');
    const created = await this.client.createInboundOrder(A3, {
      customerId: CID3,
      warehouseId: this.wp09WarehouseId!,
      arrivalType: 'CARTON',
      trackingNo: `WP09-C3-ISO-${Date.now()}`,
      lines: [{ productId: seed.PRODUCT_ID_SKU3!, forecastQty: qty }],
    });
    mustOk(created, '夹具客户三建入库单（隔离仓）');
    const inboundId = (created.body.data as any).id as number;
    mustOk(await this.client.submitInboundOrder(A3, inboundId), '提交入库单');
    mustOk(await this.client.approveInbound(inboundId), '审核入库单');
    const detail = await this.client.wmsInboundDetailIn(inboundId, this.wp09WarehouseId!);
    mustOk(detail, '入库详情');
    const lineId = ((detail.body.data as any).lines[0] as any).id as number;
    mustOk(await this.client.receiveInbound(inboundId, [{ lineId, qty }]), '收货');
    mustOk(await this.client.finishReceiving(inboundId), '结束收货');
    const pos = await this.client.putawayOrders(inboundId);
    mustOk(pos, '上架单列表');
    for (const po of pos.body.data as any[]) {
      const lines = await this.client.putawayLines(po.id);
      mustOk(lines, '上架行');
      for (const line of lines.body.data as any[]) {
        const rest = line.plannedQty - line.doneQty;
        if (rest > 0) {
          mustOk(
            await this.client.completePutawayLine(po.id, line.id, this.wp09LocationId!, rest),
            '完成上架',
          );
        }
      }
    }
    this.wp09InboundFeeDoc = await feeDocOf(this, CID3, 'INBOUND', inboundId);
  },
);

When(
  '为夹具客户三在 WP-09 隔离仓新建方案 {string} 并审核通过',
  async function (this: FleexWorld, code: string) {
    assert.ok(this.wp09WarehouseId, '应先建 WP-09 隔离仓库');
    const res = await this.client.createPricingPlan({
      code,
      name: `WP-09 自动化客户三方案 ${code}`,
      type: 'RECEIVABLE',
      customerId: CID3,
      warehouseId: this.wp09WarehouseId!,
      currency: 'USD',
      validFrom: daysFromNow(-30),
      validTo: daysFromNow(400),
    });
    mustOk(res, `建客户三方案 ${code}`);
    const id = (res.body.data as any).id as number;
    this.wp07Plans[code] = id;
    mustOk(await this.client.approvePricingPlan(id), `审核客户三方案 ${code}`);
  },
);
