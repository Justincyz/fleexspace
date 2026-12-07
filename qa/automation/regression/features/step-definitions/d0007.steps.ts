import { Given, When, Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import type { FleexWorld } from '../support/world';

/**
 * D0007 提交门 step 定义。调用一律走 lib/api-client.ts 共享层，
 * 与 Playwright API 套件（api/oms-submit-gate.spec.ts）同口径、同坐标。
 */
const seed = loadSeedEnv();

const CUSTOMERS: Record<string, { account: string; customerId: number; products: Record<string, number> }> = {
  演示客户: {
    account: seed.OMS_ACCOUNT,
    customerId: seed.CUSTOMER_ID,
    products: { 'DEV-SKU-001': seed.PRODUCT_ID_SKU, 'DEV-SKU-HEAVY': seed.PRODUCT_ID_HEAVY },
  },
  低余额客户: {
    account: seed.OMS_ACCOUNT2,
    customerId: seed.CUSTOMER2_ID,
    products: { 'DEV-SKU-HEAVY': seed.PRODUCT_ID_HEAVY2 },
  },
};

Given('演示种子已装载且服务可达', async function (this: FleexWorld) {
  const health = await this.client.get('/actuator/health');
  assert.equal(health.status, 200, `健康检查 HTTP ${health.status}`);
  assert.equal((health.body as any).status, 'UP');
});

When(
  '{word}以产品 {string} 数量 {int} 建单并提交',
  async function (this: FleexWorld, who: string, sku: string, qty: number) {
    const c = CUSTOMERS[who];
    assert.ok(c, `未知客户称谓：${who}`);
    const productId = c.products[sku];
    assert.ok(productId, `客户「${who}」无产品 ${sku} 的种子坐标`);
    const created = await this.client.createOutboundOrder(c.account, c.customerId, productId, qty);
    assert.equal(created.status, 200, `建单 HTTP ${created.status}：${JSON.stringify(created.body)}`);
    assert.equal(created.body.code, '0');
    this.createdOrderId = created.body.data.id;
    this.submitResult = await this.client.submitOutboundOrder(c.account, this.createdOrderId!);
  },
);

Then('提交成功，订单结果为 {string}', function (this: FleexWorld, outcome: string) {
  assert.equal(this.submitResult?.status, 200, `提交 HTTP ${this.submitResult?.status}`);
  assert.equal(this.submitResult?.body.data?.outcome, outcome);
});

Then('提交被拦截，HTTP 状态码为 {int}', function (this: FleexWorld, code: number) {
  assert.equal(this.submitResult?.status, code, `提交 HTTP ${this.submitResult?.status}：${JSON.stringify(this.submitResult?.body)}`);
});

Then('错误码为 {string}', function (this: FleexWorld, code: string) {
  assert.equal(this.submitResult?.body.code, code);
});

Then('拦截文案明示金额 {string} 与 {string}', function (this: FleexWorld, a: string, b: string) {
  const message = this.submitResult?.body.message ?? '';
  assert.ok(message.includes(a), `文案应明示 ${a}，实际：${message}`);
  assert.ok(message.includes(b), `文案应明示 ${b}，实际：${message}`);
});
