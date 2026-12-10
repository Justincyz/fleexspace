import { Given, When, Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { insertOrphanTxFixture, deleteOrphanTxFixture, inventoryRows } from '../../../lib/db';
import type { FleexWorld } from '../support/world';

/**
 * 第 38 轮 · TC-WP10-005 ★ 报表 F4 转化 step 定义。
 * 依据：契约 OMP v1.0.21 / OMS v1.0.18 + backend/README §63
 * （InventoryReportService：期间统计 + 库龄分析，次品分行 / 合计 =
 * 明细之和 / 负值 anomaly 照实呈现）+ frontend/README §39（四面抽验
 * 17 项）。断言口径：场景专属新产品（wp03 既有 step 建品）圈定流水
 * 全集，期间统计以产品筛选 + 场景时间窗回读；合计勾稽在回读数据上
 * 逐列复算（rows 逐列和 ≡ totals），不采信后端自报；期末另与库存
 * 汇总 stockOf 分质量勾稽；OMS/OMP 同口径以同参数双面逐行比对。
 * 脏账夹具：lib/db.insertOrphanTxFixture（feature 头已登记），
 * After 钩子按 doc_no 删除。退件处置链经 api-client 既有方法直走
 * （wp04 卷的退件 step 以种子产品 SKU 寻址、不能用于场景新品，故本
 * 卷以产品 id 重走同链，口径与 wp04-010 一致）。
 */
const seed = loadSeedEnv();
const A = seed.OMS_ACCOUNT;
const A2 = seed.OMS_ACCOUNT2;
const CID = seed.CUSTOMER_ID;
const CID2 = seed.CUSTOMER2_ID;
const WH = seed.WAREHOUSE_ID;
const TENANT = seed.TENANT_ID;

const LONG_MS = 120_000;

const PERIOD_COLS = [
  'openingQty',
  'inboundQty',
  'returnQty',
  'transferQty',
  'outboundQty',
  'adjustQty',
  'stocktakeQty',
  'disposalQty',
  'closingQty',
] as const;

function windowTo(): string {
  return new Date(Date.now() + 300_000).toISOString();
}

function todayUtc(): string {
  return new Date().toISOString().slice(0, 10);
}

/** 本场景产品的期间统计行（按质量取行；行集应恰属本场景产品）。 */
function periodRow(world: FleexWorld, quality: string) {
  const rows = (world.r38Period?.rows ?? []) as any[];
  const row = rows.find((r) => r.quality === quality && r.productId === world.r38ProductId);
  assert.ok(row, `期间统计应含 ${quality} 行，实际 ${JSON.stringify(rows)}`);
  return row;
}

/** 逐列复算：totals 每列 ≡ rows 逐列之和（F4 口径②的呈现层复核）。 */
function assertPeriodTotalsAreRowSums(period: any) {
  const rows = period.rows as any[];
  for (const col of PERIOD_COLS) {
    const sum = rows.reduce((s, r) => s + Number(r[col]), 0);
    assert.equal(
      Number(period.totals[col]),
      sum,
      `合计 ${col} 应等于明细之和 ${sum}，实际 ${period.totals[col]}`,
    );
  }
}

async function fetchOmpPeriod(world: FleexWorld) {
  assert.ok(world.r38WindowFrom && world.r38ProductId, '应先记录时间窗并登记场景产品');
  const res = await world.client.ompPeriodAnalysis({
    from: world.r38WindowFrom!,
    to: windowTo(),
    productId: world.r38ProductId!,
  });
  assert.equal(res.status, 200, `OMP 期间统计 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.code, '0');
  return res.body.data as any;
}

async function fetchOmsPeriod(world: FleexWorld, account: string) {
  const res = await world.client.omsPeriodAnalysis(account, {
    from: world.r38WindowFrom!,
    to: windowTo(),
    productId: world.r38ProductId!,
  });
  assert.equal(res.status, 200, `OMS 期间统计 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.code, '0');
  return res.body.data as any;
}

/** 两面期间统计逐行逐值比对（行按质量排序后逐字段 + totals 逐列）。 */
function assertPeriodEqual(omp: any, oms: any) {
  const key = (r: any) => `${r.customerId}|${r.warehouseId}|${r.productId}|${r.quality}`;
  const a = [...(omp.rows as any[])].sort((x, y) => key(x).localeCompare(key(y)));
  const b = [...(oms.rows as any[])].sort((x, y) => key(x).localeCompare(key(y)));
  assert.equal(b.length, a.length, `OMS 行数应与 OMP 一致（${a.length}），实际 ${b.length}`);
  for (let i = 0; i < a.length; i++) {
    for (const col of ['customerId', 'warehouseId', 'productId', 'quality', ...PERIOD_COLS, 'anomaly']) {
      assert.equal(b[i][col], a[i][col], `OMS/OMP 行 ${key(a[i])} 字段 ${col} 应一致`);
    }
    assert.deepEqual(b[i].anomalyReasons ?? [], a[i].anomalyReasons ?? []);
  }
  for (const col of PERIOD_COLS) assert.equal(oms.totals[col], omp.totals[col], `totals.${col} 双端应一致`);
  assert.equal((oms.anomalies as any[]).length, (omp.anomalies as any[]).length, 'anomalies 条数双端应一致');
}

// ---------------------------------------------------------- 造景
Given('记录报表场景时间窗起点', function (this: FleexWorld) {
  // 不回拨（第 37 轮定案口径）：同机同时钟、全套串行，本场景流水都在
  // 记录后经建品/入库链数秒才产生，起点即窗左界。
  this.r38WindowFrom = new Date().toISOString();
});

When('登记报表场景产品', function (this: FleexWorld) {
  assert.ok(this.wp03ProductId, '应先经 wp03 step 新建场景产品');
  this.r38ProductId = this.wp03ProductId;
});

/**
 * 次品上架处置状态（D0010 数据化）：与 wp04.steps 的
 * ensureDefectiveStockState 同语义的本地承接（幂等保证 DEFECTIVE_STOCK
 * 启用态存在；租户级配置多卷共用，不重复建、不冒充内置态）。
 */
async function ensureDefectiveStockState(world: FleexWorld): Promise<string> {
  const code = 'DEFECTIVE_STOCK';
  const list = await world.client.listDispositionStates();
  assert.equal(list.status, 200, `处置状态列表 HTTP ${list.status}：${JSON.stringify(list.body)}`);
  const found = (list.body.data as any[]).find((s) => s.code === code);
  if (!found) {
    const created = await world.client.createDispositionState({
      code,
      name: '次品入库',
      actionType: 'PUTAWAY_DEFECTIVE',
      targetPart: 'DEFECTIVE',
      destinationRequired: false,
      sortOrder: 20,
    });
    assert.equal(created.status, 200, `建次品入库状态 HTTP ${created.status}：${JSON.stringify(created.body)}`);
  } else if (!found.enabled) {
    const upd = await world.client.updateDispositionState(found.id, { enabled: true });
    assert.equal(upd.status, 200, `启用次品入库状态 HTTP ${upd.status}：${JSON.stringify(upd.body)}`);
  }
  return code;
}

When(
  '场景产品退件处置：预报 {int} 件、清点正品 {int} 次品 {int}、正品入正品区、次品入次品区',
  { timeout: LONG_MS },
  async function (this: FleexWorld, forecast: number, good: number, defective: number) {
    assert.ok(this.r38ProductId, '应先登记场景产品');
    const created = await this.client.createReturnOrder(A, {
      type: 'BUYER',
      customerId: CID,
      warehouseId: WH,
      trackingNo: `R38-RPT-${this.r38ProductId}-${Date.now()}`,
      fba: false,
      lines: [{ productId: this.r38ProductId, forecastQty: forecast }],
    });
    assert.equal(created.status, 200, `建退件单 HTTP ${created.status}：${JSON.stringify(created.body)}`);
    this.r38ReturnId = created.body.data.id as number;
    const lines = await this.client.omsReturnLines(A, this.r38ReturnId);
    this.r38ReturnLineId = (lines.body.data as any[])[0].id as number;
    const arrival = await this.client.registerReturnArrival(this.r38ReturnId);
    assert.equal(arrival.status, 200, `登记到仓 HTTP ${arrival.status}：${JSON.stringify(arrival.body)}`);
    const counted = await this.client.countReturn(this.r38ReturnId, this.r38ReturnLineId, good, defective);
    assert.equal(counted.status, 200, `清点 HTTP ${counted.status}：${JSON.stringify(counted.body)}`);
    const closed = await this.client.closeReturnCounting(this.r38ReturnId, true);
    assert.equal(closed.status, 200, `结束清点 HTTP ${closed.status}：${JSON.stringify(closed.body)}`);
    const posLoc = await this.client.seedPositiveLocationId();
    const pg = await this.client.processReturnGood(this.r38ReturnId, this.r38ReturnLineId, posLoc);
    assert.equal(pg.status, 200, `处置正品 HTTP ${pg.status}：${JSON.stringify(pg.body)}`);
    const code = await ensureDefectiveStockState(this);
    const defLoc = await this.client.seedDefectiveLocationId();
    const pd = await this.client.processReturnDefective(this.r38ReturnId, this.r38ReturnLineId, code, {
      locationId: defLoc,
    });
    assert.equal(pd.status, 200, `处置次品 HTTP ${pd.status}：${JSON.stringify(pd.body)}`);
  },
);

When(
  '直落无源出库脏账流水 {int} 件（夹具，单号登记待清理）',
  { timeout: LONG_MS },
  async function (this: FleexWorld, qty: number) {
    assert.ok(this.r38ProductId, '应先登记场景产品');
    this.r38OrphanDocNo = `QA38-ORPHAN-${this.r38ProductId}`;
    await insertOrphanTxFixture({
      tenantId: TENANT,
      customerId: CID,
      warehouseId: WH,
      productId: this.r38ProductId!,
      // 指向不存在的账本行：取产品 id 偏移的大额未用 id，避免与真实行相撞
      orphanInventoryId: 900_000_000 + this.r38ProductId!,
      qty,
      docNo: this.r38OrphanDocNo,
    });
  },
);

// ---------------------------------------------------------- 期间统计断言
When('查询 OMP 期间统计（场景产品、场景时间窗）', async function (this: FleexWorld) {
  this.r38Period = await fetchOmpPeriod(this);
});

Then(
  'OMP 期间统计正品行：期初 {int}、入库 {int}、退件 {int}、期末 {int}，且无异常标记',
  function (this: FleexWorld, opening: number, inbound: number, ret: number, closing: number) {
    const row = periodRow(this, 'POSITIVE');
    assert.equal(row.openingQty, opening);
    assert.equal(row.inboundQty, inbound);
    assert.equal(row.returnQty, ret);
    assert.equal(row.closingQty, closing);
    assert.equal(row.anomaly, false, '正品行不应带异常标记');
  },
);

Then(
  'OMP 期间统计次品行：退件 {int}、期末 {int}，且无异常标记',
  function (this: FleexWorld, ret: number, closing: number) {
    const row = periodRow(this, 'DEFECTIVE');
    assert.equal(row.returnQty, ret);
    assert.equal(row.closingQty, closing);
    assert.equal(row.anomaly, false, '次品行不应带异常标记');
  },
);

Then(
  'OMP 期间统计合计逐列等于明细之和、合计期末 {int}、异常清单为空',
  function (this: FleexWorld, closing: number) {
    assertPeriodTotalsAreRowSums(this.r38Period);
    assert.equal(this.r38Period.totals.closingQty, closing);
    assert.equal((this.r38Period.anomalies as any[]).length, 0, '异常清单应为空');
  },
);

Then('OMS 期间统计与 OMP 逐行逐值一致', async function (this: FleexWorld) {
  const oms = await fetchOmsPeriod(this, A);
  assertPeriodEqual(this.r38Period, oms);
});

Then(
  '期间期末与库存汇总勾稽：正品总量 {int}、次品总量 {int}',
  async function (this: FleexWorld, positive: number, defective: number) {
    const res = await this.client.stockSummary(CID, this.r38ProductId!);
    assert.equal(res.status, 200, `库存汇总 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    assert.equal(res.body.data.positiveTotal, positive, '正品总量应与期间期末勾稽');
    assert.equal(res.body.data.defectiveTotal, defective, '次品总量应与期间期末勾稽');
  },
);

// ---------------------------------------------------------- 库龄分析断言
When('查询 OMP 库龄分析（场景产品，统计日为今日）', async function (this: FleexWorld) {
  assert.ok(this.r38ProductId, '应先登记场景产品');
  const res = await this.client.ompAgeAnalysis({ productId: this.r38ProductId, asOf: todayUtc() });
  assert.equal(res.status, 200, `OMP 库龄分析 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.code, '0');
  this.r38Period = res.body.data;
});

Then(
  'OMP 库龄分析正品行：0~30 段 {int} 件、其余段为 0、总件数 {int}、平均库龄与批次日期勾稽',
  { timeout: LONG_MS },
  async function (this: FleexWorld, bucket: number, total: number) {
    const rows = (this.r38Period.rows as any[]).filter((r) => r.productId === this.r38ProductId);
    assert.equal(rows.length, 1, `库龄应恰一行，实际 ${JSON.stringify(rows)}`);
    const row = rows[0];
    assert.equal(row.quality, 'POSITIVE');
    assert.equal(row.bucket0To30, bucket);
    assert.equal(row.bucket31To60, 0);
    assert.equal(row.bucket61To90, 0);
    assert.equal(row.bucket91To180, 0);
    assert.equal(row.bucketOver180, 0);
    assert.equal(row.totalQty, total);
    assert.equal(row.anomaly, false);
    // 平均库龄以账本行批次日期（DbTool 只读回读）独立复算：asOf − 上架日 + 1
    const inv = await inventoryRows(TENANT, CID, WH, this.r38ProductId!);
    assert.equal(inv.length, 1, '账本应恰一行（单批次）');
    const batch = inv[0].batchNo;
    const age =
      Math.round(
        (Date.parse(`${todayUtc()}T00:00:00Z`) - Date.parse(`${batch}T00:00:00Z`)) / 86_400_000,
      ) + 1;
    assert.ok(
      Math.abs(Number(row.averageAgeDays) - age) < 0.011,
      `平均库龄应为 ${age}（批次 ${batch}），实际 ${row.averageAgeDays}`,
    );
  },
);

Then(
  'OMP 库龄分析合计逐列等于明细之和、合计总件数 {int}',
  function (this: FleexWorld, total: number) {
    const rows = this.r38Period.rows as any[];
    const totals = this.r38Period.totals as any;
    for (const col of ['bucket0To30', 'bucket31To60', 'bucket61To90', 'bucket91To180', 'bucketOver180', 'totalQty']) {
      const sum = rows.reduce((s, r) => s + Number(r[col]), 0);
      assert.equal(Number(totals[col]), sum, `库龄合计 ${col} 应等于明细之和 ${sum}`);
    }
    assert.equal(totals.totalQty, total);
  },
);

Then('OMS 库龄分析与 OMP 逐行逐值一致', async function (this: FleexWorld) {
  const res = await this.client.omsAgeAnalysis(A, { productId: this.r38ProductId, asOf: todayUtc() });
  assert.equal(res.status, 200, `OMS 库龄分析 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  const oms = res.body.data as any;
  const a = this.r38Period.rows as any[];
  const b = oms.rows as any[];
  assert.equal(b.length, a.length, 'OMS 库龄行数应与 OMP 一致');
  const intCols = ['bucket0To30', 'bucket31To60', 'bucket61To90', 'bucket91To180', 'bucketOver180', 'totalQty'];
  for (let i = 0; i < a.length; i++) {
    for (const col of intCols) assert.equal(b[i][col], a[i][col], `库龄行 ${col} 双端应一致`);
    for (const col of ['totalWeightKg', 'totalVolumeCbm', 'totalDeclaredAmount', 'averageAgeDays']) {
      assert.ok(
        Math.abs(Number(b[i][col]) - Number(a[i][col])) < 1e-9,
        `库龄行 ${col} 双端应一致（${a[i][col]} vs ${b[i][col]}）`,
      );
    }
  }
  assert.equal(oms.totals.totalQty, this.r38Period.totals.totalQty);
});

Then('库龄合计件数与库存汇总总量勾稽为 {int}', async function (this: FleexWorld, total: number) {
  const res = await this.client.stockSummary(CID, this.r38ProductId!);
  assert.equal(res.status, 200, `库存汇总 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.data.total, total, '库存汇总总量应与库龄合计件数勾稽');
  assert.equal(this.r38Period.totals.totalQty, res.body.data.total);
});

// ---------------------------------------------------------- 负值脏账断言
Then(
  'OMP 期间统计正品行：入库 {int}、出库 {int}、期末 {int}，且带异常标记、原因含 {string}',
  function (this: FleexWorld, inbound: number, outbound: number, closing: number, reason: string) {
    const row = periodRow(this, 'POSITIVE');
    assert.equal(row.inboundQty, inbound);
    assert.equal(row.outboundQty, outbound);
    assert.equal(row.closingQty, closing);
    assert.equal(row.anomaly, true, '负期末行应带异常标记');
    assert.ok(
      (row.anomalyReasons as string[]).some((r) => r.includes(reason)),
      `异常原因应含「${reason}」，实际 ${JSON.stringify(row.anomalyReasons)}`,
    );
  },
);

Then(
  'OMP 期间统计异常清单恰 1 行、合计期末 {int}（异常行照常计入合计）',
  function (this: FleexWorld, closing: number) {
    const anomalies = this.r38Period.anomalies as any[];
    assert.equal(anomalies.length, 1, `异常清单应恰 1 行，实际 ${JSON.stringify(anomalies)}`);
    assert.equal(anomalies[0].productId, this.r38ProductId);
    assert.equal(anomalies[0].closingQty, closing);
    assertPeriodTotalsAreRowSums(this.r38Period);
    assert.equal(this.r38Period.totals.closingQty, closing, '异常行应照常计入合计');
  },
);

Then(
  'OMS 期间统计同见该异常行：期末 {int}、带异常标记',
  async function (this: FleexWorld, closing: number) {
    const oms = await fetchOmsPeriod(this, A);
    const row = (oms.rows as any[]).find((r) => r.productId === this.r38ProductId);
    assert.ok(row, 'OMS 应同见该产品行');
    assert.equal(row.closingQty, closing);
    assert.equal(row.anomaly, true);
    assert.equal((oms.anomalies as any[]).length, 1);
  },
);

Then(
  '脏账照实分歧：报表期末 {int} 与库存汇总总量 {int} 并存不被修正',
  async function (this: FleexWorld, closing: number, stockTotal: number) {
    assert.equal(periodRow(this, 'POSITIVE').closingQty, closing);
    const res = await this.client.stockSummary(CID, this.r38ProductId!);
    assert.equal(res.status, 200, `库存汇总 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    assert.equal(
      res.body.data.total,
      stockTotal,
      '账本行未被脏流水改动——报表按流水照实呈现负值、账本按行照实呈现，两者分歧显性并存',
    );
  },
);

// ---------------------------------------------------------- 窗口守卫 + 定界
When('尝试以倒置时间窗查询 OMP 期间统计', async function (this: FleexWorld) {
  const from = new Date(Date.now() + 3_600_000).toISOString();
  this.r38ReportAttempt = await this.client.ompPeriodAnalysis({
    from,
    to: this.r38WindowFrom!,
    productId: this.r38ProductId,
  });
});

When('尝试以倒置时间窗查询 OMS 期间统计', async function (this: FleexWorld) {
  const from = new Date(Date.now() + 3_600_000).toISOString();
  this.r38ReportAttempt = await this.client.omsPeriodAnalysis(A, {
    from,
    to: this.r38WindowFrom!,
    productId: this.r38ProductId,
  });
});

Then(
  '报表尝试被以 {int} 与错误码 {string} 拒绝且文案含 {string}',
  function (this: FleexWorld, status: number, code: string, text: string) {
    const r = this.r38ReportAttempt;
    assert.ok(r, '应先执行报表尝试动作');
    assert.equal(r.status, status, `HTTP 应为 ${status}，实际 ${r.status}：${JSON.stringify(r.body)}`);
    assert.equal(r.body.code, code);
    assert.ok(String(r.body.message).includes(text), `文案应含「${text}」，实际「${r.body.message}」`);
  },
);

Then('OMS 客户二期间统计不见客户一场景产品行', async function (this: FleexWorld) {
  const oms = await fetchOmsPeriod(this, A2);
  assert.equal((oms.rows as any[]).length, 0, `客户二不应见客户一产品行，实际 ${JSON.stringify(oms.rows)}`);
});

Then('OMS 客户一期间统计可见场景产品行：期末 {int}', async function (this: FleexWorld, closing: number) {
  const oms = await fetchOmsPeriod(this, A);
  const row = (oms.rows as any[]).find((r) => r.productId === this.r38ProductId);
  assert.ok(row, '客户一应见本场景产品行');
  assert.equal(row.closingQty, closing);
});

Then('OMP 按客户二筛选期间统计不见场景产品行', async function (this: FleexWorld) {
  const res = await this.client.ompPeriodAnalysis({
    from: this.r38WindowFrom!,
    to: windowTo(),
    customerId: CID2,
    productId: this.r38ProductId!,
  });
  assert.equal(res.status, 200, `OMP 期间统计 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal((res.body.data.rows as any[]).length, 0, '按客户二筛选不应见客户一产品行');
});

// ---------------------------------------------------------- 清理钩子
After({ tags: '@report-f4', timeout: LONG_MS }, async function (this: FleexWorld) {
  if (this.r38OrphanDocNo) {
    await deleteOrphanTxFixture(this.r38OrphanDocNo);
    this.r38OrphanDocNo = undefined;
  }
});
