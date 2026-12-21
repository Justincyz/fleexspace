import { Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import * as crypto from 'node:crypto';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 94 轮 · 深挖六轮黑盒（backend/README §129）。
 * ① 并发双审核同一待审充值：恰一 200、另一被状态检查拦下，
 *    余额相对基线恰 +金额一次，引用本单号流水恰一条。
 * ② 通用费用生成账单（出账扣款）后并发双废弃：恰一 200，
 *    冲回恰一次，余额归造景前基线，账单终态已废弃。
 * ③ 接口异常同因去重：结构校验失败推单（lines 空）同外部
 *    单号同因重复推，OPEN 队列同因恰一行；异因（qty 非正）
 *    独立落行；出清后同因再推可再落新行。
 * 造景：财务/对接员工经 REST 建角色+员工（同第 51/56/91 轮
 * 口径）；金额 dummy 且带 RUN 唯一流水号/外部单号；连接收尾
 * 停用，异常行收尾出清，不留 OPEN 残留。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const A = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;
const EMP_PW = 'R94Emp!2345';

let seq = 0;
let finTok: string | undefined;
let intTok: string | undefined;
const connIds: number[] = [];

function approx(a: number, b: number): boolean {
  return Math.abs(a - b) < 0.00005;
}

async function scopedToken(
  world: FleexWorld,
  label: string,
  perms: string[],
): Promise<string> {
  seq += 1;
  const admin = await employeeToken();
  const roleRes = await world.client.request(
    'POST',
    '/api/omp/roles',
    { name: `R94${label}角色-${RUN}-${seq}`, ompPermissions: perms, wmsPermissions: [] },
    admin,
  );
  mustOk(roleRes, `建 R94 ${label}角色`);
  const account = `r94${label}${RUN.toLowerCase()}${seq}`;
  const empRes = await world.client.request(
    'POST',
    '/api/omp/employees',
    {
      account,
      name: `R94${label}员工`,
      password: EMP_PW,
      roleId: (roleRes.body.data as any).id,
    },
    admin,
  );
  mustOk(empRes, `建 R94 ${label}员工`);
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R94 ${label}员工登录 HTTP ${login.status}`);
  return body.data.token as string;
}

async function balance(world: FleexWorld): Promise<number> {
  const res = await world.client.ompBalance(CID);
  mustOk(res, '演示客户余额');
  return Number(res.body.data);
}

After(async function (this: FleexWorld) {
  if (!intTok) return;
  for (const id of connIds.splice(0)) {
    await this.client
      .request('POST', `/api/omp/integration/connections/${id}/disable`, undefined, intTok)
      .catch(() => undefined);
  }
});

Then(
  '并发双审核充值语义正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    seq += 1;
    const amount = 11.11;
    const before = await balance(this);
    const sub = await this.client.submitRecharge(A, CID, {
      currency: 'USD',
      amount,
      serialNo: `R94-${RUN}-${seq}`,
    });
    mustOk(sub, '建 R94 待审充值单');
    const order = sub.body.data as any;

    const results = await Promise.all([
      this.client.approveRecharge(order.id),
      this.client.approveRecharge(order.id),
    ]);
    const ok = results.filter((r) => r.status === 200);
    const blocked = results.filter((r) => r.status !== 200);
    assert.equal(ok.length, 1, `并发双审核恰一成功，实际状态 ${results.map((r) => r.status)}`);
    assert.equal(blocked.length, 1, '并发双审核恰一被拦下');
    assert.ok(
      blocked[0].status >= 400 && blocked[0].status < 500,
      `被拦审核应为 4xx 明示，实际 ${blocked[0].status}：${JSON.stringify(blocked[0].body)}`,
    );

    const after = await balance(this);
    assert.ok(
      approx(after - before, amount),
      `余额应恰入账一次 +${amount}，实际变动 ${after - before}`,
    );
    const flows = await this.client.ompFlows(CID);
    mustOk(flows, 'OMP 资金流水');
    const mine = (flows.body.data as any[]).filter((f) => f.refDocNo === order.docNo);
    assert.equal(mine.length, 1, `引用 ${order.docNo} 流水恰一条，实际 ${mine.length}`);
    assert.ok(approx(Number(mine[0].amount), amount), `流水金额应为 ${amount}`);
  },
);

Then(
  '并发双废弃账单语义正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    if (!finTok) finTok = await scopedToken(this, 'fin', ['OMP-10.1.7', 'OMP-10.1.1']);
    const amount = 22.22;
    const before = await balance(this);
    const rec = await this.client.request(
      'POST',
      '/api/omp/generic-fee-records',
      { customerId: CID, amount, currency: 'USD', remark: `R94-DISCARD-${RUN}` },
      finTok,
    );
    mustOk(rec, '记通用费用（双废弃造景）');
    const billRes = await this.client.request(
      'POST',
      '/api/omp/bills',
      {
        customerId: CID,
        feeDocIds: [],
        genericFeeRecordIds: [(rec.body.data as any).id],
      },
      await employeeToken(),
    );
    mustOk(billRes, '生成账单（双废弃造景）');
    const bill = billRes.body.data as any;
    const afterIssue = await balance(this);
    assert.ok(
      approx(afterIssue - before, -amount),
      `出账应扣款一次 -${amount}，实际变动 ${afterIssue - before}`,
    );

    const results = await Promise.all([
      this.client.discardBill(bill.id),
      this.client.discardBill(bill.id),
    ]);
    const ok = results.filter((r) => r.status === 200);
    const blocked = results.filter((r) => r.status !== 200);
    assert.equal(ok.length, 1, `并发双废弃恰一成功，实际状态 ${results.map((r) => r.status)}`);
    assert.equal(blocked.length, 1, '并发双废弃恰一被拦下');
    assert.ok(
      blocked[0].status >= 400 && blocked[0].status < 500,
      `被拦废弃应为 4xx 明示，实际 ${blocked[0].status}：${JSON.stringify(blocked[0].body)}`,
    );

    const after = await balance(this);
    assert.ok(
      approx(after - before, 0),
      `冲回恰一次余额归基线，实际变动 ${after - before}`,
    );
    const detail = await this.client.getBill(bill.id);
    mustOk(detail, '废弃后账单详情');
    assert.equal((detail.body.data as any).status, 'DISCARDED', '账单应为已废弃终态');
  },
);

interface Cred {
  id: number;
  appKey: string;
  secret: string;
}

async function openConnection(world: FleexWorld): Promise<Cred> {
  if (!intTok) intTok = await scopedToken(world, 'int', ['OMP-11.7']);
  seq += 1;
  const res = await world.client.request(
    'POST',
    '/api/omp/integration/connections',
    {
      customerId: CID,
      sourceSystemCode: `R94ERP-${RUN}-${seq}`,
      environment: 'PRODUCTION',
      warehouseIds: [seed.WAREHOUSE_ID],
      directRelease: false,
    },
    intTok,
  );
  mustOk(res, '登记 R94 连接');
  const id = (res.body.data as any).id as number;
  connIds.push(id);
  const issued = await world.client.request(
    'POST',
    `/api/omp/integration/connections/${id}/approve`,
    undefined,
    intTok,
  );
  mustOk(issued, '开通 R94 连接');
  const d = issued.body.data as any;
  return { id, appKey: d.appKey, secret: d.secret };
}

async function pushRaw(
  world: FleexWorld,
  cred: Cred,
  bodyObj: Record<string, unknown>,
): Promise<any> {
  const body = JSON.stringify(bodyObj);
  const ts = String(Math.floor(Date.now() / 1000));
  const sig = crypto.createHmac('sha256', cred.secret).update(`${ts}.${body}`).digest('hex');
  const resp = await fetch(`${world.client.base}/openapi/v1/orders`, {
    method: 'POST',
    headers: {
      'X-App-Key': cred.appKey,
      'X-Timestamp': ts,
      'X-Signature': sig,
      'Content-Type': 'application/json',
    },
    body,
  });
  const parsed = (await resp.json()) as any;
  assert.equal(resp.status, 200, `推单 HTTP ${resp.status}：${JSON.stringify(parsed)}`);
  return parsed.data;
}

async function openExceptions(world: FleexWorld, connId: number): Promise<any[]> {
  const res = await world.client.request(
    'GET',
    '/api/omp/integration/exceptions?status=OPEN',
    undefined,
    intTok,
  );
  mustOk(res, '接口异常 OPEN 列表');
  return (res.body.data as any[]).filter((e) => e.connectionId === connId);
}

Then(
  '接口异常同因去重语义正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    const cred = await openConnection(this);
    const extNo = `R94-${RUN}-BAD`;
    // 结构校验失败：lines 空（同因载荷）
    const badBody = {
      externalOrderNo: extNo,
      businessIdentityKey: `PLAT-${extNo}`,
      platformOrderNo: `PLAT-${extNo}`,
      externalWarehouseCode: 'DEVWH01',
      externalChannelCode: 'USPS',
      recipientName: 'Buyer',
      recipientCountry: 'US',
      recipientZip: '90210',
      lines: [],
    };
    const first = await pushRaw(this, cred, badBody);
    assert.equal(first.outcome, 'REJECTED', `校验失败推单应 REJECTED：${JSON.stringify(first)}`);
    const second = await pushRaw(this, cred, badBody);
    assert.equal(second.outcome, 'REJECTED', '同因重复推单仍 REJECTED');

    let open = await openExceptions(this, cred.id);
    const sameReason = open.filter((e) => String(e.reason).includes(`（${extNo}）`));
    assert.equal(
      sameReason.length,
      1,
      `同因 OPEN 异常恰一行不刷屏，实际 ${sameReason.length}：${JSON.stringify(sameReason.map((e) => e.reason))}`,
    );
    assert.equal(sameReason[0].type, 'VALIDATION_FAILED');
    const firstId = sameReason[0].id as number;

    // 异因独立落行：qty 非正（另一外部单号）
    const extNo2 = `R94-${RUN}-BAD2`;
    const other = await pushRaw(this, cred, {
      ...badBody,
      externalOrderNo: extNo2,
      businessIdentityKey: `PLAT-${extNo2}`,
      platformOrderNo: `PLAT-${extNo2}`,
      lines: [{ externalSku: 'DEV-SKU-001', qty: 0 }],
    });
    assert.equal(other.outcome, 'REJECTED');
    open = await openExceptions(this, cred.id);
    assert.equal(
      open.filter((e) => String(e.reason).includes(`（${extNo2}）`)).length,
      1,
      '异因应独立落一行',
    );
    assert.equal(open.length, 2, `本连接 OPEN 应恰两行，实际 ${open.length}`);

    // 出清首行后同因再推可再落新行
    const resolved = await this.client.request(
      'POST',
      `/api/omp/integration/exceptions/${firstId}/resolve`,
      { resolution: 'R94 出清探针' },
      intTok,
    );
    mustOk(resolved, '出清首行异常');
    const third = await pushRaw(this, cred, badBody);
    assert.equal(third.outcome, 'REJECTED');
    open = await openExceptions(this, cred.id);
    const relanded = open.filter((e) => String(e.reason).includes(`（${extNo}）`));
    assert.equal(relanded.length, 1, '出清后同因再发应再落一行 OPEN');
    assert.notEqual(relanded[0].id, firstId, '再落应为新行而非复活旧行');

    // 收尾出清本连接全部 OPEN，不留残留
    for (const e of open) {
      await this.client
        .request(
          'POST',
          `/api/omp/integration/exceptions/${e.id}/resolve`,
          { resolution: 'R94 收尾出清' },
          intTok,
        )
        .catch(() => undefined);
    }
  },
);
