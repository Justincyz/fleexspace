import { When, Then, After, type DataTable } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import type { FleexWorld } from '../support/world';
import { loadSeedEnv } from '../../../lib/seed-env';
import { insertForeignTenantPlanFixture, deleteForeignTenantPlanFixture } from '../../../lib/db';
import { mustOk } from './wp07.steps';

/**
 * 第 45 轮 · 完整性兜底 step 定义。
 * 依据：backend/README §70（服务层配合：方案编码前置查重 / 仓租档
 * 与省州请求内重复前置校验 / counted_qty 既有服务层拦截）+ 第十九
 * 支迁移落定口径。造景 step（隔离仓、建品上架、发起盘点、取消盘点、
 * 盘点单状态）复用 wp07/wp03 既有原文，通用拦截断言复用 wp05 的
 * 「该尝试被拦截…」（读 world.attemptResult）；本文件只补本卷专属
 * 能力：方案编码三腿的建/试/废弃与列表计数、他租户方案 DbTool
 * 夹具（lib/db.ts 第 45 轮组，登记见 feature 文件头）、仓租表重复
 * 档保存尝试与回读、省州税费重复行保存尝试与回读、盘点负数实盘
 * 提交尝试。
 * 断言口径：拦截一律钉 HTTP 状态 + 错误码 + 服务层原文（§70 逐字
 * 文案）；放行腿一律以回读面复核落档形态（列表计数 / 档序 / 省州
 * 行数），不以 200 响应本身冒充落档。
 */
const seed = loadSeedEnv();
const CID = seed.CUSTOMER_ID;
const TENANT = seed.TENANT_ID;

const DB_TIMEOUT_MS = 120_000;

function allMonths(rate: number): Record<string, number> {
  const out: Record<string, number> = {};
  for (let m = 1; m <= 12; m++) out[String(m)] = rate;
  return out;
}

function planBody(world: FleexWorld, code: string, validFrom: string, validTo: string) {
  assert.ok(world.wp07WarehouseId, '应先建隔离仓库（wp07 step 落 wp07WarehouseId）');
  return {
    code,
    name: `QA 第 45 轮方案 ${code}`,
    type: 'RECEIVABLE',
    customerId: CID,
    warehouseId: world.wp07WarehouseId!,
    currency: 'USD',
    validFrom,
    validTo,
  };
}

// ---------------------------------------------------------- 方案编码三腿

When(
  '以编码 {string} 为演示客户在隔离仓新建方案，有效期 {string} 至 {string}',
  async function (this: FleexWorld, code: string, from: string, to: string) {
    const res = await this.client.createPricingPlan(planBody(this, code, from, to));
    mustOk(res, `建方案 ${code}`);
    this.r45Plans[code] = (res.body.data as any).id as number;
  },
);

When(
  '尝试以编码 {string} 为演示客户在隔离仓新建方案，有效期 {string} 至 {string}',
  async function (this: FleexWorld, code: string, from: string, to: string) {
    this.attemptResult = await this.client.createPricingPlan(planBody(this, code, from, to));
  },
);

Then(
  '第45轮方案 {string} 状态为 {string}',
  async function (this: FleexWorld, code: string, status: string) {
    assert.ok(this.r45Plans[code], `应先建方案 ${code}`);
    const res = await this.client.getPricingPlan(this.r45Plans[code]);
    mustOk(res, `读方案 ${code}`);
    assert.equal(
      (res.body.data as any).status,
      status,
      `方案 ${code} 状态实际 ${(res.body.data as any).status}`,
    );
  },
);

Then(
  '租户内编码为 {string} 的方案恰有 {int} 份',
  async function (this: FleexWorld, code: string, count: number) {
    const res = await this.client.listPricingPlans();
    mustOk(res, '方案列表');
    const rows = (res.body.data as any[]).filter((p) => p.code === code);
    assert.equal(rows.length, count, `编码 ${code} 方案数实际 ${rows.length}（撞码不得落第二份）`);
  },
);

When('带二次确认废弃第45轮方案 {string}', async function (this: FleexWorld, code: string) {
  assert.ok(this.r45Plans[code], `应先建方案 ${code}`);
  const res = await this.client.discardPricingPlan(this.r45Plans[code], true);
  mustOk(res, `废弃方案 ${code}`);
});

// ---------------------------------------------------------- 他租户方案夹具（DbTool 登记腿）

When(
  '经 DbTool 落他租户方案夹具，编码 {string}',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld, code: string) {
    this.r45ForeignPlanId = await insertForeignTenantPlanFixture({
      tenantId: TENANT + 900_000,
      code,
    });
  },
);

Then(
  '他租户方案夹具已清理',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld) {
    assert.ok(this.r45ForeignPlanId, '应先落他租户方案夹具');
    await deleteForeignTenantPlanFixture(this.r45ForeignPlanId!);
    this.r45ForeignPlanId = undefined;
  },
);

/** 兜底清理：场景中途失败时夹具行不留痕（正常路径已由 feature 末步清理）。 */
After({ tags: '@integrity-guards', timeout: DB_TIMEOUT_MS }, async function (this: FleexWorld) {
  if (this.r45ForeignPlanId !== undefined) {
    await deleteForeignTenantPlanFixture(this.r45ForeignPlanId);
    this.r45ForeignPlanId = undefined;
  }
});

// ---------------------------------------------------------- 仓租档请求内重复

When(
  '尝试保存方案 {string} 仓租表：两档起始天数均为 {int}',
  async function (this: FleexWorld, code: string, day: number) {
    assert.ok(this.r45Plans[code], `应先建方案 ${code}`);
    this.attemptResult = await this.client.saveRentTable(this.r45Plans[code], {
      inventoryType: 'PRODUCT',
      tiers: [
        { fromAgeDays: day, toAgeDays: 45, monthlyRates: allMonths(1) },
        { fromAgeDays: day, toAgeDays: null, monthlyRates: allMonths(2) },
      ],
    });
  },
);

When(
  '保存方案 {string} 仓租表：两档起始天数 {int} 与 {int}',
  async function (this: FleexWorld, code: string, day1: number, day2: number) {
    assert.ok(this.r45Plans[code], `应先建方案 ${code}`);
    const res = await this.client.saveRentTable(this.r45Plans[code], {
      inventoryType: 'PRODUCT',
      tiers: [
        { fromAgeDays: day1, toAgeDays: day2 - 1, monthlyRates: allMonths(1) },
        { fromAgeDays: day2, toAgeDays: null, monthlyRates: allMonths(2) },
      ],
    });
    mustOk(res, `保存仓租表 ${code}`);
  },
);

Then(
  '方案 {string} 仓租表回读档起始天数依次为 {int} 与 {int}',
  async function (this: FleexWorld, code: string, day1: number, day2: number) {
    assert.ok(this.r45Plans[code], `应先建方案 ${code}`);
    const res = await this.client.getRentTable(this.r45Plans[code], 'PRODUCT');
    mustOk(res, `回读仓租表 ${code}`);
    const tiers = (res.body.data as any).tiers as any[];
    assert.equal(tiers.length, 2, `仓租档数实际 ${tiers.length}`);
    assert.deepEqual(
      tiers.map((t) => t.fromAgeDays),
      [day1, day2],
      '仓租档起始天数应按回读序恰为两档互异值',
    );
  },
);

// ---------------------------------------------------------- 省州请求内重复

When('直建第45轮物流费，渠道 {string}', async function (this: FleexWorld, channel: string) {
  const res = await this.client.createFreightDirect({
    name: `R45-${channel}`,
    channelCode: channel,
    method: 'BAND_TOTAL',
    unitSystem: 'KG',
    divisor: 5000,
    weightCarry: false,
  });
  mustOk(res, '直建第45轮物流费');
  this.r45FreightId = (res.body.data as any).id as number;
});

function surchargeBody(world: FleexWorld, name: string, table: DataTable) {
  assert.ok(world.r45FreightId, '应先直建第45轮物流费');
  return {
    freightId: world.r45FreightId!,
    name,
    category: 'TAX',
    calcType: 'PERCENT',
    ratePct: 3,
    pctBase: 'BASE_FREIGHT',
    provinceRates: table.hashes().map((r) => ({ province: r.province, ratePct: Number(r.ratePct) })),
  };
}

When(
  '尝试为第45轮物流费保存省州税费 {string}，省州费率如下：',
  async function (this: FleexWorld, name: string, table: DataTable) {
    this.attemptResult = await this.client.saveSurcharge(surchargeBody(this, name, table));
  },
);

When(
  '为第45轮物流费保存省州税费 {string}，省州费率如下：',
  async function (this: FleexWorld, name: string, table: DataTable) {
    const res = await this.client.saveSurcharge(surchargeBody(this, name, table));
    mustOk(res, `保存省州税费 ${name}`);
  },
);

Then(
  '第45轮物流费附加费 {string} 省州费率行恰 {int} 行',
  async function (this: FleexWorld, name: string, count: number) {
    assert.ok(this.r45FreightId, '应先直建第45轮物流费');
    const res = await this.client.listFreightSurcharges(this.r45FreightId!);
    mustOk(res, '附加费回读');
    const view = (res.body.data as any[]).find((v) => v.surcharge?.name === name);
    assert.ok(view, `回读应含附加费 ${name}`);
    assert.equal(
      (view.provinceRates as any[]).length,
      count,
      `附加费 ${name} 省州费率行数实际 ${(view.provinceRates as any[]).length}`,
    );
  },
);

// ---------------------------------------------------------- 盘点负数实盘

When(
  '按实盘数提交第45轮盘点：首行实盘为负数、其余行为账面',
  async function (this: FleexWorld) {
    assert.ok(this.stocktakeId, '应先以 wp03 step 发起盘点（落 stocktakeId）');
    const detail = await this.client.stocktakeDetail(this.stocktakeId!);
    mustOk(detail, '盘点单详情');
    const lines = (detail.body.data as any).lines as any[];
    assert.ok(lines.length > 0, '盘点行应存在');
    const counted: Record<number, number> = {};
    lines.forEach((l, i) => {
      counted[l.inventoryId] = i === 0 ? -1 : l.bookQty;
    });
    this.attemptResult = await this.client.submitStocktake(this.stocktakeId!, counted);
  },
);

Then('第45轮盘点单状态为 {string}', async function (this: FleexWorld, status: string) {
  assert.ok(this.stocktakeId, '应先以 wp03 step 发起盘点（落 stocktakeId）');
  const detail = await this.client.stocktakeDetail(this.stocktakeId!);
  mustOk(detail, '盘点单详情');
  const data = detail.body.data as any;
  const actual = data?.order?.status ?? data?.status;
  assert.equal(actual, status, `盘点单状态实际 ${actual}（经详情面回读，不读动作响应缓存）`);
});
