import { When, Then, type DataTable } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import type { FleexWorld } from '../support/world';
import { loadSeedEnv } from '../../../lib/seed-env';
import { feeDocOf, mustOk, putawayAll } from './wp07.steps';

/**
 * 费用项五标量卷 step 定义（第 42 轮，feeitem-scalars.feature）。
 *
 * 与 wp07.steps / feeitem-hit.steps 的分工：隔离仓、方案、挂载、产品
 * 造数与费用单回查（feeDocOf）复用 wp07 既有 step；本文件只补五标量
 * 专属能力——
 * ① 五标量保存载荷构造（wp07 的 feeItemBody 只透传 dimDivisor，其余
 *    四标量不在其参数面）：参数表五标量行写数值 = 落值、写 null =
 *    显式 null、不写 = 请求体省略该键，三种形态逐项可控；
 * ② 创建响应 / GET 回读的五标量逐项断言（null 严格判等、数值
 *    1e-9 容差比对，与 feeitem-hit 行金额断言同口径）；
 * ③ 五标量试算（OMP /api/omp/freight/trial，与实扣同源
 *    BillingTrialService；只断 OPERATION_FEE 行，物流费行不涉）；
 * ④ 多箱多产品入库链（建单多行 → 逐箱收货 receiveBox → 结束收货
 *    → putawayAll 上架完成），供 ELIGIBLE_BOX_QTY 实扣断言。
 * 余额中性化复用第 32 轮 @r32balance 钩子（feeitem-hit.steps 注册，
 * 本卷 feature 同标签触发），本文件不重复注册。
 */
const seed = loadSeedEnv();
const A = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;

const SCALAR_KEYS = ['freeQty', 'dimDivisor', 'boxWeightLimitLb', 'minCharge', 'maxCharge'] as const;

// ------------------------------------------------------------ ① 载荷构造

function parseTiers(spec: string) {
  return spec.split(';').map((part) => {
    const m = part.trim().match(/^\(([^,]+),([^\]]+)\]=(.+)$/);
    assert.ok(m, `分档写法无法解析：${part}`);
    return { rangeFrom: Number(m[1]), rangeTo: Number(m[2]), unitPrice: Number(m[3]) };
  });
}

/** 五标量参数行 → 请求体片段：数值落值 / "null" 显式 null / 缺行省略键。 */
function scalarFragment(p: Record<string, string>): Record<string, unknown> {
  const frag: Record<string, unknown> = {};
  for (const key of SCALAR_KEYS) {
    if (p[key] === undefined) continue;
    frag[key] = p[key] === 'null' ? null : Number(p[key]);
  }
  return frag;
}

function scalarFeeItemBody(name: string, p: Record<string, string>): Record<string, unknown> {
  const tiers = p.tiers
    ? parseTiers(p.tiers)
    : [{ rangeFrom: null, rangeTo: null, unitPrice: Number(p.tierPrice ?? 0) }];
  const body: Record<string, unknown> = {
    name,
    category: p.category,
    calcVariable: p.calcVariable,
    pricingMode: p.pricingMode ?? 'PER_UNIT',
    rules: [{ tiers }],
    // F14 口径：适用渠道必填非空，全渠道显式 ALL_CHANNELS（与 wp07 构造器同口径）。
    applicableChannels: ['ALL_CHANNELS'],
    ...scalarFragment(p),
  };
  if (p.weightUnit) body.weightUnit = p.weightUnit;
  if (p.weightBasis) body.weightBasis = p.weightBasis;
  return body;
}

When(
  '新建五标量费用项 {string}，参数如下：',
  async function (this: FleexWorld, name: string, table: DataTable) {
    const body = scalarFeeItemBody(name, table.rowsHash());
    const res = await this.client.createFeeItem(body);
    mustOk(res, `建五标量费用项 ${name}`);
    this.wp07FeeItems[name] = res.body.data.id as number;
    this.r42FeeItemBodies[name] = body;
    this.wp07Result = res;
  },
);

When(
  '尝试新建五标量费用项 {string}，参数如下：',
  async function (this: FleexWorld, name: string, table: DataTable) {
    this.attemptResult = await this.client.createFeeItem(scalarFeeItemBody(name, table.rowsHash()));
  },
);

Then(
  '五标量尝试被拦截，HTTP 状态码为 {int}，文案含 {string}',
  function (this: FleexWorld, status: number, fragment: string) {
    assert.ok(this.attemptResult, '应先有一次五标量尝试');
    assert.equal(
      this.attemptResult!.status,
      status,
      `HTTP 实际 ${this.attemptResult!.status}：${JSON.stringify(this.attemptResult!.body)}`,
    );
    const message = String((this.attemptResult!.body as any).message ?? '');
    assert.ok(message.includes(fragment), `文案应含「${fragment}」，实际：${message}`);
  },
);

// ------------------------------------------------------------ ② 改写与断言

When(
  '运营改写费用项 {string} 五标量为：',
  async function (this: FleexWorld, name: string, table: DataTable) {
    const id = this.wp07FeeItems[name];
    assert.ok(id, `费用项「${name}」应先创建`);
    const stored = this.r42FeeItemBodies[name];
    assert.ok(stored, `费用项「${name}」应有保存载荷留存`);
    // 表内出现的标量行覆盖旧值（数值落值 / null 清空），未出现的行保留旧值。
    const body = { ...stored, ...scalarFragment(table.rowsHash()) };
    const res = await this.client.updateFeeItem(id, body);
    mustOk(res, `改写费用项「${name}」五标量`);
    this.r42FeeItemBodies[name] = body;
  },
);

When(
  '运营改写费用项 {string} 并省略 freeQty',
  async function (this: FleexWorld, name: string) {
    const id = this.wp07FeeItems[name];
    assert.ok(id, `费用项「${name}」应先创建`);
    const stored = this.r42FeeItemBodies[name];
    assert.ok(stored, `费用项「${name}」应有保存载荷留存`);
    const body = { ...stored };
    delete body.freeQty;
    const res = await this.client.updateFeeItem(id, body);
    mustOk(res, `改写费用项「${name}」（省略 freeQty）`);
    this.r42FeeItemBodies[name] = body;
  },
);

function assertScalars(actual: any, expected: Record<string, string>, where: string) {
  assert.ok(actual, `${where}应有费用项数据`);
  for (const key of SCALAR_KEYS) {
    if (expected[key] === undefined) continue;
    const got = actual[key];
    if (expected[key] === 'null') {
      assert.strictEqual(got, null, `${where} ${key} 应为 null（清空/未设置），实际 ${JSON.stringify(got)}`);
    } else {
      assert.ok(
        got !== null && got !== undefined && Math.abs(Number(got) - Number(expected[key])) < 1e-9,
        `${where} ${key} 应为 ${expected[key]}，实际 ${JSON.stringify(got)}`,
      );
    }
  }
}

Then(
  '费用项 {string} 创建响应五标量为：',
  function (this: FleexWorld, name: string, table: DataTable) {
    assert.ok(this.wp07Result, '应先有创建响应');
    assertScalars(this.wp07Result!.body.data, table.rowsHash(), `费用项「${name}」创建响应`);
  },
);

Then(
  '费用项 {string} 回读五标量为：',
  async function (this: FleexWorld, name: string, table: DataTable) {
    const res = await this.client.getFeeItem(this.wp07FeeItems[name]);
    mustOk(res, `回读费用项「${name}」`);
    assertScalars(res.body.data, table.rowsHash(), `费用项「${name}」回读`);
  },
);

// ------------------------------------------------------------ ③ 试算

const isoToday = () => {
  const d = new Date();
  const mm = String(d.getMonth() + 1).padStart(2, '0');
  const dd = String(d.getDate()).padStart(2, '0');
  return `${d.getFullYear()}-${mm}-${dd}`;
};

async function trialIsolated(
  world: FleexWorld,
  body: Record<string, unknown>,
) {
  assert.ok(world.wp07WarehouseId, '应先建隔离仓库');
  const res = await world.client.trialOutbound({
    customerId: CID,
    warehouseId: world.wp07WarehouseId!,
    channelCode: 'USPS',
    businessDate: isoToday(),
    ...body,
  });
  mustOk(res, '五标量试算');
  world.r42Trial = res.body.data as any;
}

When(
  '试算隔离仓出库：件数 {int}，实重 {float} kg，无尺寸',
  async function (this: FleexWorld, qty: number, weightKg: number) {
    await trialIsolated(this, { qty, actualWeightKg: weightKg });
  },
);

When(
  '试算隔离仓出库：件数 {int}，实重 {float} kg，尺寸 {int}×{int}×{int} cm',
  async function (this: FleexWorld, qty: number, weightKg: number, l: number, w: number, h: number) {
    await trialIsolated(this, {
      qty,
      actualWeightKg: weightKg,
      lengthCm: l,
      widthCm: w,
      heightCm: h,
    });
  },
);

function trialOperationLine(world: FleexWorld, itemName: string) {
  assert.ok(world.r42Trial, '应先执行试算');
  return (world.r42Trial.lines as any[]).find(
    (l) => l.kind === 'OPERATION_FEE' && l.name === itemName,
  );
}

Then(
  '试算结果含操作费行 {string} 金额为 {float}',
  function (this: FleexWorld, item: string, expected: number) {
    const line = trialOperationLine(this, item);
    assert.ok(line, `试算应含操作费行「${item}」，实际行：${JSON.stringify(this.r42Trial.lines)}`);
    assert.ok(
      Math.abs(Number(line.amount) - expected) < 1e-9,
      `操作费行「${item}」金额应为 ${expected}（场景自设输入推导），实际 ${line.amount}`,
    );
  },
);

Then('试算结果不含操作费行 {string}', function (this: FleexWorld, item: string) {
  const line = trialOperationLine(this, item);
  assert.ok(
    !line,
    `试算不应含操作费行「${item}」（减免量覆盖全部计费量应不出线），实际行：${JSON.stringify(line)}`,
  );
});

// ------------------------------------------------------------ ④ 多箱入库实扣链

When(
  '演示客户多箱入库上架至隔离仓库位，箱明细如下：',
  async function (this: FleexWorld, table: DataTable) {
    assert.ok(this.wp07WarehouseId, '应先建隔离仓库');
    const rows = table.hashes() as { sku: string; qty: string }[];
    assert.ok(rows.length > 0, '箱明细不应为空');
    const byProduct = new Map<number, number>();
    for (const row of rows) {
      const pid = this.wp07Products[row.sku];
      assert.ok(pid, `产品「${row.sku}」应先创建`);
      byProduct.set(pid, (byProduct.get(pid) ?? 0) + Number(row.qty));
    }
    const created = await this.client.createInboundOrder(A, {
      customerId: CID,
      warehouseId: this.wp07WarehouseId!,
      arrivalType: 'CARTON',
      trackingNo: `R42-IN-${Date.now()}`,
      lines: [...byProduct.entries()].map(([productId, forecastQty]) => ({ productId, forecastQty })),
    });
    mustOk(created, '建多箱入库单');
    const inboundId = created.body.data.id as number;
    this.r42InboundId = inboundId;
    this.wp07InboundIds.push(inboundId);
    mustOk(await this.client.submitInboundOrder(A, inboundId), '提交入库单');
    mustOk(await this.client.approveInbound(inboundId), '审核入库单');
    for (let i = 0; i < rows.length; i++) {
      const pid = this.wp07Products[rows[i].sku];
      const rb = await this.client.receiveBox(
        inboundId,
        `R42-BOX-${Date.now()}-${i}`,
        pid,
        Number(rows[i].qty),
      );
      mustOk(rb, `逐箱收货第 ${i + 1} 箱（${rows[i].sku}）`);
    }
    mustOk(await this.client.finishReceiving(inboundId), '结束收货');
    await putawayAll(this, inboundId);
  },
);

Then(
  '多箱入库单费用单中费用项 {string} 行金额为 {float}，计费量为 {int}',
  async function (this: FleexWorld, item: string, expected: number, expectedQty: number) {
    assert.ok(this.r42InboundId, '应先完成多箱入库');
    const doc = await feeDocOf(this, CID, 'INBOUND', this.r42InboundId!);
    const lines = (doc.lines as any[]).filter(
      (l) => l.feeItemId === this.wp07FeeItems[item] && l.side === 'RECEIVABLE',
    );
    assert.equal(
      lines.length,
      1,
      `费用项「${item}」应收行应恰 1 行，实际 ${lines.length} 行：${JSON.stringify((doc.lines as any[]).map((l) => l.feeItemName))}`,
    );
    assert.equal(
      Number(lines[0].qty),
      expectedQty,
      `费用项「${item}」行计费量应为 ${expectedQty}（合格箱数：等于上限箱 + 上限内箱，超上限箱不计），实际 ${lines[0].qty}；痕迹：${lines[0].calcTrace}`,
    );
    assert.ok(
      Math.abs(Number(lines[0].amount) - expected) < 1e-9,
      `费用项「${item}」行金额应为 ${expected}（合格箱数 ${expectedQty} × 单价，场景自设输入推导），实际 ${lines[0].amount}`,
    );
  },
);
