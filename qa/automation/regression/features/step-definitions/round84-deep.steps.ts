import { Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken, omsToken } from '../../../lib/auth';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 84 轮 · 深挖腿 step 定义。
 * 口径：backend/README 深挖节（余额过账悲观行锁串行化 +
 * 认领/入库/退件/员工四面 LIKE 通配符转义，§118 深挖节）。
 * 并发过账黑盒：20 笔充值先串行提交、再 Promise.all 并发
 * 审核入账，断言余额增量恰为总额、20 条 RECHARGE_CREDIT
 * 流水 balanceAfter 恰为基线+1..+20 各一次（丢更新或链
 * 断裂都会出现重复/缺失余额点）。
 * keyword 字面：每面造含通配符的命中件与同形对照件
 * （% 对 X、_ 对 X），keyword 含通配符时只命中字面件。
 * 模拟器为后端单测资产、REST 不可达，报告登记独立复跑。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const ACCT = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;
const WH = seed.WAREHOUSE_ID;

let seq = 0;
const empIds: number[] = [];

async function omsGet(world: FleexWorld, path: string) {
  const tok = await omsToken(ACCT);
  const sep = path.includes('?') ? '&' : '?';
  return world.client.request(
    'GET', `${path}${sep}account=${encodeURIComponent(ACCT)}`, undefined, tok);
}

async function empGet(world: FleexWorld, path: string) {
  return world.client.request('GET', path, undefined, await employeeToken());
}

After(async function (this: FleexWorld) {
  for (const id of empIds.splice(0)) {
    await this.client.setEmployeeStatus(id, 'DISABLED').catch(() => undefined);
  }
});

// ---------------------------------------------------------- 并发过账

Then('并发过账余额与流水链正确', async function (this: FleexWorld) {
  const N = 20;
  const AMOUNT = 1;
  const baseRes = await this.client.ompBalance(CID);
  mustOk(baseRes, 'R84 余额基线');
  const base = Number(baseRes.body.data);

  const ids: number[] = [];
  for (let i = 0; i < N; i += 1) {
    seq += 1;
    const serialNo = `R84-CONC-${RUN}-${seq}`;
    const sub = await this.client.submitRecharge(ACCT, CID,
      { currency: 'USD', amount: AMOUNT, serialNo });
    mustOk(sub, `提交 R84 充值 ${i + 1}`);
    let rid = (sub.body.data as any)?.id as number | undefined;
    if (!rid) {
      const pend = await this.client.pendingRecharges();
      mustOk(pend, 'R84 待审核充值列表');
      const row = (pend.body.data as any[]).find((r) => r.serialNo === serialNo);
      assert.ok(row, '待审核列表应含本笔充值');
      rid = row.id;
    }
    ids.push(rid!);
  }

  const results = await Promise.all(ids.map((id) => this.client.approveRecharge(id)));
  results.forEach((r, i) => mustOk(r, `并发审核 R84 充值 ${i + 1}`));

  const afterRes = await this.client.ompBalance(CID);
  mustOk(afterRes, 'R84 并发后余额');
  const after = Number(afterRes.body.data);
  assert.ok(Math.abs(after - base - N * AMOUNT) < 0.00005,
    `并发入账后余额应增 ${N * AMOUNT}：基线 ${base} → ${after}`);

  const flowsRes = await this.client.ompFlows(CID);
  mustOk(flowsRes, 'R84 资金流水');
  const mine = (flowsRes.body.data as any[]).filter(
    (f) => f.type === 'RECHARGE_CREDIT' && ids.includes(Number(f.refId)));
  assert.equal(mine.length, N, `本卷入账流水应 ${N} 条，实际 ${mine.length}`);
  const points = mine.map((f) => Math.round((Number(f.balanceAfter) - base) * 10000))
    .sort((a, b) => a - b);
  const expected = Array.from({ length: N }, (_, i) => (i + 1) * AMOUNT * 10000);
  assert.deepEqual(points, expected,
    `流水 balanceAfter 应恰为基线+1..+${N} 各一次（无丢更新/链断裂）：${JSON.stringify(points)}`);
});

// ---------------------------------------------------------- keyword 字面

interface Fixture { hit: string; control: string; keyword: string }

function fixture(surface: string, wild: string): Fixture {
  // 命中件含通配符、对照件同位为 X；keyword 含通配符时
  // 未转义会同时命中对照件，转义后只命中字面件。
  const hit = `R84${surface}A${wild}B-${RUN}`;
  const control = `R84${surface}AXB-${RUN}`;
  return { hit, control, keyword: `R84${surface}A${wild}B` };
}

async function makeInbound(world: FleexWorld, trackingNo: string) {
  const res = await world.client.createInboundOrder(ACCT, {
    customerId: CID, warehouseId: WH, arrivalType: 'CARTON',
    trackingNo, lines: [{ productId: seed.PRODUCT_ID_SKU, forecastQty: 1 }],
  });
  mustOk(res, `建 R84 入库单 ${trackingNo}`);
}

async function makeClaim(world: FleexWorld, trackingNo: string) {
  const res = await world.client.createClaim({ warehouseId: WH, trackingNo });
  mustOk(res, `建 R84 认领单 ${trackingNo}`);
}

async function makeReturn(world: FleexWorld, trackingNo: string) {
  const res = await world.client.createReturnOrder(ACCT, {
    type: 'BUYER', customerId: CID, warehouseId: WH, trackingNo, fba: false,
    lines: [{ productId: seed.PRODUCT_ID_SKU, forecastQty: 1 }],
  });
  mustOk(res, `建 R84 退件单 ${trackingNo}`);
}

async function makeEmployee(world: FleexWorld, name: string) {
  seq += 1;
  const admin = await employeeToken();
  const roleRes = await world.client.request('POST', '/api/omp/roles',
    { name: `R84角色-${RUN}-${seq}`, ompPermissions: [], wmsPermissions: [] }, admin);
  mustOk(roleRes, '建 R84 角色');
  const res = await world.client.createEmployee({
    account: `r84emp${RUN.toLowerCase()}${seq}`,
    name, password: 'R84Emp!2345', roleId: (roleRes.body.data as any).id,
  });
  mustOk(res, `建 R84 员工 ${name}`);
  empIds.push((res.body.data as any).id);
}

function assertLiteral(rows: any[], f: Fixture, field: string, surface: string) {
  const values = rows.map((r) => String(r[field]));
  assert.ok(values.includes(f.hit),
    `${surface} keyword=${f.keyword} 应命中字面件 ${f.hit}，实际 ${JSON.stringify(values)}`);
  assert.ok(!values.includes(f.control),
    `${surface} keyword=${f.keyword} 不应通配命中对照件 ${f.control}`);
  for (const v of values) {
    assert.ok(v.toLowerCase().includes(f.keyword.toLowerCase()),
      `${surface} 命中行 ${v} 应字面含 keyword ${f.keyword}`);
  }
}

async function keywordLeg(world: FleexWorld, wild: string) {
  const inF = fixture('IN', wild);
  const clF = fixture('CL', wild);
  const rtF = fixture('RT', wild);
  const emF = fixture('EM', wild);

  await makeInbound(world, inF.hit);
  await makeInbound(world, inF.control);
  await makeClaim(world, clF.hit);
  // §142 同仓活跃认领查重后，对照件须逐腿唯一（两腿对照号同形会撞查重）
  await makeClaim(world, `${clF.control}${wild}`);
  await makeReturn(world, rtF.hit);
  await makeReturn(world, rtF.control);
  await makeEmployee(world, emF.hit);
  await makeEmployee(world, emF.control);

  // 四面全跑汇总：任一面失败不掩盖其余面结论（缺陷范围一次摸清）
  const failures: string[] = [];
  const check = (surface: string, fn: () => void) => {
    try { fn(); } catch (e) { failures.push(`${surface}：${(e as Error).message}`); }
  };

  const inbound = await world.client.omsInboundList(ACCT,
    { keyword: inF.keyword, size: 50 });
  mustOk(inbound, 'R84 入库 keyword 列表');
  check('入库面', () =>
    assertLiteral((inbound.body.data as any).items, inF, 'trackingNo', '入库面'));

  const claims = await empGet(world,
    `/api/omp/claims?keyword=${encodeURIComponent(clF.keyword)}&size=50`);
  mustOk(claims, 'R84 认领 keyword 列表');
  check('认领面', () =>
    assertLiteral((claims.body.data as any).items, clF, 'trackingNo', '认领面'));

  const returns = await omsGet(world,
    `/api/oms/return-orders?keyword=${encodeURIComponent(rtF.keyword)}&size=50`);
  mustOk(returns, 'R84 退件 keyword 列表');
  check('退件面', () =>
    assertLiteral((returns.body.data as any).items, rtF, 'trackingNo', '退件面'));

  const employees = await empGet(world,
    `/api/omp/employees?keyword=${encodeURIComponent(emF.keyword)}&size=50`);
  mustOk(employees, 'R84 员工 keyword 列表');
  const empData = employees.body.data as any;
  check('员工面', () =>
    assertLiteral(empData.items ?? empData, emF, 'name', '员工面'));

  assert.deepEqual(failures, [], `keyword 字面匹配失败面：\n${failures.join('\n')}`);
}

Then('keyword 百分号字面匹配正确', async function (this: FleexWorld) {
  await keywordLeg(this, '%');
});

Then('keyword 下划线字面匹配正确', async function (this: FleexWorld) {
  await keywordLeg(this, '_');
});
