import { Given, When, Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import type { FleexWorld } from '../support/world';
import { loadSeedEnv } from '../../../lib/seed-env';
import { DEMO_CREDENTIALS } from '../../../fixtures/scenarios';
import { loginOms } from '../../../lib/auth';
import {
  trustDeviceForAdminAccount,
  trustDeviceForAccountId,
  deleteTrustedDeviceFixture,
} from '../../../lib/db';
import type { ApiResult } from '../../../lib/api-client';

/**
 * WP-01 卷 B8/B9 补转 step 定义（OMS 账号/角色管理 REST 面补齐包落地后，
 * backend/README §41.5 逐项接法；契约 OMP v1.0.12 / OMS v1.0.12）。
 *
 * 补转范围：TC-WP01-001 OMS 树腿（权限树端点直断）、002（员工三维 +
 * OMS 角色/账号双腿）、003（ROLE_REQUIRED 原文 + 密码独立）、004 设置腿
 * （warehouse-scope REST，替代 B8 的夹具代偿）、008（双路径重置 +
 * MUST_CHANGE_PASSWORD + 改密规则 + 设备信任直进）、009（SSO 发起 +
 * /me 装配 + 停用 403）、011 停用腿（接管/改派腿维持结构性缺口登记）、
 * 012 软删腿、015 审计腿（REST 查询，与 TC-WP09-008 合并销项）。
 *
 * 造数纪律：隔离客户经 OMP REST 创建、管理员口令与演示口令同值；
 * 子账号/角色一律经新 REST 管理面创建（不再 DbTool 直落）——唯一保留
 * 的夹具是「设备信任行」：隔离客户管理员与 REST 建号子账号不在种子
 * 设备信任名单内，且二次验证验证码为随机码、只存哈希、明文绝不落
 * 日志，黑盒无从完成 verify 挑战，故以 lib/db 设备信任夹具补行代偿
 * （与 B8/B9 先例一致，如实登记、不冒充 verify 链覆盖），登录与全部
 * 断言走 REST。密码一律用符合 PasswordPolicy 的场景常量（12–20 位、
 * 大小写+数字+特殊字符、无连续段、不含账号名）。
 */

const seed = loadSeedEnv();
const TENANT = seed.TENANT_ID;
const CID = seed.CUSTOMER_ID;
const WH = seed.WAREHOUSE_ID;
const DEVICE = seed.OMS_DEVICE_ID ?? 'dev-automation-device';

const RUN = `${Date.now().toString(36)}f`;
let counter = 0;
const uniq = (prefix: string) => `${prefix}${RUN}${++counter}`;

/** 场景密码常量（均过 PasswordPolicy，已逐个核对无连续段）。 */
const SUB_PW = 'Sub#8wR3kPz9';
const RESET_PW_1 = 'New#7xQ4mZt2';
const RESET_PW_2 = 'Alt#5kW9mQx3';
const FINAL_PW = 'Fin#6mQ8wXz4';
const ADMIN_NEW_PW = 'Adm#9kR4xQz7';
const EMP_PW = 'Emp#9kQ2xYz';

function mustOk(res: ApiResult, what: string) {
  assert.equal(
    res.status,
    200,
    `${what} HTTP ${res.status}：${JSON.stringify(res.body)}`,
  );
  assert.equal(res.body.code, '0', `${what} 业务码 ${res.body.code}`);
}

/** 管理员账号名：按调用计数唯一（别名只作场景内坐标键——同一别名会在
 * 多个场景复用，如「甲」见于 002 腿与范围守卫场景，账号名不得随别名复用撞号）。 */
const adminAccountOf = (_alias: string) => `wp01fadm${RUN}${++counter}`;

/**
 * 补转隔离客户：经 OMP REST 创建（PENDING_ACTIVATION 起）→ 激活 →
 * 给管理员补设备信任夹具（登录前置，见文件头注）→ 真实登录断言直达。
 * alias 坐标同时登记进 wp01Customers（与 wp01.steps 的客户坐标同表，
 * 供跨文件既有 step 按别名取 id）。
 */
async function makeIsolatedCustomer(
  world: FleexWorld,
  alias: string,
  usableWarehouseIds: number[],
  opts?: { activate?: boolean },
) {
  const adminAccount = adminAccountOf(alias);
  const res = await world.client.createCustomer({
    name: `WP01F 隔离客户${alias}-${RUN}`,
    adminAccount,
    adminPassword: DEMO_CREDENTIALS.omsPassword,
    email: `${adminAccount}@example.com`,
    phone: '13900000000',
    overseasWarehouseCustomer: true,
    usableWarehouseIds,
  });
  mustOk(res, `建补转隔离客户 ${alias}`);
  const data = res.body.data as any;
  world.wp01fCustomers[alias] = data.id as number;
  world.wp01fAdminAccounts[alias] = adminAccount;
  world.wp01fCustomerCodes[alias] = data.code as string;
  world.wp01Customers[alias] = data.id as number;
  world.wp01CustomerCodes[alias] = data.code as string;
  if (opts?.activate !== false) {
    mustOk(
      await world.client.setCustomerStatus(data.id as number, 'ACTIVE'),
      `激活补转隔离客户 ${alias}`,
    );
    const accountId = await trustDeviceForAdminAccount({
      tenantId: TENANT,
      customerId: data.id as number,
      deviceId: DEVICE,
    });
    world.wp01fTrustedAccountIds.push(accountId);
    const login = await loginOms(adminAccount);
    assert.equal(login.stage, 'SUCCESS', `客户 ${alias} 管理员登录应直达 SUCCESS`);
  }
  return data;
}

/** 管理员经 REST 建角色（菜单原文授予）并登记 id。 */
async function makeRole(world: FleexWorld, alias: string, grants: string[]) {
  const admin = world.wp01fAdminAccounts[alias];
  const res = await world.client.omsCreateRole(admin, {
    name: uniq('WP01F角色'),
    menuPermissions: grants,
  });
  mustOk(res, '管理员建 OMS 角色');
  world.wp01fRoleId = (res.body.data as any).id as number;
  return world.wp01fRoleId;
}

/** 管理员经 REST 建子账号（独立密码 SUB_PW），登记账号名与 id。 */
async function makeSubAccount(
  world: FleexWorld,
  alias: string,
  extra?: Record<string, unknown>,
) {
  const admin = world.wp01fAdminAccounts[alias];
  const account = uniq('wp01fsub');
  const res = await world.client.omsCreateAccount(admin, {
    account,
    password: SUB_PW,
    omsRoleId: world.wp01fRoleId,
    email: `${account}@example.com`,
    ...extra,
  });
  mustOk(res, '管理员建子账号');
  world.wp01fSubAccount = account;
  world.wp01fSubAccountId = (res.body.data as any).id as number;
  return account;
}

/** 给当前子账号补设备信任夹具（登录前置，见文件头注），返回其会话令牌。 */
async function trustSubAndLogin(world: FleexWorld): Promise<string> {
  await trustDeviceForAccountId({
    tenantId: TENANT,
    accountId: world.wp01fSubAccountId!,
    deviceId: DEVICE,
  });
  world.wp01fTrustedAccountIds.push(world.wp01fSubAccountId!);
  const res = await world.client.omsLoginWithPassword(
    world.wp01fSubAccount!,
    SUB_PW,
    DEVICE,
  );
  mustOk(res, '子账号登录');
  assert.equal(
    (res.body.data as any)?.stage,
    'SUCCESS',
    `子账号登录应直达 SUCCESS，实际 ${JSON.stringify(res.body.data)}`,
  );
  return (res.body.data as any).token as string;
}

// ------------------------------------------------------------ TC-WP01-001 OMS 树腿

When('读取 OMS 权限树枚举', async function (this: FleexWorld) {
  const res = await this.client.omsPermissionTree(seed.OMS_ACCOUNT);
  mustOk(res, '读 OMS 权限树');
  this.wp01fTree = res.body.data;
});

Then(
  '权限树标识为 {string} 且总数为 {int} 且分级计数依次为 {int}、{int}、{int}',
  function (
    this: FleexWorld,
    tree: string,
    total: number,
    l1: number,
    l2: number,
    l3: number,
  ) {
    assert.equal(this.wp01fTree?.tree, tree);
    assert.equal(this.wp01fTree?.total, total);
    assert.equal(this.wp01fTree?.level1Count, l1);
    assert.equal(this.wp01fTree?.level2Count, l2);
    assert.equal(this.wp01fTree?.level3Count, l3);
  },
);

Then(
  '节点表恰含 {int} 个节点、首节点为 {string} 且全部以 {string} 开头',
  function (this: FleexWorld, n: number, first: string, prefix: string) {
    const nodes = (this.wp01fTree?.nodes ?? []) as any[];
    assert.equal(nodes.length, n, `节点表长度实际 ${nodes.length}`);
    assert.equal(nodes[0]?.code, first);
    assert.ok(
      nodes.every((x) => String(x.code).startsWith(prefix)),
      '节点表不得混入其他树的代码',
    );
  },
);

// ------------------------------------------------------------ TC-WP01-002 员工腿

When('新建一名补转员工', async function (this: FleexWorld) {
  const res = await this.client.createEmployee({
    account: uniq('wp01femp'),
    name: 'WP01F 补转员工',
    password: EMP_PW,
    roleId: null,
  });
  mustOk(res, '建员工');
  this.wp01fEmployeeId = (res.body.data as any).id as number;
});

Then(
  '员工回读状态为 {string} 且三维数据范围均为空',
  async function (this: FleexWorld, status: string) {
    const res = await this.client.getEmployee(this.wp01fEmployeeId!);
    mustOk(res, '回读员工');
    const d = res.body.data as any;
    assert.equal(d.status, status);
    assert.deepEqual(d.wmsVisibleWarehouseIds ?? [], []);
    assert.deepEqual(d.ompVisibleWarehouseIds ?? [], []);
    assert.deepEqual(d.visibleCustomerIds ?? [], []);
    assert.ok(
      !JSON.stringify(res.body).includes('passwordHash'),
      '员工回读视图不得含密码哈希',
    );
  },
);

When('设置员工的 WMS 可见仓与可见客户两维', async function (this: FleexWorld) {
  const res = await this.client.setEmployeeDataScope(this.wp01fEmployeeId!, {
    wmsVisibleWarehouseIds: [WH],
    visibleCustomerIds: [CID],
  });
  mustOk(res, '设员工数据范围（两维）');
});

Then(
  '员工回读两维已生效且 OMP 可见仓一维仍为空',
  async function (this: FleexWorld) {
    const res = await this.client.getEmployee(this.wp01fEmployeeId!);
    mustOk(res, '回读员工（两维后）');
    const d = res.body.data as any;
    assert.deepEqual(d.wmsVisibleWarehouseIds, [WH]);
    assert.deepEqual(d.visibleCustomerIds, [CID]);
    assert.deepEqual(d.ompVisibleWarehouseIds ?? [], [], '未传维度不得被串扰');
  },
);

When('只设置员工的 OMP 可见仓一维', async function (this: FleexWorld) {
  const res = await this.client.setEmployeeDataScope(this.wp01fEmployeeId!, {
    ompVisibleWarehouseIds: [WH],
  });
  mustOk(res, '设员工数据范围（OMP 维）');
});

Then(
  '员工回读三维各自独立、与先前设置互不串扰',
  async function (this: FleexWorld) {
    const res = await this.client.getEmployee(this.wp01fEmployeeId!);
    mustOk(res, '回读员工（三维后）');
    const d = res.body.data as any;
    assert.deepEqual(d.ompVisibleWarehouseIds, [WH]);
    assert.deepEqual(d.wmsVisibleWarehouseIds, [WH], '后设 OMP 维不得串扰 WMS 维');
    assert.deepEqual(d.visibleCustomerIds, [CID], '后设 OMP 维不得串扰客户维');
  },
);

// ------------------------------------------------------------ TC-WP01-002 OMS 腿 / 通用造景

Given(
  '补转隔离客户 {string} 已激活且管理员可登录',
  { timeout: 90_000 },
  async function (this: FleexWorld, alias: string) {
    await makeIsolatedCustomer(this, alias, [WH]);
  },
);

Given(
  '补转隔离客户 {string} 刚创建',
  async function (this: FleexWorld, alias: string) {
    const data = await makeIsolatedCustomer(this, alias, [WH], {
      activate: false,
    });
    assert.equal(data.status, 'PENDING_ACTIVATION');
  },
);

When(
  '管理员新建 OMS 角色并授予菜单 {string}',
  async function (this: FleexWorld, node: string) {
    // 别名约定：本场景客户别名由前置 Given 固定登记（单客户场景）。
    const alias = Object.keys(this.wp01fAdminAccounts).pop()!;
    await makeRole(this, alias, [node]);
  },
);

Then('角色详情回读含授予的菜单权限', async function (this: FleexWorld) {
  const admin = Object.values(this.wp01fAdminAccounts).pop()!;
  const res = await this.client.omsGetRole(admin, this.wp01fRoleId!);
  mustOk(res, '回读角色详情');
  const perms = ((res.body.data as any)?.menuPermissions ?? []) as string[];
  assert.ok(perms.includes('OMS-2.4'), `角色权限应含 OMS-2.4，实际 ${JSON.stringify(perms)}`);
});

When(
  '管理员以该角色建子账号且仓库范围为仅种子仓',
  async function (this: FleexWorld) {
    const alias = Object.keys(this.wp01fAdminAccounts).pop()!;
    await makeSubAccount(this, alias, {
      warehouseScopeAll: false,
      warehouseIds: [WH],
    });
  },
);

Then(
  '账号详情回读的角色绑定与仓库范围与建号一致',
  async function (this: FleexWorld) {
    const admin = Object.values(this.wp01fAdminAccounts).pop()!;
    const res = await this.client.omsGetAccount(admin, this.wp01fSubAccount!);
    mustOk(res, '回读子账号详情');
    const d = res.body.data as any;
    assert.equal(d.type, 'SUB');
    assert.equal(d.omsRoleId, this.wp01fRoleId);
    assert.equal(d.warehouseScopeAll, false);
    assert.deepEqual(d.warehouseIds, [WH]);
    assert.equal(d.enabled, true);
  },
);

Then('账号列表含管理员与该子账号', async function (this: FleexWorld) {
  const admin = Object.values(this.wp01fAdminAccounts).pop()!;
  const res = await this.client.omsListAccounts(admin);
  mustOk(res, '读账号列表');
  const accounts = ((res.body.data ?? []) as any[]).map((a) => a.account);
  assert.ok(accounts.includes(admin), '列表应含管理员账号');
  assert.ok(accounts.includes(this.wp01fSubAccount), '列表应含新建子账号');
});

// ------------------------------------------------------------ TC-WP01-003 建号校验

When('管理员不传角色建子账号', async function (this: FleexWorld) {
  const admin = Object.values(this.wp01fAdminAccounts).pop()!;
  this.attemptResult = await this.client.omsCreateAccount(admin, {
    account: uniq('wp01fnorole'),
    password: SUB_PW,
  });
});

When('管理员建角色后以该角色建子账号', async function (this: FleexWorld) {
  const alias = Object.keys(this.wp01fAdminAccounts).pop()!;
  await makeRole(this, alias, ['OMS-2.4']);
  const admin = this.wp01fAdminAccounts[alias];
  const account = uniq('wp01fok');
  const res = await this.client.omsCreateAccount(admin, {
    account,
    password: SUB_PW,
    omsRoleId: this.wp01fRoleId,
    email: `${account}@example.com`,
  });
  mustOk(res, '以角色建子账号');
  this.wp01fSubAccount = account;
  this.wp01fSubAccountId = (res.body.data as any).id as number;
  this.wp01fLastCreateRaw = JSON.stringify(res.body);
});

Then('子账号创建成功且响应原文不含密码哈希字段', function (this: FleexWorld) {
  assert.ok(this.wp01fSubAccountId, '子账号 id 应已记录');
  assert.ok(
    !(this.wp01fLastCreateRaw ?? '').includes('passwordHash'),
    '账号视图不得回显密码哈希',
  );
});

When('管理员以相同账号再次建子账号', async function (this: FleexWorld) {
  const admin = Object.values(this.wp01fAdminAccounts).pop()!;
  this.attemptResult = await this.client.omsCreateAccount(admin, {
    account: this.wp01fSubAccount!,
    password: SUB_PW,
    omsRoleId: this.wp01fRoleId,
  });
});

When('管理员建子账号时不传密码', async function (this: FleexWorld) {
  const admin = Object.values(this.wp01fAdminAccounts).pop()!;
  this.attemptResult = await this.client.omsCreateAccount(admin, {
    account: uniq('wp01fnopw'),
    omsRoleId: this.wp01fRoleId,
  });
});

// ------------------------------------------------------------ TC-WP01-003 密码独立

Given(
  '管理员已建带独立密码的子账号',
  { timeout: 90_000 },
  async function (this: FleexWorld) {
    const alias = Object.keys(this.wp01fAdminAccounts).pop()!;
    await makeRole(this, alias, ['OMS-2.4']);
    await makeSubAccount(this, alias);
  },
);

When(
  'OMP 代管重置客户 {string} 管理员账号的密码为新主密码',
  async function (this: FleexWorld, alias: string) {
    const res = await this.client.ompResetOmsAccountPassword(
      this.wp01fCustomers[alias],
      this.wp01fAdminAccounts[alias],
      ADMIN_NEW_PW,
    );
    mustOk(res, 'OMP 代管重置管理员密码');
  },
);

Then(
  '以新主密码开始登录子账号被以 {int} 与错误码 {string} 拒绝',
  async function (this: FleexWorld, status: number, code: string) {
    const res = await this.client.omsLoginBeginRaw(
      this.wp01fSubAccount!,
      ADMIN_NEW_PW,
      DEVICE,
    );
    assert.equal(res.status, status, `HTTP 实际 ${res.status}：${JSON.stringify(res.body)}`);
    assert.equal(res.body.code, code);
  },
);

Then(
  '以子账号旧密码开始登录回阶段 {string}',
  async function (this: FleexWorld, stage: string) {
    const res = await this.client.omsLoginBeginRaw(
      this.wp01fSubAccount!,
      SUB_PW,
      DEVICE,
    );
    assert.equal(res.status, 200, `HTTP 实际 ${res.status}：${JSON.stringify(res.body)}`);
    assert.equal((res.body.data as any)?.stage, stage);
  },
);

Then(
  '以新主密码开始登录管理员回阶段 {string}',
  async function (this: FleexWorld, stage: string) {
    const alias = Object.keys(this.wp01fAdminAccounts).pop()!;
    const res = await this.client.omsLoginBeginRaw(
      this.wp01fAdminAccounts[alias],
      ADMIN_NEW_PW,
      DEVICE,
    );
    assert.equal(res.status, 200, `HTTP 实际 ${res.status}：${JSON.stringify(res.body)}`);
    assert.equal((res.body.data as any)?.stage, stage);
  },
);

// ------------------------------------------------------------ 范围守卫（§41.5 附加断言）

Given(
  '补转隔离客户 {string} 与 {string} 均已激活且管理员可登录',
  { timeout: 90_000 },
  async function (this: FleexWorld, a: string, b: string) {
    await makeIsolatedCustomer(this, a, [WH]);
    await makeIsolatedCustomer(this, b, [WH]);
  },
);

Given(
  '客户 {string} 管理员已建角色与子账号且子账号已补设备信任',
  { timeout: 90_000 },
  async function (this: FleexWorld, alias: string) {
    await makeRole(this, alias, ['OMS-2.4']);
    await makeSubAccount(this, alias);
    this.wp01fSubToken = await trustSubAndLogin(this);
  },
);

When('子账号操作员尝试新建角色', async function (this: FleexWorld) {
  this.attemptResult = await this.client.omsManageWithToken(
    this.wp01fSubToken!,
    'POST',
    `/api/oms/roles?account=${encodeURIComponent(this.wp01fSubAccount!)}`,
    { name: uniq('WP01F越权角色'), menuPermissions: [] },
  );
});

When('子账号操作员尝试列出账号', async function (this: FleexWorld) {
  this.attemptResult = await this.client.omsManageWithToken(
    this.wp01fSubToken!,
    'GET',
    `/api/oms/accounts?account=${encodeURIComponent(this.wp01fSubAccount!)}`,
  );
});

When(
  '客户 {string} 管理员读客户 {string} 的角色与子账号',
  async function (this: FleexWorld, reader: string, owner: string) {
    const readerAdmin = this.wp01fAdminAccounts[reader];
    this.wp01fForeignRoleResult = await this.client.omsGetRole(
      readerAdmin,
      this.wp01fRoleId!,
    );
    this.wp01fForeignAccountResult = await this.client.omsGetAccount(
      readerAdmin,
      this.wp01fSubAccount!,
    );
  },
);

Then(
  '跨客户读角色回 {int} 且读子账号回 {int} 与错误码 {string}',
  function (this: FleexWorld, s1: number, s2: number, code: string) {
    assert.equal(
      this.wp01fForeignRoleResult?.status,
      s1,
      `跨客户读角色 HTTP 实际 ${this.wp01fForeignRoleResult?.status}：${JSON.stringify(this.wp01fForeignRoleResult?.body)}`,
    );
    assert.equal(
      this.wp01fForeignAccountResult?.status,
      s2,
      `跨客户读账号 HTTP 实际 ${this.wp01fForeignAccountResult?.status}：${JSON.stringify(this.wp01fForeignAccountResult?.body)}`,
    );
    assert.equal(this.wp01fForeignAccountResult?.body.code, code);
  },
);

// ------------------------------------------------------------ TC-WP01-004 设置腿

Given(
  '补转隔离客户 {string} 可用种子仓与新建的第二仓且已激活',
  { timeout: 90_000 },
  async function (this: FleexWorld, alias: string) {
    const code = uniq('WP01FW');
    const w = await this.client.createWarehouse({
      code,
      name: `WP01F 第二仓 ${code}`,
      currency: 'USD',
      timezone: 'Asia/Shanghai',
      address: '4 Auto Way',
    });
    mustOk(w, '建第二仓');
    this.wp01fSecondWarehouseId = (w.body.data as any).id as number;
    this.wp01fSecondWarehouseCode = code;
    await makeIsolatedCustomer(this, alias, [WH, this.wp01fSecondWarehouseId]);
  },
);

Given(
  '管理员已建全范围子账号且已补设备信任',
  { timeout: 90_000 },
  async function (this: FleexWorld) {
    const alias = Object.keys(this.wp01fAdminAccounts).pop()!;
    await makeRole(this, alias, ['OMS-2.4']);
    await makeSubAccount(this, alias, { warehouseScopeAll: true });
  },
);

When('读取补转子账号的会话装配', { timeout: 90_000 }, async function (this: FleexWorld) {
  const token = await trustSubAndLogin(this);
  const res = await this.client.omsMeWithToken(token);
  mustOk(res, '读子账号 /me');
  this.wp01fSubMe = res.body.data;
});

Then('补转会话仓库集恰为该客户的两个可用仓', async function (this: FleexWorld) {
  const codes = ((this.wp01fSubMe?.warehouses ?? []) as any[])
    .map((w) => w.code)
    .sort();
  const list = await this.client.listWarehouses();
  mustOk(list, '回读仓库列表');
  const rows = (list.body.data?.content ?? list.body.data ?? []) as any[];
  const seedWh = rows.find((w) => w.id === WH);
  assert.ok(seedWh, '仓库列表应含种子仓');
  const expected = [seedWh.code, this.wp01fSecondWarehouseCode].sort();
  assert.deepEqual(codes, expected, `全范围仓库集实际 ${JSON.stringify(codes)}`);
  this.wp01fSubMeBefore = this.wp01fSubMe;
});

When('管理员把子账号仓库范围设置为仅第二仓', async function (this: FleexWorld) {
  const admin = Object.values(this.wp01fAdminAccounts).pop()!;
  const res = await this.client.omsSetAccountWarehouseScope(
    admin,
    this.wp01fSubAccount!,
    { scopeAll: false, warehouseIds: [this.wp01fSecondWarehouseId!] },
  );
  mustOk(res, '设子账号仓库范围');
  const d = res.body.data as any;
  assert.equal(d.warehouseScopeAll, false);
  assert.deepEqual(d.warehouseIds, [this.wp01fSecondWarehouseId]);
  this.wp01fScopeView = d;
});

Then('设置响应与账号回读的仓库范围均为仅第二仓', async function (this: FleexWorld) {
  const admin = Object.values(this.wp01fAdminAccounts).pop()!;
  const res = await this.client.omsGetAccount(admin, this.wp01fSubAccount!);
  mustOk(res, '回读子账号（收窄后）');
  const d = res.body.data as any;
  assert.equal(d.warehouseScopeAll, false);
  assert.deepEqual(d.warehouseIds, [this.wp01fSecondWarehouseId]);
});

When('再次读取补转子账号的会话装配', { timeout: 90_000 }, async function (this: FleexWorld) {
  const res = await this.client.omsLoginWithPassword(
    this.wp01fSubAccount!,
    SUB_PW,
    DEVICE,
  );
  mustOk(res, '子账号重登');
  const me = await this.client.omsMeWithToken((res.body.data as any).token as string);
  mustOk(me, '收窄后读 /me');
  this.wp01fSubMe = me.body.data;
});

Then(
  '补转会话仓库集只剩第二仓且角色权限与收窄前一致',
  function (this: FleexWorld) {
    const codes = ((this.wp01fSubMe?.warehouses ?? []) as any[]).map((w) => w.code);
    assert.deepEqual(codes, [this.wp01fSecondWarehouseCode]);
    assert.deepEqual(
      this.wp01fSubMe?.permissions,
      this.wp01fSubMeBefore?.permissions,
      '收窄仓库范围不得改变角色菜单权限',
    );
  },
);

// ------------------------------------------------------------ TC-WP01-008 双路径重置

When(
  '管理员经 OMS 账号面重置子账号密码为第一重置密码',
  async function (this: FleexWorld) {
    const admin = Object.values(this.wp01fAdminAccounts).pop()!;
    const res = await this.client.omsResetAccountPassword(
      admin,
      this.wp01fSubAccount!,
      RESET_PW_1,
    );
    mustOk(res, 'OMS 自助面重置子账号密码');
    assert.equal((res.body.data as any)?.mustChangePassword, true);
  },
);

Then('账号回读的强制改密标记为真', async function (this: FleexWorld) {
  const admin = Object.values(this.wp01fAdminAccounts).pop()!;
  const res = await this.client.omsGetAccount(admin, this.wp01fSubAccount!);
  mustOk(res, '回读子账号（重置后）');
  assert.equal((res.body.data as any)?.mustChangePassword, true);
});

Then(
  '以子账号旧密码开始登录被以 {int} 与错误码 {string} 拒绝',
  async function (this: FleexWorld, status: number, code: string) {
    const res = await this.client.omsLoginBeginRaw(
      this.wp01fSubAccount!,
      SUB_PW,
      DEVICE,
    );
    assert.equal(res.status, status, `HTTP 实际 ${res.status}：${JSON.stringify(res.body)}`);
    assert.equal(res.body.code, code);
  },
);

Then(
  '以第一重置密码开始登录子账号回阶段 {string}',
  async function (this: FleexWorld, stage: string) {
    const res = await this.client.omsLoginBeginRaw(
      this.wp01fSubAccount!,
      RESET_PW_1,
      DEVICE,
    );
    assert.equal(res.status, 200, `HTTP 实际 ${res.status}：${JSON.stringify(res.body)}`);
    assert.equal((res.body.data as any)?.stage, stage);
  },
);

When('OMP 以种子客户路径代管重置该子账号密码', async function (this: FleexWorld) {
  this.attemptResult = await this.client.ompResetOmsAccountPassword(
    CID,
    this.wp01fSubAccount!,
    RESET_PW_2,
  );
});

When('OMP 代管重置子账号密码为第二重置密码', async function (this: FleexWorld) {
  const alias = Object.keys(this.wp01fCustomers).pop()!;
  const res = await this.client.ompResetOmsAccountPassword(
    this.wp01fCustomers[alias],
    this.wp01fSubAccount!,
    RESET_PW_2,
  );
  mustOk(res, 'OMP 代管重置子账号密码');
});

Then(
  '以第二重置密码开始登录子账号回阶段 {string}',
  async function (this: FleexWorld, stage: string) {
    const res = await this.client.omsLoginBeginRaw(
      this.wp01fSubAccount!,
      RESET_PW_2,
      DEVICE,
    );
    assert.equal(res.status, 200, `HTTP 实际 ${res.status}：${JSON.stringify(res.body)}`);
    assert.equal((res.body.data as any)?.stage, stage);
  },
);

Then(
  '以第一重置密码开始登录子账号被以 {int} 与错误码 {string} 拒绝',
  async function (this: FleexWorld, status: number, code: string) {
    const res = await this.client.omsLoginBeginRaw(
      this.wp01fSubAccount!,
      RESET_PW_1,
      DEVICE,
    );
    assert.equal(res.status, status, `HTTP 实际 ${res.status}：${JSON.stringify(res.body)}`);
    assert.equal(res.body.code, code);
  },
);

// ------------------------------------------------------------ TC-WP01-008 改密规则 + 设备信任

Given(
  '管理员已建带独立密码的子账号并经 OMS 账号面重置密码',
  { timeout: 90_000 },
  async function (this: FleexWorld) {
    const alias = Object.keys(this.wp01fAdminAccounts).pop()!;
    await makeRole(this, alias, ['OMS-2.4']);
    await makeSubAccount(this, alias);
    const admin = this.wp01fAdminAccounts[alias];
    const res = await this.client.omsResetAccountPassword(
      admin,
      this.wp01fSubAccount!,
      RESET_PW_1,
    );
    mustOk(res, '前置重置子账号密码');
  },
);

When('以过短新密码完成强制改密', async function (this: FleexWorld) {
  this.attemptResult = await this.client.omsChangePasswordRaw(
    this.wp01fSubAccount!,
    RESET_PW_1,
    'Ab1!xyz',
    DEVICE,
  );
});

When('以含连续字符段的新密码完成强制改密', async function (this: FleexWorld) {
  this.attemptResult = await this.client.omsChangePasswordRaw(
    this.wp01fSubAccount!,
    RESET_PW_1,
    'Xy123!qWe9Rt',
    DEVICE,
  );
});

When(
  '为子账号补设备信任夹具并以合规新密码完成强制改密',
  { timeout: 90_000 },
  async function (this: FleexWorld) {
    await trustDeviceForAccountId({
      tenantId: TENANT,
      accountId: this.wp01fSubAccountId!,
      deviceId: DEVICE,
    });
    this.wp01fTrustedAccountIds.push(this.wp01fSubAccountId!);
    const res = await this.client.omsChangePasswordRaw(
      this.wp01fSubAccount!,
      RESET_PW_1,
      FINAL_PW,
      DEVICE,
    );
    mustOk(res, '强制改密（合规新密码）');
    this.wp01fChangeResult = res.body.data;
  },
);

Then(
  '改密回阶段 {string} 且签发令牌可装配出子账号本人会话',
  async function (this: FleexWorld, stage: string) {
    assert.equal(this.wp01fChangeResult?.stage, stage);
    const token = this.wp01fChangeResult?.token as string;
    assert.ok(token, '改密直达 SUCCESS 应签发令牌');
    const me = await this.client.omsMeWithToken(token);
    mustOk(me, '以改密令牌装配会话');
    assert.equal((me.body.data as any)?.account, this.wp01fSubAccount);
    assert.equal((me.body.data as any)?.type, 'SUB');
  },
);

Then(
  '以合规新密码在受信任设备开始登录回阶段 {string}',
  async function (this: FleexWorld, stage: string) {
    const res = await this.client.omsLoginBeginRaw(
      this.wp01fSubAccount!,
      FINAL_PW,
      DEVICE,
    );
    assert.equal(res.status, 200, `HTTP 实际 ${res.status}：${JSON.stringify(res.body)}`);
    assert.equal((res.body.data as any)?.stage, stage);
  },
);

// ------------------------------------------------------------ TC-WP01-009 SSO

When(
  'OMP 对客户 {string} 发起 SSO 跳转',
  async function (this: FleexWorld, alias: string) {
    const res = await this.client.ompSsoLogin(this.wp01fCustomers[alias]);
    mustOk(res, 'SSO 发起');
    this.wp01fSso = res.body.data;
  },
);

Then(
  'SSO 回阶段 {string} 且双令牌非空、账号为客户 {string} 的管理员',
  function (this: FleexWorld, stage: string, alias: string) {
    assert.equal(this.wp01fSso?.stage, stage);
    assert.ok(this.wp01fSso?.sessionToken, 'SSO 应签发 OMS 会话令牌');
    assert.ok(this.wp01fSso?.bearerToken, 'SSO 应同步签发 REST 令牌');
    assert.equal(this.wp01fSso?.account, this.wp01fAdminAccounts[alias]);
  },
);

Then('以 SSO 的 REST 令牌装配会话回管理员本人', async function (this: FleexWorld) {
  const me = await this.client.omsMeWithToken(this.wp01fSso?.bearerToken as string);
  mustOk(me, '以 SSO 令牌装配会话');
  assert.equal((me.body.data as any)?.account, this.wp01fSso?.account);
  assert.equal((me.body.data as any)?.type, 'ADMIN');
});

When(
  '在 OMP 停用补转隔离客户 {string}',
  async function (this: FleexWorld, alias: string) {
    mustOk(
      await this.client.setCustomerStatus(this.wp01fCustomers[alias], 'DISABLED'),
      '停用补转隔离客户',
    );
  },
);

Then(
  '对客户 {string} 再次发起 SSO 被以 {int} 与错误码 {string} 拒绝且原文为 {string}',
  async function (
    this: FleexWorld,
    alias: string,
    status: number,
    code: string,
    message: string,
  ) {
    const res = await this.client.ompSsoLogin(this.wp01fCustomers[alias]);
    assert.equal(res.status, status, `HTTP 实际 ${res.status}：${JSON.stringify(res.body)}`);
    assert.equal(res.body.code, code);
    assert.equal(res.body.message, message);
  },
);

// ------------------------------------------------------------ TC-WP01-011 停用腿

When('管理员停用该子账号', async function (this: FleexWorld) {
  const admin = Object.values(this.wp01fAdminAccounts).pop()!;
  const res = await this.client.omsSetAccountStatus(
    admin,
    this.wp01fSubAccount!,
    false,
  );
  mustOk(res, '停用子账号');
  assert.equal((res.body.data as any)?.enabled, false);
});

Then(
  '以子账号密码开始登录被以 {int} 与错误码 {string} 拒绝且原文为 {string}',
  async function (
    this: FleexWorld,
    status: number,
    code: string,
    message: string,
  ) {
    const res = await this.client.omsLoginBeginRaw(
      this.wp01fSubAccount!,
      SUB_PW,
      DEVICE,
    );
    assert.equal(res.status, status, `HTTP 实际 ${res.status}：${JSON.stringify(res.body)}`);
    assert.equal(res.body.code, code);
    assert.equal(res.body.message, message);
  },
);

When('管理员重新启用该子账号', async function (this: FleexWorld) {
  const admin = Object.values(this.wp01fAdminAccounts).pop()!;
  const res = await this.client.omsSetAccountStatus(
    admin,
    this.wp01fSubAccount!,
    true,
  );
  mustOk(res, '重新启用子账号');
  assert.equal((res.body.data as any)?.enabled, true);
});

Then(
  '以子账号密码开始登录回阶段 {string}',
  async function (this: FleexWorld, stage: string) {
    const res = await this.client.omsLoginBeginRaw(
      this.wp01fSubAccount!,
      SUB_PW,
      DEVICE,
    );
    assert.equal(res.status, 200, `HTTP 实际 ${res.status}：${JSON.stringify(res.body)}`);
    assert.equal((res.body.data as any)?.stage, stage);
  },
);

When('管理员尝试在此停用管理员账号自身', async function (this: FleexWorld) {
  const admin = Object.values(this.wp01fAdminAccounts).pop()!;
  this.attemptResult = await this.client.omsSetAccountStatus(admin, admin, false);
});

Then(
  '请求被以 {int} 拒绝且文案含 {string}',
  function (this: FleexWorld, status: number, fragment: string) {
    assert.equal(
      this.attemptResult?.status,
      status,
      `HTTP 实际 ${this.attemptResult?.status}：${JSON.stringify(this.attemptResult?.body)}`,
    );
    const message = this.attemptResult?.body.message ?? '';
    assert.ok(message.includes(fragment), `文案应含「${fragment}」，实际：${message}`);
  },
);

When('禁用该员工', async function (this: FleexWorld) {
  const res = await this.client.setEmployeeStatus(this.wp01fEmployeeId!, 'DISABLED');
  mustOk(res, '禁用员工');
});

When('启用该员工', async function (this: FleexWorld) {
  const res = await this.client.setEmployeeStatus(this.wp01fEmployeeId!, 'ENABLED');
  mustOk(res, '启用员工');
});

Then(
  '员工回读状态为 {string}',
  async function (this: FleexWorld, status: string) {
    const res = await this.client.getEmployee(this.wp01fEmployeeId!);
    mustOk(res, '回读员工状态');
    assert.equal((res.body.data as any)?.status, status);
  },
);

// ------------------------------------------------------------ TC-WP01-012 软删腿

When('OMP 软删客户 {string}', async function (this: FleexWorld, alias: string) {
  const res = await this.client.ompDeleteCustomer(this.wp01fCustomers[alias]);
  mustOk(res, '软删客户');
  this.wp01fDeleteView = res.body.data;
});

Then(
  '删除响应与详情回读的 deleted 均为真且代码与删除前一致',
  async function (this: FleexWorld) {
    const alias = Object.keys(this.wp01fCustomers).pop()!;
    assert.equal(this.wp01fDeleteView?.deleted, true);
    assert.equal(this.wp01fDeleteView?.code, this.wp01fCustomerCodes[alias]);
    const res = await this.client.getCustomer(this.wp01fCustomers[alias]);
    mustOk(res, '回读软删客户');
    assert.equal((res.body.data as any)?.deleted, true);
  },
);

Then(
  '客户业务列表不含客户 {string}',
  async function (this: FleexWorld, alias: string) {
    const res = await this.client.listCustomers();
    mustOk(res, '读客户业务列表');
    const rows = (res.body.data?.content ?? res.body.data ?? []) as any[];
    assert.ok(
      !rows.some((r) => r.id === this.wp01fCustomers[alias]),
      '软删客户不得出现在业务列表',
    );
  },
);

When('软删后新建另一客户', async function (this: FleexWorld) {
  const adminAccount = uniq('wp01fadm2');
  const res = await this.client.createCustomer({
    name: `WP01F 软删后新客户-${RUN}`,
    adminAccount,
    adminPassword: DEMO_CREDENTIALS.omsPassword,
    email: `${adminAccount}@example.com`,
    phone: '13900000000',
    overseasWarehouseCustomer: true,
    usableWarehouseIds: [WH],
  });
  mustOk(res, '软删后建新客户');
  this.wp01fNewCustomerCode = (res.body.data as any).code as string;
});

Then('新客户代码与被删客户代码不同', function (this: FleexWorld) {
  const alias = Object.keys(this.wp01fCustomerCodes).pop()!;
  assert.ok(this.wp01fNewCustomerCode, '新客户代码应已记录');
  assert.notEqual(this.wp01fNewCustomerCode, this.wp01fCustomerCodes[alias]);
});

When('再次软删客户 {string}', async function (this: FleexWorld, alias: string) {
  const res = await this.client.ompDeleteCustomer(this.wp01fCustomers[alias]);
  mustOk(res, '重复软删客户');
  this.wp01fDeleteView = res.body.data;
});

Then('删除响应 deleted 仍为真（幂等）', function (this: FleexWorld) {
  assert.equal(this.wp01fDeleteView?.deleted, true);
});

// ------------------------------------------------------------ TC-WP01-015 审计腿（REST 查询）

async function auditQuery(world: FleexWorld, params: Record<string, string | number>) {
  const res = await world.client.listAuditLogs(params);
  mustOk(res, `审计查询 ${JSON.stringify(params)}`);
  return res.body.data as any;
}

Then(
  '审计查询按动作 {string} 与客户 {string} 命中恰 {int} 条且对象类型为 {string}',
  { timeout: 90_000 },
  async function (
    this: FleexWorld,
    action: string,
    alias: string,
    total: number,
    targetType: string,
  ) {
    const page = await auditQuery(this, {
      action,
      targetId: this.wp01fCustomers[alias],
    });
    assert.equal(page.total, total, `审计命中数实际 ${page.total}`);
    assert.equal(page.items?.[0]?.action, action);
    assert.equal(page.items?.[0]?.targetType, targetType);
    assert.ok(page.items?.[0]?.actorAccount, '审计条目应带操作者账号');
  },
);

When(
  '把补转客户 {string} 激活并为其设置一笔已过期的授信后执行授信到期清零',
  async function (this: FleexWorld, alias: string) {
    const id = this.wp01fCustomers[alias];
    mustOk(await this.client.setCustomerStatus(id, 'ACTIVE'), '激活补转客户');
    const yesterday = new Date(Date.now() - 86_400_000).toISOString().slice(0, 10);
    mustOk(
      await this.client.setCreditLimit(id, {
        currency: 'EUR',
        limitAmount: 1000,
        expiryDate: yesterday,
      }),
      '设已过期授信',
    );
    mustOk(await this.client.runCreditExpiry(), '执行授信到期清零');
  },
);

Then(
  '审计查询按客户 {string} 命中的动作集含 {string} 与 {string} 与 {string}',
  { timeout: 90_000 },
  async function (
    this: FleexWorld,
    alias: string,
    a1: string,
    a2: string,
    a3: string,
  ) {
    const page = await auditQuery(this, {
      targetType: 'Customer',
      targetId: this.wp01fCustomers[alias],
      size: 200,
    });
    const actions = ((page.items ?? []) as any[]).map((i) => i.action);
    for (const action of [a1, a2, a3]) {
      assert.ok(
        actions.includes(action),
        `审计动作集应含 ${action}，实际 ${JSON.stringify(actions)}`,
      );
    }
  },
);

Then(
  '审计查询按动作 {string} 与客户 {string} 组合筛选命中的每条都同时满足两条件',
  { timeout: 90_000 },
  async function (this: FleexWorld, action: string, alias: string) {
    const page = await auditQuery(this, {
      action,
      targetType: 'Customer',
      targetId: this.wp01fCustomers[alias],
    });
    assert.ok(page.total >= 1, '组合筛选应至少命中 1 条');
    for (const item of (page.items ?? []) as any[]) {
      assert.equal(item.action, action);
      assert.equal(String(item.targetId), String(this.wp01fCustomers[alias]));
    }
    // 操作者维度再叠加：取命中条目的 actorAccount 回筛，结果集不扩大。
    const actor = (page.items as any[])[0].actorAccount as string;
    const byActor = await auditQuery(this, {
      action,
      targetId: this.wp01fCustomers[alias],
      actorAccount: actor,
    });
    assert.equal(byActor.total, page.total, '叠加真实操作者筛选不应改变命中数');
  },
);

Then(
  '审计查询以每页 {int} 条分页时总数不少于 {int} 且两页条目不重复',
  { timeout: 90_000 },
  async function (this: FleexWorld, size: number, minTotal: number) {
    const alias = Object.keys(this.wp01fCustomers).pop()!;
    const base = { targetType: 'Customer', targetId: this.wp01fCustomers[alias] };
    const p0 = await auditQuery(this, { ...base, page: 0, size });
    const p1 = await auditQuery(this, { ...base, page: 1, size });
    assert.ok(p0.total >= minTotal, `审计总数实际 ${p0.total}`);
    assert.equal((p0.items ?? []).length, size);
    assert.equal((p1.items ?? []).length, size);
    assert.notEqual(
      JSON.stringify(p0.items[0]),
      JSON.stringify(p1.items[0]),
      '分页两页首条不得重复',
    );
  },
);

Then(
  '审计查询以时间窗筛选命中既有记录且以过去终点回空页',
  { timeout: 90_000 },
  async function (this: FleexWorld) {
    const alias = Object.keys(this.wp01fCustomers).pop()!;
    const base = { targetType: 'Customer', targetId: this.wp01fCustomers[alias] };
    const wide = await auditQuery(this, {
      ...base,
      from: new Date(Date.now() - 3_600_000).toISOString(),
      to: new Date(Date.now() + 3_600_000).toISOString(),
    });
    assert.ok(wide.total >= 1, '近一小时时间窗应命中本场景审计记录');
    const past = await auditQuery(this, {
      ...base,
      to: '2000-01-01T00:00:00.000Z',
    });
    assert.equal(past.total, 0, '终点为过去的时间窗应回空页');
  },
);

Then('审计查询以不存在的动作筛选回空页', { timeout: 90_000 }, async function (this: FleexWorld) {
  const page = await auditQuery(this, { action: 'WP01F_NO_SUCH_ACTION' });
  assert.equal(page.total, 0);
  assert.deepEqual(page.items ?? [], []);
});

// ------------------------------------------------------------ 清理钩子

After({ timeout: 90_000 }, async function (this: FleexWorld) {
  // 设备信任夹具行即落即清（管理员 + 子账号，deleteTrustedDeviceFixture 按账号删夹具行）。
  for (const accountId of this.wp01fTrustedAccountIds) {
    await deleteTrustedDeviceFixture(accountId);
  }
  this.wp01fTrustedAccountIds = [];
});
