import { Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import { startWebhookStub } from '../../../lib/webhook-stub';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 142 轮 · 深挖五十二轮黑盒（backend §172，D-141-01 修复）：
 * ① custom token 真实录入成功路真库跑通——Walmart 凭证经 QA
 * 栈假端点 /v3/token 校验，平台连接 AUTHORIZED、backing 连接
 * ACTIVE 且 appKey 已签发（形状约束补齐）、secret 不回显、
 * 重录不轮换 backing appKey、解绑 backing DISABLED；
 * ② backing 守卫：未授权 backing 经 ERP 面 approve、已授权
 * backing rotate-secret/suspend 均 409 明示拒绝且状态不动。
 * 假端点只提供可控对端响应，不冒充真实联通。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const EMP_PW = 'R142Emp!2345';
const CRED = 'r142-qa-client:r142-qa-secret';

let seq = 0;
let platToken: string | undefined;
const createdConnIds: number[] = [];

async function token(world: FleexWorld): Promise<string> {
  if (platToken) return platToken;
  seq += 1;
  const admin = await employeeToken();
  const roleRes = await world.client.request(
    'POST', '/api/omp/roles',
    { name: `R142平台角色-${RUN}-${seq}`, ompPermissions: ['OMP-11.7'], wmsPermissions: [] },
    admin,
  );
  mustOk(roleRes, '建 R142 平台角色');
  const account = `r142plat${RUN.toLowerCase()}${seq}`;
  const empRes = await world.client.request(
    'POST', '/api/omp/employees',
    { account, name: 'R142平台员工', password: EMP_PW, roleId: (roleRes.body.data as any).id },
    admin,
  );
  mustOk(empRes, '建 R142 平台员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R142 员工登录 HTTP ${login.status} ${JSON.stringify(body)}`);
  platToken = body.data.token as string;
  return platToken;
}

async function omp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await token(world));
}

async function createConn(world: FleexWorld): Promise<any> {
  seq += 1;
  const shop = `r142partner${RUN.toLowerCase()}${seq}`;
  const res = await omp(world, 'POST', '/api/omp/integration/platform-connections', {
    customerId: seed.CUSTOMER_ID,
    platformCode: 'walmart',
    shopCode: shop,
    shopName: 'R142 Demo',
    warehouseIds: [seed.WAREHOUSE_ID],
    directRelease: false,
    defaultChannelCode: 'USPS',
  });
  mustOk(res, `登记平台连接 ${shop}`);
  const view = res.body.data as any;
  createdConnIds.push(view.id);
  return view;
}

async function backingOf(world: FleexWorld, conn: any): Promise<any> {
  const res = await omp(world, 'GET', '/api/omp/integration/connections');
  mustOk(res, '对接连接列表');
  const mine = (res.body.data as any[]).find((c) => c.id === conn.integrationConnectionId);
  assert.ok(mine, `backing 连接应在列表：${JSON.stringify(conn)}`);
  return mine;
}

After(async function (this: FleexWorld) {
  if (!platToken) return;
  for (const id of createdConnIds.splice(0)) {
    await this.client
      .request('POST', `/api/omp/integration/platform-connections/${id}/disconnect`, undefined, platToken)
      .catch(() => undefined);
  }
});

// ------------------------------------------------------------ R142-01

Then('custom token 录入成功语义正确', { timeout: 120_000 }, async function (this: FleexWorld) {
  await startWebhookStub();
  const conn = await createConn(this);
  const base = `/api/omp/integration/platform-connections/${conn.id}`;
  assert.equal(conn.status, 'PENDING_AUTHORIZATION', JSON.stringify(conn));
  const backingBefore = await backingOf(this, conn);
  assert.notEqual(backingBefore.status, 'ACTIVE', JSON.stringify(backingBefore));

  // 真实录入成功路（D-141-01 修复前真库整事务 400）。
  const entry = await omp(this, 'POST', `${base}/connect-custom-token`, { accessToken: CRED });
  mustOk(entry, 'custom token 真实录入');
  const view = entry.body.data as any;
  assert.equal(view.status, 'AUTHORIZED', JSON.stringify(view));
  assert.equal(view.authMethod, 'CUSTOM_TOKEN', JSON.stringify(view));
  assert.ok(!JSON.stringify(view).includes(CRED), '视图不得回显凭证原文');
  for (const k of ['accessTokenCipher', 'refreshTokenCipher', 'webhookSecretCipher']) {
    assert.ok(!(k in view), `视图不得含密文字段 ${k}`);
  }

  // backing ACTIVE 形状补齐：appKey 已签发、secret 不回显。
  const backing = await backingOf(this, conn);
  assert.equal(backing.status, 'ACTIVE', JSON.stringify(backing));
  assert.ok(backing.appKey, `backing ACTIVE 须有 appKey：${JSON.stringify(backing)}`);
  assert.ok(!('secret' in backing) || !backing.secret, '列表不得回显 backing secret');

  // 重录（换凭证）backing appKey 不轮换、状态保持。
  const reentry = await omp(this, 'POST', `${base}/connect-custom-token`, {
    accessToken: 'r142-qa-client2:r142-qa-secret2',
  });
  mustOk(reentry, 'custom token 重录');
  assert.equal((reentry.body.data as any).status, 'AUTHORIZED');
  const backing2 = await backingOf(this, conn);
  assert.equal(backing2.status, 'ACTIVE');
  assert.equal(backing2.appKey, backing.appKey, '重录不得轮换 backing appKey');

  // 解绑：backing DISABLED（保留形状，终态可查）。
  mustOk(await omp(this, 'POST', `${base}/disconnect`), '解绑连接');
  const backing3 = await backingOf(this, conn);
  assert.equal(backing3.status, 'DISABLED', JSON.stringify(backing3));
  assert.equal(backing3.appKey, backing.appKey);
});

// ------------------------------------------------------------ R142-02

Then('backing 守卫拒绝语义正确', { timeout: 120_000 }, async function (this: FleexWorld) {
  await startWebhookStub();
  const conn = await createConn(this);
  const backingId = conn.integrationConnectionId as number;
  const erpBase = `/api/omp/integration/connections/${backingId}`;

  // 未授权 backing 经 ERP 审核面开通：409 明示拒绝（会签发可
  // 披露凭证冒充 ERP 源），状态不动。
  const approve = await omp(this, 'POST', `${erpBase}/approve`);
  assert.equal(approve.status, 409, `backing approve HTTP ${approve.status} ${JSON.stringify(approve.body)}`);
  assert.ok(String(approve.body.message).includes('backing'), JSON.stringify(approve.body));
  assert.notEqual((await backingOf(this, conn)).status, 'ACTIVE');

  // 真实录入授权后，轮换/暂停同样拒绝，backing 保持 ACTIVE。
  const base = `/api/omp/integration/platform-connections/${conn.id}`;
  mustOk(await omp(this, 'POST', `${base}/connect-custom-token`, { accessToken: CRED }),
    'custom token 真实录入');
  assert.equal((await backingOf(this, conn)).status, 'ACTIVE');

  for (const action of ['rotate-secret', 'suspend', 'disable']) {
    const res = await omp(this, 'POST', `${erpBase}/${action}`);
    assert.equal(res.status, 409, `backing ${action} HTTP ${res.status} ${JSON.stringify(res.body)}`);
    assert.ok(String(res.body.message).includes('backing'), JSON.stringify(res.body));
    assert.ok(!JSON.stringify(res.body).includes(CRED), '拒绝响应不得回显凭证');
  }
  assert.equal((await backingOf(this, conn)).status, 'ACTIVE', '守卫拒绝后 backing 状态不动');
});
