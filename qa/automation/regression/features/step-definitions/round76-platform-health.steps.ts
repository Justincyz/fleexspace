import { Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import { runSql } from '../../../lib/db';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 76 轮 · 平台连接健康巡检 step 定义。
 * 口径：backend/README §110 + frontend/README §82。
 * 连接登记走 REST；已授权态与令牌到期事实黑盒不可达
 * （QA 栈无真实店铺 token/OAuth 回调）——DbTool 夹具置
 * AUTHORIZED/auth_method/到期时刻（同第 71 轮授权夹具
 * 先例）；健康派生、手动巡检、异常落点、去重、过期置
 * AUTH_EXPIRED 全走 REST 黑盒断言。巡检扫描全租户连接，
 * 计数断言以本卷连接的 [platform-health:<态>:<id>] 标记
 * 异常为准，不假设租户内无其他连接。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toLowerCase();
const EMP_PW = 'R76Emp!2345';

let seq = 0;
let intTok: string | undefined;
const platformConnIds: number[] = [];

async function token(world: FleexWorld): Promise<string> {
  if (intTok) return intTok;
  seq += 1;
  const admin = await employeeToken();
  const roleRes = await world.client.request(
    'POST',
    '/api/omp/roles',
    {
      name: `R76对接角色-${RUN}-${seq}`,
      ompPermissions: ['OMP-11.7'],
      wmsPermissions: [],
    },
    admin,
  );
  mustOk(roleRes, '建 R76 角色');
  const account = `r76int${RUN}${seq}`;
  const empRes = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: 'R76对接员工', password: EMP_PW, roleId: (roleRes.body.data as any).id },
    admin,
  );
  mustOk(empRes, '建 R76 员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R76 员工登录 HTTP ${login.status} ${JSON.stringify(body)}`);
  intTok = body.data.token as string;
  return intTok;
}

async function omp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await token(world));
}

After(async function (this: FleexWorld) {
  if (!intTok) return;
  for (const id of platformConnIds.splice(0)) {
    await this.client
      .request('POST', `/api/omp/integration/platform-connections/${id}/disconnect`, undefined, intTok)
      .catch(() => undefined);
  }
});

// ------------------------------------------------------------ 共用造景

/** 登记 Shopify 连接（待授权），返回连接 id 与 shop。 */
async function registerShop(world: FleexWorld, tag: string): Promise<{ id: number; shop: string }> {
  seq += 1;
  const shop = `r76-${tag}-${RUN}-${seq}.myshopify.com`;
  const res = await omp(world, 'POST', '/api/omp/integration/platform-connections', {
    customerId: seed.CUSTOMER_ID,
    platformCode: 'shopify',
    shopCode: shop,
    shopName: 'R76 Demo',
    warehouseIds: [seed.WAREHOUSE_ID],
    directRelease: false,
    defaultChannelCode: 'USPS',
  });
  mustOk(res, '登记 Shopify 连接');
  const id = (res.body.data as any).id as number;
  platformConnIds.push(id);
  return { id, shop };
}

/**
 * 授权事实夹具（黑盒不可达登记）：置 AUTHORIZED + 接入方式
 * + 令牌到期时刻。days 为相对今天数，null = 无到期事实。
 * cipher 写占位串，健康面断言其永不回显。
 */
async function authorizeFixture(
  id: number,
  authMethod: 'OAUTH' | 'CUSTOM_TOKEN',
  tokenDays: number | null,
  refreshDays: number | null,
  hasRefresh: boolean,
): Promise<void> {
  const at = (d: number | null) =>
    d === null ? 'NULL' : `now() + interval '${d} days'`;
  await runSql(
    `UPDATE int_platform_connection SET status='AUTHORIZED', auth_method='${authMethod}', ` +
      `access_token_cipher='r76-cipher-placeholder', ` +
      `refresh_token_cipher=${hasRefresh ? "'r76-cipher-placeholder'" : 'NULL'}, ` +
      `token_expires_at=${at(tokenDays)}, refresh_expires_at=${at(refreshDays)} ` +
      `WHERE id=${id} RETURNING id`,
  );
}

async function healthRows(world: FleexWorld): Promise<any[]> {
  const res = await omp(world, 'GET', '/api/omp/integration/platform-connections/health');
  mustOk(res, '平台连接健康面');
  return res.body.data as any[];
}

function healthOf(rows: any[], id: number): any {
  const row = rows.find((r) => r.connectionId === id);
  assert.ok(row, `健康面应含连接 ${id}`);
  return row;
}

async function patrol(world: FleexWorld): Promise<any> {
  const res = await omp(world, 'POST', '/api/omp/integration/platform-connections/health/patrol');
  mustOk(res, '手动健康巡检');
  return res.body.data as any;
}

/** 本卷连接的健康巡检 OPEN 异常（按 [platform-health:态:id] 标记）。 */
async function healthExceptions(world: FleexWorld, ids: number[]): Promise<any[]> {
  const res = await omp(world, 'GET', '/api/omp/integration/exceptions?status=OPEN');
  mustOk(res, '接口异常列表');
  return (res.body.data as any[]).filter((e) =>
    ids.some((id) => String(e.reason ?? '').includes(`:${id}]`)),
  );
}

// ------------------------------------------------------------ R76-01

Then(
  '平台连接健康派生正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    const healthy = await registerShop(this, 'healthy');
    await authorizeFixture(healthy.id, 'OAUTH', 30, 90, true);
    const soon = await registerShop(this, 'soon');
    await authorizeFixture(soon.id, 'OAUTH', 30, 3, true);
    const custom = await registerShop(this, 'custom');
    await authorizeFixture(custom.id, 'CUSTOM_TOKEN', null, null, false);
    const pending = await registerShop(this, 'pending');

    const rows = await healthRows(this);

    const h = healthOf(rows, healthy.id);
    assert.equal(h.health, 'HEALTHY', `远期到期应健康：${JSON.stringify(h)}`);
    assert.equal(h.action, '无');
    assert.ok(h.secondsToTokenExpiry > 29 * 86400, 'access 剩余秒数应约 30 天');
    assert.ok(h.secondsToRefreshExpiry > 89 * 86400, 'refresh 剩余秒数应约 90 天');

    const s = healthOf(rows, soon.id);
    assert.equal(s.health, 'REFRESH_EXPIRING_SOON', `refresh 3 天内到期应临期：${JSON.stringify(s)}`);
    assert.ok(String(s.action).includes('重新授权'), `临期处置指引应明示重新授权：${s.action}`);
    assert.ok(s.secondsToRefreshExpiry > 0 && s.secondsToRefreshExpiry <= 3 * 86400);

    const c = healthOf(rows, custom.id);
    assert.equal(c.health, 'HEALTHY_NO_EXPIRY', `custom token 恒无到期不误报：${JSON.stringify(c)}`);
    assert.equal(c.tokenExpiresAt ?? null, null);
    assert.equal(c.secondsToTokenExpiry ?? null, null);

    const p = healthOf(rows, pending.id);
    assert.equal(p.health, 'PENDING_AUTHORIZATION', `待授权明示：${JSON.stringify(p)}`);
    assert.ok(String(p.action).includes('发起授权'), `待授权处置指引：${p.action}`);

    for (const row of [h, s, c, p]) {
      assert.ok(
        !JSON.stringify(row).includes('r76-cipher-placeholder'),
        '健康面令牌永不回显',
      );
    }
  },
);

// ------------------------------------------------------------ R76-02

Then(
  '平台健康巡检落点去重正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    const soon = await registerShop(this, 'patrol-soon');
    await authorizeFixture(soon.id, 'OAUTH', 30, 3, true);
    const expired = await registerShop(this, 'patrol-expired');
    await authorizeFixture(expired.id, 'OAUTH', -1, -1, true);
    const custom = await registerShop(this, 'patrol-custom');
    await authorizeFixture(custom.id, 'CUSTOM_TOKEN', null, null, false);
    const ids = [soon.id, expired.id, custom.id];

    const first = await patrol(this);
    assert.ok(first.scanned >= 3, `巡检应扫描连接：${JSON.stringify(first)}`);
    assert.ok(first.expiringSoon >= 1, '巡检应计临期');
    assert.ok(first.expired >= 1, '巡检应计过期');
    assert.ok(first.exceptionsRaised >= 2, '临期+过期应落异常');
    assert.ok(first.markedAuthExpired >= 1, '过期应置 AUTH_EXPIRED');

    const raised = await healthExceptions(this, ids);
    assert.equal(raised.length, 2, `临期/过期各落一条、custom 不落：${JSON.stringify(raised)}`);
    assert.ok(
      raised.some((e) => String(e.reason).includes(`[platform-health:REFRESH_EXPIRING_SOON:${soon.id}]`)),
      '临期异常标记应绑连接',
    );
    assert.ok(
      raised.some((e) => String(e.reason).includes(`[platform-health:REFRESH_EXPIRED:${expired.id}]`)),
      '过期异常标记应绑连接',
    );
    for (const e of raised) {
      assert.ok(e.ownerAccount, '巡检异常须绑责任人（异常必有落点）');
      assert.ok(String(e.reason).includes('出清'), '巡检异常应带出清路径');
    }

    const after = healthOf(await healthRows(this), expired.id);
    assert.equal(after.status, 'AUTH_EXPIRED', '过期连接巡检后置 AUTH_EXPIRED 停新同步');
    assert.equal(after.health, 'AUTH_EXPIRED');

    // 二次巡检去重：同连接同类 OPEN 异常不刷屏。
    await patrol(this);
    const again = await healthExceptions(this, ids);
    assert.equal(again.length, 2, `二次巡检不得重复落异常：${JSON.stringify(again)}`);
  },
);

// ------------------------------------------------------------ R76-03

Then(
  'custom不误报与令牌过期正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    // custom token 即便留有到期事实亦恒 HEALTHY_NO_EXPIRY（§96 无 refresh 不过期口径）。
    const custom = await registerShop(this, 'custom-past');
    await authorizeFixture(custom.id, 'CUSTOM_TOKEN', -5, null, false);
    // access 已过期且无 refresh → TOKEN_EXPIRED。
    const tokenExpired = await registerShop(this, 'token-expired');
    await authorizeFixture(tokenExpired.id, 'OAUTH', -1, null, false);

    const rows = await healthRows(this);
    assert.equal(
      healthOf(rows, custom.id).health,
      'HEALTHY_NO_EXPIRY',
      'custom token 不得因到期事实误报过期',
    );
    const t = healthOf(rows, tokenExpired.id);
    assert.equal(t.health, 'TOKEN_EXPIRED', `access 过期无 refresh 应令牌已过期：${JSON.stringify(t)}`);
    assert.ok(t.secondsToTokenExpiry < 0, '过期剩余秒数应为负明示');

    await patrol(this);
    const raised = await healthExceptions(this, [custom.id, tokenExpired.id]);
    assert.equal(raised.length, 1, `仅令牌过期落异常、custom 不落：${JSON.stringify(raised)}`);
    assert.ok(
      String(raised[0].reason).includes(`[platform-health:TOKEN_EXPIRED:${tokenExpired.id}]`),
    );
    assert.equal(
      healthOf(await healthRows(this), tokenExpired.id).status,
      'AUTH_EXPIRED',
      '令牌过期巡检后置 AUTH_EXPIRED',
    );
    assert.equal(
      healthOf(await healthRows(this), custom.id).status,
      'AUTHORIZED',
      'custom 连接巡检不得被置授权过期',
    );
  },
);

// ------------------------------------------------------------ R76-04

Then(
  '待授权健康不误报正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    const pending = await registerShop(this, 'pending-patrol');
    const result = await patrol(this);
    for (const k of ['scanned', 'expiringSoon', 'expired', 'exceptionsRaised', 'markedAuthExpired']) {
      assert.equal(typeof result[k], 'number', `手动巡检计数 ${k} 应为数值：${JSON.stringify(result)}`);
    }
    const raised = await healthExceptions(this, [pending.id]);
    assert.equal(raised.length, 0, `待授权连接巡检不得落健康异常：${JSON.stringify(raised)}`);
    const row = healthOf(await healthRows(this), pending.id);
    assert.equal(row.health, 'PENDING_AUTHORIZATION');
    assert.equal(row.status, 'PENDING_AUTHORIZATION', '待授权巡检后状态不变');
  },
);
