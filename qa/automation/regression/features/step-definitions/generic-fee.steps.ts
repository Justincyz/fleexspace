import { Given, When, Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import type { FleexWorld } from '../support/world';
import type { ApiResult } from '../../../lib/api-client';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import { DEMO_CREDENTIALS } from '../../../fixtures/scenarios';
import { mustOk } from './wp07.steps';

/**
 * 第 51 轮 · D0003 通用费用记录 step 定义。
 * 口径：决策 D0003 + P0012 项三 c + 规格 §7.8；被核对象后端 §73 /
 * 前端 §55 / 契约 OMP v1.0.24。全部动作与断言走真服务 REST。
 * 身份造景：qaauto 无财务节点（OMP-10），四档权限身份经 REST 建
 * 角色/员工后以本人令牌调用（同 P0011 先例）；客户为场景自建新客
 * 户，余额断言相对场景基线。混合汇集场景的费用单由 wp09 卷既有
 * 隔离仓链 step 生成（演示客户），本文件只接通用费用侧。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36);
const EMP_PASSWORD = 'Qa51!2345';
let seq = 0;

const ACTOR_PERMISSIONS: Record<string, string[]> = {
  创建员: ['OMP-10.1.7', 'OMP-10.1.1'],
  搜索员: ['OMP-10.1.1'],
  调整员: ['OMP-10.1.5'],
  无权限员工: ['OMP-15'],
};
const roleIds: Record<string, number> = {};

function approx(a: number, b: number): boolean {
  return Math.abs(a - b) < 0.00005;
}

async function adminCall(
  world: FleexWorld,
  method: string,
  path: string,
  body?: unknown,
): Promise<ApiResult> {
  return world.client.request(method, path, body, await employeeToken());
}

async function actorToken(world: FleexWorld, alias: string): Promise<string> {
  if (world.r51ActorTokens[alias]) return world.r51ActorTokens[alias];
  const perms = ACTOR_PERMISSIONS[alias];
  assert.ok(perms, `未知财务身份 ${alias}`);
  if (!roleIds[alias]) {
    const res = await adminCall(world, 'POST', '/api/omp/roles', {
      name: `R51通用费用${alias}-${RUN}`,
      ompPermissions: perms,
      wmsPermissions: [],
    });
    mustOk(res, `建角色 ${alias}`);
    roleIds[alias] = (res.body.data as any).id as number;
  }
  seq += 1;
  const account = `r51${RUN}${seq}`;
  const created = await adminCall(world, 'POST', '/api/omp/employees', {
    account,
    name: `R51${alias}-${RUN}`,
    password: EMP_PASSWORD,
    roleId: roleIds[alias],
  });
  mustOk(created, `建员工 ${alias}`);
  const resp = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PASSWORD }),
  });
  const body = (await resp.json()) as any;
  assert.equal(resp.status, 200, `员工 ${alias} 登录 HTTP ${resp.status} ${JSON.stringify(body)}`);
  world.r51ActorTokens[alias] = body.data.token as string;
  return world.r51ActorTokens[alias];
}

async function actorCall(
  world: FleexWorld,
  alias: string,
  method: string,
  path: string,
  body?: unknown,
): Promise<ApiResult> {
  return world.client.request(method, path, body, await actorToken(world, alias));
}

function customerId(world: FleexWorld, alias: string): number {
  const id = world.r51Customers[alias];
  assert.ok(id, `客户别名 ${alias} 未建`);
  return id;
}

function record(world: FleexWorld, alias: string): any {
  const r = world.r51Records[alias];
  assert.ok(r, `通用费用记录别名 ${alias} 未建`);
  return r;
}

async function balanceOf(world: FleexWorld, alias: string): Promise<number> {
  const res = await world.client.ompBalance(customerId(world, alias));
  mustOk(res, `客户 ${alias} 余额`);
  return Number(res.body.data);
}

async function refreshRecord(world: FleexWorld, alias: string): Promise<any> {
  const res = await actorCall(
    world,
    '创建员',
    'GET',
    `/api/omp/generic-fee-records/${record(world, alias).id}`,
  );
  mustOk(res, `回读通用费用记录 ${alias}`);
  world.r51Records[alias] = res.body.data;
  return res.body.data;
}

async function createRecord(
  world: FleexWorld,
  actor: string,
  custAlias: string,
  body: Record<string, unknown>,
): Promise<ApiResult> {
  return actorCall(world, actor, 'POST', '/api/omp/generic-fee-records', {
    customerId: customerId(world, custAlias),
    ...body,
  });
}

Given('D0003 场景客户 {string} 已建并记录余额基线', async function (this: FleexWorld, alias: string) {
  seq += 1;
  const adminAccount = `r51c${RUN}${seq}`;
  const res = await adminCall(this, 'POST', '/api/omp/customers', {
    name: `R51客户${alias}-${RUN}`,
    adminAccount,
    adminPassword: DEMO_CREDENTIALS.omsPassword,
    email: `${adminAccount}@example.com`,
    phone: '13900000000',
    overseasWarehouseCustomer: true,
    usableWarehouseIds: [seed.WAREHOUSE_ID],
  });
  mustOk(res, `建客户 ${alias}`);
  this.r51Customers[alias] = (res.body.data as any).id as number;
  this.r51BalanceBase[alias] = await balanceOf(this, alias);
});

Given('通用费用四档权限身份已就绪', async function (this: FleexWorld) {
  for (const alias of Object.keys(ACTOR_PERMISSIONS)) {
    await actorToken(this, alias);
  }
});

When(
  '{string} 为客户 {string} 记通用费用 {float} {string} 备注 {string} 记为 {string}',
  async function (
    this: FleexWorld,
    actor: string,
    custAlias: string,
    amount: number,
    currency: string,
    remark: string,
    alias: string,
  ) {
    const res = await createRecord(this, actor, custAlias, { amount, currency, remark });
    mustOk(res, `记通用费用 ${alias}`);
    this.r51Records[alias] = res.body.data;
  },
);

When(
  '{string} 为客户 {string} 记通用费用 {float} {string}（业务日期 {int} 天前）记为 {string}',
  async function (
    this: FleexWorld,
    actor: string,
    custAlias: string,
    amount: number,
    currency: string,
    daysAgo: number,
    alias: string,
  ) {
    const d = new Date(Date.now() - daysAgo * 86400000);
    const businessDate = d.toISOString().slice(0, 10);
    const res = await createRecord(this, actor, custAlias, { amount, currency, businessDate });
    mustOk(res, `记通用费用 ${alias}`);
    this.r51Records[alias] = res.body.data;
  },
);

When(
  '{string} 尝试为客户 {string} 记通用费用，参数如下：',
  async function (this: FleexWorld, actor: string, custAlias: string, table: any) {
    const raw = table.rowsHash() as Record<string, string>;
    const body: Record<string, unknown> = {};
    if (raw.amount !== undefined) body.amount = Number(raw.amount);
    if (raw.currency !== undefined) body.currency = raw.currency;
    if (raw.relatedDocType !== undefined) body.relatedDocType = raw.relatedDocType;
    if (raw.relatedDocNo !== undefined) body.relatedDocNo = raw.relatedDocNo;
    this.r51Attempt = await createRecord(this, actor, custAlias, body);
  },
);

Then(
  '通用费用记录 {string} 状态为 {string}，金额 {float} {string}，单号以 GF 开头',
  async function (
    this: FleexWorld,
    alias: string,
    status: string,
    amount: number,
    currency: string,
  ) {
    const r = await refreshRecord(this, alias);
    assert.equal(r.status, status, `记录 ${alias} 状态`);
    assert.ok(approx(Number(r.amount), amount), `记录 ${alias} 金额 ${r.amount} ≠ ${amount}`);
    assert.equal(r.currency, currency, `记录 ${alias} 币种`);
    assert.ok(String(r.docNo).startsWith('GF'), `记录 ${alias} 单号 ${r.docNo} 应以 GF 开头`);
  },
);

Then('客户 {string} 余额相对 D0003 基线不变', async function (this: FleexWorld, alias: string) {
  const now = await balanceOf(this, alias);
  assert.ok(
    approx(now, this.r51BalanceBase[alias]),
    `客户 ${alias} 余额应不变，基线 ${this.r51BalanceBase[alias]} → ${now}`,
  );
});

Then(
  '客户 {string} 余额相对 D0003 基线变动 {float}',
  async function (this: FleexWorld, alias: string, delta: number) {
    const now = await balanceOf(this, alias);
    assert.ok(
      approx(now - this.r51BalanceBase[alias], delta),
      `客户 ${alias} 余额变动应为 ${delta}，实际 ${now - this.r51BalanceBase[alias]}`,
    );
  },
);

Then(
  '客户 {string} 可出账通用费用候选恰含记录 {string}',
  async function (this: FleexWorld, custAlias: string, aliases: string) {
    const res = await adminCall(
      this,
      'GET',
      `/api/omp/bills/billable-generic-fee-records?customerId=${customerId(this, custAlias)}`,
    );
    mustOk(res, '可出账通用费用候选');
    const got = (res.body.data as any[]).map((r) => r.docNo).sort();
    const want =
      aliases === '无'
        ? []
        : aliases
            .split(',')
            .map((a) => record(this, a.trim()).docNo)
            .sort();
    assert.deepEqual(got, want, `候选集应恰为 ${want}，实际 ${got}`);
  },
);

When(
  '运营以通用费用记录 {string} 为客户 {string} 生成账单记为 {string}',
  async function (this: FleexWorld, aliases: string, custAlias: string, billAlias: string) {
    const ids = aliases.split(',').map((a) => record(this, a.trim()).id);
    const res = await adminCall(this, 'POST', '/api/omp/bills', {
      customerId: customerId(this, custAlias),
      feeDocIds: [],
      genericFeeRecordIds: ids,
    });
    mustOk(res, `生成账单 ${billAlias}`);
    this.r51Bills[billAlias] = res.body.data;
  },
);

When(
  '运营尝试以通用费用记录 {string} 为客户 {string} 生成账单',
  async function (this: FleexWorld, aliases: string, custAlias: string) {
    const ids =
      aliases === '无'
        ? []
        : aliases.split(',').map((a) => record(this, a.trim()).id);
    this.r51Attempt = await adminCall(this, 'POST', '/api/omp/bills', {
      customerId: customerId(this, custAlias),
      feeDocIds: [],
      genericFeeRecordIds: ids,
    });
  },
);

Then(
  '账单 {string} 总额 {float} {string}，账期为 {int} 天前至今日，仓维度为空',
  async function (
    this: FleexWorld,
    billAlias: string,
    total: number,
    currency: string,
    daysAgo: number,
  ) {
    const bill = this.r51Bills[billAlias];
    assert.ok(bill, `账单别名 ${billAlias} 未建`);
    assert.ok(approx(Number(bill.totalAmount), total), `账单总额 ${bill.totalAmount} ≠ ${total}`);
    assert.equal(bill.currency, currency);
    const start = new Date(Date.now() - daysAgo * 86400000).toISOString().slice(0, 10);
    const today = new Date().toISOString().slice(0, 10);
    assert.equal(bill.periodStart, start, '账期起 = 汇集行业务日期 min');
    assert.equal(bill.periodEnd, today, '账期止 = 汇集行业务日期 max');
    assert.equal(bill.warehouseId ?? null, null, '纯通用费用账单仓维度为空');
  },
);

Then(
  '账单 {string} 内含通用费用记录恰为 {string} 且均已出账挂本账单',
  async function (this: FleexWorld, billAlias: string, aliases: string) {
    const bill = this.r51Bills[billAlias];
    const res = await adminCall(this, 'GET', `/api/omp/bills/${bill.id}/generic-fee-records`);
    mustOk(res, '账单内含通用费用记录');
    const rows = res.body.data as any[];
    const want = aliases.split(',').map((a) => record(this, a.trim()).docNo).sort();
    assert.deepEqual(rows.map((r) => r.docNo).sort(), want);
    for (const r of rows) {
      assert.equal(r.status, 'BILLED');
      assert.equal(r.billId, bill.id);
    }
  },
);

Then(
  '客户 {string} 资金流水含 {string} 恰 {int} 笔，金额合计 {float}，引用记录 {string}',
  async function (
    this: FleexWorld,
    custAlias: string,
    type: string,
    count: number,
    total: number,
    aliases: string,
  ) {
    const res = await this.client.ompFlows(customerId(this, custAlias));
    mustOk(res, '客户资金流水');
    const flows = (res.body.data as any[]).filter((f) => f.type === type);
    assert.equal(flows.length, count, `${type} 流水笔数`);
    const sum = flows.reduce((s, f) => s + Number(f.amount), 0);
    assert.ok(approx(sum, total), `${type} 流水合计 ${sum} ≠ ${total}`);
    const wantRefs = aliases.split(',').map((a) => record(this, a.trim()).docNo).sort();
    assert.deepEqual(flows.map((f) => f.refDocNo).sort(), wantRefs, `${type} 引用单号`);
    for (const f of flows) assert.equal(f.refType, 'GENERIC_FEE_RECORD');
  },
);

When('运营废弃账单 {string}（D0003）', async function (this: FleexWorld, billAlias: string) {
    const bill = this.r51Bills[billAlias];
    assert.ok(bill, `账单别名 ${billAlias} 未建`);
    const res = await adminCall(this, 'POST', `/api/omp/bills/${bill.id}/discard`, {});
    mustOk(res, `废弃账单 ${billAlias}`);
    this.r51Bills[billAlias] = res.body.data;
  },
);

Then('账单 {string} 状态为 {string}（D0003）', async function (this: FleexWorld, billAlias: string, status: string) {
    assert.equal(this.r51Bills[billAlias]?.status, status);
  },
);

Then(
  '通用费用记录 {string} 回未出账且不挂账单',
  async function (this: FleexWorld, alias: string) {
    const r = await refreshRecord(this, alias);
    assert.equal(r.status, 'UNBILLED');
    assert.equal(r.billId ?? null, null);
  },
);

When(
  '{string} 作废通用费用记录 {string}，原因 {string}',
  async function (this: FleexWorld, actor: string, alias: string, reason: string) {
    const res = await actorCall(
      this,
      actor,
      'POST',
      `/api/omp/generic-fee-records/${record(this, alias).id}/void`,
      { reason },
    );
    mustOk(res, `作废记录 ${alias}`);
    this.r51Records[alias] = res.body.data;
  },
);

When(
  '{string} 尝试作废通用费用记录 {string}',
  async function (this: FleexWorld, actor: string, alias: string) {
    this.r51Attempt = await actorCall(
      this,
      actor,
      'POST',
      `/api/omp/generic-fee-records/${record(this, alias).id}/void`,
      {},
    );
  },
);

Then(
  '通用费用记录 {string} 作废留痕完整，原因 {string}',
  async function (this: FleexWorld, alias: string, reason: string) {
    const r = await refreshRecord(this, alias);
    assert.equal(r.status, 'VOIDED');
    assert.equal(r.voidReason, reason);
    assert.ok(r.voidedBy, '作废人留痕');
    assert.ok(r.voidedAt, '作废时间留痕');
  },
);

When('尝试删除通用费用记录 {string}', async function (this: FleexWorld, alias: string) {
  this.r51Attempt = await actorCall(
    this,
    '创建员',
    'DELETE',
    `/api/omp/generic-fee-records/${record(this, alias).id}`,
  );
});

Then(
  '该通用费用动作被拒，HTTP {int}，原文含 {string}',
  async function (this: FleexWorld, status: number, text: string) {
    const res = this.r51Attempt;
    assert.ok(res, '应先有尝试动作');
    assert.equal(res.status, status, `HTTP 应为 ${status}，实际 ${res.status} ${JSON.stringify(res.body)}`);
    assert.ok(
      String(res.body.message ?? '').includes(text),
      `原文应含「${text}」，实际「${res.body.message}」`,
    );
  },
);

When(
  '{string} 尝试查询客户 {string} 通用费用列表',
  async function (this: FleexWorld, actor: string, custAlias: string) {
    this.r51Attempt = await actorCall(
      this,
      actor,
      'GET',
      `/api/omp/generic-fee-records?customerId=${customerId(this, custAlias)}`,
    );
  },
);

Then(
  '{string} 查询客户 {string} 通用费用列表成功且含记录 {string}',
  async function (this: FleexWorld, actor: string, custAlias: string, alias: string) {
    const res = await actorCall(
      this,
      actor,
      'GET',
      `/api/omp/generic-fee-records?customerId=${customerId(this, custAlias)}`,
    );
    mustOk(res, `${actor} 查询通用费用列表`);
    assert.ok(
      (res.body.data as any[]).some((r) => r.docNo === record(this, alias).docNo),
      '列表应含该记录',
    );
  },
);

Then(
  '客户 {string} 通用费用列表按状态 {string} 筛选恰含记录 {string}',
  async function (this: FleexWorld, custAlias: string, status: string, aliases: string) {
    const res = await actorCall(
      this,
      '创建员',
      'GET',
      `/api/omp/generic-fee-records?customerId=${customerId(this, custAlias)}&status=${status}`,
    );
    mustOk(res, '按状态筛选通用费用列表');
    const got = (res.body.data as any[]).map((r) => r.docNo).sort();
    const want =
      aliases === '无'
        ? []
        : aliases.split(',').map((a) => record(this, a.trim()).docNo).sort();
    assert.deepEqual(got, want);
  },
);

// ---- 混合汇集：费用单取 wp09 卷隔离仓链产物（演示客户） ----

When(
  '运营以最近出库费用单与通用费用记录 {string} 为演示客户生成混合账单记为 {string}',
  async function (this: FleexWorld, alias: string, billAlias: string) {
    const doc = this.wp09OutboundFeeDoc;
    assert.ok(doc, '应先由 wp09 链生成出库费用单');
    const res = await adminCall(this, 'POST', '/api/omp/bills', {
      customerId: seed.CUSTOMER_ID,
      feeDocIds: [doc.id],
      genericFeeRecordIds: [record(this, alias).id],
    });
    mustOk(res, `生成混合账单 ${billAlias}`);
    this.r51Bills[billAlias] = res.body.data;
  },
);

When(
  '运营尝试以最近出库费用单与通用费用记录 {string} 为演示客户生成混合账单',
  async function (this: FleexWorld, alias: string) {
    const doc = this.wp09OutboundFeeDoc;
    assert.ok(doc, '应先由 wp09 链生成出库费用单');
    this.r51Attempt = await adminCall(this, 'POST', '/api/omp/bills', {
      customerId: seed.CUSTOMER_ID,
      feeDocIds: [doc.id],
      genericFeeRecordIds: [record(this, alias).id],
    });
  },
);

Given('演示客户记为 D0003 客户 {string} 并记录余额基线', async function (this: FleexWorld, alias: string) {
  this.r51Customers[alias] = seed.CUSTOMER_ID;
  this.r51BalanceBase[alias] = await balanceOf(this, alias);
});

Then(
  '混合账单 {string} 总额等于最近出库费用单结算金额加 {float}，仓维度为隔离仓',
  async function (this: FleexWorld, billAlias: string, genericAmount: number) {
    const bill = this.r51Bills[billAlias];
    const doc = this.wp09OutboundFeeDoc;
    assert.ok(bill && doc);
    assert.ok(
      approx(Number(bill.totalAmount), Number(doc.settlementAmount) + genericAmount),
      `混合账单总额 ${bill.totalAmount} ≠ 费用单结算 ${doc.settlementAmount} + ${genericAmount}`,
    );
    assert.ok(bill.warehouseId, '混合账单仓维度只看费用单、应为隔离仓');
  },
);
