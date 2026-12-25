import { Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import * as crypto from 'node:crypto';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken, omsToken } from '../../../lib/auth';
import { runSql } from '../../../lib/db';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 83 轮 · TC-WP10-012 平台订单规则引擎 step 定义。
 * 口径：规格 §11.1.5 + backend/README §116 + frontend/README §90。
 * 规则面走 OMS 令牌 REST、连接登记/签名推单同第 81 轮口径；
 * 延时到期时刻以 DbTool 夹具拨至过去（等真实延时不现实，
 * 同第 71/76/77 轮先例），未到期不运行为真实断言。
 * After 批量删除本卷规则并禁用连接，不污染后续口径。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const EMP_PW = 'R83Emp!2345';
const ACCT = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;

let seq = 0;
let intTok: string | undefined;
const connIds: number[] = [];
const ruleIds: number[] = [];

async function oms(world: FleexWorld, method: string, path: string, body?: unknown) {
  const tok = await omsToken(ACCT);
  const sep = path.includes('?') ? '&' : '?';
  return world.client.request(
    method, `${path}${sep}account=${encodeURIComponent(ACCT)}`, body, tok);
}

function ruleBody(name: string, scope: string, conditions: unknown,
  channel: string, delay = 0, autoAudit = false) {
  return {
    customerId: CID, name, enabled: true, delayHours: delay,
    applyScope: scope, conditions, deliveryMode: 'DROP_SHIPPING',
    warehouseId: seed.WAREHOUSE_ID, channelCode: channel,
    labelType: 'WAREHOUSE_LABEL', autoAudit,
  };
}

async function createRule(world: FleexWorld, body: unknown): Promise<any> {
  const res = await oms(world, 'POST', '/api/oms/platform-order-rules', body);
  mustOk(res, '新建 R83 规则');
  const d = res.body.data as any;
  ruleIds.push(d.id);
  return d;
}

async function listRules(world: FleexWorld): Promise<any[]> {
  const res = await oms(world, 'GET',
    `/api/oms/platform-order-rules?customerId=${CID}`);
  mustOk(res, 'R83 规则列表');
  return res.body.data as any[];
}

async function intToken(world: FleexWorld): Promise<string> {
  if (intTok) return intTok;
  seq += 1;
  const admin = await employeeToken();
  const roleRes = await world.client.request('POST', '/api/omp/roles',
    { name: `R83对接角色-${RUN}-${seq}`, ompPermissions: ['OMP-11.7'], wmsPermissions: [] },
    admin);
  mustOk(roleRes, '建 R83 角色');
  const account = `r83int${RUN.toLowerCase()}${seq}`;
  const empRes = await world.client.request('POST', '/api/omp/employees',
    { account, name: 'R83对接员工', password: EMP_PW, roleId: (roleRes.body.data as any).id },
    admin);
  mustOk(empRes, '建 R83 员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R83 员工登录 HTTP ${login.status}`);
  intTok = body.data.token as string;
  return intTok;
}

interface Cred { id: number; appKey: string; secret: string }

async function openConnection(world: FleexWorld): Promise<Cred> {
  seq += 1;
  const tok = await intToken(world);
  const res = await world.client.request('POST', '/api/omp/integration/connections', {
    customerId: CID, sourceSystemCode: `R83ERP-${RUN}-${seq}`,
    environment: 'PRODUCTION', warehouseIds: [seed.WAREHOUSE_ID],
    directRelease: false,
  }, tok);
  mustOk(res, '登记 R83 连接');
  const id = (res.body.data as any).id as number;
  connIds.push(id);
  const issued = await world.client.request(
    'POST', `/api/omp/integration/connections/${id}/approve`, undefined, tok);
  mustOk(issued, '开通 R83 连接');
  const d = issued.body.data as any;
  return { id, appKey: d.appKey, secret: d.secret };
}

async function pushOrder(world: FleexWorld, cred: Cred, zip: string): Promise<any> {
  seq += 1;
  const externalOrderNo = `R83-${RUN}-${seq}`;
  const body = JSON.stringify({
    externalOrderNo,
    businessIdentityKey: `PLAT-${externalOrderNo}`,
    platformOrderNo: `PLAT-${externalOrderNo}`,
    recipientName: 'Buyer', recipientCountry: 'US', recipientState: 'CA',
    recipientCity: 'Los Angeles', recipientAddress: '1 Main St',
    recipientZip: zip, declaredAmount: 19.99, declaredCurrency: 'USD',
    lines: [{ externalSku: 'DEV-SKU-001', qty: 1 }],
  });
  const ts = String(Math.floor(Date.now() / 1000));
  const sig = crypto.createHmac('sha256', cred.secret).update(`${ts}.${body}`).digest('hex');
  const resp = await fetch(`${world.client.base}/openapi/v1/orders`, {
    method: 'POST',
    headers: {
      'X-App-Key': cred.appKey, 'X-Timestamp': ts, 'X-Signature': sig,
      'Content-Type': 'application/json',
    },
    body,
  });
  const json = (await resp.json()) as any;
  assert.equal(resp.status, 200, `R83 推单 HTTP ${resp.status}：${JSON.stringify(json)}`);
  return { externalOrderNo, receipt: json.data };
}

async function poolEntry(world: FleexWorld, externalOrderNo: string): Promise<any> {
  const tok = await intToken(world);
  const list = await world.client.request(
    'GET', '/api/omp/integration/order-pool', undefined, tok);
  mustOk(list, '订单池列表');
  const entry = (list.body.data as any[]).find(
    (e) => e.externalOrderNo === externalOrderNo);
  assert.ok(entry, `订单池应有外部单 ${externalOrderNo}`);
  return entry;
}

After(async function (this: FleexWorld) {
  // 逐条删：本卷内已批量删除的 id 再入批量会整批失败致残留
  for (const id of ruleIds.splice(0)) {
    await oms(this, 'DELETE',
      `/api/oms/platform-order-rules/${id}?customerId=${CID}`)
      .catch(() => undefined);
  }
  if (intTok) {
    for (const id of connIds.splice(0)) {
      await this.client.request(
        'POST', `/api/omp/integration/connections/${id}/disable`, undefined, intTok)
        .catch(() => undefined);
    }
  }
});

Then('订单规则 CRUD 与批量口径正确', async function (this: FleexWorld) {
  const r1 = await createRule(this, ruleBody(`R83加州仓-${RUN}`, 'CONDITIONS',
    { platformCodes: ['shopify'], recipientZips: ['90'] }, 'UPS'));
  const r2 = await createRule(this, ruleBody(`R83兜底仓-${RUN}`, 'ALL', {}, 'USPS'));
  assert.ok(r1.priority < r2.priority,
    `新建规则应按序排后：${r1.priority} !< ${r2.priority}`);
  assert.equal(r1.conditions.recipientZips[0], '90');

  // 详情 + 跨客户守卫（第 87 轮口径同步 backend §121：自报他客户
  // customerId 由 TokenAuthFilter 先行 403，原服务层 404 不再先达）
  const detail = await oms(this, 'GET',
    `/api/oms/platform-order-rules/${r1.id}?customerId=${CID}`);
  mustOk(detail, 'R83 规则详情');
  assert.equal((detail.body.data as any).name, r1.name);
  const cross = await oms(this, 'GET',
    `/api/oms/platform-order-rules/${r1.id}?customerId=${seed.CUSTOMER2_ID}`);
  assert.equal(cross.status, 403,
    `跨客户读规则应 403，实际 ${cross.status}：${JSON.stringify(cross.body)}`);
  assert.equal(cross.body.code, 'FORBIDDEN', '跨客户读规则错误码应 FORBIDDEN');

  // 更新（优先级不变）
  const upd = await oms(this, 'PUT', `/api/oms/platform-order-rules/${r1.id}`,
    ruleBody(`R83加州仓改-${RUN}`, 'CONDITIONS',
      { platformCodes: ['shopify'], recipientZips: ['90'] }, 'FEDEX'));
  mustOk(upd, '更新 R83 规则');
  assert.equal((upd.body.data as any).channelCode, 'FEDEX');
  assert.equal((upd.body.data as any).priority, r1.priority);

  // 校验：延时超 24h、邮编行数超 2000 均 400
  const badDelay = await oms(this, 'POST', '/api/oms/platform-order-rules',
    ruleBody(`R83坏延时-${RUN}`, 'ALL', {}, 'UPS', 25));
  assert.equal(badDelay.status, 400, `延时 25h 应 400，实际 ${badDelay.status}`);
  const badZips = await oms(this, 'POST', '/api/oms/platform-order-rules',
    ruleBody(`R83坏邮编-${RUN}`, 'CONDITIONS',
      { recipientZips: Array.from({ length: 2001 }, () => '9') }, 'UPS'));
  assert.equal(badZips.status, 400, `邮编 2001 行应 400，实际 ${badZips.status}`);

  // 重排：兜底提到最前（本卷两条相对序；列表含存量时按相对序判）
  const reordered = await oms(this, 'PUT', '/api/oms/platform-order-rules/order',
    { customerId: CID, ruleIds: [r2.id, r1.id] });
  mustOk(reordered, 'R83 规则重排');
  const rows = (reordered.body.data as any[]).filter(
    (r) => [r1.id, r2.id].includes(r.id));
  assert.equal(rows[0].id, r2.id, '重排后兜底规则应在加州规则之前');

  // 批量禁用 → 启用 → 删除一条，列表只剩另一条（本卷范围）
  const disabled = await oms(this, 'POST', '/api/oms/platform-order-rules/batch-status',
    { customerId: CID, ruleIds: [r2.id], enabled: false });
  mustOk(disabled, 'R83 批量禁用');
  assert.equal((disabled.body.data as any[])[0].enabled, false);
  const enabled = await oms(this, 'POST', '/api/oms/platform-order-rules/batch-status',
    { customerId: CID, ruleIds: [r2.id], enabled: true });
  mustOk(enabled, 'R83 批量启用');
  assert.equal((enabled.body.data as any[])[0].enabled, true);
  const del = await oms(this, 'POST', '/api/oms/platform-order-rules/batch-delete',
    { customerId: CID, ruleIds: [r2.id] });
  mustOk(del, 'R83 批量删除');
  const mine = (await listRules(this)).filter((r) => [r1.id, r2.id].includes(r.id));
  assert.deepEqual(mine.map((r) => r.id), [r1.id], '批量删除后本卷只剩加州规则');
});

Then('订单规则首命中与池单留痕正确', async function (this: FleexWorld) {
  const r1 = await createRule(this, ruleBody(`R83命中仓-${RUN}`, 'CONDITIONS',
    { recipientCountries: ['US'], recipientZips: ['90'] }, 'UPS'));
  const r2 = await createRule(this, ruleBody(`R83兜底仓-${RUN}`, 'ALL', {}, 'USPS'));
  const cred = await openConnection(this);

  const hit = await pushOrder(this, cred, '90210');
  const e1 = await poolEntry(this, hit.externalOrderNo);
  assert.equal(e1.matchedRuleId, r1.id, '首命中应为条件规则');
  assert.equal(e1.warehouseId, seed.WAREHOUSE_ID, '命中规则分仓');
  assert.equal(e1.channelCode, 'UPS', '命中规则分物流');
  assert.equal(e1.labelType, 'WAREHOUSE_LABEL');
  assert.ok(e1.ruleAppliedAt, '池单应留痕规则应用时间');

  const fallback = await pushOrder(this, cred, '10001');
  const e2 = await poolEntry(this, fallback.externalOrderNo);
  assert.equal(e2.matchedRuleId, r2.id, '未命中条件应落兜底规则');
  assert.equal(e2.channelCode, 'USPS');
  assert.equal(e2.warehouseId, seed.WAREHOUSE_ID);
});

Then('订单规则延时到期应用正确', { timeout: 120000 }, async function (this: FleexWorld) {
  const rule = await createRule(this,
    ruleBody(`R83延时仓-${RUN}`, 'ALL', {}, 'UPS', 2));
  const cred = await openConnection(this);
  const pushed = await pushOrder(this, cred, '90210');
  const before = await poolEntry(this, pushed.externalOrderNo);
  assert.equal(before.matchedRuleId, rule.id, '延时规则命中先留痕');
  assert.ok(before.ruleDueAt, '延时命中应留痕到期时间');
  assert.ok(!before.warehouseId, `延时未到动作不运行，仓应为空：${before.warehouseId}`);

  const early = await oms(this, 'POST', '/api/oms/platform-order-rules/apply-due',
    { customerId: CID });
  mustOk(early, 'R83 未到期应用面');
  assert.equal((early.body.data as any).applied, 0, '未到期 apply-due 应无动作');
  assert.ok(!(await poolEntry(this, pushed.externalOrderNo)).warehouseId,
    '未到期应用后仓仍应为空');

  // 到期时刻夹具拨至过去（等真实 2 小时不现实，同先例）
  await runSql(
    `UPDATE int_order_pool SET rule_due_at = now() - interval '60 seconds' ` +
    `WHERE id=${before.id} RETURNING id;`);
  const due = await oms(this, 'POST', '/api/oms/platform-order-rules/apply-due',
    { customerId: CID });
  mustOk(due, 'R83 到期应用面');
  assert.ok((due.body.data as any).applied >= 1,
    `到期 apply-due 应应用至少 1 单：${JSON.stringify(due.body.data)}`);
  const after = await poolEntry(this, pushed.externalOrderNo);
  assert.equal(after.warehouseId, seed.WAREHOUSE_ID, '到期运行规则分仓');
  assert.equal(after.channelCode, 'UPS', '到期运行规则分物流');
  assert.ok(after.ruleAppliedAt, '到期应用应留痕应用时间');
});

Then('无规则无仓拦截正确', async function (this: FleexWorld) {
  const mine = (await listRules(this)).filter(
    (r) => String(r.name).includes('R83'));
  assert.equal(mine.length, 0, '本场景前本卷规则应已清理');
  const cred = await openConnection(this);
  const pushed = await pushOrder(this, cred, '90210');
  assert.equal(pushed.receipt?.outcome, 'REJECTED',
    `无规则且无仓应拦截不静默：${JSON.stringify(pushed.receipt)}`);
  const entry = await poolEntry(this, pushed.externalOrderNo);
  assert.equal(entry.status, 'REJECTED');
  assert.ok(!entry.matchedRuleId, '拦截单不应有命中规则留痕');
  assert.ok(entry.holdReason, '拦截单应明示原因（异常必有落点）');
});
