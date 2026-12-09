import { When, Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { feeDocOf } from './wp07.steps';
import type { FleexWorld } from '../support/world';

/**
 * 第 35 轮异常件处置数据驱动化 step 定义（D0010 同一模型收口，
 * backend/README §56/§57；契约 WMS v1.0.17）：
 * - 异常件面（EXCEPTION_PARCEL）内置四态绑定与等价落点（RESTORED /
 *   RETURNED 关闭、转次品入账、销毁三段链回填 EXC_DISPOSE），内置态
 *   计费标识为空 → 零费用单（与数据化前行为等价的反向钉）；
 * - 自定义异常件面状态端到端：去向必填拦截 → 带去向关闭留痕 → 计费
 *   事实按状态 billingAction 发出、费用单来源 EXCEPTION_PARCEL 按
 *   「件数 × 单价」命中（后端样板 ExceptionParcelDispositionBillingTest
 *   已钉口径，本卷金额断言仅限该处置计费项）；
 * - 守卫面：停用不可选 / 未知状态 / 两面交叉拒绝（退货面状态用于异常
 *   件、异常件面状态用于退货行，后者复用 wp03/wp04 退件链 step）；
 * - 队列 wire：第 57 节对齐钉——队列行回读 dispositionCode（旧字段名
 *   disposition 不得出现），待处理行为 null、已关闭行为关闭代码。
 * 造数隔离：异常件逐场景新登记（跟踪号带时间戳）；自定义状态代码 /
 * 计费标识带时间戳后缀（租户级配置、跨场景不复用）；计费场景自建
 * 隔离仓 + 隔离方案，不动种子仓目录与种子方案；转次品落点以场景产品
 * 产品次品总量的场景内相对基线断言。
 */
const seed = loadSeedEnv();
const CID = seed.CUSTOMER_ID;
const WH = seed.WAREHOUSE_ID;
const SKU_PRODUCT = seed.PRODUCT_ID_SKU;

/** 聚合回读类 step 超时放宽（与 wp03-disposition 同口径）。 */
const DB_TIMEOUT_MS = 90_000;

/** 本场景时间戳后缀（处置状态代码/计费标识/仓库与方案编码唯一化）。 */
function runSuffix(): string {
  return String(Date.now());
}

function daysFromNow(n: number): string {
  return new Date(Date.now() + n * 86_400_000).toISOString().slice(0, 10);
}

function parcelId(world: FleexWorld, nth: number): number {
  const id = world.excParcelIds[nth - 1];
  assert.ok(id, `应先登记第 ${nth} 件异常件`);
  return id;
}

async function parcelDetail(world: FleexWorld, nth: number): Promise<any> {
  const res = await world.client.exceptionParcelDetail(parcelId(world, nth));
  assert.equal(res.status, 200, `异常件详情 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  return res.body.data.parcel as any;
}

// ---------------------------------------------------------- 配置面：异常件面内置四态

When('查询异常件面处置状态列表', async function (this: FleexWorld) {
  const res = await this.client.listDispositionStates('EXCEPTION_PARCEL');
  assert.equal(res.status, 200, `异常件面处置状态列表 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.excStates = res.body.data as any[];
});

Then('异常件面内置四态在列且动作绑定正确、计费标识均为空', function (this: FleexWorld) {
  const states = this.excStates ?? [];
  const expect: Record<string, string> = {
    EXC_TO_DEFECTIVE: 'PUTAWAY_DEFECTIVE',
    EXC_RETURNED: 'RETURN_TO_MERCHANT',
    EXC_DISPOSE: 'DISPOSE',
    EXC_RESTORED: 'RESTORE',
  };
  for (const [code, action] of Object.entries(expect)) {
    const s = states.find((x) => x.code === code);
    assert.ok(s, `异常件面内置态 ${code} 应在列`);
    assert.equal(s.scope, 'EXCEPTION_PARCEL', `${code} 适用面实际 ${s.scope}`);
    assert.equal(s.actionType, action, `${code} 落点动作实际 ${s.actionType}`);
    assert.equal(s.targetPart, 'DEFECTIVE', `${code} 适用部分应固定次品，实际 ${s.targetPart}`);
    assert.equal(s.billingAction, null, `${code} 计费标识应为空（与数据化前零计费等价）`);
    assert.equal(s.builtIn, true, `${code} 应为内置态`);
    assert.equal(s.enabled, true, `${code} 应启用中`);
  }
  const returned = states.find((x) => x.code === 'EXC_RETURNED');
  assert.equal(
    returned.destinationRequired,
    false,
    'EXC_RETURNED 去向非必填（等价优先：旧 RETURNED 不要求去向，§56 判断项）',
  );
});

// ---------------------------------------------------------- 登记（种子仓 / 隔离仓）

async function registerParcel(
  world: FleexWorld,
  warehouseId: number,
  locationId: number,
  qty: number,
  productId: number = SKU_PRODUCT,
): Promise<void> {
  const res = await world.client.registerExceptionParcel({
    warehouseId,
    type: 'DAMAGED',
    trackingNo: `WP35-EXC-${Date.now()}-${world.excParcelIds.length + 1}`,
    customerId: CID,
    productId,
    qty,
    locationId,
    remark: '外箱破损',
  });
  assert.equal(res.status, 200, `登记异常件 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  world.excParcelIds.push(res.body.data.id as number);
  world.excParcelDocNos.push(res.body.data.docNo as string);
}

When(
  '登记破损异常件（种子仓，演示客户与种子产品）{int} 件',
  async function (this: FleexWorld, qty: number) {
    await registerParcel(this, WH, await this.client.seedWarehouseLocationId(), qty);
  },
);

When(
  '登记破损异常件（种子仓，演示客户与场景产品）{int} 件',
  async function (this: FleexWorld, qty: number) {
    assert.ok(this.wp03ProductId, '应先新建场景产品');
    await registerParcel(
      this,
      WH,
      await this.client.seedWarehouseLocationId(),
      qty,
      this.wp03ProductId!,
    );
  },
);

When(
  '在异常件隔离仓登记破损异常件（演示客户与种子产品）{int} 件',
  async function (this: FleexWorld, qty: number) {
    assert.ok(this.excWarehouseId && this.excPositiveLocationId, '应先建异常件计费隔离仓');
    await registerParcel(this, this.excWarehouseId!, this.excPositiveLocationId!, qty);
  },
);

// ---------------------------------------------------------- 确认处置（成功 / 尝试）

When(
  '以处置状态 {string} 确认关闭第 {int} 件异常件',
  async function (this: FleexWorld, code: string, nth: number) {
    const res = await this.client.confirmExceptionDisposition(parcelId(this, nth), {
      dispositionCode: code,
    });
    assert.equal(res.status, 200, `确认处置 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  },
);

When(
  '以处置状态 {string} 确认关闭第 {int} 件异常件，去向 {string}',
  async function (this: FleexWorld, code: string, nth: number, destination: string) {
    const res = await this.client.confirmExceptionDisposition(parcelId(this, nth), {
      dispositionCode: code,
      destination,
    });
    assert.equal(res.status, 200, `确认处置 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  },
);

When(
  '以处置状态 {string} 转次品确认关闭第 {int} 件异常件',
  async function (this: FleexWorld, code: string, nth: number) {
    const res = await this.client.confirmExceptionDisposition(parcelId(this, nth), {
      dispositionCode: code,
      defectiveLocationId: await this.client.seedDefectiveLocationId(),
    });
    assert.equal(res.status, 200, `转次品确认处置 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  },
);

When(
  '尝试以处置状态 {string} 确认第 {int} 件异常件',
  async function (this: FleexWorld, code: string, nth: number) {
    this.excAttempt = await this.client.confirmExceptionDisposition(parcelId(this, nth), {
      dispositionCode: code,
    });
  },
);

When(
  '尝试以本场景自定义状态确认第 {int} 件异常件',
  async function (this: FleexWorld, nth: number) {
    assert.ok(this.excStateCode, '应先建异常件面自定义处置状态');
    this.excAttempt = await this.client.confirmExceptionDisposition(parcelId(this, nth), {
      dispositionCode: this.excStateCode!,
    });
  },
);

When(
  '尝试以本场景自定义状态确认第 {int} 件异常件但不填去向',
  async function (this: FleexWorld, nth: number) {
    assert.ok(this.excStateCode, '应先建异常件面自定义处置状态');
    this.excAttempt = await this.client.confirmExceptionDisposition(parcelId(this, nth), {
      dispositionCode: this.excStateCode!,
    });
  },
);

When(
  '以本场景自定义状态确认关闭第 {int} 件异常件，去向 {string}',
  async function (this: FleexWorld, nth: number, destination: string) {
    assert.ok(this.excStateCode, '应先建异常件面自定义处置状态');
    const res = await this.client.confirmExceptionDisposition(parcelId(this, nth), {
      dispositionCode: this.excStateCode!,
      destination,
    });
    assert.equal(res.status, 200, `自定义状态确认处置 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  },
);

Then(
  '异常件处置尝试被拦截，状态码 {int}，错误码 {string}，文案含 {string}',
  function (this: FleexWorld, status: number, code: string, fragment: string) {
    const r = this.excAttempt;
    assert.ok(r, '应先有一次异常件处置尝试动作');
    assert.equal(r.status, status, `HTTP 实际 ${r.status}：${JSON.stringify(r.body)}`);
    assert.equal(r.body.code, code, `错误码实际 ${r.body.code}`);
    assert.ok(
      (r.body.message ?? '').includes(fragment),
      `文案应含「${fragment}」，实际：${r.body.message}`,
    );
  },
);

// ---------------------------------------------------------- 详情回读断言

Then(
  '第 {int} 件异常件详情：状态 {string}，处置代码 {string}',
  async function (this: FleexWorld, nth: number, status: string, code: string) {
    const parcel = await parcelDetail(this, nth);
    assert.equal(parcel.status, status, `异常件状态实际 ${parcel.status}`);
    assert.equal(parcel.dispositionCode, code, `处置代码实际 ${parcel.dispositionCode}`);
  },
);

Then(
  '第 {int} 件异常件详情：状态 {string}，处置代码为空',
  async function (this: FleexWorld, nth: number, status: string) {
    const parcel = await parcelDetail(this, nth);
    assert.equal(parcel.status, status, `异常件状态实际 ${parcel.status}`);
    assert.equal(parcel.dispositionCode, null, `处置代码应为空，实际 ${parcel.dispositionCode}`);
  },
);

Then(
  '第 {int} 件异常件详情：状态 {string}，处置代码 {string}，去向 {string}',
  async function (this: FleexWorld, nth: number, status: string, code: string, dest: string) {
    const parcel = await parcelDetail(this, nth);
    assert.equal(parcel.status, status, `异常件状态实际 ${parcel.status}`);
    assert.equal(parcel.dispositionCode, code, `处置代码实际 ${parcel.dispositionCode}`);
    assert.equal(parcel.dispositionDestination, dest, `处置去向留痕实际 ${parcel.dispositionDestination}`);
  },
);

Then(
  '第 {int} 件异常件详情状态为 {string}，处置代码为本场景自定义状态，去向 {string}',
  async function (this: FleexWorld, nth: number, status: string, dest: string) {
    const parcel = await parcelDetail(this, nth);
    assert.equal(parcel.status, status, `异常件状态实际 ${parcel.status}`);
    assert.equal(parcel.dispositionCode, this.excStateCode, `处置代码实际 ${parcel.dispositionCode}`);
    assert.equal(parcel.dispositionDestination, dest, `处置去向留痕实际 ${parcel.dispositionDestination}`);
  },
);

// ---------------------------------------------------------- 队列 wire（§57 对齐钉）

async function queueRow(world: FleexWorld, nth: number, status?: string): Promise<any> {
  const res = await world.client.exceptionParcelQueue(WH, status);
  assert.equal(res.status, 200, `异常件队列 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  const id = parcelId(world, nth);
  const row = (res.body.data as any[]).find((r) => r.source === 'SITE_PARCEL' && r.sourceId === id);
  assert.ok(row, `队列（${status ?? 'OPEN'}）应含第 ${nth} 件异常件（sourceId=${id}）`);
  return row;
}

Then(
  '异常件队列待处理行中第 {int} 件处置代码为空且无旧字段 disposition',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld, nth: number) {
    const row = await queueRow(this, nth);
    assert.ok(!('disposition' in row), '队列行不得出现旧字段名 disposition（§57 已改名 dispositionCode）');
    assert.equal(row.dispositionCode, null, `待处理行处置代码应为空，实际 ${row.dispositionCode}`);
  },
);

Then(
  '异常件队列已关闭行中第 {int} 件处置代码为 {string} 且无旧字段 disposition',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld, nth: number, code: string) {
    const row = await queueRow(this, nth, 'CLOSED');
    assert.ok(!('disposition' in row), '队列行不得出现旧字段名 disposition（§57 已改名 dispositionCode）');
    assert.equal(row.dispositionCode, code, `已关闭行处置代码实际 ${row.dispositionCode}`);
  },
);

// ---------------------------------------------------------- 零计费反证 + 次品落点相对基线

Then(
  '第 {int} 件异常件未生成任何费用单',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld, nth: number) {
    const id = parcelId(this, nth);
    const list = await this.client.feeDocuments(CID);
    assert.equal(list.status, 200, `费用单列表 HTTP ${list.status}`);
    const mine = (list.body.data as any[]).filter(
      (d) => d.sourceType === 'EXCEPTION_PARCEL' && d.sourceId === id,
    );
    assert.equal(
      mine.length,
      0,
      `内置态异常件 #${id} 不应生成费用单（计费标识为空、与数据化前零计费等价），实际 ${mine.length} 张`,
    );
  },
);

When('记录场景产品次品总量基线', async function (this: FleexWorld) {
  assert.ok(this.wp03ProductId, '应先新建场景产品');
  const res = await this.client.stockSummary(CID, this.wp03ProductId!);
  assert.equal(res.status, 200, `库存汇总 HTTP ${res.status}`);
  this.excDefectiveBase = res.body.data.defectiveTotal;
});

Then(
  '场景产品次品总量较基线增加 {int}',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld, delta: number) {
    const res = await this.client.stockSummary(CID, this.wp03ProductId!);
    assert.equal(res.status, 200, `库存汇总 HTTP ${res.status}`);
    assert.equal(
      res.body.data.defectiveTotal,
      this.excDefectiveBase! + delta,
      `次品总量实际 ${res.body.data.defectiveTotal}，基线 ${this.excDefectiveBase}（转次品落点应入账 +${delta}）`,
    );
  },
);

// ---------------------------------------------------------- 销毁三段链

When(
  '尝试未二次确认申请第 {int} 件异常件销毁',
  async function (this: FleexWorld, nth: number) {
    this.excAttempt = await this.client.requestExceptionDestruction(parcelId(this, nth), false);
  },
);

When(
  '带二次确认申请第 {int} 件异常件销毁',
  async function (this: FleexWorld, nth: number) {
    const res = await this.client.requestExceptionDestruction(parcelId(this, nth), true);
    assert.equal(res.status, 200, `销毁申请 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  },
);

When('审批通过第 {int} 件异常件销毁', async function (this: FleexWorld, nth: number) {
  const res = await this.client.approveExceptionDestruction(parcelId(this, nth));
  assert.equal(res.status, 200, `销毁审批 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

// ---------------------------------------------------------- 自定义状态 + 计费隔离仓/方案

When(
  '新建异常件面自定义处置状态（退回动作，带计费标识，去向必填）',
  async function (this: FleexWorld) {
    const suffix = runSuffix();
    this.excStateCode = `EXCV_${suffix}`;
    this.excBillingAction = `EXCV_QTY_${suffix}`;
    const res = await this.client.createDispositionState({
      code: this.excStateCode,
      name: `退回供应商处理 ${suffix}`,
      actionType: 'RETURN_TO_MERCHANT',
      targetPart: 'DEFECTIVE',
      scope: 'EXCEPTION_PARCEL',
      billingAction: this.excBillingAction,
      destinationRequired: true,
      sortOrder: 40,
    });
    assert.equal(res.status, 200, `建异常件面处置状态 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    this.excStateId = res.body.data.id;
  },
);

When(
  '新建异常件面自定义处置状态（恢复动作，去向非必填）',
  async function (this: FleexWorld) {
    const suffix = runSuffix();
    this.excStateCode = `EXCR_${suffix}`;
    const res = await this.client.createDispositionState({
      code: this.excStateCode,
      name: `暂存复核 ${suffix}`,
      actionType: 'RESTORE',
      targetPart: 'DEFECTIVE',
      scope: 'EXCEPTION_PARCEL',
      destinationRequired: false,
      sortOrder: 41,
    });
    assert.equal(res.status, 200, `建异常件面处置状态 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    this.excStateId = res.body.data.id;
  },
);

When('停用该异常件面自定义处置状态', async function (this: FleexWorld) {
  assert.ok(this.excStateId, '应先建异常件面自定义处置状态');
  const res = await this.client.updateDispositionState(this.excStateId!, { enabled: false });
  assert.equal(res.status, 200, `停用处置状态 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.data.enabled, false, '停用后 enabled 应为 false');
});

When('新建异常件计费隔离仓', async function (this: FleexWorld) {
  const suffix = runSuffix().slice(-6);
  const whCode = `EXCWH${suffix}`;
  const w = await this.client.createWarehouse({
    code: whCode,
    name: `第 35 轮异常件计费隔离仓 ${whCode}`,
    currency: 'USD',
    timezone: 'America/Los_Angeles',
    address: '1 Auto Way',
  });
  assert.equal(w.status, 200, `建隔离仓 HTTP ${w.status}：${JSON.stringify(w.body)}`);
  this.excWarehouseId = w.body.data.id;
  const zp = await this.client.createZone(this.excWarehouseId!, `${whCode}-ZP`, 'POSITIVE');
  assert.equal(zp.status, 200, `建正品库区 HTTP ${zp.status}：${JSON.stringify(zp.body)}`);
  const lp = await this.client.createLocation(zp.body.data.id, `${whCode}-KW01`);
  assert.equal(lp.status, 200, `建正品库位 HTTP ${lp.status}：${JSON.stringify(lp.body)}`);
  this.excPositiveLocationId = lp.body.data.id;
});

When(
  '为演示客户在异常件隔离仓新建方案并挂异常件处置费用项，单价 {float} 并审核通过',
  async function (this: FleexWorld, unitPrice: number) {
    assert.ok(this.excWarehouseId && this.excStateCode && this.excBillingAction,
      '应先建隔离仓与异常件面自定义处置状态');
    const suffix = runSuffix();
    const fee = await this.client.createFeeItem({
      name: `异常件处置计费项 ${suffix}`,
      category: 'RETURN_OPERATION',
      calcVariable: 'DISPOSITION_QTY',
      dispositionAction: this.excBillingAction,
      pricingMode: 'PER_UNIT',
      applicableChannels: ['ALL_CHANNELS'],
      rules: [{ tiers: [{ rangeFrom: null, rangeTo: null, unitPrice }] }],
    });
    assert.equal(fee.status, 200, `建异常件处置费用项 HTTP ${fee.status}：${JSON.stringify(fee.body)}`);
    this.excFeeItemId = fee.body.data.id;
    const plan = await this.client.createPricingPlan({
      code: `EXC-P-${suffix}`,
      name: `第 35 轮异常件处置计费方案 ${suffix}`,
      type: 'RECEIVABLE',
      customerId: CID,
      warehouseId: this.excWarehouseId,
      currency: 'USD',
      validFrom: daysFromNow(-1),
      validTo: daysFromNow(30),
    });
    assert.equal(plan.status, 200, `建处置方案 HTTP ${plan.status}：${JSON.stringify(plan.body)}`);
    this.excPlanId = plan.body.data.id;
    const attach = await this.client.attachPlanFeeItem(this.excPlanId!, {
      feeItemId: this.excFeeItemId,
    });
    assert.equal(attach.status, 200, `挂处置费用项 HTTP ${attach.status}：${JSON.stringify(attach.body)}`);
    const approve = await this.client.approvePricingPlan(this.excPlanId!);
    assert.equal(approve.status, 200, `审核处置方案 HTTP ${approve.status}：${JSON.stringify(approve.body)}`);
  },
);

Then(
  '异常件费用单恰含处置费用项 {int} 行，金额为 {float}',
  { timeout: DB_TIMEOUT_MS },
  async function (this: FleexWorld, count: number, amount: number) {
    const doc = await feeDocOf(this, CID, 'EXCEPTION_PARCEL', parcelId(this, 1));
    const mine = (doc.lines as any[]).filter((l) => l.feeItemId === this.excFeeItemId);
    assert.equal(mine.length, count, `异常件处置费用项行数实际 ${mine.length}`);
    assert.ok(
      Math.abs(Number(mine[0].amount) - amount) < 0.0001,
      `处置费用项金额实际 ${mine[0].amount}，期望 ${amount}（件数 × 单价，后端样板已钉口径）`,
    );
    assert.equal(
      (doc.lines as any[]).length,
      count,
      `异常件费用单应恰 ${count} 行（隔离方案只挂处置费用项），实际 ${(doc.lines as any[]).length} 行`,
    );
    assert.ok(
      Math.abs(Number(doc.totalAmount) - amount) < 0.0001,
      `费用单总额实际 ${doc.totalAmount}，期望 ${amount}`,
    );
  },
);

// ---------------------------------------------------------- 跨面反向腿（退货行）

When(
  '尝试以异常件面状态 {string} 处置退件次品部分',
  async function (this: FleexWorld, code: string) {
    this.excAttempt = await this.client.processReturnDefective(
      this.returnId!,
      this.returnLineId!,
      code,
      { locationId: await this.client.seedDefectiveLocationId() },
    );
  },
);
