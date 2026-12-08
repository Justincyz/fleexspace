import { When, Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { feeDocOf } from './wp07.steps';
import type { FleexWorld } from '../support/world';

/**
 * WP-03 处置新面 step 定义（P0007 裁定落地 / D0010 动态处置状态集，
 * backend/README §42；契约 WMS v1.0.15）：
 * - TC-WP03-011 末腿：次品弃置单生产链（申请二次确认 → 审批 → 执行
 *   出仓，DEFECTIVE_DISPOSE 流水经 transactions 端点回查）；
 * - 处置状态配置面（内置三态绑定 / 自定义状态增改停 / resolve 拦截）；
 * - 自定义状态处置执行 + 按状态计费金额命中（后端样板
 *   DisposalBillingFactsTest 已钉口径：DISPOSITION_QTY 变量按状态
 *   计费标识取量——本包金额断言仅限该处置计费项，黄金数据集未批的
 *   其余金额仍只断结构，批准门不变）；
 * - 返修商家路径（REPAIR_RETURN：去向必填、RPR 单号与去向留痕、
 *   货物未入账不产生库存流水）；
 * - 弃置两链（未入账：DISPOSE 直执拦截 → 销毁三段 → 行处置态回填；
 *   已入账：弃置单守卫/驳回/重复审批）。
 * 造数隔离：场景产品经 wp03 既有 step 新建（OMS 新建 + WMS 维护）；
 * 计费场景自建隔离仓 + 隔离方案，不动种子仓目录与种子方案；自定义
 * 状态代码/计费标识带时间戳后缀防撞（租户级配置、跨场景不复用）。
 * 退件坐标（returnId / returnLineId）与 wp04 同落位，复用其清点 /
 * 结束清点 / 正品处置 / 销毁申请审批 step，不另写一套。
 */
const seed = loadSeedEnv();
const A = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;
const WH = seed.WAREHOUSE_ID;

/** 聚合回读类 step 超时放宽（与 wp03 同口径：负载高时列表翻页可超默认 5s）。 */
const DB_TIMEOUT_MS = 90_000;

/** 本场景时间戳后缀（处置状态代码/计费标识/方案编码唯一化）。 */
function runSuffix(): string {
  return String(Date.now());
}

function daysFromNow(n: number): string {
  return new Date(Date.now() + n * 86_400_000).toISOString().slice(0, 10);
}

// ---------------------------------------------------------- 账本行解析（库位库存列表回读）

interface InvRowLite {
  id: number;
  locationId: number;
  quality: string;
  total: number;
  available: number;
}

async function rowsOfProduct(
  world: FleexWorld,
  productId: number,
  warehouseId: number,
): Promise<InvRowLite[]> {
  const out: InvRowLite[] = [];
  const size = 200;
  for (let page = 0; ; page++) {
    const res = await world.client.locationStock(warehouseId, {
      customerId: CID,
      productId,
      page,
      size,
    });
    assert.equal(res.status, 200, `库位库存列表 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    const data = res.body.data as { items: any[]; total: number };
    for (const r of data.items) {
      out.push({
        id: r.id,
        locationId: r.locationId,
        quality: r.quality,
        total: r.qtyTotal,
        available: r.qtyAvailable,
      });
    }
    if (out.length >= data.total || data.items.length === 0) return out;
  }
}

async function resolveRow(
  world: FleexWorld,
  productId: number,
  quality: 'POSITIVE' | 'DEFECTIVE',
): Promise<InvRowLite> {
  const rows = await rowsOfProduct(world, productId, WH);
  const row = rows.find((r) => r.quality === quality && r.available > 0);
  assert.ok(row, `种子仓应有可用量大于 0 的${quality === 'DEFECTIVE' ? '次品' : '正品'}账本行`);
  return row;
}

When(
  '解析种子产品 {string} 的次品账本行',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld, _sku: string) {
    assert.ok(this.baseProductId, '应先记录种子产品基线');
    const row = await resolveRow(this, this.baseProductId!, 'DEFECTIVE');
    this.dspDefectiveRowId = row.id;
  },
);

When(
  '解析该产品次品账本行',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld) {
    const row = await resolveRow(this, this.wp03ProductId!, 'DEFECTIVE');
    this.dspDefectiveRowId = row.id;
  },
);

When(
  '解析该产品正品账本行',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld) {
    const row = await resolveRow(this, this.wp03ProductId!, 'POSITIVE');
    this.dspDefectiveRowId = row.id;
  },
);

// ---------------------------------------------------------- 弃置单链（011 末腿 + 已入账守卫/驳回）

When(
  '尝试不带二次确认对该次品行申请弃置 {int} 件，去向 {string}',
  async function (this: FleexWorld, qty: number, destination: string) {
    assert.ok(this.dspDefectiveRowId, '应先解析次品账本行');
    this.dspAttempt = await this.client.requestDefectiveDisposal({
      inventoryId: this.dspDefectiveRowId,
      qty,
      destination,
      confirmed: false,
    });
  },
);

When(
  '尝试带二次确认对该正品行申请弃置 {int} 件，去向 {string}',
  async function (this: FleexWorld, qty: number, destination: string) {
    assert.ok(this.dspDefectiveRowId, '应先解析正品账本行');
    this.dspAttempt = await this.client.requestDefectiveDisposal({
      inventoryId: this.dspDefectiveRowId,
      qty,
      destination,
      confirmed: true,
    });
  },
);

When(
  '带二次确认对该次品行申请弃置 {int} 件，去向 {string}',
  async function (this: FleexWorld, qty: number, destination: string) {
    assert.ok(this.dspDefectiveRowId, '应先解析次品账本行');
    const res = await this.client.requestDefectiveDisposal({
      inventoryId: this.dspDefectiveRowId,
      qty,
      destination,
      confirmed: true,
    });
    assert.equal(res.status, 200, `弃置申请 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    this.dspDisposalResult = res;
    this.dspDisposalId = res.body.data.id;
    this.dspDisposalDocNo = res.body.data.docNo;
  },
);

Then(
  '弃置单状态为 {string}，单号以 {string} 开头，去向为 {string}',
  function (this: FleexWorld, status: string, prefix: string, destination: string) {
    const data = this.dspDisposalResult?.body.data as any;
    assert.ok(data, '应有弃置单结果');
    assert.equal(data.status, status, `弃置单状态实际 ${data.status}`);
    assert.ok(
      String(data.docNo).startsWith(prefix),
      `弃置单号应以 ${prefix} 开头，实际 ${data.docNo}`,
    );
    assert.equal(data.destination, destination, `弃置去向实际 ${data.destination}`);
  },
);

Then('弃置单状态为 {string}', function (this: FleexWorld, status: string) {
  const data = this.dspDisposalResult?.body.data as any;
  assert.ok(data, '应有弃置单结果');
  assert.equal(data.status, status, `弃置单状态实际 ${data.status}`);
});

When('审批执行该弃置单', async function (this: FleexWorld) {
  assert.ok(this.dspDisposalId, '应先有弃置单');
  const res = await this.client.approveDefectiveDisposal(this.dspDisposalId!);
  assert.equal(res.status, 200, `弃置审批 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.dspDisposalResult = res;
});

When('驳回该弃置单', async function (this: FleexWorld) {
  assert.ok(this.dspDisposalId, '应先有弃置单');
  const res = await this.client.rejectDefectiveDisposal(this.dspDisposalId!);
  assert.equal(res.status, 200, `弃置驳回 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.dspDisposalResult = res;
});

When('尝试审批已驳回的弃置单', async function (this: FleexWorld) {
  assert.ok(this.dspDisposalId, '应先有弃置单');
  this.dspAttempt = await this.client.approveDefectiveDisposal(this.dspDisposalId!);
});

Then(
  '弃置单状态为 {string}，费用单号已回填',
  function (this: FleexWorld, status: string) {
    const data = this.dspDisposalResult?.body.data as any;
    assert.ok(data, '应有弃置单结果');
    assert.equal(data.status, status, `弃置单状态实际 ${data.status}`);
    assert.ok(data.feeDocNo, '审批执行后弃置费用单号应回填 feeDocNo');
    assert.ok(data.executedAt, '审批执行后应有执行时间留痕');
  },
);

/** DEFECTIVE_DISPOSE 流水新增笔单号断言（来源单号 = 弃置单号，D0010 出仓留痕）。 */
Then(
  '{string} 流水新增笔的来源单号为该弃置单单号',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld, type: string) {
    const pid = this.baseProductId!;
    const size = 200;
    const mine: any[] = [];
    for (let page = 0; ; page++) {
      const res = await this.client.inventoryTransactionsList(WH, {
        productId: pid,
        type,
        page,
        size,
      });
      assert.equal(res.status, 200, `库存流水列表 HTTP ${res.status}`);
      const data = res.body.data as { items: any[]; total: number };
      mine.push(...data.items.filter((t) => t.customerId === CID));
      if (mine.length >= data.total || data.items.length === 0) break;
    }
    const base = this.txBase?.[type]?.count ?? 0;
    const fresh = mine
      .sort((a, b) => a.id - b.id)
      .slice(base);
    assert.ok(fresh.length > 0, `${type} 应有新增流水`);
    for (const t of fresh) {
      assert.equal(t.docNo, this.dspDisposalDocNo, `${type} 流水来源单号应为弃置单单号`);
    }
  },
);

Then('次品总量较基线减少 {int}', async function (this: FleexWorld, delta: number) {
  const pid = this.baseProductId ?? this.wp03ProductId!;
  const res = await this.client.stockSummary(CID, pid);
  assert.equal(res.status, 200);
  assert.equal(
    res.body.data.defectiveTotal,
    this.stockBase!.defectiveTotal - delta,
    `次品总量实际 ${res.body.data.defectiveTotal}，基线 ${this.stockBase!.defectiveTotal}`,
  );
});

Then('次品总量较基线不变', async function (this: FleexWorld) {
  const pid = this.baseProductId ?? this.wp03ProductId!;
  const res = await this.client.stockSummary(CID, pid);
  assert.equal(res.status, 200);
  assert.equal(
    res.body.data.defectiveTotal,
    this.stockBase!.defectiveTotal,
    `次品总量实际 ${res.body.data.defectiveTotal}，基线 ${this.stockBase!.defectiveTotal}（驳回应库存不动）`,
  );
});

// ---------------------------------------------------------- 通用拦截断言（处置面）

Then(
  '处置尝试被拦截，状态码 {int}，错误码 {string}，文案含 {string}',
  function (this: FleexWorld, status: number, code: string, fragment: string) {
    const r = this.dspAttempt;
    assert.ok(r, '应先有一次处置尝试动作');
    assert.equal(r.status, status, `HTTP 实际 ${r.status}：${JSON.stringify(r.body)}`);
    assert.equal(r.body.code, code, `错误码实际 ${r.body.code}`);
    assert.ok(
      (r.body.message ?? '').includes(fragment),
      `文案应含「${fragment}」，实际：${r.body.message}`,
    );
  },
);

Then(
  '弃置尝试被拦截，状态码 {int}，错误码 {string}，文案含 {string}',
  function (this: FleexWorld, status: number, code: string, fragment: string) {
    const r = this.dspAttempt;
    assert.ok(r, '应先有一次弃置尝试动作');
    assert.equal(r.status, status, `HTTP 实际 ${r.status}：${JSON.stringify(r.body)}`);
    assert.equal(r.body.code, code, `错误码实际 ${r.body.code}`);
    assert.ok(
      (r.body.message ?? '').includes(fragment),
      `文案应含「${fragment}」，实际：${r.body.message}`,
    );
  },
);

// ---------------------------------------------------------- 处置状态配置面

When('查询处置状态列表', async function (this: FleexWorld) {
  const res = await this.client.listDispositionStates();
  assert.equal(res.status, 200, `处置状态列表 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.dspStates = res.body.data as any[];
});

Then('内置三态在列且动作与计费标识绑定正确', function (this: FleexWorld) {
  const states = this.dspStates ?? [];
  const byCode = (code: string) => states.find((s) => s.code === code);
  const brandNew = byCode('BRAND_NEW');
  assert.ok(brandNew, '内置态 BRAND_NEW 应在列');
  assert.equal(brandNew.actionType, 'PUTAWAY_POSITIVE');
  assert.equal(brandNew.targetPart, 'GOOD');
  assert.equal(brandNew.billingAction, null, '全新入库无独立计费标识（沿既有上架事实）');
  assert.equal(brandNew.builtIn, true);
  const repair = byCode('REPAIR_RETURN');
  assert.ok(repair, '内置态 REPAIR_RETURN 应在列');
  assert.equal(repair.actionType, 'RETURN_TO_MERCHANT');
  assert.equal(repair.targetPart, 'DEFECTIVE');
  assert.equal(repair.billingAction, 'REPAIR_QTY');
  assert.equal(repair.destinationRequired, true, '返修商家去向必填');
  assert.equal(repair.builtIn, true);
  const dispose = byCode('DISPOSE');
  assert.ok(dispose, '内置态 DISPOSE 应在列');
  assert.equal(dispose.actionType, 'DISPOSE');
  assert.equal(dispose.targetPart, 'DEFECTIVE');
  assert.equal(dispose.billingAction, 'DISPOSED_QTY');
  assert.equal(dispose.destinationRequired, true, '弃置去向必填');
  assert.equal(dispose.builtIn, true);
});

When(
  '新建自定义处置状态（次品入库动作，带计费标识）',
  async function (this: FleexWorld) {
    const suffix = runSuffix();
    this.dspStateCode = `GBS_${suffix}`;
    this.dspBillingAction = `GB_QTY_${suffix}`;
    const res = await this.client.createDispositionState({
      code: this.dspStateCode,
      name: `B 级品入库 ${suffix}`,
      actionType: 'PUTAWAY_DEFECTIVE',
      targetPart: 'DEFECTIVE',
      billingAction: this.dspBillingAction,
      destinationRequired: false,
      sortOrder: 30,
    });
    assert.equal(res.status, 200, `建处置状态 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    this.dspStateId = res.body.data.id;
  },
);

Then(
  '处置状态列表含该自定义状态：非内置、启用中、动作次品入库、计费标识一致',
  async function (this: FleexWorld) {
    const res = await this.client.listDispositionStates();
    assert.equal(res.status, 200);
    const found = (res.body.data as any[]).find((s) => s.code === this.dspStateCode);
    assert.ok(found, `自定义状态 ${this.dspStateCode} 应在列表中`);
    assert.equal(found.builtIn, false, '自定义状态 builtIn 应为 false');
    assert.equal(found.enabled, true, '新建状态应启用中');
    assert.equal(found.actionType, 'PUTAWAY_DEFECTIVE');
    assert.equal(found.targetPart, 'DEFECTIVE');
    assert.equal(found.billingAction, this.dspBillingAction);
  },
);

When('尝试以相同代码再建处置状态', async function (this: FleexWorld) {
  assert.ok(this.dspStateCode, '应先建自定义处置状态');
  this.dspAttempt = await this.client.createDispositionState({
    code: this.dspStateCode,
    name: '重复代码',
    actionType: 'PUTAWAY_DEFECTIVE',
    targetPart: 'DEFECTIVE',
    destinationRequired: false,
    sortOrder: 31,
  });
});

When('尝试以非法代码 {string} 新建处置状态', async function (this: FleexWorld, code: string) {
  this.dspAttempt = await this.client.createDispositionState({
    code,
    name: '非法代码',
    actionType: 'PUTAWAY_DEFECTIVE',
    targetPart: 'DEFECTIVE',
    destinationRequired: false,
    sortOrder: 32,
  });
});

When('停用该自定义处置状态', async function (this: FleexWorld) {
  assert.ok(this.dspStateId, '应先建自定义处置状态');
  const res = await this.client.updateDispositionState(this.dspStateId!, { enabled: false });
  assert.equal(res.status, 200, `停用处置状态 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.data.enabled, false, '停用后 enabled 应为 false');
});

// ---------------------------------------------------------- 场景产品退件（种子仓 / 处置隔离仓两面）

async function createScenarioReturn(
  world: FleexWorld,
  warehouseId: number,
  qty: number,
  tracking: string,
) {
  assert.ok(world.wp03ProductId, '应先新建场景产品');
  const res = await world.client.createReturnOrder(A, {
    type: 'BUYER',
    customerId: CID,
    warehouseId,
    trackingNo: tracking,
    fba: false,
    lines: [{ productId: world.wp03ProductId!, forecastQty: qty }],
  });
  assert.equal(res.status, 200, `建退件单 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  world.returnId = res.body.data.id;
  const lines = await world.client.omsReturnLines(A, world.returnId!);
  assert.equal(lines.status, 200, `退件行 HTTP ${lines.status}`);
  world.returnLineId = (lines.body.data as any[])[0].id;
}

When(
  '演示客户为场景产品建买家退件单，预报 {int} 件，跟踪号 {string}',
  async function (this: FleexWorld, qty: number, tracking: string) {
    await createScenarioReturn(this, WH, qty, tracking);
  },
);

When(
  '演示客户在处置隔离仓为场景产品建买家退件单，预报 {int} 件，跟踪号 {string}',
  async function (this: FleexWorld, qty: number, tracking: string) {
    assert.ok(this.dspWarehouseId, '应先建处置计费隔离仓');
    await createScenarioReturn(this, this.dspWarehouseId!, qty, tracking);
  },
);

// ---------------------------------------------------------- 处置执行（返修 / 弃置直执 / 停用与未知状态）

When('尝试以返修状态处置次品部分但不填去向', async function (this: FleexWorld) {
  this.dspAttempt = await this.client.processReturnDefective(
    this.returnId!,
    this.returnLineId!,
    'REPAIR_RETURN',
    {},
  );
});

When(
  '以返修状态处置次品部分，去向 {string}',
  async function (this: FleexWorld, destination: string) {
    const res = await this.client.processReturnDefective(
      this.returnId!,
      this.returnLineId!,
      'REPAIR_RETURN',
      { destination },
    );
    assert.equal(res.status, 200, `返修处置 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  },
);

Then(
  '退件行返修留痕齐备：处置状态 {string}，单号以 {string} 开头，去向 {string}',
  async function (this: FleexWorld, code: string, prefix: string, destination: string) {
    const lines = await this.client.omsReturnLines(A, this.returnId!);
    assert.equal(lines.status, 200);
    const line = (lines.body.data as any[])[0];
    assert.equal(line.defectiveProcessed, true, '次品部分应已处置');
    assert.equal(line.defectiveDispositionCode, code, `处置状态实际 ${line.defectiveDispositionCode}`);
    assert.ok(
      String(line.dispositionDocNo ?? '').startsWith(prefix),
      `返修单号应以 ${prefix} 开头，实际 ${line.dispositionDocNo}`,
    );
    assert.equal(line.dispositionDestination, destination, `返修去向实际 ${line.dispositionDestination}`);
  },
);

When('尝试以弃置状态直接处置次品部分', async function (this: FleexWorld) {
  this.dspAttempt = await this.client.processReturnDefective(
    this.returnId!,
    this.returnLineId!,
    'DISPOSE',
    { destination: '废弃物处理' },
  );
});

Then(
  '退件行处置状态已回填为 {string}，且次品部分已处置',
  async function (this: FleexWorld, code: string) {
    const lines = await this.client.omsReturnLines(A, this.returnId!);
    assert.equal(lines.status, 200);
    const line = (lines.body.data as any[])[0];
    assert.equal(line.defectiveProcessed, true, '次品部分应已处置');
    assert.equal(
      line.defectiveDispositionCode,
      code,
      `销毁执行后行处置状态应回填 ${code}，实际 ${line.defectiveDispositionCode}`,
    );
  },
);

When('尝试以已停用状态处置次品部分', async function (this: FleexWorld) {
  assert.ok(this.dspStateCode, '应先建并停用自定义处置状态');
  this.dspAttempt = await this.client.processReturnDefective(
    this.returnId!,
    this.returnLineId!,
    this.dspStateCode!,
    { locationId: await this.client.seedDefectiveLocationId() },
  );
});

When('尝试以未知状态 {string} 处置次品部分', async function (this: FleexWorld, code: string) {
  this.dspAttempt = await this.client.processReturnDefective(
    this.returnId!,
    this.returnLineId!,
    code,
    { locationId: await this.client.seedDefectiveLocationId() },
  );
});

// ---------------------------------------------------------- 自定义状态计费全链（隔离仓 + 隔离方案）

When(
  '新建处置计费隔离仓 {string}，含正品库位 {string} 与次品库位 {string}',
  async function (this: FleexWorld, whCode: string, posLoc: string, defLoc: string) {
    const w = await this.client.createWarehouse({
      code: whCode,
      name: `WP-03 处置计费隔离仓 ${whCode}`,
      currency: 'USD',
      timezone: 'America/Los_Angeles',
      address: '1 Auto Way',
    });
    assert.equal(w.status, 200, `建隔离仓 HTTP ${w.status}：${JSON.stringify(w.body)}`);
    this.dspWarehouseId = w.body.data.id;
    const zp = await this.client.createZone(this.dspWarehouseId!, `${whCode}-ZP`, 'POSITIVE');
    assert.equal(zp.status, 200, `建正品库区 HTTP ${zp.status}：${JSON.stringify(zp.body)}`);
    const lp = await this.client.createLocation(zp.body.data.id, posLoc);
    assert.equal(lp.status, 200, `建正品库位 HTTP ${lp.status}：${JSON.stringify(lp.body)}`);
    this.dspPositiveLocationId = lp.body.data.id;
    const zd = await this.client.createZone(this.dspWarehouseId!, `${whCode}-ZC`, 'DEFECTIVE');
    assert.equal(zd.status, 200, `建次品库区 HTTP ${zd.status}：${JSON.stringify(zd.body)}`);
    const ld = await this.client.createLocation(zd.body.data.id, defLoc);
    assert.equal(ld.status, 200, `建次品库位 HTTP ${ld.status}：${JSON.stringify(ld.body)}`);
    this.dspDefectiveLocationId = ld.body.data.id;
  },
);

When(
  '为演示客户在处置隔离仓新建处置方案并挂处置费用项，单价 {float} 并审核通过',
  async function (this: FleexWorld, unitPrice: number) {
    assert.ok(this.dspWarehouseId && this.dspStateCode && this.dspBillingAction,
      '应先建隔离仓与自定义处置状态');
    const suffix = runSuffix();
    const fee = await this.client.createFeeItem({
      name: `处置计费项 ${suffix}`,
      category: 'RETURN_OPERATION',
      calcVariable: 'DISPOSITION_QTY',
      dispositionAction: this.dspBillingAction,
      pricingMode: 'PER_UNIT',
      applicableChannels: ['ALL_CHANNELS'],
      rules: [{ tiers: [{ rangeFrom: null, rangeTo: null, unitPrice }] }],
    });
    assert.equal(fee.status, 200, `建处置费用项 HTTP ${fee.status}：${JSON.stringify(fee.body)}`);
    this.dspFeeItemId = fee.body.data.id;
    const plan = await this.client.createPricingPlan({
      code: `DSP-P-${suffix}`,
      name: `WP-03 处置计费方案 ${suffix}`,
      type: 'RECEIVABLE',
      customerId: CID,
      warehouseId: this.dspWarehouseId,
      currency: 'USD',
      validFrom: daysFromNow(-1),
      validTo: daysFromNow(30),
    });
    assert.equal(plan.status, 200, `建处置方案 HTTP ${plan.status}：${JSON.stringify(plan.body)}`);
    this.dspPlanId = plan.body.data.id;
    const attach = await this.client.attachPlanFeeItem(this.dspPlanId!, {
      feeItemId: this.dspFeeItemId,
    });
    assert.equal(attach.status, 200, `挂处置费用项 HTTP ${attach.status}：${JSON.stringify(attach.body)}`);
    const approve = await this.client.approvePricingPlan(this.dspPlanId!);
    assert.equal(approve.status, 200, `审核处置方案 HTTP ${approve.status}：${JSON.stringify(approve.body)}`);
  },
);

When('仓库以自定义处置状态处置次品部分', async function (this: FleexWorld) {
  assert.ok(this.dspStateCode && this.dspDefectiveLocationId, '应先建自定义状态与隔离仓');
  const res = await this.client.processReturnDefective(
    this.returnId!,
    this.returnLineId!,
    this.dspStateCode!,
    { locationId: this.dspDefectiveLocationId! },
  );
  assert.equal(res.status, 200, `自定义状态处置 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

Then('退件行次品处置状态为该自定义状态', async function (this: FleexWorld) {
  const lines = await this.client.omsReturnLines(A, this.returnId!);
  assert.equal(lines.status, 200);
  const line = (lines.body.data as any[])[0];
  assert.equal(line.defectiveProcessed, true, '次品部分应已处置');
  assert.equal(line.defectiveDispositionCode, this.dspStateCode);
});

Then(
  '退件费用单恰含处置费用项 {int} 行，金额为 {float}',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld, count: number, amount: number) {
    const doc = await feeDocOf(this, CID, 'RETURN', this.returnId!);
    const mine = (doc.lines as any[]).filter((l) => l.feeItemId === this.dspFeeItemId);
    assert.equal(mine.length, count, `处置费用项行数实际 ${mine.length}`);
    assert.ok(
      Math.abs(Number(mine[0].amount) - amount) < 0.0001,
      `处置费用项金额实际 ${mine[0].amount}，期望 ${amount}（件数 × 单价，后端样板已钉口径）`,
    );
    assert.equal(
      (doc.lines as any[]).length,
      count,
      `退件费用单应恰 ${count} 行（隔离方案只挂处置费用项），实际 ${(doc.lines as any[]).length} 行`,
    );
    assert.ok(
      Math.abs(Number(doc.totalAmount) - amount) < 0.0001,
      `费用单总额实际 ${doc.totalAmount}，期望 ${amount}`,
    );
  },
);
