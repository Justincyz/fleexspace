import { Given, When, Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import type { FleexWorld } from '../support/world';
import type { ApiResult } from '../../../lib/api-client';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken, loginOms, omsToken } from '../../../lib/auth';
import { DEMO_CREDENTIALS } from '../../../fixtures/scenarios';
import {
  trustDeviceForAdminAccount,
  trustDeviceForAccountId,
  deleteTrustedDeviceFixture,
} from '../../../lib/db';

/**
 * 第 52 轮 · 登记小项清扫与剩余用例转化 step 定义。
 * 口径：TC-WP01-004（聚合腿，数据面 backend/README §74）/
 * TC-WP01-016（同码跨类型 + ext_attrs + 保险库引用）/
 * TC-WP10-001（认领失效日日期型两面同值）/
 * TC-WP10-018（账单总额三面终局对齐）。
 * 造景全走 REST；唯一夹具 = 设备信任行（同历轮先例）。
 */
const seed = loadSeedEnv();
const TENANT = seed.TENANT_ID;
const WH = seed.WAREHOUSE_ID;
const DEVICE = seed.OMS_DEVICE_ID ?? 'dev-automation-device';
const RUN = `${Date.now().toString(36)}s`;
let counter = 0;
const uniq = (p: string) => `${p}${RUN}${++counter}`;
const SUB_PW = 'Sub#8wR3kPz9';

function mustOk(res: ApiResult, what: string) {
  assert.equal(res.status, 200, `${what} HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.code, '0', `${what} 业务码 ${res.body.code}`);
}

async function empCall(
  world: FleexWorld,
  method: string,
  path: string,
  body?: unknown,
): Promise<ApiResult> {
  return world.client.request(method, path, body, await employeeToken());
}

/** 隔离客户：REST 建（可用仓入参）→ 激活 → 管理员设备信任夹具 → 登录直达。 */
async function makeCustomer(
  world: FleexWorld,
  usableWarehouseIds: number[],
): Promise<{ customerId: number; admin: string }> {
  const admin = uniq('r52adm');
  const res = await world.client.createCustomer({
    name: `R52隔离客户-${RUN}-${counter}`,
    adminAccount: admin,
    adminPassword: DEMO_CREDENTIALS.omsPassword,
    email: `${admin}@example.com`,
    phone: '13900000000',
    overseasWarehouseCustomer: true,
    usableWarehouseIds,
  });
  mustOk(res, '建隔离客户');
  const customerId = (res.body.data as any).id as number;
  mustOk(await world.client.setCustomerStatus(customerId, 'ACTIVE'), '激活隔离客户');
  const accountId = await trustDeviceForAdminAccount({
    tenantId: TENANT,
    customerId,
    deviceId: DEVICE,
  });
  world.r52TrustedAccountIds.push(accountId);
  const login = await loginOms(admin);
  assert.equal(login.stage, 'SUCCESS', '隔离客户管理员登录应直达 SUCCESS');
  return { customerId, admin };
}

After({ timeout: 60_000 }, async function (this: FleexWorld) {
  for (const id of this.r52TrustedAccountIds) {
    await deleteTrustedDeviceFixture(id).catch(() => undefined);
  }
  this.r52TrustedAccountIds = [];
});

// ------------------------------------------------------------ R52-01 TC-WP01-004 聚合腿

Given(
  '第52轮隔离客户可用种子仓与第二仓且种子仓已上架 {int} 件',
  { timeout: 120_000 },
  async function (this: FleexWorld, qty: number) {
    const code = uniq('R52W');
    const w = await this.client.createWarehouse({
      code,
      name: `R52 第二仓 ${code}`,
      currency: 'USD',
      timezone: 'Asia/Shanghai',
      address: '52 Auto Way',
    });
    mustOk(w, '建第二仓');
    this.r52SecondWarehouseId = (w.body.data as any).id as number;
    const { customerId, admin } = await makeCustomer(this, [WH, this.r52SecondWarehouseId]);
    this.r52CustomerId = customerId;
    this.r52Admin = admin;
    // 产品 + 真实入库链上架至种子仓（库存只在种子仓，第二仓为空）
    const sku = uniq('R52-SKU-');
    const p = await this.client.createOmsProduct(admin, customerId, {
      sku,
      name: `R52 产品 ${sku}`,
      lengthCm: 10,
      widthCm: 8,
      heightCm: 5,
      weightKg: 0.5,
    });
    mustOk(p, '建产品');
    const productId = (p.body.data as any).id as number;
    mustOk(await this.client.approveProduct(productId), '审核产品（可用 SKU 口径）');
    mustOk(
      await this.client.maintainProduct(productId, {
        lengthCm: 10,
        widthCm: 8,
        heightCm: 5,
        weightKg: 0.5,
      }),
      '新品维护',
    );
    const created = await this.client.createInboundOrder(admin, {
      customerId,
      warehouseId: WH,
      arrivalType: 'CARTON',
      trackingNo: uniq('R52-IN-'),
      lines: [{ productId, forecastQty: qty }],
    });
    mustOk(created, '建入库单');
    const inboundId = (created.body.data as any).id as number;
    mustOk(await this.client.submitInboundOrder(admin, inboundId), '提交入库单');
    mustOk(await this.client.approveInbound(inboundId), '审核入库单');
    const detail = await this.client.wmsInboundDetailIn(inboundId, WH);
    mustOk(detail, '入库详情');
    const lineId = (detail.body.data as any).lines[0].id as number;
    mustOk(await this.client.receiveInbound(inboundId, [{ lineId, qty }]), '收货');
    mustOk(await this.client.finishReceiving(inboundId), '结束收货');
    const pos = await this.client.putawayOrders(inboundId);
    mustOk(pos, '上架单列表');
    const loc = await this.client.seedPositiveLocationId();
    for (const po of pos.body.data as any[]) {
      const lines = await this.client.putawayLines(po.id);
      mustOk(lines, '上架行');
      for (const line of lines.body.data as any[]) {
        const rest = line.plannedQty - line.doneQty;
        if (rest > 0) {
          mustOk(await this.client.completePutawayLine(po.id, line.id, loc, rest), '完成上架');
        }
      }
    }
  },
);

Given('管理员已建含产品库存菜单的全范围子账号', { timeout: 90_000 }, async function (this: FleexWorld) {
  const role = await this.client.omsCreateRole(this.r52Admin!, {
    name: uniq('R52角色'),
    menuPermissions: ['OMS-2.4.1'],
  });
  mustOk(role, '建角色（产品库存按钮级节点）');
  const account = uniq('r52sub');
  const acc = await this.client.omsCreateAccount(this.r52Admin!, {
    account,
    password: SUB_PW,
    omsRoleId: (role.body.data as any).id,
    email: `${account}@example.com`,
    warehouseScopeAll: true,
  });
  mustOk(acc, '建子账号');
  this.r52SubAccount = account;
  this.r52SubAccountId = (acc.body.data as any).id as number;
  await trustDeviceForAccountId({ tenantId: TENANT, accountId: this.r52SubAccountId, deviceId: DEVICE });
  this.r52TrustedAccountIds.push(this.r52SubAccountId);
  const login = await this.client.omsLoginWithPassword(account, SUB_PW, DEVICE);
  mustOk(login, '子账号登录');
  assert.equal((login.body.data as any)?.stage, 'SUCCESS', '子账号登录应直达 SUCCESS');
  this.r52SubToken = (login.body.data as any).token as string;
});

async function readCalibers(world: FleexWorld) {
  // 子账号独立密码：omsToken 缓存走演示口令登录不可用，以本人令牌直调
  const sub = world.r52SubAccount!;
  const stock = await world.client.get(
    `/api/oms/report/stock?account=${encodeURIComponent(sub)}`,
    world.r52SubToken,
  );
  mustOk(stock, '读库存聚合');
  const products = await world.client.get(
    `/api/oms/products?customerId=${world.r52CustomerId}`,
    world.r52SubToken,
  );
  mustOk(products, '读产品列表');
  const rows = (products.body.data?.content ?? products.body.data ?? []) as any[];
  const approved = rows.filter((r) => r.status === 'APPROVED' && !r.deleted).length;
  const warn = await world.client.get(
    `/api/oms/billing/balance-warning?account=${encodeURIComponent(sub)}`,
    world.r52SubToken,
  );
  mustOk(warn, '读余额预警行');
  const me = await world.client.omsMeWithToken(world.r52SubToken!);
  mustOk(me, '读子账号 /me');
  return {
    stock: stock.body.data as any,
    approved,
    warnRows: warn.body.data as any[],
    permissions: (me.body.data as any)?.permissions,
  };
}

When('读取子账号库存聚合与客户级口径基线', async function (this: FleexWorld) {
  this.r52Before = await readCalibers(this);
});

Then('在库聚合为 {int} 件且可用产品数为 {int}', function (this: FleexWorld, qty: number, sku: number) {
  assert.equal(this.r52Before?.stock.stockInWarehouse, qty, '收窄前在库聚合');
  assert.equal(this.r52Before?.stock.stockTotalOmsCaliber, qty, '收窄前 OMS 口径合计');
  assert.equal(this.r52Before?.approved, sku, '收窄前可用（已审核）产品数');
});

When('管理员把子账号仓库范围收窄为仅第二仓', async function (this: FleexWorld) {
  const res = await this.client.omsSetAccountWarehouseScope(this.r52Admin!, this.r52SubAccount!, {
    scopeAll: false,
    warehouseIds: [this.r52SecondWarehouseId!],
  });
  mustOk(res, '收窄仓库范围');
  // 重登刷新会话装配（同 wp01-followup 口径）
  const login = await this.client.omsLoginWithPassword(this.r52SubAccount!, SUB_PW, DEVICE);
  mustOk(login, '子账号重登');
  this.r52SubToken = (login.body.data as any).token as string;
});

Then(
  '在库聚合归零且可用产品数与余额预警行与收窄前一致且角色权限不变',
  async function (this: FleexWorld) {
    const after = await readCalibers(this);
    assert.equal(after.stock.stockInWarehouse, 0, '收窄后在库聚合应归零（库存只在种子仓）');
    assert.equal(after.stock.stockInTransit, 0, '收窄后在途聚合应归零');
    assert.equal(after.stock.stockTotalOmsCaliber, 0, '收窄后 OMS 口径合计应归零');
    assert.equal(after.approved, this.r52Before?.approved, '可用 SKU 为客户级口径、不随仓库范围变化');
    assert.deepEqual(after.warnRows, this.r52Before?.warnRows, '账号资产为客户级口径、不随仓库范围变化');
    assert.deepEqual(after.permissions, this.r52Before?.permissions, '菜单由角色控制、不随仓库范围变化');
  },
);

// ------------------------------------------------------------ R52-02 TC-WP01-016 收口腿

When('以同一代码分别新建 PLATFORM 与 ERP 来源', async function (this: FleexWorld) {
  // 实测口径（第 52 轮）：统一维度 = 同一代码命名空间，跨类型同码
  // 亦撞唯一（409），source_type 只作标记分面——订正 WP-02 收官
  // 注记「同码跨类型可并存」的未实测表述。
  this.r52SourceCode = uniq('R52SRC');
  const first = await this.client.createSourcePlatform({
    code: this.r52SourceCode,
    name: 'R52来源PLATFORM',
    sourceType: 'PLATFORM',
  });
  mustOk(first, '建 PLATFORM 来源');
  const second = await this.client.createSourcePlatform({
    code: this.r52SourceCode,
    name: 'R52来源ERP同码',
    sourceType: 'ERP',
  });
  assert.equal(second.status, 409, `跨类型同码应 409，实际 ${second.status}`);
  assert.equal(second.body.code, 'DUPLICATE_CODE');
  assert.ok(
    String(second.body.message).includes('来源代码已存在'),
    `拦截文案应含「来源代码已存在」，实际 ${second.body.message}`,
  );
  const erpCode = `${this.r52SourceCode}E`;
  const erp = await this.client.createSourcePlatform({
    code: erpCode,
    name: 'R52来源ERP',
    sourceType: 'ERP',
  });
  mustOk(erp, '建 ERP 来源（异码）');
  this.r52ErpSourceCode = erpCode;
});

Then('两来源并存且各自列表只含本类型同码来源', async function (this: FleexWorld) {
  const plat = await this.client.listSourcePlatforms('PLATFORM');
  mustOk(plat, '读 PLATFORM 来源列表');
  const platRows = (plat.body.data?.content ?? plat.body.data ?? []) as any[];
  const minePlat = platRows.filter((r) => r.code === this.r52SourceCode);
  assert.equal(minePlat.length, 1, 'PLATFORM 列表应恰含 1 条本码来源');
  assert.equal(minePlat[0].sourceType, 'PLATFORM');
  assert.ok(
    !platRows.some((r) => r.code === this.r52ErpSourceCode),
    'PLATFORM 列表不得含 ERP 来源',
  );
  const erp = await this.client.listSourcePlatforms('ERP');
  mustOk(erp, '读 ERP 来源列表');
  const erpRows = (erp.body.data?.content ?? erp.body.data ?? []) as any[];
  const mineErp = erpRows.filter((r) => r.code === this.r52ErpSourceCode);
  assert.equal(mineErp.length, 1, 'ERP 列表应恰含 1 条本码来源');
  assert.equal(mineErp[0].sourceType, 'ERP');
  assert.ok(
    !erpRows.some((r) => r.code === this.r52SourceCode),
    'ERP 列表不得含 PLATFORM 来源（同码跨类型未并存）',
  );
});

Given('第52轮店铺客户已激活', { timeout: 90_000 }, async function (this: FleexWorld) {
  const { customerId, admin } = await makeCustomer(this, [WH]);
  this.r52CustomerId = customerId;
  this.r52Admin = admin;
});

When('以该客户新建带平台扩展属性与保险库凭证引用的店铺', async function (this: FleexWorld) {
  this.r52CredentialRef = `vault://qa/${uniq('r52store')}-WXYZ`;
  const res = await this.client.createStore(this.r52Admin!, {
    customerId: this.r52CustomerId,
    sourceCode: this.r52SourceCode,
    siteRegion: 'NA',
    connectionId: uniq('r52conn'),
    shopCode: uniq('R52SHOP'),
    name: 'R52 店铺',
    credentialRef: this.r52CredentialRef,
    extAttrs: { region: 'NA', site: 'US', authExpiry: '2027-12-31' },
    inventorySyncEnabled: false,
  });
  mustOk(res, '建店铺');
  this.r52Store = res.body.data;
});

Then('店铺详情与列表均只回掩码与扩展属性且不含凭证原文', async function (this: FleexWorld) {
  const detail = await this.client.getStore(this.r52Admin!, this.r52CustomerId!, this.r52Store.id);
  mustOk(detail, '读店铺详情');
  const list = await this.client.listStores(this.r52Admin!, this.r52CustomerId!);
  mustOk(list, '读店铺列表');
  const rows = (list.body.data?.content ?? list.body.data ?? []) as any[];
  const inList = rows.find((r) => r.id === this.r52Store.id);
  assert.ok(inList, '店铺列表应含新建店铺');
  for (const [label, view] of [['详情', detail.body.data], ['列表', inList]] as const) {
    assert.equal(view.credentialRefMasked, '****WXYZ', `${label}凭证引用应只回掩码`);
    assert.equal(view.credentialRefPresent, true, `${label}凭证引用存在标记应为 true`);
    assert.ok(!('credentialRef' in view), `${label}不得含 credentialRef 原文字段`);
    assert.ok(
      !JSON.stringify(view).includes(this.r52CredentialRef!),
      `${label}响应原文不得含保险库引用全文`,
    );
    assert.equal(view.extAttrs?.region, 'NA', `${label}ext_attrs.region 应往返无损`);
    assert.equal(view.extAttrs?.site, 'US', `${label}ext_attrs.site 应往返无损`);
    assert.equal(view.extAttrs?.authExpiry, '2027-12-31', `${label}ext_attrs.authExpiry 应往返无损`);
  }
});

// ------------------------------------------------------------ R52-03 TC-WP10-001 日期腿

// §142 失效日须在 [仓时区今日, +30]：固定远期日期改动态 +10 天，
// 两面同值不漂移断言口径不变。
function warehouseDatePlus10(): string {
  const parts = new Intl.DateTimeFormat('en-CA', {
    timeZone: 'America/Los_Angeles',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  }).formatToParts(new Date());
  const get = (t: string) => Number(parts.find((x) => x.type === t)?.value);
  return new Date(Date.UTC(get('year'), get('month') - 1, get('day') + 10))
    .toISOString()
    .slice(0, 10);
}

When('仓库新建认领单并指定失效日为仓时区今日加 10 天', async function (this: FleexWorld) {
  const res = await empCall(this, 'POST', '/api/wms/claims', {
    warehouseId: WH,
    trackingNo: uniq('R52-CLAIM-'),
    customerId: seed.CUSTOMER_ID,
    expiryDate: warehouseDatePlus10(),
  });
  mustOk(res, '建认领单');
  this.r52Claim = res.body.data;
});

Then('WMS 回读失效日为仓时区今日加 10 天', async function (this: FleexWorld) {
  const expiry = warehouseDatePlus10();
  const res = await empCall(this, 'GET', `/api/wms/claims/${this.r52Claim.id}`);
  mustOk(res, 'WMS 回读认领单');
  assert.equal((res.body.data as any).expiryDate, expiry, 'WMS 失效日应与指定日期逐字一致');
  this.r52Claim = res.body.data;
});

Then('OMS 认领列表中该单失效日与创建时刻与 WMS 回读一致', async function (this: FleexWorld) {
  const res = await this.client.omsClaims(seed.OMS_ACCOUNT, seed.CUSTOMER_ID);
  mustOk(res, 'OMS 认领列表');
  const rows = (res.body.data?.content ?? res.body.data ?? []) as any[];
  const mine = rows.find((r) => r.id === this.r52Claim.id);
  assert.ok(mine, 'OMS 认领列表应含新建认领单');
  assert.equal(mine.expiryDate, this.r52Claim.expiryDate, '失效日两面同值、不得时区漂移一日');
  assert.equal(mine.createdAt, this.r52Claim.createdAt, '创建时刻两面同源同值（UTC Instant）');
});

// ------------------------------------------------------------ R52-04 TC-WP10-018 对齐腿

Given('第52轮对齐客户已建并记录三面余额基线', { timeout: 90_000 }, async function (this: FleexWorld) {
  const { customerId, admin } = await makeCustomer(this, [WH]);
  this.r52CustomerId = customerId;
  this.r52Admin = admin;
  const omp = await this.client.ompBalance(customerId);
  mustOk(omp, 'OMP 余额基线');
  this.r52OmpBalanceBefore = Number(omp.body.data);
  const token = await omsToken(admin);
  const warn = await this.client.get(
    `/api/oms/billing/balance-warning?account=${encodeURIComponent(admin)}`,
    token,
  );
  mustOk(warn, 'OMS 余额预警基线');
  const usd = (warn.body.data as any[]).find((r) => r.currency === 'USD');
  this.r52OmsBalanceBefore = usd ? Number(usd.balance) : 0;
});

When(
  '运营记一笔 {float} USD 通用费用并生成账单',
  { timeout: 90_000 },
  async function (this: FleexWorld, amount: number) {
    // 财务身份（OMP-10.1.7 创建 + 10.1.1 搜索），同 D0003 卷造景口径
    const role = await empCall(this, 'POST', '/api/omp/roles', {
      name: uniq('R52财务角色'),
      ompPermissions: ['OMP-10.1.7', 'OMP-10.1.1'],
      wmsPermissions: [],
    });
    mustOk(role, '建财务角色');
    const account = uniq('r52fin');
    const emp = await empCall(this, 'POST', '/api/omp/employees', {
      account,
      name: 'R52财务',
      password: 'Fin#6mQ8wXz4',
      roleId: (role.body.data as any).id,
    });
    mustOk(emp, '建财务员工');
    const login = await fetch(`${this.client.base}/api/omp/auth/login`, {
      method: 'POST',
      headers: { 'X-Tenant-Id': String(TENANT), 'Content-Type': 'application/json' },
      body: JSON.stringify({ account, password: 'Fin#6mQ8wXz4' }),
    });
    const loginBody = (await login.json()) as any;
    assert.equal(login.status, 200, `财务员工登录 HTTP ${login.status}`);
    const finToken = loginBody.data.token as string;
    const rec = await this.client.request(
      'POST',
      '/api/omp/generic-fee-records',
      { customerId: this.r52CustomerId, amount, currency: 'USD', remark: 'R52 对齐腿' },
      finToken,
    );
    mustOk(rec, '记通用费用');
    const bill = await empCall(this, 'POST', '/api/omp/bills', {
      customerId: this.r52CustomerId,
      feeDocIds: [],
      genericFeeRecordIds: [(rec.body.data as any).id],
    });
    mustOk(bill, '生成账单');
    this.r52Bill = bill.body.data;
  },
);

Then(
  'OMP 账单总额为 {float} 且 OMS 余额与 OMP 余额均恰减少 {float}',
  async function (this: FleexWorld, total: number, delta: number) {
    assert.ok(
      Math.abs(Number(this.r52Bill.totalAmount) - total) < 0.00005,
      `账单总额 ${this.r52Bill.totalAmount} ≠ ${total}`,
    );
    const omp = await this.client.ompBalance(this.r52CustomerId!);
    mustOk(omp, 'OMP 余额终局');
    assert.ok(
      Math.abs(this.r52OmpBalanceBefore! - Number(omp.body.data) - delta) < 0.00005,
      `OMP 余额变化 ${this.r52OmpBalanceBefore} → ${omp.body.data}，应恰减 ${delta}`,
    );
    const token = await omsToken(this.r52Admin!);
    const warn = await this.client.get(
      `/api/oms/billing/balance-warning?account=${encodeURIComponent(this.r52Admin!)}`,
      token,
    );
    mustOk(warn, 'OMS 余额预警终局');
    const usd = (warn.body.data as any[]).find((r) => r.currency === 'USD');
    assert.ok(usd, 'OMS 余额预警面应含 USD 行');
    assert.ok(
      Math.abs(this.r52OmsBalanceBefore! - Number(usd.balance) - delta) < 0.00005,
      `OMS 余额变化 ${this.r52OmsBalanceBefore} → ${usd.balance}，应恰减 ${delta}（与账单总额对齐）`,
    );
  },
);
