import { When, Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import type { FleexWorld } from '../support/world';
import { loadSeedEnv } from '../../../lib/seed-env';
import { mustOk, stockIn, stockInUntilReceived, putawayAll } from './wp07.steps';
import { runSql } from '../../../lib/db';

/**
 * WP-07 卷第 26 轮补转 step 定义（计费侧端点补齐后的缺口腿收官）。
 *
 * 端点接法见 backend/README §39.4（契约 OMP v1.0.10 / OMS v1.0.10）：
 * - TC-WP07-011 装柜方式触发腿：OMS 建单 loadingType 录入面
 *   （省略 = 未录入 null、条件不命中——与 arrivalType 省略默认 CARTON
 *   有意不同，§39.1①）。
 * - TC-WP07-018~021 仓租：方案仓租表保存/查询 + ops 日结手动触发
 *   （与定时任务同一 service 方法）。金额断言仍受机制版黄金数据集
 *   批准门约束：只断结构（单据生成/幂等/状态）、时点（归属日）、
 *   数量与痕迹中的库龄/档费率——费率均为本场景自设输入、非黄金值。
 * - TC-WP07-023 设值腿：预警余额 REST 设/清 + 客户详情回读。
 * - TC-WP07-024：授信 REST 读写 + ops 到期清零触发（替代 DbTool 直写）。
 * - TC-WP07-025：全局计费设置 REST 读写 + 前置计费行为（收货完成
 *   时点生成、上架不重单、名单外不前置）。
 *
 * 场景方案/仓库口径与 wp07.steps 同：隔离仓库 + 场景方案自建，
 * 断言相对基线或场景内定量。通用拦截断言复用 wp05 的 attemptResult 通道。
 */
const seed = loadSeedEnv();
const CID = seed.CUSTOMER_ID;
const CID3 = seed.CUSTOMER3_ID!;

const isoDate = (d: Date) => d.toISOString().slice(0, 10);
function daysFromNow(n: number): string {
  const d = new Date();
  d.setDate(d.getDate() + n);
  return isoDate(d);
}
function addDays(iso: string, n: number): string {
  const d = new Date(`${iso}T00:00:00Z`);
  d.setUTCDate(d.getUTCDate() + n);
  return d.toISOString().slice(0, 10);
}
function approx(actual: unknown, expected: number, what: string) {
  assert.ok(
    Math.abs(Number(actual) - expected) < 1e-9,
    `${what}应为 ${expected}，实际 ${actual}`,
  );
}

// ---------------------------------------------------------- 011 装柜方式触发腿

When(
  '产品 {string} 以 {string} 到仓方式、{string} 装柜方式入库上架 {int} 件至隔离仓库位',
  async function (this: FleexWorld, sku: string, arrivalType: string, loadingType: string, qty: number) {
    await stockIn(this, sku, qty, arrivalType, undefined, loadingType);
  },
);

When(
  '产品 {string} 以 {string} 到仓方式、不录装柜方式入库上架 {int} 件至隔离仓库位',
  async function (this: FleexWorld, sku: string, arrivalType: string, qty: number) {
    await stockIn(this, sku, qty, arrivalType);
  },
);

Then('最近入库单装柜方式为 {string}', function (this: FleexWorld, loadingType: string) {
  assert.ok(this.wp07LastInbound, '应先有建单回执');
  assert.equal(
    this.wp07LastInbound.loadingType,
    loadingType,
    `建单回执装柜方式实际 ${this.wp07LastInbound.loadingType}`,
  );
});

Then('最近入库单装柜方式为空', function (this: FleexWorld) {
  assert.ok(this.wp07LastInbound, '应先有建单回执');
  assert.equal(
    this.wp07LastInbound.loadingType ?? null,
    null,
    `省略录入时装柜方式应为 null（未录入），实际 ${this.wp07LastInbound.loadingType}`,
  );
});

// ---------------------------------------------------------- 018~021 仓租表

type TierSpec = { fromAgeDays: number; toAgeDays: number | null; monthlyRates: Record<string, number> };

function allMonths(rate: number): Record<string, number> {
  const out: Record<string, number> = {};
  for (let m = 1; m <= 12; m++) out[String(m)] = rate;
  return out;
}

async function saveRentTiers(world: FleexWorld, planCode: string, tiers: TierSpec[]) {
  const res = await world.client.saveRentTable(world.wp07Plans[planCode], {
    inventoryType: 'PRODUCT',
    tiers,
  });
  mustOk(res, `保存仓租表 ${planCode}`);
  world.wp07Result = res;
  return res;
}

When(
  '保存方案 {string} 仓租表：单档 1 天起不限，费率仅 {int} 月为 {float}',
  async function (this: FleexWorld, planCode: string, month: number, rate: number) {
    await saveRentTiers(this, planCode, [
      { fromAgeDays: 1, toAgeDays: null, monthlyRates: { [String(month)]: rate } },
    ]);
  },
);

When(
  '保存方案 {string} 仓租表：逐日费率档 1天0、2天0.5、3天0.65、4天0.75、5至8天1.0、9天起1.5（每月同率）',
  async function (this: FleexWorld, planCode: string) {
    await saveRentTiers(this, planCode, [
      { fromAgeDays: 1, toAgeDays: 1, monthlyRates: allMonths(0) },
      { fromAgeDays: 2, toAgeDays: 2, monthlyRates: allMonths(0.5) },
      { fromAgeDays: 3, toAgeDays: 3, monthlyRates: allMonths(0.65) },
      { fromAgeDays: 4, toAgeDays: 4, monthlyRates: allMonths(0.75) },
      { fromAgeDays: 5, toAgeDays: 8, monthlyRates: allMonths(1.0) },
      { fromAgeDays: 9, toAgeDays: null, monthlyRates: allMonths(1.5) },
    ]);
  },
);

When(
  '保存方案 {string} 仓租表：45 天内全月费率 0、46 天起全月费率 1.0',
  async function (this: FleexWorld, planCode: string) {
    await saveRentTiers(this, planCode, [
      { fromAgeDays: 1, toAgeDays: 45, monthlyRates: allMonths(0) },
      { fromAgeDays: 46, toAgeDays: null, monthlyRates: allMonths(1.0) },
    ]);
  },
);

When(
  '保存方案 {string} 仓租表：单档 1 天起不限、全月费率 1.0',
  async function (this: FleexWorld, planCode: string) {
    await saveRentTiers(this, planCode, [
      { fromAgeDays: 1, toAgeDays: null, monthlyRates: allMonths(1.0) },
    ]);
  },
);

Then('仓租表保存结果缺月报警为 {int} 条', function (this: FleexWorld, n: number) {
  const warnings = (this.wp07Result?.body.data as any)?.missingMonthWarnings as string[];
  assert.ok(Array.isArray(warnings), '保存结果应含 missingMonthWarnings');
  assert.equal(warnings.length, n, `缺月报警实际 ${warnings.length} 条：${JSON.stringify(warnings)}`);
});

Then(
  '仓租表保存结果缺月报警首条含 {string} 与 {string}',
  function (this: FleexWorld, a: string, b: string) {
    const warnings = (this.wp07Result?.body.data as any)?.missingMonthWarnings as string[];
    assert.ok(warnings?.length > 0, '应有缺月报警');
    assert.ok(warnings[0].includes(a), `首条报警应含「${a}」，实际：${warnings[0]}`);
    assert.ok(warnings[0].includes(b), `首条报警应含「${b}」，实际：${warnings[0]}`);
  },
);

When('尝试查询方案 {string} 仓租表', async function (this: FleexWorld, planCode: string) {
  this.attemptResult = await this.client.getRentTable(this.wp07Plans[planCode], 'PRODUCT');
});

Then(
  '仓租表回读：方案 {string} 档数为 {int}，首档费率月份数为 {int}',
  async function (this: FleexWorld, planCode: string, tierCount: number, monthCount: number) {
    const res = await this.client.getRentTable(this.wp07Plans[planCode], 'PRODUCT');
    mustOk(res, '回读仓租表');
    const tiers = (res.body.data as any).tiers as any[];
    assert.equal(tiers.length, tierCount, `档数实际 ${tiers.length}`);
    assert.equal(
      Object.keys(tiers[0].monthlyRates ?? {}).length,
      monthCount,
      `首档费率月份数实际 ${Object.keys(tiers[0].monthlyRates ?? {}).length}`,
    );
  },
);

Then(
  '仓租表回读：方案 {string} 首档 {int} 月费率为 {float}',
  async function (this: FleexWorld, planCode: string, month: number, rate: number) {
    const res = await this.client.getRentTable(this.wp07Plans[planCode], 'PRODUCT');
    mustOk(res, '回读仓租表');
    const tiers = (res.body.data as any).tiers as any[];
    approx(tiers[0].monthlyRates[String(month)], rate, `首档 ${month} 月费率`);
  },
);

// ---------------------------------------------------------- 018~021 仓租日结与仓租单

When('记录隔离仓场景产品 {string} 的批次日期', { timeout: 120000 }, async function (this: FleexWorld, sku: string) {
  const res = await this.client.locationStock(this.wp07WarehouseId!, {
    customerId: CID,
    productId: this.wp07Products[sku],
    page: 0,
    size: 200,
  });
  mustOk(res, '库位库存列表');
  const rows = ((res.body.data as any).items as any[]).filter((r) => Number(r.qtyTotal) > 0);
  assert.ok(rows.length > 0, '场景产品在隔离仓应有在库批次行');
  const dates = rows.map((r) => String(r.batchNo)).sort();
  // §144 仓租日结未来日拒绝：逐日递进造景原以未来日模拟库龄，
  // 现 DbTool 夹具把隔离仓场景批次回拨（库龄/档费率/金额预期
  // 不变，结算日全落过去），断言强度不变。回拨至少 40 天且须
  // 早于黄金用例固定结算日 2026-11-15（RENT-002）：2026-12-26
  // 后仅回拨 40 天批次日晚于结算日、无单可查（夜间 #18 归因），
  // 故回拨至不晚于 2026-11-01。
  const backdate = Math.max(
    40,
    Math.ceil((Date.parse(dates[0]) - Date.parse('2026-11-01')) / 86400000),
  );
  await runSql(
    `UPDATE inv_inventory SET batch_no = batch_no - ${backdate} WHERE warehouse_id = ${this.wp07WarehouseId} ` +
      `AND product_id = ${this.wp07Products[sku]} AND qty_total > 0 RETURNING id`,
  );
  this.wp07BatchDate = addDays(dates[0], -backdate);
});

When('触发仓租日结 {string}', async function (this: FleexWorld, rentDate: string) {
  const res = await this.client.runRentSettlement(rentDate);
  mustOk(res, '仓租日结触发');
  this.wp07RentCreated = (res.body.data as any).createdCount as number;
});

When('触发仓租日结（批次日 +{int} 天）', async function (this: FleexWorld, offset: number) {
  assert.ok(this.wp07BatchDate, '应先记录批次日期');
  const rentDate = addDays(this.wp07BatchDate!, offset);
  const res = await this.client.runRentSettlement(rentDate);
  mustOk(res, '仓租日结触发');
  this.wp07RentCreated = (res.body.data as any).createdCount as number;
});

Then('仓租日结生成单据数至少为 {int}', function (this: FleexWorld, n: number) {
  assert.ok(
    (this.wp07RentCreated ?? -1) >= n,
    `仓租日结生成数应 ≥ ${n}，实际 ${this.wp07RentCreated}（含同日其他已配表方案的同源生成，下限断言）`,
  );
});

Then('仓租日结生成单据数为 {int}', function (this: FleexWorld, n: number) {
  assert.equal(this.wp07RentCreated, n, `仓租日结生成数实际 ${this.wp07RentCreated}（幂等复触发应为 0）`);
});

async function rentDocOf(world: FleexWorld, rentDate: string) {
  const list = await world.client.feeDocuments(CID);
  mustOk(list, '费用单列表');
  const mine = (list.body.data as any[]).filter(
    (d) =>
      d.sourceType === 'RENT' && d.warehouseId === world.wp07WarehouseId && d.businessDate === rentDate,
  );
  assert.equal(
    mine.length,
    1,
    `隔离仓 ${rentDate} 仓租单应恰 1 张，实际 ${mine.length}（sourceRef=${world.wp07WarehouseId}@${rentDate}#PRODUCT）`,
  );
  const detail = await world.client.feeDocumentDetail(mine[0].id);
  mustOk(detail, '仓租单详情');
  return detail.body.data as any;
}

Then(
  '仓租日 {string} 的仓租单状态为 {string}，总额为 {float}',
  async function (this: FleexWorld, rentDate: string, status: string, total: number) {
    const doc = await rentDocOf(this, rentDate);
    assert.equal(doc.status, status, `仓租单状态实际 ${doc.status}`);
    approx(doc.totalAmount, total, '仓租单总额');
  },
);

Then(
  '仓租日 {string} 的仓租单行计费痕迹含 {string}',
  async function (this: FleexWorld, rentDate: string, fragment: string) {
    const doc = await rentDocOf(this, rentDate);
    const line = (doc.lines as any[]).find((l) => l.side === 'RECEIVABLE');
    assert.ok(line, '仓租单应有应收行');
    assert.ok(
      String(line.calcTrace).includes(fragment),
      `仓租单计费痕迹应含「${fragment}」，实际：${line.calcTrace}`,
    );
  },
);

Then(
  '批次日 +{int} 天的仓租单状态为 {string}，总额为 {float}',
  async function (this: FleexWorld, offset: number, status: string, total: number) {
    assert.ok(this.wp07BatchDate, '应先记录批次日期');
    const doc = await rentDocOf(this, addDays(this.wp07BatchDate!, offset));
    assert.equal(doc.status, status, `仓租单状态实际 ${doc.status}`);
    approx(doc.totalAmount, total, '仓租单总额');
  },
);

Then(
  '批次日 +{int} 天的仓租单行计费痕迹含 {string}',
  async function (this: FleexWorld, offset: number, fragment: string) {
    assert.ok(this.wp07BatchDate, '应先记录批次日期');
    const doc = await rentDocOf(this, addDays(this.wp07BatchDate!, offset));
    const line = (doc.lines as any[]).find((l) => l.side === 'RECEIVABLE');
    assert.ok(line, '仓租单应有应收行');
    assert.ok(
      String(line.calcTrace).includes(fragment),
      `仓租单计费痕迹应含「${fragment}」，实际：${line.calcTrace}`,
    );
  },
);

Then(
  '批次日 +{int} 天的仓租单行计费痕迹含 {string} 与 {string}',
  async function (this: FleexWorld, offset: number, a: string, b: string) {
    assert.ok(this.wp07BatchDate, '应先记录批次日期');
    const doc = await rentDocOf(this, addDays(this.wp07BatchDate!, offset));
    const line = (doc.lines as any[]).find((l) => l.side === 'RECEIVABLE');
    assert.ok(line, '仓租单应有应收行');
    assert.ok(String(line.calcTrace).includes(a), `计费痕迹应含「${a}」，实际：${line.calcTrace}`);
    assert.ok(String(line.calcTrace).includes(b), `计费痕迹应含「${b}」，实际：${line.calcTrace}`);
  },
);

Then(
  '批次日 +{int} 天的仓租单行计费痕迹含仓租日期（该日）',
  async function (this: FleexWorld, offset: number) {
    assert.ok(this.wp07BatchDate, '应先记录批次日期');
    const rentDate = addDays(this.wp07BatchDate!, offset);
    const doc = await rentDocOf(this, rentDate);
    const line = (doc.lines as any[]).find((l) => l.side === 'RECEIVABLE');
    assert.ok(line, '仓租单应有应收行');
    assert.ok(
      String(line.calcTrace).includes(`仓租日期 ${rentDate}`),
      `计费痕迹表头应含「仓租日期 ${rentDate}」，实际：${line.calcTrace}`,
    );
  },
);

Then(
  '夹具客户三授信 {string} 行为 {int}',
  async function (this: FleexWorld, currency: string, amount: number) {
    const row = await creditRow(this, currency);
    assert.ok(row, `应有 ${currency} 授信行`);
    approx(row.limitAmount, amount, `${currency} 授信额`);
  },
);

// ---------------------------------------------------------- 023 预警余额设值腿

When('运营经 REST 把演示客户预警余额设为 {int}', async function (this: FleexWorld, value: number) {
  mustOk(await this.client.setWarningBalance(CID, value), '设预警余额');
});

When('运营经 REST 清除演示客户预警余额', async function (this: FleexWorld) {
  mustOk(await this.client.setWarningBalance(CID, null), '清除预警余额');
});

Then('演示客户详情回读预警余额为 {int}', async function (this: FleexWorld, value: number) {
  const res = await this.client.getCustomer(CID);
  mustOk(res, '客户详情');
  approx((res.body.data as any).warningBalance, value, '回读预警余额');
});

Then('演示客户详情回读预警余额为空', async function (this: FleexWorld) {
  const res = await this.client.getCustomer(CID);
  mustOk(res, '客户详情');
  assert.equal(
    (res.body.data as any).warningBalance ?? null,
    null,
    `清除后预警余额应为空，实际 ${(res.body.data as any).warningBalance}`,
  );
});

// ---------------------------------------------------------- 024 授信 REST 读写与到期清零

async function setCredit(world: FleexWorld, currency: string, amount: number, expiryDate?: string) {
  const res = await world.client.setCreditLimit(CID3, {
    currency,
    limitAmount: amount,
    ...(expiryDate ? { expiryDate } : {}),
  });
  mustOk(res, `设授信 ${currency}`);
}

When(
  '运营经 REST 为夹具客户三设授信 {string} {int}，到期日为昨日',
  async function (this: FleexWorld, currency: string, amount: number) {
    await setCredit(this, currency, amount, daysFromNow(-1));
  },
);

When(
  '运营经 REST 为夹具客户三设授信 {string} {int}，到期日为明日',
  async function (this: FleexWorld, currency: string, amount: number) {
    await setCredit(this, currency, amount, daysFromNow(1));
  },
);

When(
  '运营经 REST 复位夹具客户三授信 {string} 额度为 0',
  async function (this: FleexWorld, currency: string) {
    await setCredit(this, currency, 0);
  },
);

async function creditRow(world: FleexWorld, currency: string) {
  const res = await world.client.getCreditLimits(CID3);
  mustOk(res, '授信行回读');
  return (res.body.data as any[]).find((r) => r.currency === currency);
}

Then(
  '夹具客户三授信 {string} 行为 {int} 且到期日为昨日',
  async function (this: FleexWorld, currency: string, amount: number) {
    const row = await creditRow(this, currency);
    assert.ok(row, `应有 ${currency} 授信行`);
    approx(row.limitAmount, amount, `${currency} 授信额`);
    assert.equal(row.expiryDate, daysFromNow(-1), `${currency} 到期日实际 ${row.expiryDate}`);
  },
);

Then(
  '夹具客户三授信 {string} 行为 {int} 且到期日为明日',
  async function (this: FleexWorld, currency: string, amount: number) {
    const row = await creditRow(this, currency);
    assert.ok(row, `应有 ${currency} 授信行`);
    approx(row.limitAmount, amount, `${currency} 授信额`);
    assert.equal(row.expiryDate, daysFromNow(1), `${currency} 到期日实际 ${row.expiryDate}`);
  },
);

Then(
  '夹具客户三授信 {string} 行为 {int} 且到期日为空',
  async function (this: FleexWorld, currency: string, amount: number) {
    const row = await creditRow(this, currency);
    assert.ok(row, `应有 ${currency} 授信行（清零保留行、额度归零）`);
    approx(row.limitAmount, amount, `${currency} 授信额`);
    assert.equal(row.expiryDate ?? null, null, `清零后到期日应清空，实际 ${row.expiryDate}`);
  },
);

When('运营触发授信到期清零', async function (this: FleexWorld) {
  const res = await this.client.runCreditExpiry();
  mustOk(res, '授信到期清零触发');
  this.wp07CreditCleared = (res.body.data as any).clearedCount as number;
});

Then('授信到期清零数至少为 {int}', function (this: FleexWorld, n: number) {
  assert.ok(
    (this.wp07CreditCleared ?? -1) >= n,
    `清零数应 ≥ ${n}，实际 ${this.wp07CreditCleared}`,
  );
});

Then('授信到期清零数为 {int}', function (this: FleexWorld, n: number) {
  assert.equal(this.wp07CreditCleared, n, `清零数实际 ${this.wp07CreditCleared}（幂等复触发应为 0）`);
});

// ---------------------------------------------------------- 025 计费设置与前置计费行为

Then('计费设置回读：前置计费为关且名单为空', async function (this: FleexWorld) {
  const res = await this.client.getBillingSettings();
  mustOk(res, '计费设置回读');
  const data = res.body.data as any;
  assert.equal(data.preChargeEnabled, false, `前置计费开关实际 ${data.preChargeEnabled}`);
  assert.equal(
    (data.preChargeCustomerIds as unknown[]).length,
    0,
    `前置计费名单应为空，实际 ${JSON.stringify(data.preChargeCustomerIds)}`,
  );
});

When('运营设置前置计费开启，名单为演示客户', async function (this: FleexWorld) {
  const res = await this.client.setPreCharge(true, [CID]);
  mustOk(res, '设前置计费（名单=演示客户）');
});

When('运营设置前置计费开启，名单为夹具客户三', async function (this: FleexWorld) {
  const res = await this.client.setPreCharge(true, [CID3]);
  mustOk(res, '设前置计费（名单=夹具客户三）');
});

When('运营设置前置计费关闭并清空名单', async function (this: FleexWorld) {
  const res = await this.client.setPreCharge(false, []);
  mustOk(res, '关前置计费并清空名单');
});

Then('计费设置回读：前置计费开启且名单含演示客户', async function (this: FleexWorld) {
  const res = await this.client.getBillingSettings();
  mustOk(res, '计费设置回读');
  const data = res.body.data as any;
  assert.equal(data.preChargeEnabled, true, `前置计费开关实际 ${data.preChargeEnabled}`);
  assert.ok(
    (data.preChargeCustomerIds as number[]).map(Number).includes(CID),
    `名单应含演示客户，实际 ${JSON.stringify(data.preChargeCustomerIds)}`,
  );
});

When(
  '产品 {string} 入库至收货完成 {int} 件至隔离仓（暂不上架）',
  async function (this: FleexWorld, sku: string, qty: number) {
    await stockInUntilReceived(this, sku, qty, 'CARTON');
  },
);

When('完成最近入库单上架', async function (this: FleexWorld) {
  const inboundId = this.wp07InboundIds[this.wp07InboundIds.length - 1];
  assert.ok(inboundId, '应先有入库单');
  await putawayAll(this, inboundId);
});

Then('最近入库单费用单数为 {int}', async function (this: FleexWorld, n: number) {
  const inboundId = this.wp07InboundIds[this.wp07InboundIds.length - 1];
  assert.ok(inboundId, '应先有入库单');
  const list = await this.client.feeDocuments(CID);
  mustOk(list, '费用单列表');
  const mine = (list.body.data as any[]).filter(
    (d) => d.sourceType === 'INBOUND' && d.sourceId === inboundId,
  );
  assert.equal(mine.length, n, `入库单 ${inboundId} 费用单数实际 ${mine.length}`);
});
