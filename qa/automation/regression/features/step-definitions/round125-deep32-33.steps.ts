import { Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import * as crypto from 'node:crypto';
import { employeeToken, omsToken } from '../../../lib/auth';
import { loadSeedEnv } from '../../../lib/seed-env';
import { runSql } from '../../../lib/db';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 125 轮 · 深挖三十二/三十三轮黑盒 step 定义。口径：
 * backend/README §152（入队 dedup 原子性/规则动作快照/SENDING
 * 认领字段/凭证保留期清理，迁移 45/46/47）+ §153（认领三字段
 * 下发/OMP 手动清理面租户隔离，契约 OMP v1.0.58）。前端腿见
 * qa/e2e round125 卷（frontend §124/§125）。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const A = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;
const WH = seed.WAREHOUSE_ID;
const EMP_PW = 'R125Emp!2345';
let seq = 0;

let intTok: string | undefined;
const connIds: number[] = [];
const ruleIds: number[] = [];

async function token(world: FleexWorld): Promise<string> {
  if (intTok) return intTok;
  seq += 1;
  const admin = await employeeToken();
  const roleRes = await world.client.request(
    'POST',
    '/api/omp/roles',
    { name: `R125对接角色-${RUN}-${seq}`, ompPermissions: ['OMP-11.7'], wmsPermissions: [] },
    admin,
  );
  mustOk(roleRes, '建 R125 角色');
  const account = `r125int${RUN.toLowerCase()}${seq}`;
  const empRes = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: 'R125对接员工', password: EMP_PW, roleId: (roleRes.body.data as any).id },
    admin,
  );
  mustOk(empRes, '建 R125 员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R125 员工登录 HTTP ${login.status}`);
  intTok = body.data.token as string;
  return intTok;
}

async function omp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await token(world));
}

async function ompAdmin(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await employeeToken());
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

async function newConnection(world: FleexWorld): Promise<Conn> {
  seq += 1;
  const res = await omp(world, 'POST', '/api/omp/integration/connections', {
    customerId: CID,
    sourceSystemCode: `R125ERP-${RUN}-${seq}`,
    environment: 'PRODUCTION',
    warehouseIds: [WH],
    directRelease: false,
  });
  mustOk(res, '登记 R125 连接');
  const id = (res.body.data as any).id as number;
  const approved = await omp(world, 'POST', `/api/omp/integration/connections/${id}/approve`);
  mustOk(approved, '开通 R125 连接');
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

async function messages(world: FleexWorld) {
  const res = await omp(world, 'GET', '/api/omp/integration/messages');
  mustOk(res, '回传消息列表');
  return res.body.data as any[];
}

After(async function (this: FleexWorld) {
  for (const id of ruleIds.splice(0)) {
    await oms(this, 'DELETE', `/api/oms/platform-order-rules/${id}?customerId=${CID}`).catch(
      () => undefined,
    );
  }
  if (intTok) {
    for (const id of connIds.splice(0)) {
      await this.client
        .request('POST', `/api/omp/integration/connections/${id}/disable`, undefined, intTok)
        .catch(() => undefined);
    }
  }
});

// ------------------------------------------------------------ R125-01 并发入队幂等

Then('并发入队幂等语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const conn = await newConnection(this);
  seq += 1;
  const extNo = `R125-${RUN}-ENQ-${seq}`;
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
  // 四路并发同键推单：入队 dedup advisory 锁串行化（§152），
  // 后到者等赢家提交后幂等命中，不得撞唯一键整事务回滚 500。
  const pushes = await Promise.all(
    [0, 1, 2, 3].map(() => openApiRaw(this, conn, '/openapi/v1/orders', orderBody)),
  );
  for (const p of pushes) {
    assert.equal(p.status, 200, `并发同推不得 500：HTTP ${p.status} ${JSON.stringify(p.parsed)}`);
  }
  const outcomes = pushes.map((p) => p.data.outcome).sort();
  assert.deepEqual(
    outcomes,
    ['ACCEPTED', 'DUPLICATE', 'DUPLICATE', 'DUPLICATE'],
    `四路回执应一 ACCEPTED 三 DUPLICATE：${JSON.stringify(pushes.map((p) => p.data))}`,
  );
  const poolDocNos = new Set(pushes.map((p) => p.data.poolDocNo));
  assert.equal(poolDocNos.size, 1, '四回执应指同一池单号');
  const poolList = await omp(this, 'GET', '/api/omp/integration/order-pool');
  mustOk(poolList, '订单池列表');
  const entries = (poolList.body.data as any[]).filter((e) => e.externalOrderNo === extNo);
  assert.equal(entries.length, 1, `并发同推池单恰一，实际 ${entries.length}`);
  const acceptedMsgs = (await messages(this)).filter(
    (m) => m.externalRef === extNo && m.messageType === 'ORDER_ACCEPTED_TO_POOL',
  );
  assert.equal(acceptedMsgs.length, 1, `入池回传消息恰一（入队幂等），实际 ${acceptedMsgs.length}`);

  // 四路并发放行：同一出库单、放行回传消息恰一（同 dedup 面）。
  const entryId = entries[0].id;
  const releases = await Promise.all(
    [0, 1, 2, 3].map(() => omp(this, 'POST', `/api/omp/integration/order-pool/${entryId}/release`)),
  );
  for (const r of releases) {
    assert.equal(r.status, 200, `并发放行不得 500：${JSON.stringify(r.body)}`);
    assert.equal(r.body.data?.status, 'RELEASED', '并发放行均回 RELEASED');
  }
  const outboundDocNos = new Set(releases.map((r) => r.body.data?.outboundDocNo));
  assert.equal(outboundDocNos.size, 1, '并发放行应回同一出库单不得双建单');
  const releasedMsgs = (await messages(this)).filter(
    (m) => m.externalRef === extNo && m.messageType === 'ORDER_RELEASED',
  );
  assert.equal(releasedMsgs.length, 1, `放行回传消息恰一（入队幂等），实际 ${releasedMsgs.length}`);

  // 收尾截单取消释放锁定（同第 101 轮先例）。
  const outboundDocNo = [...outboundDocNos][0] as string;
  const list = await this.client.omsOutboundList(A);
  mustOk(list, 'OMS 出库单列表');
  const hit = (list.body.data as any[]).find((r) => r.order?.docNo === outboundDocNo);
  assert.ok(hit, `OMS 列表应有出库单 ${outboundDocNo}`);
  const req = await this.client.requestInterception(hit.order.id, 'R125 收尾截单');
  mustOk(req, 'R125 收尾发起截单');
  const conf = await this.client.confirmInterception((req.body.data as any).id);
  mustOk(conf, 'R125 收尾确认截单');
});

// ------------------------------------------------------------ R125-02 动作漂移按快照

Then('动作漂移快照语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const ruleBody = (channel: string, labelType: string, autoAudit: boolean) => ({
    customerId: CID,
    name: `R125动作快照-${RUN}`,
    enabled: true,
    delayHours: 2,
    applyScope: 'CONDITIONS',
    conditions: { recipientCountries: ['US'], recipientZips: ['941'] },
    deliveryMode: 'DROP_SHIPPING',
    warehouseId: WH,
    channelCode: channel,
    labelType,
    autoAudit,
  });
  const created = await oms(
    this,
    'POST',
    '/api/oms/platform-order-rules',
    ruleBody('UPS', 'WAREHOUSE_LABEL', false),
  );
  mustOk(created, '建 R125 动作快照规则');
  const ruleId = (created.body.data as any).id as number;
  ruleIds.push(ruleId);

  const conn = await newConnection(this);
  seq += 1;
  const extNo = `R125-${RUN}-SNAP-${seq}`;
  const pushed = await openApiRaw(this, conn, '/openapi/v1/orders', {
    externalOrderNo: extNo,
    businessIdentityKey: `PLAT-${extNo}`,
    platformOrderNo: `PLAT-${extNo}`,
    recipientName: 'Buyer',
    recipientCountry: 'US',
    recipientState: 'CA',
    recipientCity: 'San Francisco',
    recipientAddress: '1 Main St',
    recipientZip: '94110',
    declaredAmount: 19.99,
    declaredCurrency: 'USD',
    lines: [{ externalSku: 'DEV-SKU-001', qty: 1 }],
  });
  assert.equal(pushed.status, 200, `R125 推单 HTTP ${pushed.status}：${JSON.stringify(pushed.parsed)}`);
  const poolEntry = async () => {
    const list = await omp(this, 'GET', '/api/omp/integration/order-pool');
    mustOk(list, '订单池列表');
    const entry = (list.body.data as any[]).find((e) => e.externalOrderNo === extNo);
    assert.ok(entry, `订单池应有外部单 ${extNo}`);
    return entry;
  };
  const before = await poolEntry();
  assert.equal(before.matchedRuleId, ruleId, '摄入应命中动作快照规则');

  // 摄入后改规则动作（渠道 UPS→USPS、面单、自动审核开）：
  // 到期按摄入快照落动作，不得静默改道存量单（§152 裁定）。
  const updated = await oms(
    this,
    'PUT',
    `/api/oms/platform-order-rules/${ruleId}`,
    ruleBody('USPS', 'PLATFORM_LABEL', true),
  );
  mustOk(updated, '改规则动作（漂移）');
  await runSql(
    `UPDATE int_order_pool SET rule_due_at = now() - interval '60 seconds' ` +
      `WHERE id = ${before.id} RETURNING id;`,
  );
  const applied = await oms(this, 'POST', '/api/oms/platform-order-rules/apply-due', {
    customerId: CID,
  });
  mustOk(applied, 'apply-due');
  assert.equal(
    Number((applied.body.data as any).applied ?? 0),
    1,
    `到期应应用快照单 1 张：${JSON.stringify(applied.body.data)}`,
  );
  const after = await poolEntry();
  assert.equal(after.warehouseId, WH, '快照仓应照常分仓');
  assert.equal(after.channelCode, 'UPS', `渠道应按摄入快照 UPS 不得漂移为 USPS：${after.channelCode}`);
  assert.notEqual(after.status, 'RELEASED', '自动审核快照为关，不得按漂移后的开自动放行');
});

// ------------------------------------------------------------ R125-03 SENDING 接管

Then('SENDING接管语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const fixture = async (tag: string, leaseExpr: string) => {
    const payload = JSON.stringify({
      platformConnectionId: 999999125,
      platformCode: 'shopify',
      shopCode: `r125-${RUN.toLowerCase()}.myshopify.com`,
    }).replace(/'/g, "''");
    const inserted = await runSql(
      `INSERT INTO int_message (tenant_id, created_at, updated_at, created_by, updated_by, ` +
        `direction, connection_id, message_type, dedup_key, external_ref, status, ` +
        `payload_json, attempts, next_retry_at, owner_account, claimed_by, claimed_at, lease_until) VALUES ` +
        `(${seed.TENANT_ID}, NOW(), NOW(), 'r125-fixture', 'r125-fixture', 'OUTBOUND', ` +
        `999999125, 'PLATFORM_INVENTORY_PUSH', 'R125-${RUN}:${tag}:fixture', 'R125-${RUN}', 'SENDING', ` +
        `'${payload}', 1, ${leaseExpr}, 'r125-fixture', 'r125-worker-${tag}', ` +
        `NOW() - INTERVAL '10 minutes', ${leaseExpr}) RETURNING id`,
    );
    const id = Number(String(inserted[0]).trim().split(/\s+/).pop());
    assert.ok(id > 0, `SENDING 夹具应落表：${JSON.stringify(inserted)}`);
    return id;
  };
  // 先只摆 LIVE 行核认领三字段：EXPIRED 行一落表即可能被后台
  // dispatch 接管回 PENDING（夜间 #18 实测竞态，产品行为正确），
  // 先断言其 SENDING 态必竞态；EXPIRED 在三字段核完后才摆。
  const liveId = await fixture('LIVE', `NOW() + INTERVAL '30 minutes'`);

  // 认领三字段下发（§153）：SENDING 行 claimedBy/claimedAt/leaseUntil 非空
  const before = await messages(this);
  for (const [id, tag] of [[liveId, 'LIVE']] as const) {
    const row = before.find((m) => m.id === id);
    assert.ok(row, `${tag} 夹具消息应在运营视图可见`);
    assert.equal(row.status, 'SENDING', `${tag} 应为 SENDING`);
    assert.equal(row.claimedBy, `r125-worker-${tag}`, `${tag} 认领人须下发`);
    assert.ok(row.claimedAt, `${tag} claimedAt 须下发`);
    assert.ok(row.leaseUntil, `${tag} leaseUntil 须下发`);
  }

  const expiredId = await fixture('EXPIRED', `NOW() - INTERVAL '5 minutes'`);
  const tok = await token(this);
  const results = await Promise.all(
    [0, 1, 2, 3].map(() => this.client.request('POST', '/api/omp/integration/dispatch', {}, tok)),
  );
  for (const r of results) mustOk(r, '并发 dispatch');

  const after = await messages(this);
  const expired = after.filter((m) => m.id === expiredId);
  assert.equal(expired.length, 1, '接管后过期租约消息恒一条');
  assert.equal(expired[0].attempts, 2, `租约过期接管恰一次 attempts 1→2，实际 ${expired[0].attempts}`);
  assert.equal(expired[0].status, 'PENDING', '无真实连接接管尝试失败应退避停队列');
  assert.ok(!expired[0].claimedBy, '围栏回写后认领人应清空');
  assert.ok(!expired[0].leaseUntil, '围栏回写后租约应清空');
  assert.notEqual(expired[0].outcome, 'LEASE_CLAIMED', '不得再写 LEASE_CLAIMED 标记');

  const live = after.filter((m) => m.id === liveId);
  assert.equal(live.length, 1, '未过期租约消息恒一条');
  assert.equal(live[0].status, 'SENDING', '租约未过期不得被接管');
  assert.equal(live[0].attempts, 1, '租约未过期 attempts 不变');
  assert.equal(live[0].claimedBy, 'r125-worker-LIVE', '租约未过期认领人不变');
});

// ------------------------------------------------------------ R125-04 凭证清理隔离

Then('凭证清理隔离语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const foreignTenant = seed.TENANT_ID + 900125;
  const oldVoucher = async (tenantId: number, tag: string, orderStatus: string) => {
    seq += 1;
    const docNo = `R125-${RUN}-${tag}-${seq}`.slice(0, 32);
    const orderInserted = await runSql(
      `INSERT INTO bl_recharge_order (tenant_id, created_at, updated_at, created_by, updated_by, ` +
        `doc_no, customer_id, currency, amount, status) VALUES ` +
        `(${tenantId}, NOW() - INTERVAL '400 days', NOW(), 'r125-fixture', 'r125-fixture', ` +
        `'${docNo}', ${CID}, 'USD', 100.0000, '${orderStatus}') RETURNING id`,
    );
    const orderId = Number(String(orderInserted[0]).trim().split(/\s+/).pop());
    assert.ok(orderId > 0, `充值单夹具应落表：${JSON.stringify(orderInserted)}`);
    const storageKey = `r125${RUN.toLowerCase()}${tag.toLowerCase()}${seq}`.padEnd(32, '0').slice(0, 32);
    const voucherInserted = await runSql(
      `INSERT INTO bl_recharge_voucher_attachment (tenant_id, created_at, updated_at, created_by, updated_by, ` +
        `recharge_order_id, customer_id, file_name, extension, size_bytes, storage_key, status, scan_status, uploaded_by) VALUES ` +
        `(${tenantId}, NOW() - INTERVAL '400 days', NOW(), 'r125-fixture', 'r125-fixture', ` +
        `${orderId}, ${CID}, 'voucher.pdf', 'pdf', 1234, '${storageKey}', 'READY', 'PASSED', 'r125-fixture') RETURNING id`,
    );
    const voucherId = Number(String(voucherInserted[0]).trim().split(/\s+/).pop());
    assert.ok(voucherId > 0, `凭证夹具应落表：${JSON.stringify(voucherInserted)}`);
    return { orderId, voucherId };
  };
  const own = await oldVoucher(seed.TENANT_ID, 'OWN', 'APPROVED');
  const foreign = await oldVoucher(foreignTenant, 'FOREIGN', 'APPROVED');
  const pending = await oldVoucher(seed.TENANT_ID, 'PENDING', 'PENDING');
  const voucherStatus = async (voucherId: number) => {
    const lines = await runSql(
      `SELECT status FROM bl_recharge_voucher_attachment WHERE id = ${voucherId}`,
    );
    return lines[0];
  };

  // 非法保留天数 400 明示（年限不取隐藏默认，§153）
  for (const bad of [0, -5]) {
    const res = await ompAdmin(this, 'POST', '/api/omp/recharges/voucher-retention/cleanup', {
      retentionDays: bad,
      dryRun: false,
    });
    assert.equal(res.status, 400, `retentionDays=${bad} 应 400：${JSON.stringify(res.body)}`);
  }

  // 省略 dryRun 默认只报候选不删；候选只计本租户终态超期
  const dry = await ompAdmin(this, 'POST', '/api/omp/recharges/voucher-retention/cleanup', {
    retentionDays: 365,
  });
  mustOk(dry, '凭证清理 dry-run');
  assert.equal(dry.body.data.dryRun, true, '省略 dryRun 默认 true');
  assert.equal(dry.body.data.candidates, 1, `候选租户隔离且待审不清，实际 ${dry.body.data.candidates}`);
  assert.equal(dry.body.data.removed, 0, 'dry-run 不得真清');
  assert.equal(await voucherStatus(own.voucherId), 'READY', 'dry-run 后本租户凭证仍 READY');

  // 真清：本租户终态超期标 REMOVED 不可下载，他租户/待审不连坐
  const real = await ompAdmin(this, 'POST', '/api/omp/recharges/voucher-retention/cleanup', {
    retentionDays: 365,
    dryRun: false,
  });
  mustOk(real, '凭证清理真清');
  assert.equal(real.body.data.removed, 1, `真清恰一，实际 ${real.body.data.removed}`);
  const list = await ompAdmin(this, 'GET', `/api/omp/recharges/${own.orderId}/voucher`);
  mustOk(list, 'OMP 凭证清单');
  const row = (list.body.data as any[]).find((v) => v.id === own.voucherId);
  assert.ok(row, '清理后凭证行留痕应在清单可见');
  assert.equal(row.status, 'REMOVED', '真清后标 REMOVED');
  assert.equal(row.downloadable, false, 'REMOVED 不可下载');
  assert.equal(await voucherStatus(foreign.voucherId), 'READY', '他租户凭证不得被手动清理连坐');
  assert.equal(await voucherStatus(pending.voucherId), 'READY', '待审单凭证永不清');
});
