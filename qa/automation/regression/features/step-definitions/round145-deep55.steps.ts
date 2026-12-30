import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import { runSql } from '../../../lib/db';
import { DEMO_CREDENTIALS } from '../../../fixtures/scenarios';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 145 轮 · 深挖五十五轮黑盒（backend §175）：配置类 upsert
 * 「先查后插」首创无行可锁，并发首存撞唯一约束整事务 500；
 * advisory 事务锁按业务键串行化后输家命中既有行更新。
 * 造景：计费设置 JSON 快照→清空→8 并发首存→还原；
 * 授信新客户、看板新员工账号均为全新业务键并发首存。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const N = 8;

function assertAllOk(results: any[], label: string) {
  for (const [i, r] of results.entries()) {
    assert.equal(r.status, 200, `${label} #${i} HTTP ${r.status} ${JSON.stringify(r.body)}`);
    assert.equal(String(r.body.code), '0', `${label} #${i} code ${r.body.code}`);
  }
}

Then('计费设置并发首存语义正确', { timeout: 120_000 }, async function (this: FleexWorld) {
  const tid = seed.TENANT_ID;
  const snapLines = await runSql(
    `SELECT row_to_json(t) FROM bl_billing_settings t WHERE tenant_id=${tid}`,
  );
  const snapshot = snapLines.map((l) => JSON.parse(l));
  try {
    await runSql(`DELETE FROM bl_billing_settings WHERE tenant_id=${tid} RETURNING id`);
    const tok = await employeeToken();
    const results = await Promise.all(
      Array.from({ length: N }, () =>
        this.client.request(
          'POST',
          '/api/omp/billing-settings/pre-charge',
          { preChargeEnabled: true, preChargeCustomerIds: [] },
          tok,
        ),
      ),
    );
    assertAllOk(results, '计费设置并发首存');
    const back = await this.client.request('GET', '/api/omp/billing-settings', undefined, tok);
    mustOk(back, '回读计费设置');
    assert.equal(back.body.data.preChargeEnabled, true, '首存后前置计费开关应为开');
    const rows = await runSql(
      `SELECT count(*) FROM bl_billing_settings WHERE tenant_id=${tid}`,
    );
    assert.equal(Number(rows[0]), 1, `计费设置应恰一行，实际 ${rows[0]}`);
  } finally {
    await runSql(`DELETE FROM bl_billing_settings WHERE tenant_id=${tid} RETURNING id`);
    if (snapshot.length > 0) {
      const json = JSON.stringify(snapshot).replace(/'/g, "''");
      await runSql(
        `INSERT INTO bl_billing_settings SELECT * FROM jsonb_populate_recordset(null::bl_billing_settings, '${json}'::jsonb) RETURNING id`,
      );
    }
  }
});

Then('授信看板并发首存语义正确', { timeout: 180_000 }, async function (this: FleexWorld) {
  const admin = await employeeToken();
  // 授信：新客户全新 (客户,币种) 键并发首设
  const custAdmin = `r145adm${RUN.toLowerCase()}`;
  const cust = await this.client.createCustomer({
    name: `R145隔离客户-${RUN}`,
    adminAccount: custAdmin,
    adminPassword: DEMO_CREDENTIALS.omsPassword,
    email: `${custAdmin}@example.com`,
    phone: '13900000145',
    overseasWarehouseCustomer: true,
    usableWarehouseIds: [seed.WAREHOUSE_ID],
  });
  mustOk(cust, '建 R145 隔离客户');
  const custId = (cust.body.data as any).id as number;
  mustOk(await this.client.setCustomerStatus(custId, 'ACTIVE'), '激活 R145 客户');
  const creditResults = await Promise.all(
    Array.from({ length: N }, () =>
      this.client.request(
        'POST',
        `/api/omp/customers/${custId}/credit-limits`,
        { currency: 'USD', limitAmount: 100 },
        admin,
      ),
    ),
  );
  assertAllOk(creditResults, '授信并发首设');
  const limits = await this.client.getCreditLimits(custId);
  mustOk(limits, '授信回读');
  const rows = limits.body.data as any[];
  assert.equal(rows.length, 1, `授信应恰一行，实际 ${JSON.stringify(rows)}`);
  assert.equal(Number(rows[0].limitAmount), 100, '授信额度应为 100');

  // 看板：新员工账号全新 (端,账号) 键并发首存
  const roleRes = await this.client.request(
    'POST',
    '/api/omp/roles',
    { name: `R145角色-${RUN}`, ompPermissions: ['OMP-15'], wmsPermissions: [] },
    admin,
  );
  mustOk(roleRes, '建 R145 角色');
  const account = `r145emp${RUN.toLowerCase()}`;
  const empRes = await this.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: 'R145员工', password: 'R145Emp!2345', roleId: (roleRes.body.data as any).id },
    admin,
  );
  mustOk(empRes, '建 R145 员工');
  const login = await fetch(`${this.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: 'R145Emp!2345' }),
  });
  const loginBody = (await login.json()) as any;
  assert.equal(login.status, 200, `R145 员工登录 HTTP ${login.status}`);
  const empTok = loginBody.data.token as string;
  const items = [{ key: 'inbound_order_count', visible: true, sortOrder: 1, params: {} }];
  const dashResults = await Promise.all(
    Array.from({ length: N }, () =>
      this.client.request('PUT', '/api/omp/dashboard/config', { items }, empTok),
    ),
  );
  assertAllOk(dashResults, '看板并发首存');
  const back = await this.client.request('GET', '/api/omp/dashboard/config', undefined, empTok);
  mustOk(back, '回读看板配置');
  assert.equal(back.body.data.customized, true, '看板首存后应 customized=true');
});
