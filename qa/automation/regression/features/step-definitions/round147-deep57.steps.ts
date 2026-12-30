import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { employeeToken, omsToken } from '../../../lib/auth';
import { loadSeedEnv } from '../../../lib/seed-env';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 147 轮 · 深挖五十七轮黑盒（backend §177）：
 * 主数据/账号唯一约束并发撞库翻译——8 并发同编码创建，
 * 恰一成功，其余须 409 DUPLICATE_CODE 业务文案明示
 * （服务层查重与 DB 约束翻译同口径），不回 500、
 * 不泄露约束名/SQL。断言全走 REST。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();

function assertDuplicateCaliber(results: any[], messagePart: string, surface: string) {
  const ok = results.filter((r) => r.status >= 200 && r.status < 300);
  const dup = results.filter((r) => r.status === 409);
  assert.equal(ok.length, 1,
    `${surface} 并发同编码应恰一成功，实际 ${JSON.stringify(results.map((r) => [r.status, r.body?.code, r.body?.message]))}`);
  assert.equal(dup.length, results.length - 1,
    `${surface} 其余应全 409，实际 ${JSON.stringify(results.map((r) => [r.status, r.body?.code]))}`);
  for (const r of dup) {
    assert.equal(r.body?.code, 'DUPLICATE_CODE', `${surface} 错误码应 DUPLICATE_CODE`);
    assert.ok(String(r.body?.message).includes(messagePart),
      `${surface} 文案应含「${messagePart}」，实际 ${r.body?.message}`);
    assert.ok(!/uq_|constraint|SQL|duplicate key/i.test(String(r.body?.message)),
      `${surface} 文案不得泄露约束名/SQL：${r.body?.message}`);
  }
}

Then('并发同编码建仓语义正确', { timeout: 180_000 }, async function (this: FleexWorld) {
  const code = `R147WH${RUN}`.slice(0, 20);
  const results = await Promise.all(Array.from({ length: 8 }, () =>
    this.client.createWarehouse({
      code, name: `R147 并发仓 ${code}`, currency: 'USD',
      timezone: 'America/Los_Angeles', address: '1 Auto Way',
    })));
  assertDuplicateCaliber(results, '仓库编码已存在', '建仓');
});

Then('并发同SKU与同员工账号语义正确', { timeout: 180_000 }, async function (this: FleexWorld) {
  // SKU：OMS 建品面 8 并发同 SKU
  const sku = `R147SKU-${RUN}`;
  const token = await omsToken(seed.OMS_ACCOUNT);
  const skuResults = await Promise.all(Array.from({ length: 8 }, () =>
    this.client.request('POST',
      `/api/oms/products?customerId=${seed.CUSTOMER_ID}&account=${encodeURIComponent(seed.OMS_ACCOUNT)}`,
      {
        sku, barcode: `BC-${sku}`, name: `R147 产品 ${sku}`, lengthCm: 10, widthCm: 8,
        heightCm: 6, weightKg: 0.5, declaredPrice: 9.99, origin: 'CN', type: '普通',
      }, token)));
  assertDuplicateCaliber(skuResults, 'SKU', '建品');

  // 员工账号：OMP 建员工面 8 并发同账号（先建角色供挂载）
  const admin = await employeeToken();
  const roleRes = await this.client.request('POST', '/api/omp/roles',
    { name: `R147角色-${RUN}`, ompPermissions: [], wmsPermissions: [] }, admin);
  mustOk(roleRes, '建 R147 角色');
  const account = `r147emp${RUN.toLowerCase()}`;
  const empResults = await Promise.all(Array.from({ length: 8 }, () =>
    this.client.createEmployee({
      account, name: 'R147 并发员工', password: 'R147Emp!2345',
      roleId: (roleRes.body.data as any).id,
    })));
  assertDuplicateCaliber(empResults, '员工账号已存在', '建员工');
});
