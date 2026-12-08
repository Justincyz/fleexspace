import { When, Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { TC_WP06_005 } from '../../../fixtures/scenarios';
import type { FleexWorld } from '../support/world';

/**
 * TC-WP06-005 step 定义（无报价方案客户门槛，QA 第 20 轮补转）。
 * 夹具 = 种子客户三（devcust3 / 5PAE003，backend/README §26）：无报价
 * 方案、余额 −0.1200、设备信任预置；坐标一律读种子 env，不硬编码。
 * HTTP 调用走 lib/api-client.ts 共享层；库存/费用断言相对场景基线。
 *
 * (b) 段授信：第 20 轮时 OMP 契约无授信调整 REST 端点，曾经
 * lib/db.ts 的 DbTool 手段直写 md_customer_credit_limit（夹具操作、
 * 非 REST 覆盖）。**第 26 轮切换**：计费侧端点补齐包已落地授信
 * REST 读写（backend/README §39.1⑤，契约 OMP v1.0.10），本文件两支
 * 授信 step 改走 REST（POST /api/omp/customers/{id}/credit-limits），
 * DbTool 直写退役。口径差异一处如实注记：REST 无删除行端点，「复位」
 * 以额度 0 覆盖行实现——可下单金额 = 余额 + 信用额度，0 额度行与
 * 无授信行在门槛口径上等价；到期日与原 DbTool 口径同钉 2027-12-31。
 */
const seed = loadSeedEnv();

function fixtureIds() {
  assert.ok(seed.CUSTOMER3_ID, '种子 env 缺 CUSTOMER3_ID（需含客户三夹具的种子，backend/README §26）');
  assert.ok(seed.PRODUCT_ID_SKU3, '种子 env 缺 PRODUCT_ID_SKU3');
  assert.ok(seed.OMS_ACCOUNT3, '种子 env 缺 OMS_ACCOUNT3');
  return {
    customerId: seed.CUSTOMER3_ID!,
    productId: seed.PRODUCT_ID_SKU3!,
    account: seed.OMS_ACCOUNT3!,
  };
}

async function stockOfCustomer(world: FleexWorld, customerId: number, productId: number) {
  const res = await world.client.stockSummary(customerId, productId);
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

async function feeCountOfCustomer(world: FleexWorld, customerId: number): Promise<number> {
  const res = await world.client.feeDocuments(customerId);
  assert.equal(res.status, 200, `费用单查询 HTTP ${res.status}`);
  return (res.body.data as unknown[]).length;
}

// ---------------------------------------------------------------- 基线与授信运行时操作

When(
  '记录基线：夹具客户三产品 {string} 的库存与费用单数量',
  async function (this: FleexWorld, sku: string) {
    const f = fixtureIds();
    assert.equal(sku, 'DEV-SKU-001', '夹具客户三在库产品只有 DEV-SKU-001（种子口径）');
    this.baseProductId = f.productId;
    this.baseCustomerId = f.customerId;
    this.stockBase = await stockOfCustomer(this, f.customerId, f.productId);
    this.feeCountBase = await feeCountOfCustomer(this, f.customerId);
  },
);

/**
 * 授信两步（第 26 轮起走 REST，第 25 轮的 DbTool 90s 超时口径随
 * DbTool 退役一并作废——REST 调用为毫秒级，无需放宽）。
 * 到期日钉 2027-12-31：与种子主客户授信、原 DbTool 直写同口径，
 * 避免授信到期清零干扰本场景。
 */
const CREDIT_EXPIRY_PIN = '2027-12-31';

When(
  '运行时复位夹具客户三授信（删除授信行，回到种子基线）',
  async function (this: FleexWorld) {
    const f = fixtureIds();
    // REST 无删除端点：以额度 0 覆盖行复位（可下单口径与无授信行等价）。
    const res = await this.client.setCreditLimit(f.customerId, {
      currency: 'USD',
      limitAmount: 0,
      expiryDate: CREDIT_EXPIRY_PIN,
    });
    assert.equal(res.status, 200, `复位授信 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  },
);

When(
  '运行时为夹具客户三授信 USD {int}',
  async function (this: FleexWorld, amount: number) {
    const f = fixtureIds();
    assert.equal(amount, TC_WP06_005.creditGrantUsd, '授信额以夹具坐标为准（USD 10 → 可下单 9.88）');
    const res = await this.client.setCreditLimit(f.customerId, {
      currency: 'USD',
      limitAmount: amount,
      expiryDate: CREDIT_EXPIRY_PIN,
    });
    assert.equal(res.status, 200, `授信 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  },
);

// ---------------------------------------------------------------- 造单与提交

When(
  // 文案尾带「订单」以避开 d0007.steps 的 {word} 模式全串匹配（防 step 歧义）
  '夹具客户三以产品 {string} 数量 {int} 建单并提交订单',
  async function (this: FleexWorld, sku: string, qty: number) {
    const f = fixtureIds();
    assert.equal(sku, 'DEV-SKU-001');
    const created = await this.client.createOutboundOrder(f.account, f.customerId, f.productId, qty, '90210');
    assert.equal(created.status, 200, `建单 HTTP ${created.status}：${JSON.stringify(created.body)}`);
    assert.equal(created.body.code, '0');
    this.createdOrderId = created.body.data.id;
    this.submitResult = await this.client.submitOutboundOrder(f.account, this.createdOrderId!);
  },
);

When('夹具客户三再次提交该订单', async function (this: FleexWorld) {
  const f = fixtureIds();
  this.submitResult = await this.client.submitOutboundOrder(f.account, this.createdOrderId!);
});

// ---------------------------------------------------------------- 断言

Then('拦截文案含 {string}', function (this: FleexWorld, fragment: string) {
  const message = this.submitResult?.body.message ?? '';
  assert.ok(message.includes(fragment), `拦截文案应含「${fragment}」，实际：${message}`);
});

Then('夹具客户三该产品库存与基线一致', async function (this: FleexWorld) {
  const now = await stockOfCustomer(this, this.baseCustomerId!, this.baseProductId!);
  assert.deepEqual(now, this.stockBase, `库存应回基线 ${JSON.stringify(this.stockBase)}，实际 ${JSON.stringify(now)}`);
});

Then('夹具客户三费用单数量与基线一致', async function (this: FleexWorld) {
  const now = await feeCountOfCustomer(this, this.baseCustomerId!);
  assert.equal(now, this.feeCountBase, `费用单数实际 ${now}，基线 ${this.feeCountBase}`);
});

Then('该订单在 WMS 处理队列中', async function (this: FleexWorld) {
  const res = await this.client.processingQueue();
  assert.equal(res.status, 200, `处理队列 HTTP ${res.status}`);
  const hit = (res.body.data as any[]).some((row) => row.order?.id === this.createdOrderId);
  assert.equal(hit, true, '提交成功后订单应进入 WMS 处理队列（仓库处理中）');
});

Then('夹具客户三订单 OMS 状态为 {string}', async function (this: FleexWorld, status: string) {
  const f = fixtureIds();
  const res = await this.client.omsOrderView(f.account, this.createdOrderId!);
  assert.equal(res.status, 200, `OMS 视图 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.data.order.omsStatus, status, `OMS 状态实际 ${res.body.data.order.omsStatus}`);
});
