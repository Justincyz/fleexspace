import { Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import * as fs from 'node:fs';
import * as path from 'node:path';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken, omsToken } from '../../../lib/auth';
import { trustDeviceForAccountId, deleteTrustedDeviceFixture } from '../../../lib/db';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 79 轮 · B13–B17 step 定义。口径：D0019/P0019 +
 * frontend/README §85 + backend/README §113。页面腿
 * （消毒注入不执行、仓租费锁藏、OMS 三页整页门）归
 * E2E omp/oms-round79；本卷验 /me 币种、首页权限门、
 * OMS 装配集与转运建单接口拦截、B17 Jenkins 配置面。
 * 子账号设备信任为 DbTool 夹具（同第 41/43 轮先例），
 * 登录与断言全走 REST。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const EMP_PW = 'R79Emp!2345';
const SUB_PW = 'R79Sub!2345';
const DEVICE = seed.OMS_DEVICE_ID || 'dev-automation-device';

let seq = 0;
const trustedAccountIds: number[] = [];

After({ tags: '@round79', timeout: 60_000 }, async function () {
  for (const accountId of trustedAccountIds.splice(0)) {
    await deleteTrustedDeviceFixture(accountId).catch(() => undefined);
  }
});

async function createEmployee(
  world: FleexWorld,
  label: string,
  ompPermissions: string[],
  wmsPermissions: string[],
): Promise<{ account: string; token: string }> {
  seq += 1;
  const admin = await employeeToken();
  const role = await world.client.request(
    'POST',
    '/api/omp/roles',
    { name: `R79${label}角色-${RUN}-${seq}`, ompPermissions, wmsPermissions },
    admin,
  );
  mustOk(role, `建 R79 ${label} 角色`);
  const account = `r79${label}${RUN.toLowerCase()}${seq}`;
  const emp = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: `R79${label}员工`, password: EMP_PW, roleId: (role.body.data as any).id },
    admin,
  );
  mustOk(emp, `建 R79 ${label} 员工`);
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R79 ${label} 登录 HTTP ${login.status}：${JSON.stringify(body)}`);
  assert.ok(body.data?.token, `R79 ${label} 登录应回令牌`);
  return { account, token: body.data.token as string };
}

function collectMenuCodes(nodes: any[]): string[] {
  const out: string[] = [];
  for (const n of nodes ?? []) {
    out.push(n.code as string);
    out.push(...collectMenuCodes(n.children ?? []));
  }
  return out;
}

// ------------------------------------------------------------ R79-01

Then(
  '三端 me 仓库币种下发正确',
  { timeout: 180000 },
  async function (this: FleexWorld) {
    seq += 1;
    const eurCode = `R79EUR${RUN}${seq}`;
    const created = await this.client.createWarehouse({
      code: eurCode,
      name: `R79 欧元仓 ${eurCode}`,
      currency: 'EUR',
      timezone: 'Europe/Berlin',
      address: '1 Auto Way',
    });
    mustOk(created, '建 R79 EUR 仓');
    const eurId = (created.body.data as any).id as number;

    const warehouses = await this.client.listWarehouses();
    mustOk(warehouses, '仓库列表（币种真源）');
    const seedWh = (warehouses.body.data as any[]).find((w) => w.id === seed.WAREHOUSE_ID);
    assert.ok(seedWh, '仓库列表应含种子仓');
    assert.ok(seedWh.currency, '种子仓币种真源应非空');

    const emp = await createEmployee(this, 'me', ['OMP-1'], ['WMS-1']);
    for (const end of ['omp', 'wms'] as const) {
      const me = await this.client.request('GET', `/api/${end}/auth/me`, undefined, emp.token);
      mustOk(me, `${end.toUpperCase()} /me`);
      const rows = (me.body.data as any).warehouses as any[];
      assert.ok(Array.isArray(rows), `${end} /me warehouses 应为数组`);
      const seedRow = rows.find((w) => w.id === seed.WAREHOUSE_ID);
      const eurRow = rows.find((w) => w.id === eurId);
      assert.ok(seedRow, `${end} /me 应含种子仓`);
      assert.ok(eurRow, `${end} /me 应含本卷 EUR 仓`);
      assert.equal(seedRow.currency, seedWh.currency, `${end} 种子仓币种应与仓库真源一致`);
      assert.equal(seedRow.timezone, seedWh.timezone, `${end} 种子仓时区应与仓库真源一致`);
      assert.equal(eurRow.code, eurCode);
      assert.equal(eurRow.currency, 'EUR', `${end} EUR 仓币种不得串成种子仓币种`);
      assert.equal(eurRow.timezone, 'Europe/Berlin');
    }

    const omsMe = await this.client.omsMe(seed.OMS_ACCOUNT);
    mustOk(omsMe, 'OMS /me');
    const omsRows = (omsMe.body.data as any).warehouses as any[];
    assert.ok(Array.isArray(omsRows) && omsRows.length > 0, 'OMS /me warehouses 应非空');
    const omsSeed = omsRows.find((w) => w.id === seed.WAREHOUSE_ID);
    assert.ok(omsSeed, 'OMS /me 应含种子仓');
    assert.equal(omsSeed.currency, seedWh.currency, 'OMS 种子仓币种应与仓库真源一致');
    assert.equal(omsSeed.timezone, seedWh.timezone, 'OMS 种子仓时区应与仓库真源一致');
    assert.ok(
      omsRows.every((w) => typeof w.currency === 'string' && w.currency.length > 0),
      'OMS /me 逐仓 currency 均应下发非空原值',
    );
  },
);

// ------------------------------------------------------------ R79-02

Then(
  '首页数据面权限门正确',
  { timeout: 180000 },
  async function (this: FleexWorld) {
    const noHome = await createEmployee(this, 'nohome', ['OMP-1.1.2'], ['WMS-1']);
    const ompHome = await createEmployee(this, 'omphome', ['OMP-15.1.1'], ['WMS-1']);
    const wmsHome = await createEmployee(this, 'wmshome', ['OMP-1'], ['WMS-13.1.1']);

    const ompPaths = ['/api/omp/home/summary', '/api/omp/home/range', '/api/omp/dashboard/values'];
    const wmsPaths = [
      `/api/wms/home/summary?warehouseId=${seed.WAREHOUSE_ID}`,
      `/api/wms/home/range?warehouseId=${seed.WAREHOUSE_ID}`,
      `/api/wms/dashboard/values?warehouseId=${seed.WAREHOUSE_ID}`,
    ];

    for (const p of ompPaths) {
      const res = await this.client.request('GET', p, undefined, noHome.token);
      assert.equal(res.status, 403, `无首页节点 OMP ${p} 应 403，实际 ${res.status}`);
      assert.equal(res.body.code, 'FORBIDDEN', `无首页节点 OMP ${p} 错误码`);
    }
    for (const p of wmsPaths) {
      const res = await this.client.request('GET', p, undefined, noHome.token);
      assert.equal(res.status, 403, `无首页节点 WMS ${p} 应 403，实际 ${res.status}`);
      assert.equal(res.body.code, 'FORBIDDEN', `无首页节点 WMS ${p} 错误码`);
    }

    // 持 OMP 子节点放行 OMP 面，但 WMS 面仍拦（两端权限集不串）。
    for (const p of ompPaths) {
      const res = await this.client.request('GET', p, undefined, ompHome.token);
      mustOk(res, `持 OMP-15.1.1 访问 ${p}`);
      assert.equal(res.body.code, '0');
    }
    for (const p of wmsPaths) {
      const res = await this.client.request('GET', p, undefined, ompHome.token);
      assert.equal(res.status, 403, `仅 OMP 首页节点访问 WMS ${p} 应 403，实际 ${res.status}`);
      assert.equal(res.body.code, 'FORBIDDEN');
    }

    // 持 WMS 子节点放行 WMS 面，但 OMP 面仍拦。
    for (const p of wmsPaths) {
      const res = await this.client.request('GET', p, undefined, wmsHome.token);
      mustOk(res, `持 WMS-13.1.1 访问 ${p}`);
      assert.equal(res.body.code, '0');
    }
    for (const p of ompPaths) {
      const res = await this.client.request('GET', p, undefined, wmsHome.token);
      assert.equal(res.status, 403, `仅 WMS 首页节点访问 OMP ${p} 应 403，实际 ${res.status}`);
      assert.equal(res.body.code, 'FORBIDDEN');
    }
  },
);

// ------------------------------------------------------------ R79-03

async function createOmsSub(
  world: FleexWorld,
  label: string,
  grants: string[],
): Promise<{ account: string; token: string; menuCodes: string[]; permissions: string[] }> {
  seq += 1;
  const role = await world.client.omsCreateRole(seed.OMS_ACCOUNT, {
    name: `R79${label}角色-${RUN}-${seq}`,
    menuPermissions: grants,
  });
  mustOk(role, `建 R79 OMS ${label} 角色`);
  const account = `r79${label}${RUN.toLowerCase()}${seq}`;
  const acc = await world.client.omsCreateAccount(seed.OMS_ACCOUNT, {
    account,
    password: SUB_PW,
    omsRoleId: (role.body.data as any).id,
    email: `${account}@example.com`,
  });
  mustOk(acc, `建 R79 OMS ${label} 子账号`);
  const accountId = (acc.body.data as any).id as number;
  await trustDeviceForAccountId({ tenantId: seed.TENANT_ID, accountId, deviceId: DEVICE });
  trustedAccountIds.push(accountId);
  const login = await world.client.omsLoginWithPassword(account, SUB_PW, DEVICE);
  mustOk(login, `R79 OMS ${label} 登录`);
  const data = login.body.data as any;
  assert.equal(data?.stage, 'SUCCESS', `R79 OMS ${label} 登录应直达 SUCCESS`);
  const token = data.token as string;
  const me = await world.client.omsMeWithToken(token);
  mustOk(me, `R79 OMS ${label} /me`);
  const menus = await world.client.omsMenusWithToken(token);
  mustOk(menus, `R79 OMS ${label} 菜单装配`);
  return {
    account,
    token,
    menuCodes: collectMenuCodes((menus.body.data as any)?.menus ?? []),
    permissions: ((me.body.data as any)?.permissions ?? []) as string[],
  };
}

Then(
  'OMS 整页门装配与接口拦截正确',
  { timeout: 180000 },
  async function (this: FleexWorld) {
    const gateCodes = ['oms.transshipment', 'oms.warehouse-service.outbound', 'oms.account.recharge'];

    const denied = await createOmsSub(this, 'denied', ['OMS-2.4']);
    assert.deepEqual([...denied.permissions].sort(), ['OMS-2.4']);
    for (const code of gateCodes) {
      assert.ok(!denied.menuCodes.includes(code), `无节点装配集不应含 ${code}`);
    }

    // 接口同拦截：无转运节点子账号建转运单服务端 403（D0004 既有守卫）。
    const attempt = await this.client.request(
      'POST',
      `/api/oms/transshipment-orders?account=${encodeURIComponent(denied.account)}`,
      {
        customerId: seed.CUSTOMER_ID,
        warehouseId: seed.WAREHOUSE_ID,
        destinationType: 'OTHER',
        attachmentCount: 0,
        lines: [{ productId: seed.PRODUCT_ID_SKU, boxWeightsKg: [2] }],
      },
      denied.token,
    );
    assert.equal(attempt.status, 403, `无转运节点建单应 403，实际 ${attempt.status}`);
    assert.equal(attempt.body.code, 'FORBIDDEN');
    assert.ok(
      String(attempt.body.message ?? '').includes('转运单'),
      `建单拦截文案应明示转运单权限，实际 ${attempt.body.message}`,
    );

    const allowed = await createOmsSub(this, 'allowed', ['OMS-3.1', 'OMS-2.3', 'OMS-7.1']);
    assert.deepEqual([...allowed.permissions].sort(), ['OMS-2.3', 'OMS-3.1', 'OMS-7.1']);
    for (const code of gateCodes) {
      assert.ok(allowed.menuCodes.includes(code), `持节点装配集应含 ${code}`);
    }

    // 管理员直通对照：装配集含三页节点。
    const adminMenus = await this.client.omsMenusWithToken(await omsToken(seed.OMS_ACCOUNT));
    mustOk(adminMenus, 'OMS 管理员菜单装配');
    const adminCodes = collectMenuCodes((adminMenus.body.data as any)?.menus ?? []);
    for (const code of gateCodes) {
      assert.ok(adminCodes.includes(code), `管理员装配集应含 ${code}`);
    }
  },
);

// ------------------------------------------------------------ R79-04

Then('Jenkins 夜间回归配置正确', function () {
  const repoRoot = path.resolve(__dirname, '../../../../..');
  const jenkins = fs.readFileSync(
    path.join(repoRoot, 'qa/config/jenkins/Jenkinsfile.nightly'),
    'utf8',
  );
  const runAll = fs.readFileSync(path.join(repoRoot, 'qa/automation/run-all.sh'), 'utf8');

  // B17：夜间定时、全量含 E2E、禁并发、clamd 前置、报告归档。
  assert.ok(jenkins.includes("cron('TZ=Asia/Shanghai\\nH 2 * * *')"), '夜间 cron 应为上海时区每日 02:00 散列分钟');
  assert.ok(jenkins.includes("WITH_E2E = '1'"), '夜间 job 环境应开 E2E');
  assert.ok(
    jenkins.includes("sh 'WITH_E2E=1 ./qa/automation/run-all.sh'"),
    '夜间 job 应以 WITH_E2E=1 调 run-all 唯一口径',
  );
  assert.ok(jenkins.includes('disableConcurrentBuilds()'), '夜间 job 应禁并发（两栈端口固定）');
  assert.ok(jenkins.includes('127.0.0.1/3310'), '夜间 job 应前置探活 clamd');
  assert.ok(jenkins.includes('archiveArtifacts'), '夜间 job 应归档报告');
  assert.ok(jenkins.includes('NIGHTLY REGRESSION FAILED'), '夜间失败应明示归因日志行');

  // 白天现状不变：run-all 默认关 E2E，WITH_E2E=1 才追加。
  assert.ok(
    runAll.includes('if [ "${WITH_E2E:-0}" = "1" ]; then'),
    'run-all 应仅在 WITH_E2E=1 时跑 E2E（白天默认关）',
  );
});
