import { When, Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { invalidateTokenCache } from '../../../lib/auth';
import type { FleexWorld } from '../support/world';

/**
 * WP-06 异常落点与截单 step 定义（B1 批次，TC-WP06-001/002/006~012）。
 * 调用一律走 lib/api-client.ts 共享层；库存/费用断言一律相对场景基线
 * （同批场景与 API 套件会正常消耗、恢复库存，不钉种子绝对量）。
 * 造单坐标 = 演示客户（seed.OMS_ACCOUNT / CUSTOMER_ID），产品坐标与
 * d0007.steps.ts 同源（种子 env）。
 */
const seed = loadSeedEnv();

const PRODUCTS: Record<string, number> = {
  'DEV-SKU-001': seed.PRODUCT_ID_SKU,
  'DEV-SKU-HEAVY': seed.PRODUCT_ID_HEAVY,
};

function productIdOf(sku: string): number {
  const id = PRODUCTS[sku];
  assert.ok(id, `未知产品 ${sku}（仅种子演示产品可造单）`);
  return id;
}

async function stockOf(world: FleexWorld, productId: number) {
  const res = await world.client.stockSummary(seed.CUSTOMER_ID, productId);
  assert.equal(res.status, 200, `库存查询 HTTP ${res.status}`);
  return res.body.data as {
    total: number;
    available: number;
    locked: number;
    inTransit: number;
    positiveTotal: number;
    positiveAvailable: number;
    positiveLocked: number;
    defectiveTotal: number;
    defectiveAvailable: number;
    defectiveLocked: number;
  };
}

async function feeCount(world: FleexWorld): Promise<number> {
  const res = await world.client.feeDocuments(seed.CUSTOMER_ID);
  assert.equal(res.status, 200, `费用单查询 HTTP ${res.status}`);
  return (res.body.data as unknown[]).length;
}

async function omsView(world: FleexWorld, orderId: number) {
  const res = await world.client.omsOrderView(seed.OMS_ACCOUNT, orderId);
  assert.equal(res.status, 200, `OMS 视图 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  return res.body.data as any;
}

async function wmsView(world: FleexWorld, orderId: number) {
  const res = await world.client.wmsOrderView(orderId);
  assert.equal(res.status, 200, `WMS 视图 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  return res.body.data as any;
}

async function findOpenException(world: FleexWorld, orderId: number) {
  const res = await world.client.omsOpenExceptions(seed.OMS_ACCOUNT, seed.CUSTOMER_ID);
  assert.equal(res.status, 200, `异常队列 HTTP ${res.status}`);
  return (res.body.data as any[]).find((e) => e.outboundOrderId === orderId && e.status === 'OPEN');
}

/** 建单（可指定邮编）并提交，结果落 world.createdOrderId / submitResult（与 d0007 口径一致）。 */
async function createAndSubmit(world: FleexWorld, sku: string, qty: number, zip?: string) {
  const created = await world.client.createOutboundOrder(
    seed.OMS_ACCOUNT,
    seed.CUSTOMER_ID,
    productIdOf(sku),
    qty,
    zip,
  );
  assert.equal(created.status, 200, `建单 HTTP ${created.status}：${JSON.stringify(created.body)}`);
  assert.equal(created.body.code, '0');
  world.createdOrderId = created.body.data.id;
  world.submitResult = await world.client.submitOutboundOrder(seed.OMS_ACCOUNT, world.createdOrderId!);
  return world.submitResult;
}

// ---------------------------------------------------------------- 基线

When('记录基线：产品 {string} 的库存与费用单数量', async function (this: FleexWorld, sku: string) {
  this.baseProductId = productIdOf(sku);
  this.baseCustomerId = seed.CUSTOMER_ID;
  this.stockBase = await stockOf(this, this.baseProductId);
  this.feeCountBase = await feeCount(this);
});

// ---------------------------------------------------------------- 造单

When(
  '演示客户以邮编 {string} 产品 {string} 数量 {int} 建单并提交',
  async function (this: FleexWorld, zip: string, sku: string, qty: number) {
    await createAndSubmit(this, sku, qty, zip);
  },
);

When(
  '演示客户以产品 {string} 数量 {int} 连续建单并提交 {int} 次',
  async function (this: FleexWorld, sku: string, qty: number, times: number) {
    this.batchOrderIds = [];
    this.batchSubmitResults = [];
    for (let i = 0; i < times; i++) {
      const r = await createAndSubmit(this, sku, qty);
      this.batchOrderIds.push(this.createdOrderId!);
      this.batchSubmitResults.push(r);
    }
  },
);

When(
  '演示客户以产品 {string} 数量 {int} 建草稿单',
  async function (this: FleexWorld, sku: string, qty: number) {
    const created = await this.client.createOutboundOrder(
      seed.OMS_ACCOUNT,
      seed.CUSTOMER_ID,
      productIdOf(sku),
      qty,
    );
    assert.equal(created.status, 200, `建草稿单 HTTP ${created.status}`);
    this.createdOrderId = created.body.data.id;
  },
);

When('再建一张对照订单并提交', async function (this: FleexWorld) {
  const created = await this.client.createOutboundOrder(
    seed.OMS_ACCOUNT,
    seed.CUSTOMER_ID,
    seed.PRODUCT_ID_SKU,
    1,
  );
  assert.equal(created.status, 200, `对照单建单 HTTP ${created.status}`);
  this.controlOrderId = created.body.data.id;
  const submitted = await this.client.submitOutboundOrder(seed.OMS_ACCOUNT, this.controlOrderId!);
  assert.equal(submitted.body.data?.outcome, 'SUBMITTED', `对照单提交：${JSON.stringify(submitted.body)}`);
});

When('再次提交该订单', async function (this: FleexWorld) {
  this.submitResult = await this.client.submitOutboundOrder(seed.OMS_ACCOUNT, this.createdOrderId!);
});

// ---------------------------------------------------------------- 异常处置

When('将该订单邮编改为 {string}', async function (this: FleexWorld, zip: string) {
  const res = await this.client.changeOutboundZip(seed.OMS_ACCOUNT, this.createdOrderId!, zip);
  assert.equal(res.status, 200, `改邮编 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

When('以 {string} 处置该订单异常', async function (this: FleexWorld, disposition: string) {
  const exc = await findOpenException(this, this.createdOrderId!);
  assert.ok(exc, `订单 ${this.createdOrderId} 应有 OPEN 异常可处置`);
  this.exceptionId = exc.id;
  const res = await this.client.disposeException(exc.id, disposition);
  assert.equal(res.status, 200, `异常处置 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.attemptResult = res;
});

// ---------------------------------------------------------------- 截单与波次

When('对该订单发起截单', async function (this: FleexWorld) {
  const res = await this.client.requestInterception(this.createdOrderId!, '自动化回归截单');
  assert.equal(res.status, 200, `发起截单 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.interceptionId = res.body.data.id;
  this.interceptionResult = res;
});

When('确认该截单申请', async function (this: FleexWorld) {
  const res = await this.client.confirmInterception(this.interceptionId!);
  assert.equal(res.status, 200, `确认截单 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.interceptionResult = res;
});

When('驳回该截单申请', async function (this: FleexWorld) {
  const res = await this.client.rejectInterception(this.interceptionId!, '自动化回归驳回');
  assert.equal(res.status, 200, `驳回截单 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.interceptionResult = res;
});

When('将该订单手工建波次', async function (this: FleexWorld) {
  const res = await this.client.manualWave([this.createdOrderId!]);
  assert.equal(res.status, 200, `手工建波次 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.waveId = res.body.data.id;
});

When('将该订单手工建波次并完成拣货', async function (this: FleexWorld) {
  const wave = await this.client.manualWave([this.createdOrderId!]);
  assert.equal(wave.status, 200, `手工建波次 HTTP ${wave.status}：${JSON.stringify(wave.body)}`);
  this.waveId = wave.body.data.id;
  const picked = await this.client.completePicking(this.waveId!);
  assert.equal(picked.status, 200, `完成拣货 HTTP ${picked.status}：${JSON.stringify(picked.body)}`);
});

When('按新建波次规则生成波次', async function (this: FleexWorld) {
  const rule = await this.client.createWaveRule(`QA-B1回归规则-${Date.now()}`);
  assert.equal(rule.status, 200, `建波次规则 HTTP ${rule.status}：${JSON.stringify(rule.body)}`);
  const gen = await this.client.generateRuleWave(rule.body.data.id);
  assert.equal(gen.status, 200, `规则生成波次 HTTP ${gen.status}：${JSON.stringify(gen.body)}`);
});

// ---------------------------------------------------------------- 尝试类（硬拦截取证）

When('尝试手工将该订单建波次', async function (this: FleexWorld) {
  this.attemptResult = await this.client.manualWave([this.createdOrderId!]);
});

When('尝试对该订单复核', async function (this: FleexWorld) {
  this.attemptResult = await this.client.reviewScan(this.createdOrderId!, 'DEV-SKU-001');
});

When('尝试对该订单快速出库', async function (this: FleexWorld) {
  this.attemptResult = await this.client.quickCompleteOutbound(this.createdOrderId!);
});

When('尝试对已提交的该订单直接取消', async function (this: FleexWorld) {
  this.attemptResult = await this.client.cancelOutboundOrder(seed.OMS_ACCOUNT, this.createdOrderId!);
});

When('再建一张草稿单并尝试对其发起截单', async function (this: FleexWorld) {
  const created = await this.client.createOutboundOrder(
    seed.OMS_ACCOUNT,
    seed.CUSTOMER_ID,
    seed.PRODUCT_ID_SKU,
    1,
  );
  assert.equal(created.status, 200, `建草稿单 HTTP ${created.status}`);
  this.attemptResult = await this.client.requestInterception(created.body.data.id, '未提交截单尝试');
});

// ---------------------------------------------------------------- 客户停用

When('停用演示客户', async function (this: FleexWorld) {
  const res = await this.client.setCustomerStatus(seed.CUSTOMER_ID, 'DISABLED');
  assert.equal(res.status, 200, `停用客户 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.data?.status, 'DISABLED');
  this.customerDisabledByScenario = true;
});

When('停用演示客户后恢复启用', async function (this: FleexWorld) {
  const off = await this.client.setCustomerStatus(seed.CUSTOMER_ID, 'DISABLED');
  assert.equal(off.status, 200, `停用客户 HTTP ${off.status}`);
  const on = await this.client.setCustomerStatus(seed.CUSTOMER_ID, 'ACTIVE');
  assert.equal(on.status, 200, `恢复客户 HTTP ${on.status}：${JSON.stringify(on.body)}`);
  assert.equal(on.body.data?.status, 'ACTIVE');
  // 停用已使该客户既有 OMS 会话失效：清掉进程内令牌缓存，后续调用重新登录
  invalidateTokenCache();
  this.customerDisabledByScenario = false;
});

When('在停用期间完成该订单复核称重打包并出库', async function (this: FleexWorld) {
  const view = await wmsView(this, this.createdOrderId!);
  const sku = (view.lines as any[])[0]?.sku as string;
  assert.ok(sku, 'WMS 视图应有明细行可取 SKU');
  const scan = await this.client.reviewScan(this.createdOrderId!, sku);
  assert.equal(scan.status, 200, `停用期间复核 HTTP ${scan.status}：${JSON.stringify(scan.body)}`);
  const weigh = await this.client.weighOrder(this.createdOrderId!, 0.5);
  assert.equal(weigh.status, 200, `停用期间称重 HTTP ${weigh.status}：${JSON.stringify(weigh.body)}`);
  const pack = await this.client.packOrder(this.createdOrderId!, [
    { weightKg: 0.5, lengthCm: 10, widthCm: 8, heightCm: 5 },
  ]);
  assert.equal(pack.status, 200, `停用期间打包 HTTP ${pack.status}：${JSON.stringify(pack.body)}`);
  const done = await this.client.completeOutbound(this.createdOrderId!);
  assert.equal(done.status, 200, `停用期间出库 HTTP ${done.status}：${JSON.stringify(done.body)}`);
});

/** 场景兜底：凡本场景停用过客户，无论断言成败都恢复启用并失效旧令牌缓存。 */
After(async function (this: FleexWorld) {
  if (this.customerDisabledByScenario) {
    await this.client.setCustomerStatus(seed.CUSTOMER_ID, 'ACTIVE');
    invalidateTokenCache();
    this.customerDisabledByScenario = false;
  }
});

// ---------------------------------------------------------------- 断言

Then('提交结果为异常落点 {string}', function (this: FleexWorld, outcome: string) {
  assert.equal(this.submitResult?.status, 200, `提交 HTTP ${this.submitResult?.status}`);
  assert.equal(this.submitResult?.body.data?.outcome, outcome);
});

Then('异常原因含 {string}', function (this: FleexWorld, fragment: string) {
  const message = this.submitResult?.body.data?.message ?? '';
  assert.ok(message.includes(fragment), `异常原因应含「${fragment}」，实际：${message}`);
});

Then(
  '{int} 次提交均为异常落点且异常原因均含 {string}',
  function (this: FleexWorld, times: number, fragment: string) {
    assert.equal(this.batchSubmitResults.length, times);
    for (const r of this.batchSubmitResults) {
      assert.equal(r.body.data?.outcome, 'VALIDATION_FAILED_ABNORMAL', JSON.stringify(r.body));
      const message = r.body.data?.message ?? '';
      assert.ok(message.includes(fragment), `异常原因应含「${fragment}」，实际：${message}`);
    }
  },
);

Then('订单 OMS 状态为 {string}', async function (this: FleexWorld, status: string) {
  const view = await omsView(this, this.createdOrderId!);
  assert.equal(view.order.omsStatus, status, `OMS 状态实际 ${view.order.omsStatus}`);
});

Then('订单 WMS 状态为 {string}', async function (this: FleexWorld, status: string) {
  const view = await wmsView(this, this.createdOrderId!);
  assert.equal(view.order.wmsStatus, status, `WMS 状态实际 ${view.order.wmsStatus}`);
});

Then(
  '异常队列中存在该订单的 OPEN 异常，类型为 {string}',
  async function (this: FleexWorld, type: string) {
    const exc = await findOpenException(this, this.createdOrderId!);
    assert.ok(exc, `订单 ${this.createdOrderId} 应在 OMS 异常队列中有 OPEN 异常`);
    assert.equal(exc.type, type);
    this.exceptionId = exc.id;
  },
);

Then('异常队列中不存在该订单的 OPEN 异常', async function (this: FleexWorld) {
  const exc = await findOpenException(this, this.createdOrderId!);
  assert.equal(exc, undefined, `订单 ${this.createdOrderId} 的异常应已出清，实际仍在队列`);
});

Then('异常队列中该批订单恰有 {int} 条 OPEN 异常', async function (this: FleexWorld, count: number) {
  const res = await this.client.omsOpenExceptions(seed.OMS_ACCOUNT, seed.CUSTOMER_ID);
  const mine = (res.body.data as any[]).filter(
    (e) => this.batchOrderIds.includes(e.outboundOrderId) && e.status === 'OPEN',
  );
  assert.equal(mine.length, count, `该批异常数实际 ${mine.length}`);
});

Then('该产品库存与基线一致', async function (this: FleexWorld) {
  const now = await stockOf(this, this.baseProductId!);
  assert.deepEqual(now, this.stockBase, `库存应回基线 ${JSON.stringify(this.stockBase)}，实际 ${JSON.stringify(now)}`);
});

Then('该产品锁定库存较基线增加 {int}', async function (this: FleexWorld, delta: number) {
  const now = await stockOf(this, this.baseProductId!);
  assert.equal(now.locked, this.stockBase!.locked + delta, `锁定实际 ${now.locked}`);
  assert.equal(now.available, this.stockBase!.available - delta, `可用实际 ${now.available}`);
});

Then('该订单不在 WMS 处理队列中', async function (this: FleexWorld) {
  const res = await this.client.processingQueue();
  assert.equal(res.status, 200);
  const hit = (res.body.data as any[]).some((row) => row.order?.id === this.createdOrderId);
  assert.equal(hit, false, '异常单不得同步 WMS 处理队列');
});

Then('客户费用单数量与基线一致', async function (this: FleexWorld) {
  const now = await feeCount(this);
  assert.equal(now, this.feeCountBase, `费用单数实际 ${now}，基线 ${this.feeCountBase}`);
});

Then(
  '截单队列中存在该订单申请，阶段为 {string} 状态为 {string}',
  async function (this: FleexWorld, stage: string, status: string) {
    const res = await this.client.interceptionQueue();
    assert.equal(res.status, 200);
    const row = (res.body.data as any[]).find((r) => r.id === this.interceptionId);
    assert.ok(row, `截单队列应含申请 ${this.interceptionId}`);
    assert.equal(row.outboundOrderId, this.createdOrderId);
    assert.equal(row.stage, stage);
    assert.equal(row.status, status);
  },
);

Then(
  '截单申请已完成，完成方式为 {string}',
  function (this: FleexWorld, completionMode: string) {
    assert.equal(this.interceptionResult?.body.data?.status, 'COMPLETED');
    assert.equal(this.interceptionResult?.body.data?.completionMode, completionMode);
    assert.ok(
      this.interceptionResult?.body.data?.returnToStockDocNo !== undefined,
      '确认结果应含回库上架单号字段',
    );
  },
);

Then('截单申请状态为 {string}', function (this: FleexWorld, status: string) {
  assert.equal(this.interceptionResult?.body.data?.status, status);
});

Then(
  '回库上架单明细含该产品数量 {int} 且库位为种子正品库位',
  async function (this: FleexWorld, qty: number) {
    const res = await this.client.returnToStockView(this.interceptionId!);
    assert.equal(res.status, 200, `回库上架单视图 HTTP ${res.status}`);
    const view = res.body.data as any;
    assert.equal(view.order.status, 'COMPLETED');
    assert.equal(view.order.interceptionRequestId, this.interceptionId);
    const line = (view.lines as any[]).find((l) => l.productId === this.baseProductId);
    assert.ok(line, '回库上架单明细应含该产品行');
    assert.equal(line.qty, qty);
    const positiveLocationId = await this.client.seedPositiveLocationId();
    assert.equal(line.locationId, positiveLocationId, '货应回种子正品库位');
  },
);

Then('该波次状态为 {string}', async function (this: FleexWorld, status: string) {
  const res = await this.client.getWave(this.waveId!);
  assert.equal(res.status, 200);
  assert.equal(res.body.data?.status, status);
});

Then('该尝试被硬拦截，文案含 {string}', function (this: FleexWorld, fragment: string) {
  assert.equal(
    this.attemptResult?.status,
    409,
    `应以 409 硬拦截，实际 HTTP ${this.attemptResult?.status}：${JSON.stringify(this.attemptResult?.body)}`,
  );
  assert.equal(this.attemptResult?.body.code, 'ILLEGAL_STATE_TRANSITION');
  const message = this.attemptResult?.body.message ?? '';
  assert.ok(message.includes(fragment), `拦截文案应含「${fragment}」，实际：${message}`);
});

Then('该订单未被扫入波次，对照订单已被扫入波次', async function (this: FleexWorld) {
  const target = await wmsView(this, this.createdOrderId!);
  assert.equal(target.order.waveId, null, '截单处理中订单不得被规则波次扫入');
  const control = await wmsView(this, this.controlOrderId!);
  assert.ok(control.order.waveId, '对照正常订单应被规则波次扫入');
});

Then('草稿单可经 OMS 直接取消且未同步 WMS', async function (this: FleexWorld) {
  const res = await this.client.cancelOutboundOrder(seed.OMS_ACCOUNT, this.createdOrderId!);
  assert.equal(res.status, 200, `草稿取消 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  const view = await omsView(this, this.createdOrderId!);
  assert.equal(view.order.omsStatus, 'CANCELLED');
  assert.equal(view.order.wmsStatus, 'NOT_SYNCED');
});

Then(
  'WMS 处理队列中该订单带停用标记且提示含 {string}',
  async function (this: FleexWorld, fragment: string) {
    const res = await this.client.processingQueue();
    assert.equal(res.status, 200);
    const row = (res.body.data as any[]).find((r) => r.order?.id === this.createdOrderId);
    assert.ok(row, '在途单应仍在 WMS 处理队列');
    assert.equal(row.customerDisabled, true, '队列行应带客户停用标记');
    assert.ok(
      (row.disabledNotice ?? '').includes(fragment),
      `停用提示应含「${fragment}」，实际：${row.disabledNotice}`,
    );
  },
);
