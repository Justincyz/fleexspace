import { Given, When, Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import type { FleexWorld } from '../support/world';
import type { ApiResult } from '../../../lib/api-client';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import { DEMO_CREDENTIALS } from '../../../fixtures/scenarios';
import {
  insertInFlightInboundFixture,
  deleteInFlightInboundFixture,
} from '../../../lib/db';
import { mustOk } from './wp07.steps';

/**
 * 第 47 轮 · P0011 员工停用客户绑定转交 step 定义。
 * 口径：补丁单 P0011（客户绑定修订版）+ D0013 + 规格 §8.4；
 * 被核对象后端 §72 / 契约 OMP v1.0.23。全部动作与断言走真服务 REST
 * （管理员 = qaauto 令牌，具「权限&账号」级联集；普通员工身份以其
 * 本人令牌打绑定/紧急停用面验权限）。唯一可见造景收窄存量员工范围
 * 并在 After 恢复；在途入库单为 DbTool 夹具（见 feature 文件头）。
 */
const seed = loadSeedEnv();
const WH = seed.WAREHOUSE_ID;
const RUN = Date.now().toString(36);
const SENTINEL = 999999999;
const EMP_PASSWORD = 'QaP11!2345';
let seq = 0;

type Emp = { id: number; account: string; token?: string };

function emp(world: FleexWorld, alias: string): Emp {
  const e = world.p11Employees[alias];
  assert.ok(e, `员工别名 ${alias} 未建`);
  return e;
}
function cust(world: FleexWorld, alias: string): { id: number; code: string } {
  const c = world.p11Customers[alias];
  assert.ok(c, `客户别名 ${alias} 未建`);
  return c;
}

async function tokenOf(world: FleexWorld, alias: string): Promise<string> {
  const e = emp(world, alias);
  if (e.token) return e.token;
  const resp = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account: e.account, password: EMP_PASSWORD }),
  });
  const body = (await resp.json()) as any;
  assert.equal(resp.status, 200, `员工 ${alias} 登录 HTTP ${resp.status} ${JSON.stringify(body)}`);
  e.token = body.data.token as string;
  return e.token;
}

/** actorAlias 缺省 = 管理员 qaauto；否则以该员工本人令牌调用。 */
async function call(
  world: FleexWorld,
  actorAlias: string | null,
  method: string,
  path: string,
  body?: unknown,
): Promise<ApiResult> {
  const token = actorAlias ? await tokenOf(world, actorAlias) : await employeeToken();
  return world.client.request(method, path, body, token);
}

let plainRoleId: number | undefined;

/** 普通员工角色：仅 OMP-15（首页），可登录但无任何管理权限（权限腿身份造景）。 */
async function ensurePlainRole(world: FleexWorld): Promise<number> {
  if (plainRoleId) return plainRoleId;
  const res = await call(world, null, 'POST', '/api/omp/roles', {
    name: `P11普通员工角色-${RUN}`,
    ompPermissions: ['OMP-15'],
    wmsPermissions: [],
  });
  mustOk(res, '建 P11 普通员工角色');
  plainRoleId = (res.body.data as any).id as number;
  return plainRoleId;
}

async function createEmployee(world: FleexWorld, alias: string, superiorAlias?: string) {
  seq += 1;
  const account = `p11${RUN}${seq}`;
  const res = await call(world, null, 'POST', '/api/omp/employees', {
    account,
    name: `P11员工${alias}-${RUN}`,
    password: EMP_PASSWORD,
    roleId: await ensurePlainRole(world),
    ...(superiorAlias ? { superiorEmployeeId: emp(world, superiorAlias).id } : {}),
  });
  mustOk(res, `建员工 ${alias}`);
  world.p11Employees[alias] = { id: (res.body.data as any).id, account };
}

async function createCustomer(world: FleexWorld, alias: string) {
  seq += 1;
  const adminAccount = `p11c${RUN}${seq}`;
  const res = await call(world, null, 'POST', '/api/omp/customers', {
    name: `P11客户${alias}-${RUN}`,
    adminAccount,
    adminPassword: DEMO_CREDENTIALS.omsPassword,
    email: `${adminAccount}@example.com`,
    phone: '13900000000',
    overseasWarehouseCustomer: true,
    usableWarehouseIds: [WH],
  });
  mustOk(res, `建客户 ${alias}`);
  const d = res.body.data as any;
  world.p11Customers[alias] = { id: d.id, code: d.code };
}

async function bind(
  world: FleexWorld,
  custAlias: string,
  empAlias: string | null,
  actorAlias: string | null = null,
): Promise<ApiResult> {
  return call(
    world,
    actorAlias,
    'POST',
    `/api/omp/customers/${cust(world, custAlias).id}/responsible-employee`,
    { employeeId: empAlias ? emp(world, empAlias).id : null },
  );
}

async function bindingOf(world: FleexWorld, custAlias: string): Promise<any> {
  const res = await call(
    world,
    null,
    'GET',
    `/api/omp/customers/${cust(world, custAlias).id}/responsible-employee`,
  );
  mustOk(res, `读客户 ${custAlias} 绑定`);
  return res.body.data;
}

async function employeeView(world: FleexWorld, alias: string): Promise<any> {
  const res = await call(world, null, 'GET', `/api/omp/employees/${emp(world, alias).id}`);
  mustOk(res, `读员工 ${alias}`);
  return res.body.data;
}

async function setScope(world: FleexWorld, alias: string, body: Record<string, unknown>) {
  const res = await call(
    world,
    null,
    'POST',
    `/api/omp/employees/${emp(world, alias).id}/data-scope`,
    body,
  );
  mustOk(res, `设员工 ${alias} 数据范围`);
}

async function preview(
  world: FleexWorld,
  alias: string,
  params: Record<string, number> = {},
): Promise<ApiResult> {
  const qs = new URLSearchParams(
    Object.entries(params).map(([k, v]) => [k, String(v)]),
  ).toString();
  const res = await call(
    world,
    null,
    'GET',
    `/api/omp/employees/${emp(world, alias).id}/disable-preview${qs ? `?${qs}` : ''}`,
  );
  world.p11Result = res;
  world.p11Preview = res.status === 200 ? res.body.data : undefined;
  return res;
}

async function disable(
  world: FleexWorld,
  alias: string,
  body: Record<string, unknown> = {},
): Promise<ApiResult> {
  const res = await call(world, null, 'POST', `/api/omp/employees/${emp(world, alias).id}/disable`, body);
  world.p11Result = res;
  return res;
}

async function auditItems(
  world: FleexWorld,
  params: Record<string, string | number>,
): Promise<any[]> {
  const res = await world.client.listAuditLogs({ size: 200, ...params });
  mustOk(res, `审计查询 ${JSON.stringify(params)}`);
  return ((res.body.data as any).items ?? []) as any[];
}

function blockerCodes(world: FleexWorld): string[] {
  return ((world.p11Preview?.blockers ?? []) as any[]).map((b) => b.code);
}

// After：恢复被收窄的存量员工范围、删除在途夹具、兜底复位 qaauto。
After({ timeout: 120000 }, async function (this: FleexWorld) {
  for (const b of this.p11ScopeBackup) {
    await call(this, null, 'POST', `/api/omp/employees/${b.id}/data-scope`, {
      wmsVisibleWarehouseIds: b.wms,
      ompVisibleWarehouseIds: b.omp,
      visibleCustomerIds: b.customers,
    }).catch(() => undefined);
  }
  this.p11ScopeBackup = [];
  if (this.p11InboundFixtureId) {
    await deleteInFlightInboundFixture(this.p11InboundFixtureId).catch(() => undefined);
    this.p11InboundFixtureId = undefined;
  }
  if (this.p11FallbackTouched) {
    const list = await call(this, null, 'GET', '/api/omp/employees?keyword=qaauto&size=5');
    const qa = ((list.body.data as any)?.items ?? []).find((e: any) => e.account === 'qaauto');
    if (qa) {
      await call(this, null, 'POST', '/api/omp/employees/responsibility-fallback', {
        employeeId: qa.id,
      }).catch(() => undefined);
    }
    this.p11FallbackTouched = false;
  }
});

// ------------------------------------------------------------ 造景

Given('租户兜底责任管理员尚未指定', async function (this: FleexWorld) {
  const res = await call(this, null, 'GET', '/api/omp/employees/responsibility-fallback');
  mustOk(res, '读兜底责任管理员');
  assert.equal(
    (res.body.data as any).employeeId,
    null,
    '本场景依赖 run-all 从零重置后兜底未指定（首场景口径）',
  );
  this.p11FallbackTouched = true;
});

Given('新建员工 {string} 无上级', async function (this: FleexWorld, alias: string) {
  await createEmployee(this, alias);
});

Given(
  '新建员工 {string} 上级为 {string}',
  async function (this: FleexWorld, alias: string, superior: string) {
    await createEmployee(this, alias, superior);
  },
);

Given('新建客户 {string}', async function (this: FleexWorld, alias: string) {
  await createCustomer(this, alias);
});

Given(
  '客户 {string} 绑定负责员工 {string}',
  async function (this: FleexWorld, custAlias: string, empAlias: string) {
    const res = await bind(this, custAlias, empAlias);
    mustOk(res, `绑定客户 ${custAlias} 至 ${empAlias}`);
    assert.equal((res.body.data as any).employeeId, emp(this, empAlias).id);
  },
);

Given('指定兜底责任管理员为 {string}', async function (this: FleexWorld, alias: string) {
  const res = await call(this, null, 'POST', '/api/omp/employees/responsibility-fallback', {
    employeeId: emp(this, alias).id,
  });
  mustOk(res, `指定兜底 ${alias}`);
  this.p11FallbackTouched = true;
});

Given(
  '员工 {string} 数据范围收窄为种子仓与客户 {string}',
  async function (this: FleexWorld, alias: string, custAlias: string) {
    await setScope(this, alias, {
      wmsVisibleWarehouseIds: [WH],
      ompVisibleWarehouseIds: [WH],
      visibleCustomerIds: [cust(this, custAlias).id],
    });
  },
);

Given('员工 {string} 数据范围收窄至不可达', async function (this: FleexWorld, alias: string) {
  await setScope(this, alias, {
    wmsVisibleWarehouseIds: [SENTINEL],
    ompVisibleWarehouseIds: [SENTINEL],
    visibleCustomerIds: [SENTINEL],
  });
});

Given('员工 {string} WMS 可见仓收窄至不可达', async function (this: FleexWorld, alias: string) {
  await setScope(this, alias, { wmsVisibleWarehouseIds: [SENTINEL] });
});

Given('员工 {string} WMS 可见仓收窄为种子仓', async function (this: FleexWorld, alias: string) {
  await setScope(this, alias, { wmsVisibleWarehouseIds: [WH] });
});

Given('员工 {string} OMP 可见仓收窄至不可达', async function (this: FleexWorld, alias: string) {
  await setScope(this, alias, { ompVisibleWarehouseIds: [SENTINEL] });
});

Given('员工 {string} 可见客户范围收窄至不可达', async function (this: FleexWorld, alias: string) {
  await setScope(this, alias, { visibleCustomerIds: [SENTINEL] });
});

When('员工 {string} 可见客户范围扩至客户 {string}', async function (
  this: FleexWorld,
  alias: string,
  custAlias: string,
) {
  await setScope(this, alias, { visibleCustomerIds: [cust(this, custAlias).id] });
});

When('员工 {string} WMS 可见仓扩至种子仓', async function (this: FleexWorld, alias: string) {
  await setScope(this, alias, { wmsVisibleWarehouseIds: [WH] });
});

/**
 * 唯一可见造景：把全部其他启用员工的指定维收窄至哨兵不可达。
 * 本场景员工（p11Employees）不在收窄集——其范围由场景显式设定；
 * 存量员工（含 qaauto 与此前各卷所建）原范围记录后 After 恢复。
 */
async function restrictOthers(world: FleexWorld, dims: Array<'wms' | 'omp' | 'customers'>) {
  const mine = new Set(Object.values(world.p11Employees).map((e) => e.id));
  const all: any[] = [];
  for (let page = 0; ; page += 1) {
    const res = await call(world, null, 'GET', `/api/omp/employees?page=${page}&size=200`);
    mustOk(res, '员工全量列表');
    const items = ((res.body.data as any).items ?? []) as any[];
    all.push(...items);
    if (items.length < 200) break;
  }
  for (const e of all) {
    if (mine.has(e.id) || e.status !== 'ENABLED') continue;
    if (!world.p11ScopeBackup.some((b) => b.id === e.id)) {
      world.p11ScopeBackup.push({
        id: e.id,
        wms: e.wmsVisibleWarehouseIds ?? [],
        omp: e.ompVisibleWarehouseIds ?? [],
        customers: e.visibleCustomerIds ?? [],
      });
    }
    const body: Record<string, unknown> = {};
    if (dims.includes('wms')) body.wmsVisibleWarehouseIds = [SENTINEL];
    if (dims.includes('omp')) body.ompVisibleWarehouseIds = [SENTINEL];
    if (dims.includes('customers')) body.visibleCustomerIds = [SENTINEL];
    const res = await call(world, null, 'POST', `/api/omp/employees/${e.id}/data-scope`, body);
    mustOk(res, `收窄存量员工 ${e.account} 数据范围`);
  }
}

Given('收窄全部其他启用员工三维至不可达', { timeout: 120000 }, async function (this: FleexWorld) {
  await restrictOthers(this, ['wms', 'omp', 'customers']);
});

Given('收窄全部其他启用员工 WMS 维至不可达', { timeout: 120000 }, async function (this: FleexWorld) {
  await restrictOthers(this, ['wms']);
});

Given(
  '客户 {string} 在种子仓有一张在途入库单',
  { timeout: 90_000 },
  async function (this: FleexWorld, custAlias: string) {
    seq += 1;
    this.p11InboundFixtureId = await insertInFlightInboundFixture({
      tenantId: seed.TENANT_ID,
      customerId: cust(this, custAlias).id,
      warehouseId: WH,
      docNo: `P11IN${RUN}${seq}`.slice(0, 32),
    });
  },
);

// ------------------------------------------------------------ 预览 / 停用动作

When('预览停用员工 {string}', async function (this: FleexWorld, alias: string) {
  await preview(this, alias);
});

When(
  '预览停用员工 {string} 改选目标 {string}',
  async function (this: FleexWorld, alias: string, target: string) {
    await preview(this, alias, { transferTargetEmployeeId: emp(this, target).id });
  },
);

When('确认停用员工 {string}', async function (this: FleexWorld, alias: string) {
  await disable(this, alias);
});

Given('确认停用员工 {string} 成功', async function (this: FleexWorld, alias: string) {
  const res = await disable(this, alias);
  mustOk(res, `停用员工 ${alias}`);
  assert.equal((await employeeView(this, alias)).status, 'DISABLED');
});

When(
  '确认停用员工 {string} 并同请求指定兜底 {string}',
  async function (this: FleexWorld, alias: string, fallback: string) {
    this.p11FallbackTouched = true;
    await disable(this, alias, { fallbackAdministratorId: emp(this, fallback).id });
  },
);

When(
  '确认停用员工 {string} 改选目标 {string}',
  async function (this: FleexWorld, alias: string, target: string) {
    await disable(this, alias, { transferTargetEmployeeId: emp(this, target).id });
  },
);

When('经状态端点停用员工 {string}', async function (this: FleexWorld, alias: string) {
  this.p11Result = await call(
    this,
    null,
    'POST',
    `/api/omp/employees/${emp(this, alias).id}/status`,
    { status: 'DISABLED' },
  );
});

When('经状态端点启用员工 {string}', async function (this: FleexWorld, alias: string) {
  const res = await call(this, null, 'POST', `/api/omp/employees/${emp(this, alias).id}/status`, {
    status: 'ENABLED',
  });
  mustOk(res, `启用员工 ${alias}`);
  this.p11Result = res;
});

// ------------------------------------------------------------ 预览断言

Then('预览不可停用且拦截码含 {string}', function (this: FleexWorld, code: string) {
  assert.equal(this.p11Preview?.canDisable, false, '预览应不可停用');
  assert.ok(blockerCodes(this).includes(code), `拦截码应含 ${code}，实际 ${blockerCodes(this)}`);
});

Then('预览拦截码含 {string}', function (this: FleexWorld, code: string) {
  assert.ok(blockerCodes(this).includes(code), `拦截码应含 ${code}，实际 ${blockerCodes(this)}`);
});

Then('预览不可停用', function (this: FleexWorld) {
  assert.equal(this.p11Preview?.canDisable, false, '预览应不可停用');
});

Then('预览转交目标为空', function (this: FleexWorld) {
  assert.equal(this.p11Preview?.transferTarget, null);
});

Then(
  '预览可停用且转交目标为 {string} 解析为 {string}',
  function (this: FleexWorld, alias: string, resolution: string) {
    assert.equal(this.p11Preview?.canDisable, true, `预览应可停用，blockers=${JSON.stringify(this.p11Preview?.blockers)}`);
    assert.equal(this.p11Preview?.transferTarget?.employeeId, emp(this, alias).id);
    assert.equal(this.p11Preview?.transferTarget?.resolution, resolution);
  },
);

Then('预览绑定客户数为 {int}', function (this: FleexWorld, n: number) {
  assert.equal(this.p11Preview?.boundCustomerCount, n);
});

Then('预览不可停用且绑定客户数为 {int}', function (this: FleexWorld, n: number) {
  assert.equal(this.p11Preview?.canDisable, false);
  assert.equal(this.p11Preview?.boundCustomerCount, n);
});

Then('预览警告含 {string}', function (this: FleexWorld, text: string) {
  const warnings = ((this.p11Preview?.warnings ?? []) as string[]).join('；');
  assert.ok(warnings.includes(text), `预览警告应含「${text}」，实际 ${warnings}`);
});

Then('预览在途单据数为 {int}', function (this: FleexWorld, n: number) {
  assert.equal(this.p11Preview?.inFlightDocumentCount, n);
});

Then(
  '预览转交客户 {string} 不可达原因含 {string}',
  function (this: FleexWorld, custAlias: string, text: string) {
    const row = ((this.p11Preview?.transferCustomers ?? []) as any[]).find(
      (c) => c.customerId === cust(this, custAlias).id,
    );
    assert.ok(row, `预览转交清单应含客户 ${custAlias}`);
    assert.equal(row.reachable, false);
    assert.ok(
      (row.unreachableReasons as string[]).join('；').includes(text),
      `不可达原因应含 ${text}，实际 ${JSON.stringify(row.unreachableReasons)}`,
    );
  },
);

Then(
  '预览唯一可见拦截恰含三维种子仓与客户 {string}',
  function (this: FleexWorld, custAlias: string) {
    const hits = ((this.p11Preview?.interceptions ?? []) as any[]).map(
      (i) => `${i.dimension}:${i.objectId}`,
    );
    assert.deepEqual(
      hits.sort(),
      [`OMP_WAREHOUSE:${WH}`, `VISIBLE_CUSTOMER:${cust(this, custAlias).id}`, `WMS_WAREHOUSE:${WH}`].sort(),
      `三维唯一可见命中实际 ${JSON.stringify(hits)}`,
    );
  },
);

Then(
  '预览拦截含客户维 {string} 与 WMS 仓维种子仓',
  function (this: FleexWorld, custAlias: string) {
    const hits = ((this.p11Preview?.interceptions ?? []) as any[]).map(
      (i) => `${i.dimension}:${i.objectId}`,
    );
    assert.ok(hits.includes(`VISIBLE_CUSTOMER:${cust(this, custAlias).id}`), `应含客户维命中，实际 ${hits}`);
    assert.ok(hits.includes(`WMS_WAREHOUSE:${WH}`), `应含 WMS 仓维命中，实际 ${hits}`);
  },
);

Then('预览唯一可见拦截仅剩 WMS 仓维种子仓', function (this: FleexWorld) {
  const hits = ((this.p11Preview?.interceptions ?? []) as any[]).map(
    (i) => `${i.dimension}:${i.objectId}`,
  );
  assert.deepEqual(hits, [`WMS_WAREHOUSE:${WH}`], `唯一可见拦截实际 ${JSON.stringify(hits)}`);
});

// QA 第 57 轮转化：clearedInterceptions 已随契约 OMP v1.0.29 移除
// （第 47 轮 S3 恒空字段冗余销项，backend/README §80）——断言字段
// 不存在而非恒空；客户维随转交解除的结果口径由 interceptions 命中
// 集合本身钉住（解除即不进 interceptions，见 R47-07 前后两段）。
Then('预览不含 clearedInterceptions 字段', function (this: FleexWorld) {
  assert.ok(this.p11Preview, '应先有停用预览');
  assert.ok(
    !('clearedInterceptions' in this.p11Preview),
    `预览不应再含 clearedInterceptions，实际字段 ${Object.keys(this.p11Preview)}`,
  );
});

Then('预览唯一可见拦截为空且可停用', function (this: FleexWorld) {
  assert.deepEqual(this.p11Preview?.interceptions, []);
  assert.equal(this.p11Preview?.canDisable, true, `blockers=${JSON.stringify(this.p11Preview?.blockers)}`);
});

Then(
  '预览被以 {int} 拒绝且文案含 {string}',
  function (this: FleexWorld, status: number, text: string) {
    assert.equal(this.p11Result?.status, status, JSON.stringify(this.p11Result?.body));
    assert.ok(String(this.p11Result?.body.message ?? '').includes(text), `文案实际 ${this.p11Result?.body.message}`);
  },
);

// ------------------------------------------------------------ 停用结果断言

Then(
  '停用被以 {int} 与错误码 {string} 拒绝且文案含 {string}',
  function (this: FleexWorld, status: number, code: string, text: string) {
    assert.equal(this.p11Result?.status, status, JSON.stringify(this.p11Result?.body));
    assert.equal(this.p11Result?.body.code, code);
    assert.ok(String(this.p11Result?.body.message ?? '').includes(text), `文案实际 ${this.p11Result?.body.message}`);
  },
);

Then(
  '停用成功转交客户 {int} 个至 {string} 且批次号非空',
  function (this: FleexWorld, n: number, alias: string) {
    assert.equal(this.p11Result?.status, 200, JSON.stringify(this.p11Result?.body));
    const d = this.p11Result?.body.data as any;
    assert.equal(d.transferredCustomerCount, n);
    assert.equal(d.transferTargetEmployeeId, emp(this, alias).id);
    assert.ok(d.transferBatchNo, '转交批次号应非空');
    assert.equal(d.status, 'DISABLED');
  },
);

Then('停用回已停用幂等且转交客户 {int} 个', function (this: FleexWorld, n: number) {
  assert.equal(this.p11Result?.status, 200, JSON.stringify(this.p11Result?.body));
  const d = this.p11Result?.body.data as any;
  assert.equal(d.alreadyDisabled, true);
  assert.equal(d.transferredCustomerCount, n);
});

Then('员工 {string} 状态为 {string}', async function (this: FleexWorld, alias: string, status: string) {
  assert.equal((await employeeView(this, alias)).status, status);
});

Then('客户 {string} 负责员工为 {string}', async function (this: FleexWorld, custAlias: string, empAlias: string) {
  const view = await bindingOf(this, custAlias);
  assert.equal(view.employeeId, emp(this, empAlias).id, `客户 ${custAlias} 负责员工实际 ${view.employeeAccount}`);
});

Then('兜底责任管理员为 {string}', async function (this: FleexWorld, alias: string) {
  const res = await call(this, null, 'GET', '/api/omp/employees/responsibility-fallback');
  mustOk(res, '读兜底责任管理员');
  assert.equal((res.body.data as any).employeeId, emp(this, alias).id);
});

Then('员工 {string} WMS 可见仓仍不可达种子仓', async function (this: FleexWorld, alias: string) {
  const view = await employeeView(this, alias);
  const scope = (view.wmsVisibleWarehouseIds ?? []) as number[];
  assert.ok(scope.length > 0 && !scope.includes(WH), `系统不得自动扩范围，实际 ${JSON.stringify(scope)}`);
});

Then(
  '审计含客户 {string} 的绑定变更且批次与停用批次一致',
  async function (this: FleexWorld, custAlias: string) {
    const batch = (this.p11Result?.body.data as any).transferBatchNo as string;
    const items = await auditItems(this, {
      targetType: 'Customer',
      targetId: cust(this, custAlias).id,
      action: 'CUSTOMER_RESPONSIBLE_EMPLOYEE_CHANGED',
    });
    assert.ok(
      items.some((i) => String(i.detail ?? '').includes(`batch=${batch}`)),
      `审计应含批次 ${batch} 的绑定变更，实际 ${JSON.stringify(items.map((i) => i.detail))}`,
    );
  },
);

Then('两客户审计绑定变更批次一致', async function (this: FleexWorld) {
  const batch = (this.p11Result?.body.data as any).transferBatchNo as string;
  for (const alias of ['客一', '客二']) {
    const items = await auditItems(this, {
      targetType: 'Customer',
      targetId: cust(this, alias).id,
      action: 'CUSTOMER_RESPONSIBLE_EMPLOYEE_CHANGED',
    });
    assert.ok(
      items.some((i) => String(i.detail ?? '').includes(`batch=${batch}`)),
      `客户 ${alias} 审计应含同一批次 ${batch}`,
    );
  }
});

Then(
  '审计含员工 {string} 的 {string} 记录',
  async function (this: FleexWorld, alias: string, action: string) {
    const items = await auditItems(this, {
      targetType: 'Employee',
      targetId: emp(this, alias).id,
      action,
    });
    assert.ok(items.length >= 1, `审计应含 ${action}，实际 ${items.length} 条`);
  },
);

Then(
  '审计含员工 {string} 的 {string} 记录且含原因',
  async function (this: FleexWorld, alias: string, action: string) {
    const items = await auditItems(this, {
      targetType: 'Employee',
      targetId: emp(this, alias).id,
      action,
    });
    assert.ok(
      items.some((i) => String(i.detail ?? '').includes('reason=')),
      `审计 ${action} 应含紧急原因，实际 ${JSON.stringify(items.map((i) => i.detail))}`,
    );
  },
);

// ------------------------------------------------------------ 绑定权限

When('以员工 {string} 身份解绑客户 {string}', async function (this: FleexWorld, actor: string, custAlias: string) {
  this.p11Result = await bind(this, custAlias, null, actor);
});

When(
  '以员工 {string} 身份把客户 {string} 改绑至 {string}',
  async function (this: FleexWorld, actor: string, custAlias: string, target: string) {
    this.p11Result = await bind(this, custAlias, target, actor);
  },
);

When(
  '管理员把客户 {string} 改绑至 {string}',
  async function (this: FleexWorld, custAlias: string, target: string) {
    this.p11Result = await bind(this, custAlias, target);
  },
);

When('查询客户 {string} 绑定', async function (this: FleexWorld, custAlias: string) {
  this.p11Result = await call(
    this,
    null,
    'GET',
    `/api/omp/customers/${cust(this, custAlias).id}/responsible-employee`,
  );
  mustOk(this.p11Result, `查询客户 ${custAlias} 绑定`);
});

Then(
  '绑定动作被以 {int} 拒绝且文案含 {string}',
  function (this: FleexWorld, status: number, text: string) {
    assert.equal(this.p11Result?.status, status, JSON.stringify(this.p11Result?.body));
    assert.ok(String(this.p11Result?.body.message ?? '').includes(text), `文案实际 ${this.p11Result?.body.message}`);
  },
);

Then('绑定警告含 {string}', function (this: FleexWorld, text: string) {
  const warnings = (((this.p11Result?.body.data as any)?.warnings ?? []) as string[]).join('；');
  assert.ok(warnings.includes(text), `绑定警告应含「${text}」，实际 ${warnings}`);
});

// ------------------------------------------------------------ 上级维护

When(
  '设置员工 {string} 上级为 {string}',
  async function (this: FleexWorld, alias: string, superior: string) {
    this.p11Result = await call(this, null, 'POST', `/api/omp/employees/${emp(this, alias).id}/superior`, {
      superiorEmployeeId: emp(this, superior).id,
    });
  },
);

Then(
  '上级动作被以 {int} 拒绝且文案含 {string}',
  function (this: FleexWorld, status: number, text: string) {
    assert.equal(this.p11Result?.status, status, JSON.stringify(this.p11Result?.body));
    assert.ok(String(this.p11Result?.body.message ?? '').includes(text), `文案实际 ${this.p11Result?.body.message}`);
  },
);

Then('员工 {string} 上级为 {string}', async function (this: FleexWorld, alias: string, superior: string) {
  assert.equal((await employeeView(this, alias)).superiorEmployeeId, emp(this, superior).id);
});

// ------------------------------------------------------------ 紧急停用 / 真空待办

When(
  '以员工 {string} 身份紧急停用员工 {string} 原因 {string}',
  async function (this: FleexWorld, actor: string, alias: string, reason: string) {
    this.p11Result = await call(
      this,
      actor,
      'POST',
      `/api/omp/employees/${emp(this, alias).id}/emergency-disable`,
      { reason },
    );
  },
);

When(
  '管理员紧急停用员工 {string} 原因 {string}',
  async function (this: FleexWorld, alias: string, reason: string) {
    this.p11Result = await call(
      this,
      null,
      'POST',
      `/api/omp/employees/${emp(this, alias).id}/emergency-disable`,
      { reason },
    );
  },
);

Then(
  '紧急停用被以 {int} 拒绝且文案含 {string}',
  function (this: FleexWorld, status: number, text: string) {
    assert.equal(this.p11Result?.status, status, JSON.stringify(this.p11Result?.body));
    assert.ok(String(this.p11Result?.body.message ?? '').includes(text), `文案实际 ${this.p11Result?.body.message}`);
  },
);

Then(
  '紧急停用成功转交客户 {int} 个至 {string} 且真空待办数至少 {int}',
  function (this: FleexWorld, n: number, alias: string, minTodos: number) {
    assert.equal(this.p11Result?.status, 200, JSON.stringify(this.p11Result?.body));
    const d = this.p11Result?.body.data as any;
    assert.equal(d.emergency, true);
    assert.equal(d.transferredCustomerCount, n);
    assert.equal(d.transferTargetEmployeeId, emp(this, alias).id);
    assert.ok(d.vacuumTodoCount >= minTodos, `真空待办数实际 ${d.vacuumTodoCount}`);
  },
);

let p11TodoId: number | undefined;

When('查询真空待办队列', async function (this: FleexWorld) {
  this.p11Result = await call(this, null, 'GET', '/api/omp/responsibility-vacuum-todos?status=PENDING');
  mustOk(this.p11Result, '查询真空待办队列');
});

Then(
  '待办含责任人 {string} 的 WMS 仓维种子仓项',
  function (this: FleexWorld, alias: string) {
    const rows = (this.p11Result?.body.data ?? []) as any[];
    const hit = rows.find(
      (t) =>
        t.employeeId === emp(this, alias).id &&
        t.dimension === 'WMS_WAREHOUSE' &&
        t.warehouseId === WH &&
        t.status === 'PENDING',
    );
    assert.ok(hit, `待办应含责任人 ${alias} 的 WMS 仓维种子仓项，实际 ${JSON.stringify(rows)}`);
    p11TodoId = hit.id;
  },
);

When('出清该真空待办两次', async function (this: FleexWorld) {
  assert.ok(p11TodoId, '应先定位真空待办');
  const first = await call(this, null, 'POST', `/api/omp/responsibility-vacuum-todos/${p11TodoId}/resolve`, {
    note: 'QA47 出清',
  });
  mustOk(first, '首次出清真空待办');
  this.p11Result = await call(
    this,
    null,
    'POST',
    `/api/omp/responsibility-vacuum-todos/${p11TodoId}/resolve`,
    { note: 'QA47 二次出清' },
  );
  mustOk(this.p11Result, '二次出清真空待办');
});

Then('待办状态为 {string} 且二次出清幂等', function (this: FleexWorld, status: string) {
  assert.equal((this.p11Result?.body.data as any).status, status);
});
