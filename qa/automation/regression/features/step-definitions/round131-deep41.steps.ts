import { Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import * as crypto from 'node:crypto';
import { employeeToken } from '../../../lib/auth';
import { runSql } from '../../../lib/db';
import { loadSeedEnv } from '../../../lib/seed-env';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 131 轮 · 深挖四十一轮黑盒（backend §161 契约 OMP v1.0.66 +
 * frontend §134）：预报池 REJECTED 原地重评（配对修复重推同
 * docNo 转待放行、OPEN 异常出清、重评审计行）、运营拒绝终态
 * 重推 DUPLICATE 不复活；bind-token 清理 dry-run 只报不删、
 * 真清只删终态、活跃永不删、retentionDays 0~36500 边界。
 * 过期令牌回拨 expires_at 摆位（R129 先例），断言全走 REST。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const WH = seed.WAREHOUSE_ID;
const EMP_PW = 'R131Emp!2345';
let seq = 0;
let intTok: string | undefined;
const connIds: number[] = [];

async function token(world: FleexWorld): Promise<string> {
  if (intTok) return intTok;
  const admin = await employeeToken();
  seq += 1;
  const role = await world.client.request(
    'POST',
    '/api/omp/roles',
    { name: `R131角色-${RUN}-${seq}`, ompPermissions: ['OMP-11.7'], wmsPermissions: [] },
    admin,
  );
  mustOk(role, '建 R131 角色');
  const account = `r131emp${RUN.toLowerCase()}${seq}`;
  mustOk(
    await world.client.request(
      'POST',
      '/api/omp/employees',
      { account, name: 'R131员工', password: EMP_PW, roleId: (role.body.data as any).id },
      admin,
    ),
    '建 R131 员工',
  );
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R131 员工登录 ${JSON.stringify(body)}`);
  intTok = body.data.token as string;
  return intTok;
}

async function omp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await token(world));
}

After(async function (this: FleexWorld) {
  for (const id of connIds.splice(0)) {
    await omp(this, 'POST', `/api/omp/integration/connections/${id}/disable`).catch(
      () => undefined,
    );
  }
});

interface Conn { id: number; appKey: string; secret: string }

async function makeConn(world: FleexWorld): Promise<Conn> {
  seq += 1;
  const res = await omp(world, 'POST', '/api/omp/integration/connections', {
    customerId: seed.CUSTOMER_ID,
    sourceSystemCode: `R131ERP-${RUN}-${seq}`,
    environment: 'PRODUCTION',
    warehouseIds: [WH],
    directRelease: false,
  });
  mustOk(res, '登记 R131 连接');
  const id = (res.body.data as any).id as number;
  connIds.push(id);
  const approved = await omp(world, 'POST', `/api/omp/integration/connections/${id}/approve`);
  mustOk(approved, '开通 R131 连接');
  const issued = approved.body.data as any;
  return { id, appKey: issued.appKey, secret: issued.secret };
}

async function pushForecast(world: FleexWorld, conn: Conn, bodyObj: unknown) {
  const body = JSON.stringify(bodyObj);
  const ts = String(Math.floor(Date.now() / 1000));
  const sig = crypto.createHmac('sha256', conn.secret).update(`${ts}.${body}`).digest('hex');
  const resp = await fetch(`${world.client.base}/openapi/v1/inbound-forecasts`, {
    method: 'POST',
    headers: {
      'X-App-Key': conn.appKey,
      'X-Timestamp': ts,
      'X-Signature': sig,
      'Content-Type': 'application/json',
    },
    body,
  });
  const parsed = (await resp.json().catch(() => ({}))) as any;
  assert.equal(resp.status, 200, `预报推单 HTTP ${resp.status}：${JSON.stringify(parsed)}`);
  return parsed.data;
}

function forecastBody(alias: string, warehouseCode: string) {
  return {
    externalForecastNo: `R131-${RUN}-${alias}`,
    businessIdentityKey: `FC131-${RUN}-${alias}`,
    externalWarehouseCode: warehouseCode,
    trackingNo: `TRK131-${RUN}-${alias}`,
    arrivalType: 'CARTON',
    lines: [{ externalSku: 'DEV-SKU-001', qty: 2 }],
  };
}

async function forecastEntry(world: FleexWorld, alias: string) {
  const res = await omp(world, 'GET', '/api/omp/integration/forecast-pool');
  mustOk(res, '预报池列表');
  return (res.body.data as any[]).find(
    (e) => e.externalForecastNo === `R131-${RUN}-${alias}`,
  );
}

// ---------------------------------------------------------- R131-01
Then('预报池重评语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const conn = await makeConn(this);
  const extWh = `NOWH131-${RUN}`;
  const first = await pushForecast(this, conn, forecastBody('ree', extWh));
  assert.equal(first.outcome, 'REJECTED', `未配对仓码摄入应 REJECTED：${JSON.stringify(first)}`);
  const docNo = first.poolDocNo as string;
  assert.ok(docNo?.startsWith('FPOOL'), `拒绝须落池留点：${JSON.stringify(first)}`);
  const rejected = await forecastEntry(this, 'ree');
  assert.equal(rejected.status, 'REJECTED');

  // 配对修复后同报文重推：原地重评同 docNo 转待放行
  mustOk(
    await omp(this, 'PUT', `/api/omp/integration/connections/${conn.id}/pairings`, {
      pairingType: 'WAREHOUSE',
      externalCode: extWh,
      internalRefId: WH,
      internalCode: 'DEVWH01',
    }),
    '补仓库配对',
  );
  const second = await pushForecast(this, conn, forecastBody('ree', extWh));
  assert.equal(second.outcome, 'ACCEPTED', `配对修复重推应重评进池：${JSON.stringify(second)}`);
  assert.equal(second.poolDocNo, docNo, '重评保留原 docNo');
  assert.equal(second.status, 'PENDING_RELEASE');
  const entry = await forecastEntry(this, 'ree');
  assert.equal(entry.status, 'PENDING_RELEASE');
  assert.equal(entry.docNo, docNo);

  // OPEN 异常出清 + 重评审计行
  const exc = await omp(this, 'GET', '/api/omp/integration/exceptions?status=OPEN');
  mustOk(exc, '接口异常列表');
  assert.ok(
    !(exc.body.data as any[]).some((e) => e.forecastPoolEntryId === entry.id),
    '重评进池后名下 OPEN 异常应出清',
  );
  const audit = await this.client.listAuditLogs({
    action: 'INTEGRATION_FORECAST_REEVALUATED',
    size: 50,
  });
  mustOk(audit, '重评审计回读');
  const rows = (audit.body.data as any).items as any[];
  assert.ok(
    rows.some(
      (r) => String(r.detail ?? '').includes(docNo) || String(r.targetId ?? '') === String(entry.id),
    ),
    `应有 INTEGRATION_FORECAST_REEVALUATED 审计行：${JSON.stringify(rows.slice(0, 3))}`,
  );
});

// ---------------------------------------------------------- R131-02
Then('预报池运营拒绝不复活语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const conn = await makeConn(this);
  const first = await pushForecast(this, conn, forecastBody('ops', 'DEVWH01'));
  assert.equal(first.outcome, 'ACCEPTED', JSON.stringify(first));
  const entry = await forecastEntry(this, 'ops');
  mustOk(
    await omp(this, 'POST', `/api/omp/integration/forecast-pool/${entry.id}/reject`, {
      reason: 'R131 运营拒绝',
    }),
    '运营拒绝预报池单',
  );
  const repush = await pushForecast(this, conn, forecastBody('ops', 'DEVWH01'));
  assert.equal(
    repush.outcome,
    'DUPLICATE',
    `运营拒绝终态重推应 DUPLICATE 不复活：${JSON.stringify(repush)}`,
  );
  assert.equal(repush.poolDocNo, first.poolDocNo);
  const after = await forecastEntry(this, 'ops');
  assert.equal(after.status, 'REJECTED', '运营拒绝维持 REJECTED 终态');
});

// ---------------------------------------------------------- R131-03
async function emp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await employeeToken());
}

async function issueToken(world: FleexWorld): Promise<number> {
  const issued = await world.client.issuePdaBindToken(WH);
  mustOk(issued, '签发绑定令牌');
  const list = await emp(world, 'GET', `/api/omp/pda/bind-tokens?warehouseId=${WH}&size=200`);
  mustOk(list, 'ACTIVE 令牌列表');
  const items = (list.body.data as any).items as any[];
  return Number(items.reduce((a, b) => (Number(b.id) > Number(a.id) ? b : a)).id);
}

async function tokenIds(world: FleexWorld, status: string): Promise<number[]> {
  const res = await emp(
    world,
    'GET',
    `/api/omp/pda/bind-tokens?warehouseId=${WH}&status=${status}&size=200`,
  );
  mustOk(res, `令牌列表 ${status}`);
  return ((res.body.data as any).items as any[]).map((t) => Number(t.id));
}

Then('bind-token清理语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const active = await issueToken(this);
  const revoked = await issueToken(this);
  const expired = await issueToken(this);
  mustOk(await emp(this, 'POST', `/api/omp/pda/bind-tokens/${revoked}/revoke`, {}), '撤销令牌');
  await runSql(
    `UPDATE wms_pda_bind_token SET expires_at = now() - interval '1 hour' WHERE id = ${expired} RETURNING id`,
  );

  // 天数边界：-1 / 36501 明示拒绝
  for (const days of [-1, 36501]) {
    const bad = await emp(this, 'POST', '/api/omp/pda/bind-tokens/cleanup', {
      dryRun: true,
      retentionDays: days,
    });
    assert.ok(
      bad.status >= 400 && bad.status < 500,
      `retentionDays=${days} 应 4xx，实际 ${bad.status}：${JSON.stringify(bad.body)}`,
    );
  }
  // 大保留期：刚终态者不入选
  const far = await emp(this, 'POST', '/api/omp/pda/bind-tokens/cleanup', {
    dryRun: true,
    retentionDays: 36500,
  });
  mustOk(far, '大保留期 dry-run');
  assert.equal((far.body.data as any).candidates, 0, '保留 36500 天候选应为 0');

  // 省略 dryRun 默认只报不删；保留 0 天候选含本枚终态两枚
  const dry = await emp(this, 'POST', '/api/omp/pda/bind-tokens/cleanup', { retentionDays: 0 });
  mustOk(dry, '默认 dry-run 清理');
  const dryData = dry.body.data as any;
  assert.equal(dryData.dryRun, true, '省略 dryRun 应默认 true');
  assert.ok(dryData.candidates >= 2, `候选应含撤销+过期两枚：${JSON.stringify(dryData)}`);
  assert.equal(dryData.deleted, 0, 'dry-run 不得删除');
  assert.ok((await tokenIds(this, 'REVOKED')).includes(revoked), 'dry-run 后撤销令牌仍在');
  assert.ok((await tokenIds(this, 'EXPIRED')).includes(expired), 'dry-run 后过期令牌仍在');

  // 真清：只删终态，活跃永不删
  const real = await emp(this, 'POST', '/api/omp/pda/bind-tokens/cleanup', {
    dryRun: false,
    retentionDays: 0,
  });
  mustOk(real, '真清');
  const realData = real.body.data as any;
  assert.ok(realData.deleted >= 2, `真清应删终态候选：${JSON.stringify(realData)}`);
  assert.ok(!(await tokenIds(this, 'REVOKED')).includes(revoked), '撤销令牌应已删');
  assert.ok(!(await tokenIds(this, 'EXPIRED')).includes(expired), '过期令牌应已删');
  assert.ok((await tokenIds(this, 'ACTIVE')).includes(active), '活跃令牌永不删');
});
