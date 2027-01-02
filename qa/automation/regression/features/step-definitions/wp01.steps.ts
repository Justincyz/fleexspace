import { Given, When, Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import type { FleexWorld } from '../support/world';
import { loadSeedEnv } from '../../../lib/seed-env';
import { DEMO_CREDENTIALS } from '../../../fixtures/scenarios';
import { loginOms, invalidateTokenCache } from '../../../lib/auth';
import {
  insertOmsRoleFixture,
  insertOmsSubAccountFixture,
  updateOmsSubAccountScope,
  deleteOmsSubAccountFixture,
  auditActionsFor,
} from '../../../lib/db';
import type { ApiResult } from '../../../lib/api-client';

/**
 * WP-01 平台地基卷 step 定义（B8 批次，TC-WP01-001~016，用例库实数 16 条）。
 *
 * 口径（与 FEATURE-MAP B8 / feature 文件头注一致）：
 * - 全转 4 条（005/007/010/013）、部分转 5 条（001/004/006/012/015）落场景；
 *   未转 7 条（002/003/008/009/011/014/016）为端点缺口，只登记不硬凑。
 * - 子账号/OMS 角色无 REST 管理面：以 lib/db 的 WP-01 夹具落库造「有这样
 *   一个子账号」，登录与全部断言走真实 REST；夹具行 After 钩子即删。
 * - 断言用相对基线与恒等式（收窄前后对照、代码互异、展开计数），
 *   不钉种子绝对量；本卷无计费金额断言（黄金数据集批准门）。
 */

const seed = loadSeedEnv();
const TENANT = seed.TENANT_ID;
const CID = seed.CUSTOMER_ID;
const CID2 = seed.CUSTOMER2_ID;
const WH = seed.WAREHOUSE_ID;
const DEVICE = seed.OMS_DEVICE_ID ?? 'dev-automation-device';

const RUN = Date.now().toString(36);
let counter = 0;
const uniq = (prefix: string) => `${prefix}${RUN}${++counter}`;
const adminAccountOf = (alias: string) => `wp01adm${RUN}${alias.charCodeAt(0)}`;

function mustOk(res: ApiResult, what: string) {
  assert.equal(
    res.status,
    200,
    `${what} HTTP ${res.status}：${JSON.stringify(res.body)}`,
  );
  assert.equal(res.body.code, '0', `${what} 业务码 ${res.body.code}`);
}

/** 隔离客户：经 OMP REST 创建（系统生成代码），返回响应 data。 */
async function createIsolatedCustomer(
  world: FleexWorld,
  alias: string,
  usableWarehouseIds: number[],
) {
  const res = await world.client.createCustomer({
    name: `WP01 隔离客户${alias}-${RUN}`,
    adminAccount: adminAccountOf(alias),
    // 管理员口令与演示口令同值：子账号夹具复制管理员哈希后，
    // 须能经 lib/auth 的 loginOms（演示口令）真实登录。
    adminPassword: DEMO_CREDENTIALS.omsPassword,
    email: `${adminAccountOf(alias)}@example.com`,
    phone: '13900000000',
    overseasWarehouseCustomer: true,
    usableWarehouseIds,
  });
  mustOk(res, `建隔离客户 ${alias}`);
  const data = res.body.data as any;
  world.wp01Customers[alias] = data.id as number;
  world.wp01CustomerCodes[alias] = data.code as string;
  return data;
}

/** 子账号夹具：角色 + 子账号 + 设备信任（lib/db WP-01 节），登记待 After 清理。 */
async function makeSubFixture(
  world: FleexWorld,
  customerId: number,
  grants: string[],
  opts?: { email?: string; phone?: string; scopeAll?: boolean },
) {
  const suffix = `${RUN}${++counter}`;
  const roleId = await insertOmsRoleFixture({
    tenantId: TENANT,
    customerId,
    name: `WP01夹具角色${suffix}`,
    permissions: grants,
  });
  const account = `wp01sub${suffix}`;
  const accountId = await insertOmsSubAccountFixture({
    tenantId: TENANT,
    customerId,
    account,
    roleId,
    email: opts?.email ?? `${account}@example.com`,
    phone: opts?.phone ?? '13900002222',
    warehouseScopeAll: opts?.scopeAll ?? true,
    warehouseIds: [],
    deviceId: DEVICE,
  });
  world.wp01Fixtures.push({ account, accountId, roleId });
  world.wp01SubAccount = account;
  world.wp01SubAccountId = accountId;
  return account;
}

// ------------------------------------------------------------ TC-WP01-001

When(
  '以全部 {int} 个 OMP 一级节点新建平台角色',
  async function (this: FleexWorld, n: number) {
    const codes = Array.from({ length: n }, (_, i) => `OMP-${i + 1}`);
    this.wp01RoleResult = await this.client.createPlatformRole({
      name: uniq('WP01全量OMP角色'),
      ompPermissions: codes,
    });
    mustOk(this.wp01RoleResult, '建 OMP 全量角色');
  },
);

When(
  '以全部 {int} 个 WMS 一级节点新建平台角色',
  async function (this: FleexWorld, n: number) {
    const codes = Array.from({ length: n }, (_, i) => `WMS-${i + 1}`);
    this.wp01RoleResult = await this.client.createPlatformRole({
      name: uniq('WP01全量WMS角色'),
      wmsPermissions: codes,
    });
    mustOk(this.wp01RoleResult, '建 WMS 全量角色');
  },
);

Then(
  '角色的 OMP 权限展开为 {int} 个节点且全部以 {string} 开头',
  function (this: FleexWorld, n: number, prefix: string) {
    const perms = (this.wp01RoleResult?.body.data?.ompPermissions ?? []) as string[];
    assert.equal(perms.length, n, `OMP 展开计数实际 ${perms.length}`);
    assert.ok(
      perms.every((p) => p.startsWith(prefix)),
      'OMP 展开集不得混入其他树的代码',
    );
  },
);

Then(
  '角色的 WMS 权限展开为 {int} 个节点且全部以 {string} 开头',
  function (this: FleexWorld, n: number, prefix: string) {
    const perms = (this.wp01RoleResult?.body.data?.wmsPermissions ?? []) as string[];
    assert.equal(perms.length, n, `WMS 展开计数实际 ${perms.length}`);
    assert.ok(
      perms.every((p) => p.startsWith(prefix)),
      'WMS 展开集不得混入其他树的代码',
    );
  },
);

When(
  '只勾选一级节点 {string} 新建平台角色',
  async function (this: FleexWorld, code: string) {
    this.wp01RoleResult = await this.client.createPlatformRole({
      name: uniq('WP01级联角色'),
      ompPermissions: [code],
    });
    mustOk(this.wp01RoleResult, '建级联角色');
  },
);

Then(
  '角色的 OMP 权限展开为 {int} 个节点',
  function (this: FleexWorld, n: number) {
    const perms = (this.wp01RoleResult?.body.data?.ompPermissions ?? []) as string[];
    assert.equal(perms.length, n, `单父级展开计数实际 ${perms.length}`);
  },
);

Then(
  '展开集包含按钮级节点 {string} 且不包含 {string}',
  function (this: FleexWorld, included: string, excluded: string) {
    const perms = (this.wp01RoleResult?.body.data?.ompPermissions ?? []) as string[];
    assert.ok(perms.includes(included), `展开集应含 ${included}`);
    assert.ok(!perms.includes(excluded), `展开集不应含兄弟树根 ${excluded}`);
  },
);

When(
  '以同一名称连续新建平台角色两次',
  async function (this: FleexWorld) {
    const name = uniq('WP01重名角色');
    mustOk(
      await this.client.createPlatformRole({ name, ompPermissions: ['OMP-1'] }),
      '首次建角色',
    );
    this.attemptResult = await this.client.createPlatformRole({
      name,
      ompPermissions: ['OMP-1'],
    });
  },
);

Then(
  '第二次创建被以 {int} 与错误码 {string} 拒绝',
  function (this: FleexWorld, status: number, code: string) {
    assert.equal(
      this.attemptResult?.status,
      status,
      `第二次创建 HTTP 实际 ${this.attemptResult?.status}：${JSON.stringify(this.attemptResult?.body)}`,
    );
    assert.equal(this.attemptResult?.body.code, code);
  },
);

// ------------------------------------------------------------ TC-WP01-004

Given(
  '隔离客户 {string} 可用种子仓与新建的第二仓',
  async function (this: FleexWorld, alias: string) {
    const code = uniq('WP01W');
    const w = await this.client.createWarehouse({
      code,
      name: `WP01 第二仓 ${code}`,
      currency: 'USD',
      timezone: 'Asia/Shanghai',
      address: '2 Auto Way',
    });
    mustOk(w, '建第二仓');
    this.wp01SecondWarehouseId = w.body.data.id as number;
    this.wp01SecondWarehouseCode = code;
    const data = await createIsolatedCustomer(this, alias, [
      WH,
      this.wp01SecondWarehouseId,
    ]);
    assert.equal(data.status, 'PENDING_ACTIVATION');
    mustOk(
      await this.client.setCustomerStatus(data.id as number, 'ACTIVE'),
      '激活隔离客户',
    );
  },
);

Given(
  '已为客户 {string} 造子账号夹具且仓库范围为全部可用仓',
  { timeout: 90_000 },
  async function (this: FleexWorld, alias: string) {
    await makeSubFixture(this, this.wp01Customers[alias], ['OMS-2.4'], {
      scopeAll: true,
    });
  },
);

When('读取子账号的会话装配', async function (this: FleexWorld) {
  const res = await this.client.omsMe(this.wp01SubAccount!);
  mustOk(res, '读子账号 /me');
  this.wp01Me = res.body.data;
});

Then(
  '会话仓库集恰为该客户的两个可用仓',
  async function (this: FleexWorld) {
    const codes = (this.wp01Me?.warehouses ?? []).map((w: any) => w.code).sort();
    // 种子仓代码经仓库列表回读（seed-env 只钉 id，不钉代码字面；无单仓详情端点）。
    const list = await this.client.empGet('/api/omp/warehouses');
    mustOk(list, '回读仓库列表');
    const rows = (list.body.data?.content ?? list.body.data ?? []) as any[];
    const seedWh = rows.find((w) => w.id === WH);
    assert.ok(seedWh, '仓库列表应含种子仓');
    const expected = [seedWh.code, this.wp01SecondWarehouseCode].sort();
    assert.deepEqual(codes, expected, `全范围仓库集实际 ${JSON.stringify(codes)}`);
    this.wp01MeBefore = this.wp01Me;
  },
);

When(
  '以夹具把子账号仓库范围收窄为仅第二仓并再次读取会话装配',
  { timeout: 90_000 },
  async function (this: FleexWorld) {
    await updateOmsSubAccountScope({
      accountId: this.wp01SubAccountId!,
      scopeAll: false,
      warehouseIds: [this.wp01SecondWarehouseId!],
    });
    const res = await this.client.omsMe(this.wp01SubAccount!);
    mustOk(res, '收窄后读 /me');
    this.wp01Me = res.body.data;
  },
);

Then(
  '会话仓库集只剩第二仓且角色权限与客户视图与收窄前一致',
  function (this: FleexWorld) {
    const codes = (this.wp01Me?.warehouses ?? []).map((w: any) => w.code);
    assert.deepEqual(codes, [this.wp01SecondWarehouseCode]);
    assert.deepEqual(
      this.wp01Me?.permissions,
      this.wp01MeBefore?.permissions,
      '收窄仓库范围不得改变角色菜单权限',
    );
    assert.deepEqual(
      this.wp01Me?.customer,
      this.wp01MeBefore?.customer,
      '收窄仓库范围不得改变客户视图',
    );
  },
);

// ------------------------------------------------- TC-WP01-005 / 006 / 007

Given(
  '已为种子客户一造子账号夹具且角色授予 {string}',
  { timeout: 90_000 },
  async function (this: FleexWorld, node: string) {
    await makeSubFixture(this, CID, [node]);
  },
);

Given(
  '已为种子客户一造子账号夹具且本人邮箱电话区别于管理员',
  { timeout: 90_000 },
  async function (this: FleexWorld) {
    const email = `wp01self${RUN}@example.com`;
    const phone = '13900001111';
    await makeSubFixture(this, CID, ['OMS-2.4'], { email, phone });
    this.wp01SubEmail = email;
    this.wp01SubPhone = phone;
  },
);

When('子账号直链请求产品库存报表', async function (this: FleexWorld) {
  this.attemptResult = await this.client.omsReportStock(this.wp01SubAccount!);
});

When('种子客户一管理员直链请求产品库存报表', async function (this: FleexWorld) {
  this.attemptResult = await this.client.omsReportStock(seed.OMS_ACCOUNT);
});

Then('请求成功', function (this: FleexWorld) {
  assert.equal(
    this.attemptResult?.status,
    200,
    `请求 HTTP 实际 ${this.attemptResult?.status}：${JSON.stringify(this.attemptResult?.body)}`,
  );
  assert.equal(this.attemptResult?.body.code, '0');
});

Then(
  '请求被以 {int} 与错误码 {string} 拒绝且原文为 {string}',
  function (this: FleexWorld, status: number, code: string, message: string) {
    assert.equal(
      this.attemptResult?.status,
      status,
      `HTTP 实际 ${this.attemptResult?.status}：${JSON.stringify(this.attemptResult?.body)}`,
    );
    assert.equal(this.attemptResult?.body.code, code);
    assert.equal(this.attemptResult?.body.message, message);
  },
);

Then(
  '请求被以 {int} 与错误码 {string} 拒绝且文案含 {string}',
  function (this: FleexWorld, status: number, code: string, fragment: string) {
    assert.equal(
      this.attemptResult?.status,
      status,
      `HTTP 实际 ${this.attemptResult?.status}：${JSON.stringify(this.attemptResult?.body)}`,
    );
    assert.equal(this.attemptResult?.body.code, code);
    const message = this.attemptResult?.body.message ?? '';
    assert.ok(message.includes(fragment), `文案应含「${fragment}」，实际：${message}`);
  },
);

Then(
  '请求被以 {int} 与错误码 {string} 拒绝',
  function (this: FleexWorld, status: number, code: string) {
    assert.equal(
      this.attemptResult?.status,
      status,
      `HTTP 实际 ${this.attemptResult?.status}：${JSON.stringify(this.attemptResult?.body)}`,
    );
    assert.equal(this.attemptResult?.body.code, code);
  },
);

When('子账号尝试创建小包出库单', async function (this: FleexWorld) {
  this.attemptResult = await this.client.createOutboundOrder(
    this.wp01SubAccount!,
    CID,
    seed.PRODUCT_ID_SKU!,
    1,
  );
});

When('子账号创建小包出库单', async function (this: FleexWorld) {
  const res = await this.client.createOutboundOrder(
    this.wp01SubAccount!,
    CID,
    seed.PRODUCT_ID_SKU!,
    1,
  );
  mustOk(res, '子账号建出库单');
  this.createdOrderId = res.body.data.id as number;
});

Then('出库单创建成功且随后被取消清理', async function (this: FleexWorld) {
  assert.ok(this.createdOrderId, '出库单 id 应已记录');
  const res = await this.client.cancelOutboundOrder(
    this.wp01SubAccount!,
    this.createdOrderId!,
  );
  mustOk(res, '取消子账号出库草稿');
});

When('读取子账号的个人中心', async function (this: FleexWorld) {
  const res = await this.client.omsProfile(this.wp01SubAccount!);
  mustOk(res, '读子账号个人中心');
  this.wp01Profile = res.body.data;
});

Then('回显的是子账号本人的邮箱与电话', function (this: FleexWorld) {
  assert.equal(this.wp01Profile?.account, this.wp01SubAccount);
  assert.equal(this.wp01Profile?.email, this.wp01SubEmail);
  assert.equal(this.wp01Profile?.phone, this.wp01SubPhone);
});

When('读取种子客户一管理员的个人中心', async function (this: FleexWorld) {
  const res = await this.client.omsProfile(seed.OMS_ACCOUNT);
  mustOk(res, '读管理员个人中心');
  this.wp01Profile = res.body.data;
});

Then(
  '回显的是管理员本人的邮箱与电话且与子账号的不同',
  function (this: FleexWorld) {
    // 种子契约口径（DevSeedRunner / dev-demo-dataset）：管理员账号本人联系方式。
    assert.equal(this.wp01Profile?.email, 'devcust@example.com');
    assert.equal(this.wp01Profile?.phone, '18900000001');
    assert.notEqual(this.wp01Profile?.email, this.wp01SubEmail);
    assert.notEqual(this.wp01Profile?.phone, this.wp01SubPhone);
  },
);

// ------------------------------------------------------------ TC-WP01-010

Given('种子客户二处于启用状态且已登录', async function (this: FleexWorld) {
  const before = await this.client.getCustomer(CID2);
  mustOk(before, '读客户二');
  if (before.body.data?.status !== 'ACTIVE') {
    mustOk(await this.client.setCustomerStatus(CID2, 'ACTIVE'), '恢复客户二启用');
    invalidateTokenCache();
  }
  this.wp01RawToken = (await loginOms(seed.OMS_ACCOUNT2)).token;
});

When('在 OMP 停用种子客户二', async function (this: FleexWorld) {
  mustOk(await this.client.setCustomerStatus(CID2, 'DISABLED'), '停用客户二');
  this.wp01Customer2Disabled = true;
});

Then(
  '停用前签发的令牌调用会话装配被以 {int} 与错误码 {string} 拒绝且原文为 {string}',
  async function (
    this: FleexWorld,
    status: number,
    code: string,
    message: string,
  ) {
    // 用例口径（TC-WP01-010）：已登录会话刷新即失效「且须有明确提示」
    // （领星原行为为静默掉线无提示，属缺陷，复刻侧已修正）——实测旧令牌
    // /me 回 403 ACCOUNT_DISABLED + 停用原文，会话不可用且提示明确，
    // 按用例语义钉死此三元组（非 401 静默失效）。
    const res = await this.client.omsMeWithToken(this.wp01RawToken!);
    assert.equal(
      res.status,
      status,
      `旧令牌 /me HTTP 实际 ${res.status}：${JSON.stringify(res.body)}`,
    );
    assert.equal(res.body.code, code);
    assert.equal(res.body.message, message);
  },
);

Then(
  '以正确密码登录种子客户二被以 {int} 与错误码 {string} 拒绝且原文为 {string}',
  async function (this: FleexWorld, status: number, code: string, message: string) {
    this.wp01LoginAttempt = await this.client.omsLoginRaw(
      seed.OMS_ACCOUNT2,
      DEMO_CREDENTIALS.omsPassword,
      DEVICE,
    );
    assert.equal(this.wp01LoginAttempt.status, status);
    assert.equal(this.wp01LoginAttempt.body.code, code);
    assert.equal(this.wp01LoginAttempt.body.message, message);
  },
);

Then(
  '以错误密码登录种子客户二只报 {int} 与错误码 {string} 不泄露停用状态',
  async function (this: FleexWorld, status: number, code: string) {
    const res = await this.client.omsLoginRaw(
      seed.OMS_ACCOUNT2,
      'Wrong#12345',
      DEVICE,
    );
    assert.equal(res.status, status);
    assert.equal(res.body.code, code);
    assert.ok(
      !(res.body.message ?? '').includes('停用'),
      `错密响应不得泄露停用状态，实际：${res.body.message}`,
    );
  },
);

Given('隔离客户 {string} 刚创建', async function (this: FleexWorld, alias: string) {
  const data = await createIsolatedCustomer(this, alias, [WH]);
  assert.equal(data.status, 'PENDING_ACTIVATION', '新建客户应为待激活');
});

When(
  '尝试把客户 {string} 直接停用',
  async function (this: FleexWorld, alias: string) {
    this.attemptResult = await this.client.setCustomerStatus(
      this.wp01Customers[alias],
      'DISABLED',
    );
  },
);

When(
  '依次把客户 {string} 激活、停用、再激活',
  async function (this: FleexWorld, alias: string) {
    const id = this.wp01Customers[alias];
    for (const target of ['ACTIVE', 'DISABLED', 'ACTIVE'] as const) {
      mustOk(await this.client.setCustomerStatus(id, target), `流转到 ${target}`);
      const now = await this.client.getCustomer(id);
      mustOk(now, '回读客户状态');
      assert.equal(now.body.data?.status, target, `流转后状态应为 ${target}`);
    }
  },
);

Then(
  '每次流转后客户 {string} 的状态与目标一致',
  async function (this: FleexWorld, alias: string) {
    const now = await this.client.getCustomer(this.wp01Customers[alias]);
    mustOk(now, '终态回读');
    assert.equal(now.body.data?.status, 'ACTIVE');
  },
);

// ------------------------------------------------------------ TC-WP01-012

Given(
  '隔离客户 {string} 与 {string} 先后创建',
  async function (this: FleexWorld, a: string, b: string) {
    await createIsolatedCustomer(this, a, [WH]);
    await createIsolatedCustomer(this, b, [WH]);
  },
);

Then('两客户的系统生成代码互不相同', function (this: FleexWorld) {
  const codes = Object.values(this.wp01CustomerCodes);
  assert.equal(codes.length, 2);
  assert.notEqual(codes[0], codes[1], '系统生成代码必须互异');
  for (const code of codes) {
    assert.match(code, /^5PAE\d+$/, `代码形态应为系统生成序：${code}`);
  }
});

When(
  '以客户 {string} 的管理员账号再建客户',
  async function (this: FleexWorld, alias: string) {
    this.attemptResult = await this.client.createCustomer({
      name: `WP01 重复管理员客户-${RUN}`,
      adminAccount: adminAccountOf(alias),
      adminPassword: 'Wp01!23456',
      email: `dup${RUN}@example.com`,
      phone: '13900000000',
      overseasWarehouseCustomer: true,
      usableWarehouseIds: [WH],
    });
  },
);

// ------------------------------------------------------------ TC-WP01-013

Given(
  '新建币种为 EUR 的仓库且隔离客户 {string} 可用该仓',
  async function (this: FleexWorld, alias: string) {
    const code = uniq('WP01EUR');
    const w = await this.client.createWarehouse({
      code,
      name: `WP01 EUR 仓 ${code}`,
      currency: 'EUR',
      timezone: 'Europe/Berlin',
      address: '3 Auto Way',
    });
    mustOk(w, '建 EUR 仓');
    assert.equal(w.body.data?.currency, 'EUR', '仓库币种应原生落 EUR');
    this.wp01EurWarehouseId = w.body.data.id as number;
    const data = await createIsolatedCustomer(this, alias, [
      this.wp01EurWarehouseId,
    ]);
    mustOk(
      await this.client.setCustomerStatus(data.id as number, 'ACTIVE'),
      '激活 EUR 客户',
    );
  },
);

When(
  '为客户 {string} 设置 EUR 授信行',
  async function (this: FleexWorld, alias: string) {
    const res = await this.client.setCreditLimit(this.wp01Customers[alias], {
      currency: 'EUR',
      limitAmount: 5000,
      expiryDate: '2027-12-31',
    });
    mustOk(res, '设 EUR 授信行');
  },
);

Then(
  '客户 {string} 的授信矩阵含币种为 {string} 的行',
  async function (this: FleexWorld, alias: string, currency: string) {
    const res = await this.client.getCreditLimits(this.wp01Customers[alias]);
    mustOk(res, '读授信矩阵');
    const rows = (res.body.data ?? []) as any[];
    // 只断言行存在性与币种（金额数值不断言——黄金数据集批准门）。
    assert.ok(
      rows.some((r) => r.currency === currency),
      `授信矩阵应含 ${currency} 行，实际 ${JSON.stringify(rows.map((r) => r.currency))}`,
    );
  },
);

When(
  '为客户 {string} 在该 EUR 仓新建 EUR 报价方案并审核通过',
  async function (this: FleexWorld, alias: string) {
    const code = uniq('WP01PLAN');
    const created = await this.client.createPricingPlan({
      code,
      name: `WP01 EUR 方案 ${code}`,
      type: 'RECEIVABLE',
      customerId: this.wp01Customers[alias],
      warehouseId: this.wp01EurWarehouseId!,
      currency: 'EUR',
      // 相对日期（QA177）：须今日生效，禁止写死日历日期跨年过期。
      validFrom: new Date(Date.now() - 365 * 86400000).toISOString().slice(0, 10),
      validTo: new Date(Date.now() + 1825 * 86400000).toISOString().slice(0, 10),
    });
    mustOk(created, '建 EUR 方案');
    const approved = await this.client.approvePricingPlan(
      created.body.data.id as number,
    );
    mustOk(approved, '审核 EUR 方案');
    this.wp01Plan = approved.body.data;
  },
);

Then(
  '方案状态为 {string} 且币种为 {string}',
  function (this: FleexWorld, status: string, currency: string) {
    assert.equal(this.wp01Plan?.status, status);
    assert.equal(this.wp01Plan?.currency, currency);
  },
);

// ------------------------------------------------------------ TC-WP01-015

Then(
  '操作日志中存在客户 {string} 的 {string} 记录',
  { timeout: 90_000 },
  async function (this: FleexWorld, alias: string, action: string) {
    const actions = await auditActionsFor(
      TENANT,
      'Customer',
      this.wp01Customers[alias],
    );
    assert.ok(
      actions.includes(action),
      `操作日志应含 ${action}，实际 ${JSON.stringify(actions)}`,
    );
  },
);

When(
  '把客户 {string} 激活并为其设置一笔已过期的授信后执行授信到期清零',
  { timeout: 90_000 },
  async function (this: FleexWorld, alias: string) {
    const id = this.wp01Customers[alias];
    mustOk(await this.client.setCustomerStatus(id, 'ACTIVE'), '激活客户');
    const yesterday = new Date(Date.now() - 86_400_000)
      .toISOString()
      .slice(0, 10);
    const set = await this.client.setCreditLimit(id, {
      currency: 'EUR',
      limitAmount: 1000,
      expiryDate: yesterday,
    });
    mustOk(set, '设已过期授信');
    mustOk(await this.client.runCreditExpiry(), '执行授信到期清零');
  },
);

Then(
  '操作日志中存在客户 {string} 的 {string} 与 {string} 与 {string} 记录',
  { timeout: 90_000 },
  async function (
    this: FleexWorld,
    alias: string,
    a1: string,
    a2: string,
    a3: string,
  ) {
    const actions = await auditActionsFor(
      TENANT,
      'Customer',
      this.wp01Customers[alias],
    );
    for (const action of [a1, a2, a3]) {
      assert.ok(
        actions.includes(action),
        `操作日志应含 ${action}，实际 ${JSON.stringify(actions)}`,
      );
    }
  },
);

// ------------------------------------------------------------ 清理钩子

After({ timeout: 90_000 }, async function (this: FleexWorld) {
  // 种子客户二停用腿：无论场景成败都恢复 ACTIVE 并失效令牌缓存（wp06 同纪律）。
  if (this.wp01Customer2Disabled) {
    await this.client.setCustomerStatus(CID2, 'ACTIVE');
    invalidateTokenCache();
    this.wp01Customer2Disabled = false;
  }
  // 子账号夹具行即落即清（设备信任/范围/账号/角色权限/角色）。
  for (const fx of this.wp01Fixtures) {
    await deleteOmsSubAccountFixture({
      accountId: fx.accountId,
      roleId: fx.roleId,
    });
  }
  this.wp01Fixtures = [];
});
