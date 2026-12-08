import { When, Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import type { FleexWorld } from '../support/world';
import { loadSeedEnv } from '../../../lib/seed-env';
import { DEMO_CREDENTIALS } from '../../../fixtures/scenarios';
import { loginOms } from '../../../lib/auth';
import {
  customerApiKeySummaries,
  trustDeviceForAdminAccount,
  deleteTrustedDeviceFixture,
} from '../../../lib/db';
import type { ApiResult } from '../../../lib/api-client';

/**
 * WP-02 主数据卷 step 定义（B9 批次，TC-WP02-001~010，用例库实数 10 条）。
 *
 * 口径（与 FEATURE-MAP B9 / feature 文件头注一致）：
 * - 全转 1 条（007）、部分转 6 条（001/002/003/004/006/009）落 8 场景；
 *   未转 3 条（005 组合 / 008 箱型 / 010 店铺）为端点缺口，只登记不硬凑。
 * - 隔离客户经 OMP REST 创建；其管理员登录的设备信任以 lib/db 的
 *   WP-02 夹具补一行（断言全走 REST，After 钩子删夹具行）；
 *   API Key 产物无 REST 查询面，以 DbTool 只读回读核对（secret 只取长度）。
 * - 断言用原文文案/业务码钉死与相对关系（同号同 id），不钉种子绝对量；
 *   本卷无计费金额断言。
 */

const seed = loadSeedEnv();
const TENANT = seed.TENANT_ID;
const WH = seed.WAREHOUSE_ID;
const DEVICE = seed.OMS_DEVICE_ID ?? 'dev-automation-device';

const RUN = Date.now().toString(36);
let counter = 0;
const uniq = (prefix: string) => `${prefix}${RUN}${++counter}`;

function mustOk(res: ApiResult, what: string) {
  assert.equal(res.status, 200, `${what} HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.code, '0', `${what} 业务码 ${res.body.code}`);
}

/** 隔离客户：经 OMP REST 创建（系统生成代码、PENDING_ACTIVATION 起），返回响应 data。 */
async function createIsolatedCustomer(world: FleexWorld, alias: string, exempt: boolean) {
  const account = uniq('wp02adm');
  const res = await world.client.createCustomer({
    name: `WP02 隔离客户${alias}-${RUN}`,
    adminAccount: account,
    // 管理员口令与演示口令同值：后续经 lib/auth 的 loginOms（演示口令）真实登录。
    adminPassword: DEMO_CREDENTIALS.omsPassword,
    adminEmail: `${account}@example.com`,
    adminPhone: '13900004444',
    productReviewExempt: exempt,
    usableWarehouseIds: [WH],
  });
  mustOk(res, `建隔离客户 ${alias}`);
  const data = res.body.data as any;
  world.wp02Customers[alias] = data.id as number;
  world.wp02AdminAccounts[alias] = account;
  return data;
}

/** 激活隔离客户并给管理员补设备信任夹具，然后走真实登录链断言直达 SUCCESS。 */
async function activateAndLogin(world: FleexWorld, alias: string) {
  const customerId = world.wp02Customers[alias];
  const account = world.wp02AdminAccounts[alias];
  const act = await world.client.setCustomerStatus(customerId, 'ACTIVE');
  mustOk(act, `激活客户 ${alias}`);
  const accountId = await trustDeviceForAdminAccount({
    tenantId: TENANT,
    customerId,
    deviceId: DEVICE,
  });
  world.wp02TrustedAccountIds.push(accountId);
  const login = await loginOms(account);
  assert.equal(login.stage, 'SUCCESS', `客户 ${alias} 管理员登录应直达 SUCCESS，实际 ${login.stage}`);
}

const FULL_DIMS = { lengthCm: 10, widthCm: 10, heightCm: 10, weightKg: 0.5 };

// ------------------------------------------------------------ 夹具清理

After({ timeout: 90_000 }, async function (this: FleexWorld) {
  for (const accountId of this.wp02TrustedAccountIds) {
    await deleteTrustedDeviceFixture(accountId);
  }
  this.wp02TrustedAccountIds = [];
});

// ------------------------------------------------------------ TC-WP02-001

When('以编码 {string} 新建仓库', async function (this: FleexWorld, prefix: string) {
  const code = uniq(prefix);
  this.wp02WarehouseCode = code;
  const res = await this.client.createWarehouse({
    code,
    name: `WP02 场景仓 ${code}`,
    currency: 'USD',
    timezone: 'America/Los_Angeles',
  });
  this.wp02Result = res;
  if (res.status === 200) this.wp02WarehouseId = (res.body.data as any).id;
});

Then('仓库新建成功且启用状态为 true', function (this: FleexWorld) {
  mustOk(this.wp02Result!, '新建仓库');
  assert.equal((this.wp02Result!.body.data as any).enabled, true, '新建仓库应为启用态');
});

When('以相同编码再次新建仓库', async function (this: FleexWorld) {
  this.wp02Result = await this.client.createWarehouse({
    code: this.wp02WarehouseCode!,
    name: 'WP02 同码仓',
    currency: 'USD',
    timezone: 'UTC',
  });
});

When('停用该仓库', async function (this: FleexWorld) {
  const res = await this.client.updateWarehouse(this.wp02WarehouseId!, { enabled: false });
  mustOk(res, '停用仓库');
  this.wp02Result = res;
});

Then('仓库回读启用状态为 false', function (this: FleexWorld) {
  assert.equal((this.wp02Result!.body.data as any).enabled, false, '停用后回读 enabled 应为 false');
});

When('查询 OMP 仓库全量列表', async function (this: FleexWorld) {
  const res = await this.client.listWarehouses();
  mustOk(res, 'OMP 仓库列表');
  this.wp02Result = res;
});

Then('列表包含该仓库且其启用状态为 false', function (this: FleexWorld) {
  const hit = (this.wp02Result!.body.data as any[]).find((w) => w.id === this.wp02WarehouseId);
  assert.ok(hit, '停用仓应仍在 OMP 全量列表中（历史可查）');
  assert.equal(hit.enabled, false, '列表中该仓 enabled 应为 false');
});

// ------------------------------------------------------------ 通用拦截断言

Then(
  '动作被拦截 {int} 且业务码为 {string} 且文案包含 {string}',
  function (this: FleexWorld, status: number, code: string, fragment: string) {
    const res = this.wp02Result!;
    assert.equal(res.status, status, `HTTP 状态：${JSON.stringify(res.body)}`);
    assert.equal(res.body.code, code, `业务码：${JSON.stringify(res.body)}`);
    assert.ok(
      (res.body.message ?? '').includes(fragment),
      `文案应包含「${fragment}」，实际「${res.body.message}」`,
    );
  },
);

// ------------------------------------------------------------ TC-WP02-002

When('以免审标记 {word} 新建隔离客户 {string}', async function (this: FleexWorld, flag: string, alias: string) {
  const data = await createIsolatedCustomer(this, alias, flag === 'true');
  this.wp02Result = { status: 200, body: { code: '0', data } } as ApiResult;
});

Then('客户建成功且初始状态为 {string}', function (this: FleexWorld, status: string) {
  assert.equal((this.wp02Result!.body.data as any).status, status, '新客户初始状态');
});

When(
  '只读回读客户 {string} 的 API Key 产物',
  { timeout: 90_000 },
  async function (this: FleexWorld, alias: string) {
    this.wp02ProductView = await customerApiKeySummaries(TENANT, this.wp02Customers[alias]);
  },
);

Then('恰有 1 行且 App Key、Secret、备注、创建时间与创建人齐备', function (this: FleexWorld) {
  const rows = this.wp02ProductView as any[];
  assert.equal(rows.length, 1, `建客户应恰生成 1 对 API Key，实际 ${rows.length} 行`);
  const row = rows[0];
  assert.ok(row.appKey && row.appKey.length > 0, 'App Key 应非空');
  assert.ok(row.secretLength > 0, 'Secret 应非空（只断长度，不读原文）');
  assert.equal(row.remarkPresent, true, '备注应非空');
  assert.equal(row.createdAtPresent, true, '创建时间应落库');
  assert.ok(row.createdBy && row.createdBy.length > 0, '创建人应非空');
});

When(
  '激活客户 {string} 并以其管理员身份登录',
  { timeout: 90_000 },
  async function (this: FleexWorld, alias: string) {
    await activateAndLogin(this, alias);
  },
);

Then('客户 {string} 的 OMS 产品列表为空（无系统测试产品 ceshi）', async function (this: FleexWorld, alias: string) {
  const res = await this.client.omsProducts(this.wp02AdminAccounts[alias], this.wp02Customers[alias]);
  mustOk(res, `客户 ${alias} 产品列表`);
  assert.deepEqual(res.body.data, [], '新客户产品列表应为空（系统测试产品 ceshi 不复刻，规格 §4.1）');
});

// ------------------------------------------------------------ TC-WP02-003 / 004

When(
  '以种子客户一新建 SKU 为 {string} 的产品（全尺寸）',
  async function (this: FleexWorld, prefix: string) {
    const sku = `${prefix}${RUN}`;
    const res = await this.client.createOmsProduct(seed.OMS_ACCOUNT, seed.CUSTOMER_ID, {
      sku,
      name: `WP02 产品 ${sku}`,
      ...FULL_DIMS,
    });
    this.wp02Result = res;
    if (res.status === 200) this.wp02Products[sku] = (res.body.data as any).id;
    this.wp02ProductView = res.body.data;
  },
);

When(
  '以种子客户一再次新建同 SKU 产品（全尺寸）',
  async function (this: FleexWorld) {
    const sku = Object.keys(this.wp02Products).pop()!;
    this.wp02Result = await this.client.createOmsProduct(seed.OMS_ACCOUNT, seed.CUSTOMER_ID, {
      sku,
      name: `WP02 同码产品 ${sku}`,
      ...FULL_DIMS,
    });
  },
);

Then('产品新建成功', function (this: FleexWorld) {
  mustOk(this.wp02Result!, '新建产品');
});

When(
  '以客户 {string} 新建 SKU 为 {string} 的产品（全尺寸）',
  async function (this: FleexWorld, alias: string, prefix: string) {
    const sku = `${prefix}${RUN}`;
    const res = await this.client.createOmsProduct(
      this.wp02AdminAccounts[alias],
      this.wp02Customers[alias],
      { sku, name: `WP02 产品 ${sku}`, ...FULL_DIMS },
    );
    this.wp02Result = res;
    if (res.status === 200) this.wp02Products[`${alias}:${sku}`] = (res.body.data as any).id;
    this.wp02ProductView = res.body.data;
  },
);

When(
  '以客户 {string} 再次新建同 SKU 产品（全尺寸）',
  async function (this: FleexWorld, alias: string) {
    const key = Object.keys(this.wp02Products).filter((k) => k.startsWith(`${alias}:`)).pop()!;
    const sku = key.split(':')[1];
    this.wp02Result = await this.client.createOmsProduct(
      this.wp02AdminAccounts[alias],
      this.wp02Customers[alias],
      { sku, name: `WP02 同码产品 ${sku}`, ...FULL_DIMS },
    );
  },
);

Then('产品新建成功且审核状态为 {string}', function (this: FleexWorld, status: string) {
  mustOk(this.wp02Result!, '新建产品');
  assert.equal((this.wp02ProductView as any).status, status, '建产品初始审核状态');
});

// ------------------------------------------------------------ TC-WP02-006

When('以种子客户一新建无尺寸产品', async function (this: FleexWorld) {
  this.wp02Result = await this.client.createOmsProduct(seed.OMS_ACCOUNT, seed.CUSTOMER_ID, {
    sku: uniq('WP02ND'),
    name: 'WP02 无尺寸产品',
  });
});

Then('拦截文案逐项点名长、宽、高、重量四项', function (this: FleexWorld) {
  const msg = this.wp02Result!.body.message ?? '';
  for (const f of ['lengthCm（长）', 'widthCm（宽）', 'heightCm（高）', 'weightKg（重量）']) {
    assert.ok(msg.includes(f), `文案应逐项点名 ${f}，实际「${msg}」`);
  }
});

When('以种子客户一新建仅缺高的产品', async function (this: FleexWorld) {
  this.wp02Result = await this.client.createOmsProduct(seed.OMS_ACCOUNT, seed.CUSTOMER_ID, {
    sku: uniq('WP02NH'),
    name: 'WP02 缺高产品',
    lengthCm: 10,
    widthCm: 10,
    weightKg: 0.5,
  });
});

Then('拦截文案不包含 {string} 与 {string}', function (this: FleexWorld, a: string, b: string) {
  const msg = this.wp02Result!.body.message ?? '';
  assert.ok(!msg.includes(a), `文案不应包含 ${a}，实际「${msg}」`);
  assert.ok(!msg.includes(b), `文案不应包含 ${b}，实际「${msg}」`);
});

// ------------------------------------------------------------ TC-WP02-007

When('以种子客户一在种子仓新建入库预报单', async function (this: FleexWorld) {
  const res = await this.client.createInboundOrder(seed.OMS_ACCOUNT, {
    customerId: seed.CUSTOMER_ID,
    warehouseId: WH,
    arrivalType: 'CARTON',
    trackingNo: uniq('WP02-SRC-'),
    lines: [{ productId: seed.PRODUCT_ID_SKU, forecastQty: 2 }],
  });
  mustOk(res, 'OMS 建入库预报单');
  this.wp02InboundId = (res.body.data as any).id;
  this.wp02InboundDocNo = (res.body.data as any).docNo;
});

Then('入库单新建成功且单号符合 {string} 前缀流水形态', function (this: FleexWorld, prefix: string) {
  assert.ok(this.wp02InboundId, '入库单 id 应存在');
  assert.match(this.wp02InboundDocNo!, new RegExp(`^${prefix}\\d+$`), `单号形态应为 ${prefix}+流水，实际 ${this.wp02InboundDocNo}`);
});

When('查询 OMP 入库单列表', async function (this: FleexWorld) {
  const res = await this.client.ompInboundOrders({ size: 200 });
  mustOk(res, 'OMP 入库单列表');
  this.wp02Result = res;
});

Then('列表中同单号单据与 OMS 建单为同一单（id 一致）', function (this: FleexWorld) {
  const items = (this.wp02Result!.body.data as any).items as any[];
  const hit = items.find((o) => o.docNo === this.wp02InboundDocNo);
  assert.ok(hit, `OMP 列表应含单号 ${this.wp02InboundDocNo}`);
  assert.equal(hit.id, this.wp02InboundId, 'OMP 列表同单号单据 id 应与 OMS 建单一致');
});

When('查询 WMS 入库单详情', async function (this: FleexWorld) {
  const res = await this.client.wmsInboundDetail(this.wp02InboundId!);
  mustOk(res, 'WMS 入库单详情');
  this.wp02Result = res;
});

Then('WMS 详情单号与 OMS 建单号一致', function (this: FleexWorld) {
  assert.equal(
    (this.wp02Result!.body.data as any).order.docNo,
    this.wp02InboundDocNo,
    'WMS 详情单号应与 OMS 建单号三端同源',
  );
});

// ------------------------------------------------------------ TC-WP02-009

When('查询种子仓的库区目录', async function (this: FleexWorld) {
  const res = await this.client.listZones(WH);
  mustOk(res, '种子仓库区目录');
  this.wp02ProductView = res.body.data;
});

Then(
  '库区目录含正品区与次品区且类型分别为 {string} 与 {string}',
  function (this: FleexWorld, positive: string, defective: string) {
    const zones = this.wp02ProductView as any[];
    assert.ok(zones.some((z) => z.type === positive && !z.systemVirtual), '应含正品区');
    assert.ok(zones.some((z) => z.type === defective && !z.systemVirtual), '应含次品区');
  },
);

When('查询种子仓的 WMS 库位目录', async function (this: FleexWorld) {
  const res = await this.client.wmsLocations(WH);
  mustOk(res, '种子仓 WMS 库位目录');
  this.wp02ProductView = res.body.data;
});

Then(
  '库位 {string} 的库区类型为 {string} 且库位 {string} 的库区类型为 {string}',
  function (this: FleexWorld, codeA: string, typeA: string, codeB: string, typeB: string) {
    const locs = this.wp02ProductView as any[];
    const a = locs.find((l) => l.code === codeA);
    const b = locs.find((l) => l.code === codeB);
    assert.ok(a && b, '种子库位应在目录中');
    assert.equal(a.zoneType, typeA, `${codeA} 的库区类型`);
    assert.equal(b.zoneType, typeB, `${codeB} 的库区类型`);
  },
);

Then(
  '库位目录含系统虚拟库位 {string} 且其虚拟标记为 true',
  function (this: FleexWorld, code: string) {
    const locs = this.wp02ProductView as any[];
    const hit = locs.find((l) => l.code === code);
    assert.ok(hit, `目录应含系统虚拟库位 ${code}`);
    assert.equal(hit.systemVirtual, true, '系统虚拟库位应带 systemVirtual=true 标记');
  },
);

When('在自建仓新建次品库区与库位', async function (this: FleexWorld) {
  const code = uniq('WP02ZWH');
  const wh = await this.client.createWarehouse({
    code,
    name: `WP02 库区场景仓 ${code}`,
    currency: 'USD',
    timezone: 'America/Los_Angeles',
  });
  mustOk(wh, '建自建仓');
  this.wp02WarehouseId = (wh.body.data as any).id;
  const zone = await this.client.createZone(this.wp02WarehouseId!, uniq('WP02ZC'), 'DEFECTIVE');
  mustOk(zone, '建次品库区');
  const loc = await this.client.createLocation((zone.body.data as any).id, uniq('WP02KW'));
  mustOk(loc, '建次品库位');
  this.wp02ProductView = (loc.body.data as any).id;
});

Then('自建仓库位目录中该库位的库区类型为 {string}', async function (this: FleexWorld, type: string) {
  const res = await this.client.wmsLocations(this.wp02WarehouseId!);
  mustOk(res, '自建仓 WMS 库位目录');
  const hit = (res.body.data as any[]).find((l) => l.id === this.wp02ProductView);
  assert.ok(hit, '自建库位应在目录中');
  assert.equal(hit.zoneType, type, '自建次品库位的库区类型映射');
});
