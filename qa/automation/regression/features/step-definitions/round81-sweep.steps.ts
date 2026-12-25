import { Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import * as crypto from 'node:crypto';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import { runSql } from '../../../lib/db';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 81 轮 · 清扫腿 step 定义。口径：backend/README §115 +
 * frontend/README §87/§88。入库试算造景（方案/费用项/审核）
 * 与连接登记/签名推单全走 REST 黑盒；平台履约引用摄入
 * 需真实平台拉单（无客户 token），以 DbTool 夹具置引用值
 * 验池单呈现面（同第 71/76/77 轮先例），ERP 单 null 为
 * 真实推单断言；存量旧声明同理夹具置旧值验列表刷新。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const EMP_PW = 'R81Emp!2345';

let seq = 0;
let intTok: string | undefined;
const connIds: number[] = [];

async function token(world: FleexWorld): Promise<string> {
  if (intTok) return intTok;
  seq += 1;
  const admin = await employeeToken();
  const roleRes = await world.client.request(
    'POST',
    '/api/omp/roles',
    { name: `R81对接角色-${RUN}-${seq}`, ompPermissions: ['OMP-11.7'], wmsPermissions: [] },
    admin,
  );
  mustOk(roleRes, '建 R81 角色');
  const account = `r81int${RUN.toLowerCase()}${seq}`;
  const empRes = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: 'R81对接员工', password: EMP_PW, roleId: (roleRes.body.data as any).id },
    admin,
  );
  mustOk(empRes, '建 R81 员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R81 员工登录 HTTP ${login.status}`);
  intTok = body.data.token as string;
  return intTok;
}

After(async function (this: FleexWorld) {
  if (!intTok) return;
  for (const id of connIds.splice(0)) {
    await this.client
      .request('POST', `/api/omp/integration/connections/${id}/disable`, undefined, intTok)
      .catch(() => undefined);
  }
});

interface Cred {
  id: number;
  appKey: string;
  secret: string;
}

async function openConnection(world: FleexWorld): Promise<Cred> {
  seq += 1;
  const tok = await token(world);
  const res = await world.client.request(
    'POST',
    '/api/omp/integration/connections',
    {
      customerId: seed.CUSTOMER_ID,
      sourceSystemCode: `R81ERP-${RUN}-${seq}`,
      environment: 'PRODUCTION',
      warehouseIds: [seed.WAREHOUSE_ID],
      directRelease: false,
    },
    tok,
  );
  mustOk(res, '登记 R81 连接');
  const id = (res.body.data as any).id as number;
  connIds.push(id);
  const issued = await world.client.request(
    'POST',
    `/api/omp/integration/connections/${id}/approve`,
    undefined,
    tok,
  );
  mustOk(issued, '开通 R81 连接');
  const d = issued.body.data as any;
  return { id, appKey: d.appKey, secret: d.secret };
}

Then('入库试算只计入库费且运费为零', async function (this: FleexWorld) {
  assert.ok(seed.CUSTOMER3_ID, '种子夹具客户三坐标缺失');
  seq += 1;
  const planRes = await this.client.createPricingPlan({
    code: `R81-IN-${RUN}-${seq}`,
    name: `R81 入库试算方案 ${seq}`,
    type: 'RECEIVABLE',
    customerId: seed.CUSTOMER3_ID,
    warehouseId: seed.WAREHOUSE_ID,
    currency: 'USD',
    validFrom: '2027-02-01',
    validTo: '2027-02-28',
  });
  mustOk(planRes, '建 R81 入库试算方案');
  const planId = (planRes.body.data as any).id as number;
  // 入库合格箱费 2/箱（≤50lb）+ 出库费 9/件（不应计入入库试算）
  for (const [name, category, calcVariable, price] of [
    [`R81入库箱费-${RUN}`, 'INBOUND_OPERATION', 'ELIGIBLE_BOX_QTY', 2],
    [`R81出库件费-${RUN}`, 'OUTBOUND_OPERATION', 'QTY', 9],
  ] as const) {
    const item = await this.client.createFeeItem({
      name,
      category,
      calcVariable,
      pricingMode: 'PER_UNIT',
      ...(calcVariable === 'ELIGIBLE_BOX_QTY' ? { boxWeightLimitLb: 50 } : {}),
      applicableChannels: ['ALL_CHANNELS'],
      rules: [{ conditions: [], tiers: [{ rangeFrom: null, rangeTo: null, unitPrice: price }] }],
    });
    mustOk(item, `建费用项 ${name}`);
    const attach = await this.client.attachPlanFeeItem(planId, {
      feeItemId: (item.body.data as any).id,
      confirmed: true,
    });
    mustOk(attach, `方案挂费用项 ${name}`);
  }
  mustOk(await this.client.approvePricingPlan(planId), '审核 R81 方案');

  const trial = await this.client.empPost('/api/omp/freight/trial-inbound', {
    customerId: seed.CUSTOMER3_ID,
    warehouseId: seed.WAREHOUSE_ID,
    businessDate: '2027-02-15',
    actualWeightKg: 63.5,
    qty: 3,
    boxWeightsLb: [10, 50, 80],
  });
  mustOk(trial, '入库试算');
  const d = trial.body.data as any;
  // 合格箱 2（10/50lb）× 2 = 4；出库费 9×3 不计；运费恒 0
  assert.ok(Math.abs(Number(d.operationFeeTotal) - 4) < 1e-9,
    `入库操作费应为 4，实际 ${d.operationFeeTotal}：${JSON.stringify(d)}`);
  assert.ok(Math.abs(Number(d.freightTotal)) < 1e-9,
    `入库试算运费应恒 0，实际 ${d.freightTotal}`);
  assert.ok(Math.abs(Number(d.total) - 4) < 1e-9,
    `入库试算总计应为 4，实际 ${d.total}`);
  const lineNames = (d.lines as any[]).map((l) => l.name);
  assert.ok(!lineNames.some((n: string) => n.includes('R81出库件费')),
    `入库试算构成不应含出库费行：${JSON.stringify(lineNames)}`);
});

Then('池单履约引用呈现正确', { timeout: 120000 }, async function (this: FleexWorld) {
  const cred = await openConnection(this);
  seq += 1;
  const externalOrderNo = `R81-${RUN}-${seq}`;
  const body = JSON.stringify({
    externalOrderNo,
    businessIdentityKey: `PLAT-${externalOrderNo}`,
    platformOrderNo: `PLAT-${externalOrderNo}`,
    externalWarehouseCode: 'DEVWH01',
    externalChannelCode: 'USPS',
    recipientName: 'Buyer',
    recipientCountry: 'US',
    recipientState: 'CA',
    recipientCity: 'Los Angeles',
    recipientAddress: '1 Main St',
    recipientZip: '90210',
    declaredAmount: 19.99,
    declaredCurrency: 'USD',
    lines: [{ externalSku: 'DEV-SKU-001', qty: 1 }],
  });
  const ts = String(Math.floor(Date.now() / 1000));
  const sig = crypto.createHmac('sha256', cred.secret).update(`${ts}.${body}`).digest('hex');
  const resp = await fetch(`${this.client.base}/openapi/v1/orders`, {
    method: 'POST',
    headers: {
      'X-App-Key': cred.appKey,
      'X-Timestamp': ts,
      'X-Signature': sig,
      'Content-Type': 'application/json',
    },
    body,
  });
  assert.equal(resp.status, 200, `R81 推单 HTTP ${resp.status}`);

  const tok = await token(this);
  const poolEntry = async () => {
    const list = await this.client.request(
      'GET', '/api/omp/integration/order-pool', undefined, tok);
    mustOk(list, '订单池列表');
    const entry = (list.body.data as any[]).find(
      (e) => e.externalOrderNo === externalOrderNo);
    assert.ok(entry, `订单池应有外部单 ${externalOrderNo}`);
    return entry;
  };
  const erpEntry = await poolEntry();
  assert.ok('platformFulfillmentRef' in erpEntry, '池单 entry 应含 platformFulfillmentRef 字段');
  assert.strictEqual(erpEntry.platformFulfillmentRef, null,
    `ERP 推单履约引用应为 null，实际 ${JSON.stringify(erpEntry.platformFulfillmentRef)}`);

  // 平台引用摄入需真实平台拉单，夹具置引用值验呈现面原样回读
  const ref = `gid://shopify/FulfillmentOrder/R81-${RUN}`;
  await runSql(
    `UPDATE int_order_pool SET platform_fulfillment_ref='${ref}' WHERE id=${erpEntry.id} RETURNING id;`,
  );
  const presented = await poolEntry();
  assert.equal(presented.platformFulfillmentRef, ref,
    '池单列表应原样呈现平台履约引用');
});

Then('存量能力声明刷新正确', { timeout: 120000 }, async function (this: FleexWorld) {
  const cred = await openConnection(this);
  // 模拟存量旧声明（仅出库单、费用 NONE_PHASE1）
  await runSql(
    `UPDATE int_connection SET capability_json='{"documentTypes":["OUTBOUND_ORDER"],` +
      `"feeDataForm":"NONE_PHASE1","rateLimitPerMinute":600}' WHERE id=${cred.id} RETURNING id;`,
  );
  const tok = await token(this);
  const list = await this.client.request(
    'GET', '/api/omp/integration/connections', undefined, tok);
  mustOk(list, '连接列表');
  const row = (list.body.data as any[]).find((r) => r.id === cred.id);
  assert.ok(row, '连接列表应含本卷连接');
  const capability = String(row.capabilityJson ?? '');
  assert.ok(
    capability.includes('INBOUND_FORECAST') &&
      capability.includes('RETURN_FORECAST') &&
      capability.includes('FEE_DETAIL_CALLBACK'),
    `存量能力声明应刷新为现行矩阵：${capability}`,
  );
  assert.ok(!capability.includes('NONE_PHASE1'),
    `刷新后不应残留 NONE_PHASE1：${capability}`);
});
