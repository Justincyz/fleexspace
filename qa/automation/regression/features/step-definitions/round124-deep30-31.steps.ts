import { Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import * as crypto from 'node:crypto';
import { employeeToken, omsToken } from '../../../lib/auth';
import { DEMO_CREDENTIALS } from '../../../fixtures/scenarios';
import { loadSeedEnv } from '../../../lib/seed-env';
import { runSql } from '../../../lib/db';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 124 轮 · 深挖三十/三十一轮黑盒 step 定义。口径：
 * frontend/README §121 + backend/README §151（迁移 43/44）。
 * 黑盒腿：① outbox/库存回写并发冲刷 lease-CAS 认领恰一次
 * （库存夹具 attempts 恰 +1、WAITING_ENDPOINT 复活回等待
 * 不伪造送达、租约标记出清）；② 订单/预报双通道并发推单
 * DUPLICATE 回执非 500、池单恰一、内容冲突 DUPLICATE_CONFLICT
 * + 异常落点；③ 延时规则条件漂移（摄入后改条件）到期跳过
 * 清痕+落点、对照单照常应用；④ 跨客户同店登记拒绝
 * DUPLICATE_CODE（迁移 44 全局唯一黑盒面）。前端腿见
 * qa/e2e round124 卷。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const A = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;
const WH = seed.WAREHOUSE_ID;
const EMP_PW = 'R124Emp!2345';
let seq = 0;

let intTok: string | undefined;
const connIds: number[] = [];
const platConnIds: number[] = [];
const ruleIds: number[] = [];

async function token(world: FleexWorld): Promise<string> {
  if (intTok) return intTok;
  seq += 1;
  const admin = await employeeToken();
  const roleRes = await world.client.request(
    'POST',
    '/api/omp/roles',
    { name: `R124对接角色-${RUN}-${seq}`, ompPermissions: ['OMP-11.7'], wmsPermissions: [] },
    admin,
  );
  mustOk(roleRes, '建 R124 角色');
  const account = `r124int${RUN.toLowerCase()}${seq}`;
  const empRes = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: 'R124对接员工', password: EMP_PW, roleId: (roleRes.body.data as any).id },
    admin,
  );
  mustOk(empRes, '建 R124 员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R124 员工登录 HTTP ${login.status}`);
  intTok = body.data.token as string;
  return intTok;
}

async function omp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await token(world));
}

async function oms(world: FleexWorld, method: string, path: string, body?: unknown) {
  const tok = await omsToken(A);
  const sep = path.includes('?') ? '&' : '?';
  return world.client.request(method, `${path}${sep}account=${encodeURIComponent(A)}`, body, tok);
}

interface Conn {
  id: number;
  appKey: string;
  secret: string;
}

async function newConnection(world: FleexWorld, customerId = CID): Promise<Conn> {
  seq += 1;
  const res = await omp(world, 'POST', '/api/omp/integration/connections', {
    customerId,
    sourceSystemCode: `R124ERP-${RUN}-${seq}`,
    environment: 'PRODUCTION',
    warehouseIds: [WH],
    directRelease: false,
  });
  mustOk(res, '登记 R124 连接');
  const id = (res.body.data as any).id as number;
  const approved = await omp(world, 'POST', `/api/omp/integration/connections/${id}/approve`);
  mustOk(approved, '开通 R124 连接');
  const issued = approved.body.data as any;
  connIds.push(id);
  return { id, appKey: issued.appKey, secret: issued.secret };
}

async function openApiRaw(world: FleexWorld, conn: Conn, path: string, bodyObj: unknown) {
  const body = JSON.stringify(bodyObj);
  const ts = String(Math.floor(Date.now() / 1000));
  const signature = crypto.createHmac('sha256', conn.secret).update(`${ts}.${body}`).digest('hex');
  const resp = await fetch(`${world.client.base}${path}`, {
    method: 'POST',
    headers: {
      'X-App-Key': conn.appKey,
      'X-Timestamp': ts,
      'X-Signature': signature,
      'Content-Type': 'application/json',
    },
    body,
  });
  const parsed = (await resp.json().catch(() => ({}))) as any;
  return { status: resp.status, parsed, data: parsed.data };
}

After(async function (this: FleexWorld) {
  for (const id of ruleIds.splice(0)) {
    await oms(this, 'DELETE', `/api/oms/platform-order-rules/${id}?customerId=${CID}`).catch(
      () => undefined,
    );
  }
  if (intTok) {
    for (const id of platConnIds.splice(0)) {
      await this.client
        .request('POST', `/api/omp/integration/platform-connections/${id}/disconnect`, undefined, intTok)
        .catch(() => undefined);
    }
    for (const id of connIds.splice(0)) {
      await this.client
        .request('POST', `/api/omp/integration/connections/${id}/disable`, undefined, intTok)
        .catch(() => undefined);
    }
  }
});

// ------------------------------------------------------------ R124-01 认领恰一次

Then('outbox库存认领语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const tok = await token(this);
  const messages = async () => {
    const res = await this.client.request('GET', '/api/omp/integration/messages', undefined, tok);
    mustOk(res, '回传消息列表');
    return res.body.data as any[];
  };
  // 夹具一：库存回写 PENDING（连接指向不存在平台连接，尝试必
  // 失败退避，同第 121 轮摆位先例），断言全走 REST。
  const invPayload = JSON.stringify({
    platformConnectionId: 999999124,
    platformCode: 'shopify',
    shopCode: `r124-${RUN.toLowerCase()}.myshopify.com`,
  }).replace(/'/g, "''");
  const invInserted = await runSql(
    `INSERT INTO int_message (tenant_id, created_at, updated_at, created_by, updated_by, ` +
      `direction, connection_id, message_type, dedup_key, external_ref, status, ` +
      `payload_json, attempts, next_retry_at, owner_account) VALUES ` +
      `(${seed.TENANT_ID}, NOW(), NOW(), 'r124-fixture', 'r124-fixture', 'OUTBOUND', ` +
      `999999124, 'PLATFORM_INVENTORY_PUSH', 'R124-${RUN}:INV:fixture', 'R124-${RUN}', 'PENDING', ` +
      `'${invPayload}', 1, NOW() - INTERVAL '1 hour', 'r124-fixture') RETURNING id`,
  );
  const invId = Number(String(invInserted[0]).trim().split(/\s+/).pop());
  assert.ok(invId > 0, `库存夹具应落表：${JSON.stringify(invInserted)}`);
  // 夹具二：通用 outbox WAITING_ENDPOINT（端点未配置停等，
  // 深挖三十一轮 claimLeaseForDispatch 一并可认领复活）。
  const waitInserted = await runSql(
    `INSERT INTO int_message (tenant_id, created_at, updated_at, created_by, updated_by, ` +
      `direction, connection_id, message_type, dedup_key, external_ref, status, ` +
      `payload_json, attempts, next_retry_at, owner_account) VALUES ` +
      `(${seed.TENANT_ID}, NOW(), NOW(), 'r124-fixture', 'r124-fixture', 'OUTBOUND', ` +
      `999999125, 'ORDER_ACCEPTED_TO_POOL', 'R124-${RUN}:WAIT:fixture', 'R124-${RUN}', ` +
      `'WAITING_ENDPOINT', '{"r124":true}', 2, NOW() - INTERVAL '1 hour', 'r124-fixture') RETURNING id`,
  );
  const waitId = Number(String(waitInserted[0]).trim().split(/\s+/).pop());
  assert.ok(waitId > 0, `等待夹具应落表：${JSON.stringify(waitInserted)}`);

  const before = await messages();
  const invBefore = before.find((m) => m.id === invId);
  const waitBefore = before.find((m) => m.id === waitId);
  assert.ok(invBefore && waitBefore, '两夹具消息应在运营视图可见');

  const results = await Promise.all(
    [0, 1, 2, 3].map(() => this.client.request('POST', '/api/omp/integration/dispatch', {}, tok)),
  );
  for (const r of results) mustOk(r, '并发 dispatch');

  const after = await messages();
  const invAfter = after.filter((m) => m.id === invId);
  assert.equal(invAfter.length, 1, '并发冲刷后库存消息恒一条');
  assert.equal(
    invAfter[0].attempts,
    invBefore.attempts + 1,
    `库存认领恰一次：attempts ${invBefore.attempts} → ${invAfter[0].attempts}`,
  );
  assert.equal(invAfter[0].status, 'PENDING', '无真实连接尝试失败应退避停队列');
  assert.ok(!invAfter[0].sentAt, '不得伪造库存已回写');
  assert.notEqual(invAfter[0].outcome, 'LEASE_CLAIMED', '退避回写应清租约标记');

  const waitAfter = after.filter((m) => m.id === waitId);
  assert.equal(waitAfter.length, 1, '并发冲刷后等待消息恒一条');
  assert.equal(waitAfter[0].status, 'WAITING_ENDPOINT', '端点未配置复活后仍回等待不伪造送达');
  assert.equal(waitAfter[0].attempts, waitBefore.attempts, '等待复活不计真尝试');
  assert.ok(!waitAfter[0].sentAt, '等待消息不得伪造送达');
  assert.notEqual(waitAfter[0].outcome, 'LEASE_CLAIMED', '等待回写应清租约标记');
});

// ------------------------------------------------------------ R124-02 双通道 DUPLICATE

Then('双通道DUPLICATE语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const connA = await newConnection(this);
  const connB = await newConnection(this);
  seq += 1;
  const extNo = `R124-${RUN}-DUAL-${seq}`;
  const orderBody = {
    externalOrderNo: extNo,
    businessIdentityKey: `PLAT-${extNo}`,
    platformOrderNo: `PLAT-${extNo}`,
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
  };
  const [pushA, pushB] = await Promise.all([
    openApiRaw(this, connA, '/openapi/v1/orders', orderBody),
    openApiRaw(this, connB, '/openapi/v1/orders', orderBody),
  ]);
  for (const p of [pushA, pushB]) {
    assert.equal(p.status, 200, `双通道推单不得 500：HTTP ${p.status} ${JSON.stringify(p.parsed)}`);
  }
  const outcomes = [pushA.data.outcome, pushB.data.outcome].sort();
  assert.deepEqual(
    outcomes,
    ['ACCEPTED', 'DUPLICATE'],
    `双通道回执应一 ACCEPTED 一 DUPLICATE：${JSON.stringify([pushA.data, pushB.data])}`,
  );
  assert.equal(pushA.data.poolDocNo, pushB.data.poolDocNo, '两回执应指同一池单号');
  const poolList = await omp(this, 'GET', '/api/omp/integration/order-pool');
  mustOk(poolList, '订单池列表');
  const entries = (poolList.body.data as any[]).filter((e) => e.externalOrderNo === extNo);
  assert.equal(entries.length, 1, `双通道池单恰一，实际 ${entries.length}`);

  // 内容冲突重推：同身份键异内容 → DUPLICATE_CONFLICT + 异常落点
  const conflict = await openApiRaw(this, connB, '/openapi/v1/orders', {
    ...orderBody,
    recipientZip: '10001',
    lines: [{ externalSku: 'DEV-SKU-001', qty: 9 }],
  });
  assert.equal(conflict.status, 200, `冲突重推不得 500：HTTP ${conflict.status}`);
  assert.equal(conflict.data.outcome, 'DUPLICATE_CONFLICT', JSON.stringify(conflict.data));
  assert.equal(conflict.data.poolDocNo, pushA.data.poolDocNo, '冲突回执仍指原池单');
  const exc = await omp(this, 'GET', '/api/omp/integration/exceptions');
  mustOk(exc, '接口异常列表');
  const landing = (exc.body.data as any[]).find(
    (e) => Number(e.poolEntryId) === Number(entries[0].id) && e.status === 'OPEN',
  );
  assert.ok(landing, '内容冲突应有 OPEN 异常落点');

  // 预报双通道同口径
  seq += 1;
  const fcNo = `R124-${RUN}-FC-${seq}`;
  const fcBody = {
    externalForecastNo: fcNo,
    businessIdentityKey: `FC-${fcNo}`,
    externalWarehouseCode: 'DEVWH01',
    trackingNo: `TRK-${fcNo}`,
    arrivalType: 'CARTON',
    lines: [{ externalSku: 'DEV-SKU-001', qty: 2 }],
  };
  const [fcA, fcB] = await Promise.all([
    openApiRaw(this, connA, '/openapi/v1/inbound-forecasts', fcBody),
    openApiRaw(this, connB, '/openapi/v1/inbound-forecasts', fcBody),
  ]);
  for (const p of [fcA, fcB]) {
    assert.equal(p.status, 200, `预报双通道不得 500：HTTP ${p.status} ${JSON.stringify(p.parsed)}`);
  }
  const fcOutcomes = [fcA.data.outcome, fcB.data.outcome].sort();
  assert.deepEqual(
    fcOutcomes,
    ['ACCEPTED', 'DUPLICATE'],
    `预报双通道回执应一 ACCEPTED 一 DUPLICATE：${JSON.stringify([fcA.data, fcB.data])}`,
  );
  assert.equal(fcA.data.poolDocNo, fcB.data.poolDocNo, '预报两回执应指同一池单号');
  const fcList = await omp(this, 'GET', '/api/omp/integration/forecast-pool');
  mustOk(fcList, '预报池列表');
  const fcEntries = (fcList.body.data as any[]).filter((e) => e.externalForecastNo === fcNo);
  assert.equal(fcEntries.length, 1, `预报双通道池单恰一，实际 ${fcEntries.length}`);
});

// ------------------------------------------------------------ R124-03 规则漂移

Then('规则漂移跳过语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const ruleBody = (name: string, scope: string, conditions: unknown, channel: string) => ({
    customerId: CID,
    name,
    enabled: true,
    delayHours: 2,
    applyScope: scope,
    conditions,
    deliveryMode: 'DROP_SHIPPING',
    warehouseId: WH,
    channelCode: channel,
    labelType: 'WAREHOUSE_LABEL',
    autoAudit: false,
  });
  const driftRule = await oms(
    this,
    'POST',
    '/api/oms/platform-order-rules',
    ruleBody(`R124漂移延时-${RUN}`, 'CONDITIONS', { recipientCountries: ['US'], recipientZips: ['90'] }, 'UPS'),
  );
  mustOk(driftRule, '建 R124 漂移规则');
  const driftRuleId = (driftRule.body.data as any).id as number;
  ruleIds.push(driftRuleId);
  const keepRule = await oms(
    this,
    'POST',
    '/api/oms/platform-order-rules',
    ruleBody(`R124对照延时-${RUN}`, 'ALL', {}, 'USPS'),
  );
  mustOk(keepRule, '建 R124 对照规则');
  ruleIds.push((keepRule.body.data as any).id);

  const conn = await newConnection(this);
  const push = async (zip: string) => {
    seq += 1;
    const externalOrderNo = `R124-${RUN}-DRIFT-${seq}`;
    const res = await openApiRaw(this, conn, '/openapi/v1/orders', {
      externalOrderNo,
      businessIdentityKey: `PLAT-${externalOrderNo}`,
      platformOrderNo: `PLAT-${externalOrderNo}`,
      recipientName: 'Buyer',
      recipientCountry: 'US',
      recipientState: 'CA',
      recipientCity: 'Los Angeles',
      recipientAddress: '1 Main St',
      recipientZip: zip,
      declaredAmount: 19.99,
      declaredCurrency: 'USD',
      lines: [{ externalSku: 'DEV-SKU-001', qty: 1 }],
    });
    assert.equal(res.status, 200, `R124 推单 HTTP ${res.status}：${JSON.stringify(res.parsed)}`);
    return externalOrderNo;
  };
  const poolEntry = async (externalOrderNo: string) => {
    const list = await omp(this, 'GET', '/api/omp/integration/order-pool');
    mustOk(list, '订单池列表');
    const entry = (list.body.data as any[]).find((e) => e.externalOrderNo === externalOrderNo);
    assert.ok(entry, `订单池应有外部单 ${externalOrderNo}`);
    return entry;
  };

  const driftOrder = await push('90210');
  const keepOrder = await push('10001');
  const beforeDrift = await poolEntry(driftOrder);
  const beforeKeep = await poolEntry(keepOrder);
  assert.equal(beforeDrift.matchedRuleId, driftRuleId, '漂移单摄入应命中 US 条件规则');
  assert.equal(beforeKeep.matchedRuleId, (keepRule.body.data as any).id, '对照单应命中兜底规则');

  // 摄入后把规则条件改成只收 DE：到期以摄入快照复检现行条件
  // 不符 → 跳过清痕+落点，不得按漂移规则分仓（§151）。
  const updated = await oms(
    this,
    'PUT',
    `/api/oms/platform-order-rules/${driftRuleId}`,
    ruleBody(`R124漂移延时-${RUN}`, 'CONDITIONS', { recipientCountries: ['DE'] }, 'UPS'),
  );
  mustOk(updated, '改漂移规则条件为 DE');
  await runSql(
    `UPDATE int_order_pool SET rule_due_at = now() - interval '60 seconds' ` +
      `WHERE id IN (${beforeDrift.id}, ${beforeKeep.id}) RETURNING id;`,
  );

  const applied = await oms(this, 'POST', '/api/oms/platform-order-rules/apply-due', {
    customerId: CID,
  });
  mustOk(applied, 'apply-due');
  assert.equal(
    Number((applied.body.data as any).applied ?? 0),
    1,
    `到期只应应用对照单 1 张：${JSON.stringify(applied.body.data)}`,
  );

  const afterDrift = await poolEntry(driftOrder);
  assert.ok(!afterDrift.warehouseId, `条件漂移单不得分仓：${afterDrift.warehouseId}`);
  assert.ok(!afterDrift.matchedRuleId, `条件漂移单应清命中痕：${afterDrift.matchedRuleId}`);
  assert.ok(!afterDrift.ruleDueAt, `条件漂移单应清到期痕：${afterDrift.ruleDueAt}`);
  const afterKeep = await poolEntry(keepOrder);
  assert.equal(afterKeep.warehouseId, WH, '对照单应照常分仓');
  assert.equal(afterKeep.channelCode, 'USPS', '对照单应照常分物流');

  const exc = await omp(this, 'GET', '/api/omp/integration/exceptions');
  mustOk(exc, '接口异常列表');
  const landing = (exc.body.data as any[]).find(
    (e) => Number(e.poolEntryId) === Number(beforeDrift.id) && e.status === 'OPEN',
  );
  assert.ok(landing, '条件漂移跳过应有 OPEN 异常落点');
  assert.ok(
    String(landing.reason ?? '').includes('条件'),
    `落点原因应明示条件漂移：${landing.reason}`,
  );
});

// ------------------------------------------------------------ R124-04 跨店拒绝

Then('跨店登记拒绝语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  seq += 1;
  const shop = `r124-${RUN.toLowerCase()}-${seq}.myshopify.com`;
  const first = await omp(this, 'POST', '/api/omp/integration/platform-connections', {
    customerId: CID,
    platformCode: 'shopify',
    shopCode: shop,
    shopName: 'R124 Demo',
    warehouseIds: [WH],
    directRelease: false,
    defaultChannelCode: 'USPS',
  });
  mustOk(first, '登记 R124 首家店铺连接');
  platConnIds.push((first.body.data as any).id);

  // 第二客户登记同一店铺：全局唯一（迁移 44）拒绝，
  // DUPLICATE_CODE 业务原文非 500。
  seq += 1;
  const adminAccount = `r124cust${RUN.toLowerCase()}${seq}`;
  const custRes = await this.client.createCustomer({
    name: `R124 第二客户-${RUN}-${seq}`,
    adminAccount,
    adminPassword: DEMO_CREDENTIALS.omsPassword,
    email: `${adminAccount}@example.com`,
    phone: '13900000000',
    overseasWarehouseCustomer: true,
    usableWarehouseIds: [WH],
  });
  mustOk(custRes, '建 R124 第二客户');
  const cust2 = (custRes.body.data as any).id as number;
  mustOk(await this.client.setCustomerStatus(cust2, 'ACTIVE'), '激活 R124 第二客户');

  const cross = await omp(this, 'POST', '/api/omp/integration/platform-connections', {
    customerId: cust2,
    platformCode: 'shopify',
    shopCode: shop,
    shopName: 'R124 Cross',
    warehouseIds: [WH],
    directRelease: false,
    defaultChannelCode: 'USPS',
  });
  assert.notEqual(cross.status, 500, `跨客户同店不得 500：${JSON.stringify(cross.body)}`);
  assert.equal(cross.status, 409, `跨客户同店 HTTP ${cross.status} ${JSON.stringify(cross.body)}`);
  assert.equal(cross.body.code, 'DUPLICATE_CODE', JSON.stringify(cross.body));

  // 并发双登记新店（两客户同抢）：恰一成、另一 DUPLICATE_CODE
  seq += 1;
  const raceShop = `r124-race-${RUN.toLowerCase()}-${seq}.myshopify.com`;
  const raceBody = (customerId: number) => ({
    customerId,
    platformCode: 'shopify',
    shopCode: raceShop,
    shopName: 'R124 Race',
    warehouseIds: [WH],
    directRelease: false,
    defaultChannelCode: 'USPS',
  });
  const [raceA, raceB] = await Promise.all([
    omp(this, 'POST', '/api/omp/integration/platform-connections', raceBody(CID)),
    omp(this, 'POST', '/api/omp/integration/platform-connections', raceBody(cust2)),
  ]);
  const statuses = [raceA.status, raceB.status].sort();
  assert.deepEqual(
    statuses,
    [200, 409],
    `并发同店恰一成一拒：${JSON.stringify([raceA.body, raceB.body])}`,
  );
  const loser = raceA.status === 409 ? raceA : raceB;
  assert.equal(loser.body.code, 'DUPLICATE_CODE', JSON.stringify(loser.body));
  const winner = raceA.status === 200 ? raceA : raceB;
  platConnIds.push((winner.body.data as any).id);
});
