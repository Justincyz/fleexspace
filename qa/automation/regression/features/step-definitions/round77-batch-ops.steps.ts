import { Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import * as crypto from 'node:crypto';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import { runSql } from '../../../lib/db';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 77 轮 · 批量操作 step 定义。口径：backend/README §111 +
 * frontend/README §83。连接登记/开通/签名推单走 REST（同第 56
 * 轮口径）；异常/消息行黑盒无直造端点——DbTool 夹具置行绑
 * 本卷连接（同第 71/76 轮先例），批量动作、逐单结果、落定
 * 状态全走 REST 黑盒断言。批量拒绝待 B12 拍板，不在本轮。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const EMP_PW = 'R77Emp!2345';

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
    { name: `R77对接角色-${RUN}-${seq}`, ompPermissions: ['OMP-11.7'], wmsPermissions: [] },
    admin,
  );
  mustOk(roleRes, '建 R77 角色');
  const account = `r77int${RUN.toLowerCase()}${seq}`;
  const empRes = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: 'R77对接员工', password: EMP_PW, roleId: (roleRes.body.data as any).id },
    admin,
  );
  mustOk(empRes, '建 R77 员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R77 员工登录 HTTP ${login.status} ${JSON.stringify(body)}`);
  intTok = body.data.token as string;
  return intTok;
}

async function omp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await token(world));
}

After(async function (this: FleexWorld) {
  if (!intTok) return;
  for (const id of connIds.splice(0)) {
    await this.client
      .request('POST', `/api/omp/integration/connections/${id}/disable`, undefined, intTok)
      .catch(() => undefined);
  }
});

// ------------------------------------------------------------ 造景

interface Cred {
  id: number;
  appKey: string;
  secret: string;
}

async function openConnection(world: FleexWorld): Promise<Cred> {
  seq += 1;
  const res = await omp(world, 'POST', '/api/omp/integration/connections', {
    customerId: seed.CUSTOMER_ID,
    sourceSystemCode: `R77ERP-${RUN}-${seq}`,
    environment: 'PRODUCTION',
    warehouseIds: [seed.WAREHOUSE_ID],
    directRelease: false,
  });
  mustOk(res, '登记 R77 连接');
  const id = (res.body.data as any).id as number;
  connIds.push(id);
  const issued = await omp(world, 'POST', `/api/omp/integration/connections/${id}/approve`);
  mustOk(issued, '开通 R77 连接');
  const d = issued.body.data as any;
  return { id, appKey: d.appKey, secret: d.secret };
}

async function pushOrder(
  world: FleexWorld,
  cred: Cred,
  alias: string,
  sku: string,
): Promise<number> {
  seq += 1;
  const externalOrderNo = `R77-${RUN}-${alias}-${seq}`;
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
    lines: [{ externalSku: sku, qty: 1 }],
  });
  const ts = String(Math.floor(Date.now() / 1000));
  const sig = crypto.createHmac('sha256', cred.secret).update(`${ts}.${body}`).digest('hex');
  const resp = await fetch(`${world.client.base}/openapi/v1/orders`, {
    method: 'POST',
    headers: {
      'X-App-Key': cred.appKey,
      'X-Timestamp': ts,
      'X-Signature': sig,
      'Content-Type': 'application/json',
    },
    body,
  });
  const parsed = (await resp.json()) as any;
  assert.equal(resp.status, 200, `推单 ${alias} HTTP ${resp.status}：${JSON.stringify(parsed)}`);
  const list = await omp(world, 'GET', '/api/omp/integration/order-pool');
  mustOk(list, '订单池列表');
  const entry = (list.body.data as any[]).find((e) => e.externalOrderNo === externalOrderNo);
  assert.ok(entry, `订单池应有外部单 ${externalOrderNo}`);
  return entry.id as number;
}

/** 异常行夹具（黑盒无直造端点，绑本卷连接）。 */
async function exceptionFixture(
  connId: number,
  status: 'OPEN' | 'RESOLVED',
  tag: string,
): Promise<number> {
  seq += 1;
  const resolved =
    status === 'RESOLVED'
      ? `'r77-op', now(), '夹具已出清'`
      : `NULL, NULL, NULL`;
  const rows = await runSql(
    `INSERT INTO int_exception (tenant_id, created_at, updated_at, created_by, updated_by, ` +
      `connection_id, warehouse_id, type, reason, status, owner_account, resolved_by, resolved_at, resolution) ` +
      `VALUES (${seed.TENANT_ID}, now(), now(), 'r77-fixture', 'r77-fixture', ${connId}, ` +
      `${seed.WAREHOUSE_ID}, 'CALLBACK_FAILED', 'R77-${RUN}-${tag}-${seq} 批量夹具异常', ` +
      `'${status}', 'r77-op', ${resolved}) RETURNING id`,
  );
  const id = Number(rows[0]);
  assert.ok(id > 0, `异常夹具应回 id：${rows}`);
  return id;
}

/** 消息行夹具（黑盒无直造端点，绑本卷连接）。 */
async function messageFixture(
  connId: number,
  status: 'DEAD_LETTER' | 'SENT',
  tag: string,
): Promise<number> {
  seq += 1;
  const sentAt = status === 'SENT' ? 'now()' : 'NULL';
  const rows = await runSql(
    `INSERT INTO int_message (tenant_id, created_at, updated_at, created_by, updated_by, ` +
      `direction, connection_id, message_type, dedup_key, external_ref, status, attempts, ` +
      `owner_account, sent_at) VALUES (${seed.TENANT_ID}, now(), now(), 'r77-fixture', ` +
      `'r77-fixture', 'OUTBOUND', ${connId}, 'ORDER_RELEASED', 'r77-${RUN}-${tag}-${seq}', ` +
      `'R77-${tag}-${seq}', '${status}', 3, 'r77-op', ${sentAt}) RETURNING id`,
  );
  const id = Number(rows[0]);
  assert.ok(id > 0, `消息夹具应回 id：${rows}`);
  return id;
}

function itemOf(result: any, id: number): any {
  const item = (result.items as any[]).find((i) => i.id === id);
  assert.ok(item, `逐单结果应含 id ${id}：${JSON.stringify(result)}`);
  return item;
}

// ------------------------------------------------------------ R77-01

Then(
  '批量放行部分失败去重正确',
  { timeout: 180000 },
  async function (this: FleexWorld) {
    const cred = await openConnection(this);
    const ok1 = await pushOrder(this, cred, 'OK1', 'DEV-SKU-001');
    const ok2 = await pushOrder(this, cred, 'OK2', 'DEV-SKU-001');
    const held = await pushOrder(this, cred, 'HELD', `R77-UNKNOWN-${RUN}`);

    const res = await omp(this, 'POST', '/api/omp/integration/order-pool/batch-release', {
      ids: [ok1, held, ok2, ok1, 999999999],
    });
    mustOk(res, '批量放行');
    const r = res.body.data as any;
    assert.equal(r.total, 4, `重复 id 去重保序 total 应为 4：${JSON.stringify(r)}`);
    assert.equal(r.succeeded, 2, `两单成功：${JSON.stringify(r)}`);
    assert.equal(r.failed, 2, `挂起+不存在两单失败：${JSON.stringify(r)}`);
    assert.deepEqual(
      (r.items as any[]).map((i) => i.id),
      [ok1, held, ok2, 999999999],
      '逐单结果保输入序（去重后）',
    );
    assert.equal(itemOf(r, ok1).success, true);
    assert.equal(itemOf(r, ok1).status, 'RELEASED');
    const heldItem = itemOf(r, held);
    assert.equal(heldItem.success, false, '未知 SKU 挂起单批量放行应逐条失败不绕校验');
    assert.ok(heldItem.errorCode, '失败条须带错误码不静默');
    assert.ok(String(heldItem.message).includes('SKU'), `失败原文应明示 SKU：${heldItem.message}`);
    assert.equal(itemOf(r, ok2).success, true, '失败单之后成功单不回滚/不中断');
    assert.equal(itemOf(r, 999999999).success, false);
    assert.equal(itemOf(r, 999999999).errorCode, 'NOT_FOUND');

    // 成功单落库、挂起单仍挂起（部分失败不回滚实证）。
    const detail = await omp(this, 'GET', `/api/omp/integration/order-pool/${ok2}`);
    mustOk(detail, '池单详情');
    assert.equal((detail.body.data as any).entry.status, 'RELEASED');
    const heldDetail = await omp(this, 'GET', `/api/omp/integration/order-pool/${held}`);
    mustOk(heldDetail, '挂起池单详情');
    assert.notEqual(
      (heldDetail.body.data as any).entry.status,
      'RELEASED',
      '挂起单不得被批量放行绕过校验',
    );
  },
);

// ------------------------------------------------------------ R77-02

Then(
  '批量出清重放部分失败正确',
  { timeout: 180000 },
  async function (this: FleexWorld) {
    const cred = await openConnection(this);
    const e1 = await exceptionFixture(cred.id, 'OPEN', 'E1');
    const e2 = await exceptionFixture(cred.id, 'RESOLVED', 'E2');

    const res = await omp(this, 'POST', '/api/omp/integration/exceptions/batch-resolve', {
      ids: [e1, e2, e1, 999999998],
      resolution: 'R77 批量确认出清',
    });
    mustOk(res, '批量出清');
    const r = res.body.data as any;
    assert.equal(r.total, 3, `重复 id 去重 total 应为 3：${JSON.stringify(r)}`);
    assert.equal(r.succeeded, 1);
    assert.equal(r.failed, 2);
    assert.equal(itemOf(r, e1).success, true);
    assert.equal(itemOf(r, e1).status, 'RESOLVED');
    assert.equal(itemOf(r, e2).success, false, '已出清逐条失败明示');
    assert.equal(itemOf(r, e2).errorCode, 'ILLEGAL_STATE_TRANSITION');
    assert.ok(itemOf(r, e2).message, '失败条须带原文');
    assert.equal(itemOf(r, 999999998).errorCode, 'NOT_FOUND');

    // 出清落库：OPEN 列表不再含 e1。
    const open = await omp(this, 'GET', '/api/omp/integration/exceptions?status=OPEN');
    mustOk(open, '接口异常列表');
    assert.ok(
      !(open.body.data as any[]).some((e) => e.id === e1),
      '批量出清成功条应离开 OPEN 队列',
    );

    const m1 = await messageFixture(cred.id, 'DEAD_LETTER', 'M1');
    const m2 = await messageFixture(cred.id, 'SENT', 'M2');
    const rr = await omp(this, 'POST', '/api/omp/integration/messages/batch-replay', {
      ids: [m1, m2, m1],
    });
    mustOk(rr, '批量重放');
    const replay = rr.body.data as any;
    assert.equal(replay.total, 2, `重复 id 去重 total 应为 2：${JSON.stringify(replay)}`);
    assert.equal(replay.succeeded, 1);
    assert.equal(replay.failed, 1);
    assert.equal(itemOf(replay, m1).success, true);
    assert.equal(itemOf(replay, m1).status, 'PENDING', '死信重放回待发送');
    assert.equal(itemOf(replay, m2).success, false, '已发送逐条失败明示');
    assert.ok(itemOf(replay, m2).errorCode, '失败条须带错误码');
    assert.ok(itemOf(replay, m2).message, '失败条须带原文');

    const messages = await omp(this, 'GET', '/api/omp/integration/messages');
    mustOk(messages, '回传消息列表');
    const mine = (messages.body.data as any[]).find((m) => m.id === m1);
    assert.ok(mine, '消息列表应含重放条');
    assert.equal(mine.status, 'PENDING', '重放成功条落库 PENDING');
  },
);

// ------------------------------------------------------------ R77-03

Then(
  '批量整批校验拒绝正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    const cases: Array<{ path: string; body: unknown; label: string }> = [
      { path: '/api/omp/integration/order-pool/batch-release', body: { ids: [] }, label: '空 ids' },
      {
        path: '/api/omp/integration/exceptions/batch-resolve',
        body: { ids: Array.from({ length: 201 }, (_, i) => i + 1), resolution: '超上限' },
        label: '超 200 上限',
      },
      {
        path: '/api/omp/integration/messages/batch-replay',
        body: { ids: [0, -1] },
        label: '非正数 id',
      },
      {
        path: '/api/omp/integration/exceptions/batch-resolve',
        body: { ids: [1], resolution: 'x'.repeat(513) },
        label: '出清说明超 512 字',
      },
    ];
    for (const c of cases) {
      const res = await omp(this, 'POST', c.path, c.body);
      assert.equal(
        res.status,
        400,
        `${c.label} 应整批 400 拒绝：HTTP ${res.status} ${JSON.stringify(res.body)}`,
      );
    }
    // 上限内（200 条不存在 id）不整批拒绝，逐条 NOT_FOUND 明示。
    const res = await omp(this, 'POST', '/api/omp/integration/messages/batch-replay', {
      ids: Array.from({ length: 200 }, (_, i) => 900000000 + i),
    });
    mustOk(res, '上限内批量重放');
    const r = res.body.data as any;
    assert.equal(r.total, 200);
    assert.equal(r.succeeded, 0);
    assert.equal(r.failed, 200);
    assert.ok(
      (r.items as any[]).every((i) => i.success === false && i.errorCode === 'NOT_FOUND'),
      '上限内逐条 NOT_FOUND 明示不静默',
    );
  },
);
