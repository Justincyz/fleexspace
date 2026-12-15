import { Given, When, Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import type { FleexWorld } from '../support/world';
import type { ApiResult } from '../../../lib/api-client';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken, loginOms, omsToken } from '../../../lib/auth';
import { DEMO_CREDENTIALS } from '../../../fixtures/scenarios';
import { trustDeviceForAdminAccount, deleteTrustedDeviceFixture } from '../../../lib/db';

/**
 * 第 59 轮 · 首页区间单量/费用卡 step 定义（WP-10 盘点 #6/#7，D0016）。
 * 相对基线增量断言：隔离客户今日入/出库单各 1 + 通用费用
 * USD/EUR 今日各一笔、USD 过去一笔，核三端范围、默认近 7 日、
 * 自定义区间、逐币种费用与已产生/已结算切换。
 */
const seed = loadSeedEnv();
const TENANT = seed.TENANT_ID;
const WH = seed.WAREHOUSE_ID;
const DEVICE = seed.OMS_DEVICE_ID ?? 'dev-automation-device';
const RUN = `${Date.now().toString(36)}r`;
let counter = 0;
const EMP_PASSWORD = 'R59Fin!2345';
const uniq = (p: string) => `${p}${RUN}${++counter}`;

function mustOk(res: ApiResult, what: string) {
  assert.equal(res.status, 200, `${what} HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.code, '0', `${what} 业务码 ${res.body.code}`);
}

function shiftDate(iso: string, days: number): string {
  const d = new Date(`${iso}T12:00:00Z`);
  d.setUTCDate(d.getUTCDate() + days);
  return d.toISOString().slice(0, 10);
}

/** 区间别名 → [from,to]；today 锚 = OMP 默认响应 to（服务端今日）。 */
function rangeOf(world: FleexWorld, alias: string): [string, string] | null {
  if (alias === 'default') return null;
  const today = world.r59Base['omp:INCURRED:default'].to as string;
  if (alias === 'today') return [today, today];
  return [shiftDate(today, -10), shiftDate(today, -8)];
}

async function range(
  world: FleexWorld,
  end: 'omp' | 'wms' | 'oms',
  caliber: 'INCURRED' | 'SETTLED',
  alias: string,
): Promise<any> {
  const r = rangeOf(world, alias);
  const params = new URLSearchParams({ feeCaliber: caliber });
  if (r) {
    params.set('from', r[0]);
    params.set('to', r[1]);
  }
  let path: string;
  let token: string;
  if (end === 'omp') {
    path = `/api/omp/home/range?${params}`;
    token = await employeeToken();
  } else if (end === 'wms') {
    params.set('warehouseId', String(WH));
    path = `/api/wms/home/range?${params}`;
    token = await employeeToken();
  } else {
    params.set('account', world.r59Admin!);
    path = `/api/oms/home/range?${params}`;
    token = await omsToken(world.r59Admin!);
  }
  const res = await world.client.get(path, token);
  mustOk(res, `读 ${end} 区间汇总 ${caliber}/${alias}`);
  return res.body.data as any;
}

function feeAmount(data: any, currency: string): number {
  const row = (data.feesByCurrency as any[]).find((f) => f.currency === currency);
  return row ? Number(row.amount) : 0;
}

function feeCount(data: any, currency: string): number {
  const row = (data.feesByCurrency as any[]).find((f) => f.currency === currency);
  return row ? Number(row.documentCount) : 0;
}

function approxEq(actual: number, expected: number, what: string) {
  assert.ok(Math.abs(actual - expected) < 0.00005, `${what}：实际 ${actual}，期望 ${expected}`);
}

let financeToken: string | undefined;
async function genericFee(
  world: FleexWorld,
  alias: string,
  amount: number,
  currency: string,
  businessDate: string,
) {
  if (!financeToken) {
    const role = await world.client.request(
      'POST',
      '/api/omp/roles',
      { name: `R59财务-${RUN}`, ompPermissions: ['OMP-10.1.7', 'OMP-10.1.1'], wmsPermissions: [] },
      await employeeToken(),
    );
    mustOk(role, '建财务角色');
    const account = uniq('r59fin');
    const emp = await world.client.request(
      'POST',
      '/api/omp/employees',
      {
        account,
        name: `R59财务-${RUN}`,
        password: EMP_PASSWORD,
        roleId: (role.body.data as any).id,
      },
      await employeeToken(),
    );
    mustOk(emp, '建财务员工');
    const resp = await fetch(`${world.client.base}/api/omp/auth/login`, {
      method: 'POST',
      headers: { 'X-Tenant-Id': String(TENANT), 'Content-Type': 'application/json' },
      body: JSON.stringify({ account, password: EMP_PASSWORD }),
    });
    const body = (await resp.json()) as any;
    assert.equal(resp.status, 200, `财务员工登录 HTTP ${resp.status}`);
    financeToken = body.data.token as string;
  }
  const res = await world.client.request(
    'POST',
    '/api/omp/generic-fee-records',
    { customerId: world.r59CustomerId, amount, currency, businessDate, remark: `R59 ${alias}` },
    financeToken,
  );
  mustOk(res, `记通用费用 ${alias}`);
  world.r59Fees[alias] = res.body.data;
}

After({ timeout: 60_000 }, async function (this: FleexWorld) {
  for (const id of this.r59TrustedAccountIds) {
    await deleteTrustedDeviceFixture(id).catch(() => undefined);
  }
  this.r59TrustedAccountIds = [];
});

Given(
  '区间隔离客户与产品已就绪并记录三端区间基线',
  { timeout: 120_000 },
  async function (this: FleexWorld) {
    const admin = uniq('r59adm');
    const res = await this.client.createCustomer({
      name: `R59隔离客户-${RUN}`,
      adminAccount: admin,
      adminPassword: DEMO_CREDENTIALS.omsPassword,
      email: `${admin}@example.com`,
      phone: '13900000000',
      overseasWarehouseCustomer: true,
      usableWarehouseIds: [], // 不限仓：通用费用计入 OMS（收窄时按 §82 不计）
    });
    mustOk(res, '建隔离客户');
    this.r59CustomerId = (res.body.data as any).id as number;
    this.r59Admin = admin;
    mustOk(await this.client.setCustomerStatus(this.r59CustomerId, 'ACTIVE'), '激活隔离客户');
    const accountId = await trustDeviceForAdminAccount({
      tenantId: TENANT,
      customerId: this.r59CustomerId,
      deviceId: DEVICE,
    });
    this.r59TrustedAccountIds.push(accountId);
    const login = await loginOms(admin);
    assert.equal(login.stage, 'SUCCESS', '隔离客户管理员登录应直达 SUCCESS');

    const sku = uniq('R59-SKU-');
    const prod = await this.client.createOmsProduct(admin, this.r59CustomerId, {
      sku,
      name: `R59 产品 ${sku}`,
      lengthCm: 10,
      widthCm: 8,
      heightCm: 5,
      weightKg: 0.5,
    });
    mustOk(prod, '建产品');
    this.r59ProductId = (prod.body.data as any).id as number;
    mustOk(await this.client.approveProduct(this.r59ProductId), '审核产品');
    mustOk(
      await this.client.maintainProduct(this.r59ProductId, {
        lengthCm: 10,
        widthCm: 8,
        heightCm: 5,
        weightKg: 0.5,
      }),
      '新品维护',
    );

    // 先取 OMP 默认定 today 锚，再记三端 × 两口径 × 三区间基线。
    this.r59Base['omp:INCURRED:default'] = await range(this, 'omp', 'INCURRED', 'default');
    for (const end of ['omp', 'wms', 'oms'] as const) {
      for (const caliber of ['INCURRED', 'SETTLED'] as const) {
        for (const alias of ['default', 'today', 'past']) {
          const key = `${end}:${caliber}:${alias}`;
          if (!this.r59Base[key]) this.r59Base[key] = await range(this, end, caliber, alias);
        }
      }
    }
  },
);

Then('默认区间为近 7 日且三端范围与归日口径明示', async function (this: FleexWorld) {
  const omp = this.r59Base['omp:INCURRED:default'];
  assert.equal(omp.from, shiftDate(omp.to, -6), '默认区间起 = 今日-6（近 7 日含两端）');
  assert.equal(omp.scope, 'ALL_TENANT', 'OMP 范围全租户');
  assert.equal(omp.dayAttribution, 'SERVER_DATE', '当前服务端日期归日明示');
  assert.ok(omp.serverTimezone, '响应明示服务端时区');
  assert.equal(omp.feeCaliber, 'INCURRED', '默认费用口径已产生');
  assert.equal(omp.feeCaliberLabel, '已产生费用');
  const wms = this.r59Base['wms:INCURRED:default'];
  assert.equal(wms.scope, 'WAREHOUSE', 'WMS 范围当前仓库');
  assert.equal(wms.warehouseId, WH);
  const oms = this.r59Base['oms:INCURRED:default'];
  assert.equal(oms.scope, 'CUSTOMER', 'OMS 范围本客户');
  assert.equal(oms.customerId, this.r59CustomerId);
  const settled = this.r59Base['omp:SETTLED:default'];
  assert.equal(settled.feeCaliber, 'SETTLED');
  assert.equal(settled.feeCaliberLabel, '已结算费用（已出账）');
});

When('隔离客户今日新建入库单与出库单各 1', { timeout: 90_000 }, async function (this: FleexWorld) {
  const inbound = await this.client.createInboundOrder(this.r59Admin!, {
    customerId: this.r59CustomerId,
    warehouseId: WH,
    arrivalType: 'CARTON',
    trackingNo: uniq('R59-IN-'),
    lines: [{ productId: this.r59ProductId, forecastQty: 3 }],
  });
  mustOk(inbound, '建入库单');
  const outbound = await this.client.createOutboundOrder(
    this.r59Admin!,
    this.r59CustomerId!,
    this.r59ProductId!,
    1,
  );
  mustOk(outbound, '建出库单');
});

Then('三端默认与今日区间入出库单量各增加 1 且过去区间不变', async function (this: FleexWorld) {
  for (const end of ['omp', 'wms', 'oms'] as const) {
    for (const alias of ['default', 'today']) {
      const now = await range(this, end, 'INCURRED', alias);
      const base = this.r59Base[`${end}:INCURRED:${alias}`];
      assert.equal(now.inboundOrderCount, base.inboundOrderCount + 1, `${end}/${alias} 入库 +1`);
      assert.equal(now.outboundOrderCount, base.outboundOrderCount + 1, `${end}/${alias} 出库 +1`);
    }
    const past = await range(this, end, 'INCURRED', 'past');
    const pastBase = this.r59Base[`${end}:INCURRED:past`];
    assert.equal(past.inboundOrderCount, pastBase.inboundOrderCount, `${end}/past 入库不变`);
    assert.equal(past.outboundOrderCount, pastBase.outboundOrderCount, `${end}/past 出库不变`);
  }
});

When(
  '运营为隔离客户记今日通用费用 USD {float} 与 EUR {float} 及过去 USD {float}',
  { timeout: 90_000 },
  async function (this: FleexWorld, usd: number, eur: number, pastUsd: number) {
    const today = this.r59Base['omp:INCURRED:default'].to as string;
    await genericFee(this, 'USD', usd, 'USD', today);
    await genericFee(this, 'EUR', eur, 'EUR', today);
    await genericFee(this, 'PAST', pastUsd, 'USD', shiftDate(today, -9));
  },
);

Then(
  'OMP 与 OMS 已产生费用逐币种增加且已结算不变且 WMS 费用不变',
  async function (this: FleexWorld) {
    for (const end of ['omp', 'oms'] as const) {
      const now = await range(this, end, 'INCURRED', 'default');
      const base = this.r59Base[`${end}:INCURRED:default`];
      approxEq(feeAmount(now, 'USD'), feeAmount(base, 'USD') + 12.5, `${end} 已产生 USD +12.5`);
      approxEq(feeAmount(now, 'EUR'), feeAmount(base, 'EUR') + 7.25, `${end} 已产生 EUR +7.25`);
      assert.equal(feeCount(now, 'USD'), feeCount(base, 'USD') + 1, `${end} USD 笔数 +1`);
      assert.equal(feeCount(now, 'EUR'), feeCount(base, 'EUR') + 1, `${end} EUR 笔数 +1`);
      const settled = await range(this, end, 'SETTLED', 'default');
      const settledBase = this.r59Base[`${end}:SETTLED:default`];
      approxEq(feeAmount(settled, 'USD'), feeAmount(settledBase, 'USD'), `${end} 已结算 USD 不变`);
      approxEq(feeAmount(settled, 'EUR'), feeAmount(settledBase, 'EUR'), `${end} 已结算 EUR 不变`);
    }
    // 通用费用无仓库归属，WMS 当前仓口径不计。
    const wms = await range(this, 'wms', 'INCURRED', 'default');
    const wmsBase = this.r59Base['wms:INCURRED:default'];
    assert.deepEqual(wms.feesByCurrency, wmsBase.feesByCurrency, 'WMS 费用不含通用费用、不变');
  },
);

Then('过去区间已产生 USD 费用增加 99 且默认区间不受过去费用影响', async function (this: FleexWorld) {
  for (const end of ['omp', 'oms'] as const) {
    const past = await range(this, end, 'INCURRED', 'past');
    const pastBase = this.r59Base[`${end}:INCURRED:past`];
    approxEq(feeAmount(past, 'USD'), feeAmount(pastBase, 'USD') + 99, `${end} 过去区间 USD +99`);
    const now = await range(this, end, 'INCURRED', 'default');
    const base = this.r59Base[`${end}:INCURRED:default`];
    approxEq(
      feeAmount(now, 'USD'),
      feeAmount(base, 'USD') + 12.5,
      `${end} 默认区间只含今日 USD（过去 99 不入）`,
    );
  }
});

When('运营将今日 USD 通用费用生成账单', { timeout: 90_000 }, async function (this: FleexWorld) {
  const res = await this.client.request(
    'POST',
    '/api/omp/bills',
    {
      customerId: this.r59CustomerId,
      feeDocIds: [],
      genericFeeRecordIds: [this.r59Fees['USD'].id],
    },
    await employeeToken(),
  );
  mustOk(res, 'USD 通用费用生成账单');
});

Then(
  'OMP 与 OMS 已结算 USD 费用增加 12.5 且已产生不变且 EUR 已结算不变',
  async function (this: FleexWorld) {
    for (const end of ['omp', 'oms'] as const) {
      const settled = await range(this, end, 'SETTLED', 'default');
      const settledBase = this.r59Base[`${end}:SETTLED:default`];
      approxEq(
        feeAmount(settled, 'USD'),
        feeAmount(settledBase, 'USD') + 12.5,
        `${end} 已结算 USD +12.5（出账后）`,
      );
      approxEq(feeAmount(settled, 'EUR'), feeAmount(settledBase, 'EUR'), `${end} EUR 未出账已结算不变`);
      const incurred = await range(this, end, 'INCURRED', 'default');
      const incurredBase = this.r59Base[`${end}:INCURRED:default`];
      approxEq(
        feeAmount(incurred, 'USD'),
        feeAmount(incurredBase, 'USD') + 12.5,
        `${end} 已产生 USD 出账后仍计（不重复不消失）`,
      );
    }
  },
);

Then('逐仓明细含种子仓时区与当地时间留痕', async function (this: FleexWorld) {
  const wms = await range(this, 'wms', 'INCURRED', 'default');
  const row = (wms.warehouseBreakdowns as any[]).find((r) => r.warehouseId === WH);
  assert.ok(row, 'WMS 逐仓明细恒含当前仓行');
  assert.ok(row.warehouseTimezone, '逐仓回仓库时区原值');
  assert.ok(row.rangeStartWarehouseLocalTime, '区间起仓库当地时间留痕');
  assert.ok(row.rangeEndWarehouseLocalTime, '区间止仓库当地时间留痕');
  assert.ok(row.latestOrderCreatedAtWarehouseLocalTime, '最新单据仓库当地时间留痕');
  assert.equal(row.inboundOrderCount, wms.inboundOrderCount, '逐仓入库数与汇总一致');
  assert.equal(row.outboundOrderCount, wms.outboundOrderCount, '逐仓出库数与汇总一致');
});

When('尝试以倒置区间与非法费用口径与超长区间读 OMP 区间汇总', async function (this: FleexWorld) {
  const today = this.r59Base['omp:INCURRED:default'].to as string;
  const token = await employeeToken();
  const attempts: ApiResult[] = [];
  attempts.push(
    await this.client.get(
      `/api/omp/home/range?from=${today}&to=${shiftDate(today, -1)}`,
      token,
    ),
  );
  attempts.push(await this.client.get('/api/omp/home/range?feeCaliber=UNKNOWN', token));
  attempts.push(
    await this.client.get(
      `/api/omp/home/range?from=${shiftDate(today, -400)}&to=${today}`,
      token,
    ),
  );
  (this as any).r59Attempts = attempts;
});

Then('三次尝试均回 400', async function (this: FleexWorld) {
  const attempts = (this as any).r59Attempts as ApiResult[];
  assert.equal(attempts.length, 3);
  for (const [i, res] of attempts.entries()) {
    assert.equal(res.status, 400, `尝试 ${i + 1} HTTP ${res.status}：${JSON.stringify(res.body)}`);
    assert.notEqual(res.body.code, '0', `尝试 ${i + 1} 业务码非成功`);
  }
});
