import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import * as crypto from 'node:crypto';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 149 轮 · 深挖五十九轮黑盒（领星 OMS 连接器骨架）。
 * 连接器映射产物 identity=LINGXING:<出库单号> 经订单池 openapi
 * 入池：同单重复拉取（同身份键同内容）回 DUPLICATE 指向原池单、
 * 池内恰一条；同键内容变更回 DUPLICATE_CONFLICT 不覆盖原单。
 * 造景同第 101 轮：REST 建具 OMP-11.7 员工+连接，签名推单。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const EMP_PW = 'R149Emp!2345';

let seq = 0;
let intTok: string | undefined;

async function token(world: FleexWorld): Promise<string> {
  if (intTok) return intTok;
  seq += 1;
  const admin = await employeeToken();
  const roleRes = await world.client.request(
    'POST',
    '/api/omp/roles',
    { name: `R149对接角色-${RUN}-${seq}`, ompPermissions: ['OMP-11.7'], wmsPermissions: [] },
    admin,
  );
  mustOk(roleRes, '建 R149 对接角色');
  const account = `r149int${RUN.toLowerCase()}${seq}`;
  const empRes = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: 'R149对接员工', password: EMP_PW, roleId: (roleRes.body.data as any).id },
    admin,
  );
  mustOk(empRes, '建 R149 对接员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R149 对接员工登录 HTTP ${login.status}`);
  intTok = body.data.token as string;
  return intTok;
}

async function omp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await token(world));
}

interface Conn { id: number; appKey: string; secret: string }

async function newConnection(world: FleexWorld): Promise<Conn> {
  seq += 1;
  const res = await omp(world, 'POST', '/api/omp/integration/connections', {
    customerId: seed.CUSTOMER_ID,
    sourceSystemCode: `LINGXING-R149-${RUN}-${seq}`,
    environment: 'PRODUCTION',
    warehouseIds: [seed.WAREHOUSE_ID],
    directRelease: false,
  });
  mustOk(res, '登记 R149 连接');
  const id = (res.body.data as any).id as number;
  const approved = await omp(world, 'POST', `/api/omp/integration/connections/${id}/approve`);
  mustOk(approved, '开通 R149 连接');
  const issued = approved.body.data as any;
  return { id, appKey: issued.appKey, secret: issued.secret };
}

async function push(world: FleexWorld, conn: Conn, bodyObj: unknown): Promise<any> {
  const body = JSON.stringify(bodyObj);
  const ts = String(Math.floor(Date.now() / 1000));
  const signature = crypto.createHmac('sha256', conn.secret).update(`${ts}.${body}`).digest('hex');
  const resp = await fetch(`${world.client.base}/openapi/v1/orders`, {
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
  assert.equal(resp.status, 200, `openapi 推单 HTTP ${resp.status}：${JSON.stringify(parsed)}`);
  return parsed.data;
}

/** 领星映射形态：externalOrderNo=出库单号，identity=LINGXING:<出库单号>。 */
function lingxingOrder(obsNo: string, qty: number) {
  return {
    externalOrderNo: obsNo,
    businessIdentityKey: `LINGXING:${obsNo}`,
    platformOrderNo: `REF-${obsNo}`,
    externalWarehouseCode: 'DEVWH01',
    externalChannelCode: 'USPS',
    recipientName: 'Dummy Receiver',
    recipientCountry: 'US',
    recipientState: 'CA',
    recipientCity: 'Los Angeles',
    recipientAddress: '1 Dummy St',
    recipientZip: '90001',
    declaredAmount: 19.99,
    declaredCurrency: 'USD',
    lines: [{ externalSku: 'DEV-SKU-001', qty }],
  };
}

async function poolEntries(world: FleexWorld, obsNo: string): Promise<any[]> {
  const list = await omp(world, 'GET', '/api/omp/integration/order-pool');
  mustOk(list, '订单池列表');
  return (list.body.data as any[]).filter((e) => e.externalOrderNo === obsNo);
}

Then('领星订单映射幂等语义正确', async function (this: FleexWorld) {
  const conn = await newConnection(this);
  seq += 1;
  const obsNo = `OBS-R149-${RUN}-${seq}`;
  const first = await push(this, conn, lingxingOrder(obsNo, 2));
  assert.equal(first.outcome, 'ACCEPTED', JSON.stringify(first));
  assert.equal(first.duplicate, false);
  // 同单重复拉取两次：均 DUPLICATE 指向原池单，不重复入池。
  for (let i = 0; i < 2; i += 1) {
    const again = await push(this, conn, lingxingOrder(obsNo, 2));
    assert.equal(again.outcome, 'DUPLICATE', JSON.stringify(again));
    assert.equal(again.duplicate, true);
    assert.equal(again.poolDocNo, first.poolDocNo);
  }
  const entries = await poolEntries(this, obsNo);
  assert.equal(entries.length, 1, `池内应恰一条，实际 ${entries.length}`);
  assert.equal(entries[0].docNo, first.poolDocNo);
});

Then('领星订单映射冲突语义正确', async function (this: FleexWorld) {
  const conn = await newConnection(this);
  seq += 1;
  const obsNo = `OBS-R149-${RUN}-${seq}`;
  const first = await push(this, conn, lingxingOrder(obsNo, 1));
  assert.equal(first.outcome, 'ACCEPTED', JSON.stringify(first));
  // 同身份键内容变更（数量 1→5）：冲突明示，不覆盖原单。
  const conflict = await push(this, conn, lingxingOrder(obsNo, 5));
  assert.equal(conflict.outcome, 'DUPLICATE_CONFLICT', JSON.stringify(conflict));
  assert.equal(conflict.poolDocNo, first.poolDocNo);
  const entries = await poolEntries(this, obsNo);
  assert.equal(entries.length, 1);
  const detail = await omp(this, 'GET', `/api/omp/integration/order-pool/${entries[0].id}`);
  mustOk(detail, '池单详情');
  assert.equal((detail.body.data as any).lines[0].qty, 1, '冲突重推不得覆盖原单数量');
});
