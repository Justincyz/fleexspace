import { After, Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import type { FleexWorld } from '../support/world';
import { loadSeedEnv } from '../../../lib/seed-env';
import {
  insertCandidateEmployeesFixture,
  deleteCandidateEmployeesFixture,
} from '../../../lib/db';
import { mustOk } from './wp07.steps';

/**
 * 第 61 轮 · 盘点 A7/A8 + A11/A12 核验 step 定义。
 * 口径：backend/README §87/§88 + frontend/README §68/§69。
 * 员工/客户造景复用 p0011 卷 step，隔离仓/方案/费用项/试算行
 * 断言复用 wp07 + feeitem-scalars 卷 step；本文件只补绑定清单
 * 分页、候选全量、逐箱试算双端与门槛构成四组断言。
 * 候选夹具前缀带运行后缀，After 兜底清理（场景内已清亦幂等）。
 */
const seed = loadSeedEnv();
const CID = seed.CUSTOMER_ID;
const RUN = Date.now().toString(36);
const CAND_PREFIX = `r61cand${RUN}-`;
let candFixtureLive = false;

After(async function () {
  if (candFixtureLive) {
    await deleteCandidateEmployeesFixture(CAND_PREFIX).catch(() => undefined);
    candFixtureLive = false;
  }
});

const isoToday = () => {
  const d = new Date();
  const mm = String(d.getMonth() + 1).padStart(2, '0');
  const dd = String(d.getDate()).padStart(2, '0');
  return `${d.getFullYear()}-${mm}-${dd}`;
};

function assertAmount(actual: unknown, expected: number, where: string) {
  assert.ok(
    actual !== null &&
      actual !== undefined &&
      Math.abs(Number(actual) - expected) < 1e-9,
    `${where} 应为 ${expected}（场景自设输入推导），实际 ${JSON.stringify(actual)}`,
  );
}

function opLine(trial: any, itemName: string) {
  return (trial.lines as any[]).find(
    (l) => l.kind === 'OPERATION_FEE' && l.name === itemName,
  );
}

// ------------------------------------------------------------ A7 绑定分页

Then(
  '绑定清单按员工 {string} 分页形状正确且两页不重不漏',
  async function (this: FleexWorld, empAlias: string) {
    const emp = this.p11Employees[empAlias];
    assert.ok(emp, `员工别名 ${empAlias} 未建`);
    const page0 = await this.client.empGet(
      `/api/omp/employee-customer-bindings?employeeId=${emp.id}&page=0&size=1`,
    );
    mustOk(page0, '绑定清单按员工第 0 页');
    const d0 = page0.body.data as any;
    assert.equal(d0.total, 2, `按员工筛选 total 应为 2，实际 ${d0.total}`);
    assert.equal(d0.page, 0);
    assert.equal(d0.size, 1);
    assert.equal(d0.items.length, 1);
    assert.equal(d0.items[0].employeeId, emp.id);
    const page1 = await this.client.empGet(
      `/api/omp/employee-customer-bindings?employeeId=${emp.id}&page=1&size=1`,
    );
    mustOk(page1, '绑定清单按员工第 1 页');
    const d1 = page1.body.data as any;
    assert.equal(d1.total, 2);
    assert.equal(d1.items.length, 1);
    assert.notEqual(
      d1.items[0].customerId,
      d0.items[0].customerId,
      '两页客户不应重复',
    );
    const ids = [d0.items[0].customerId, d1.items[0].customerId].sort();
    const expected = [
      this.p11Customers['绑一'].id,
      this.p11Customers['绑二'].id,
    ].sort();
    assert.deepEqual(ids, expected, '两页合集应恰为两名绑定客户');
    assert.ok(
      d0.items[0].customerId < d1.items[0].customerId,
      '绑定清单应按客户 id 升序',
    );
    const beyond = await this.client.empGet(
      `/api/omp/employee-customer-bindings?employeeId=${emp.id}&page=9&size=1`,
    );
    mustOk(beyond, '绑定清单越界页');
    assert.equal((beyond.body.data as any).total, 2, '越界页 total 不变');
    assert.equal((beyond.body.data as any).items.length, 0, '越界页空 items');
  },
);

Then(
  '绑定清单未绑定筛选含客户 {string} 且行内员工为空',
  async function (this: FleexWorld, custAlias: string) {
    const cust = this.p11Customers[custAlias];
    assert.ok(cust, `客户别名 ${custAlias} 未建`);
    // 未绑定宇宙含存量客户，逐页拉至 total 耗尽定位本场景客户。
    let found: any;
    for (let page = 0; page < 50 && !found; page++) {
      const res = await this.client.empGet(
        `/api/omp/employee-customer-bindings?unboundOnly=true&page=${page}&size=200`,
      );
      mustOk(res, `绑定清单未绑定第 ${page} 页`);
      const d = res.body.data as any;
      for (const row of d.items) {
        assert.strictEqual(
          row.employeeId,
          null,
          `未绑定筛选行 employeeId 应显式为 null，实际 ${JSON.stringify(row)}`,
        );
      }
      found = d.items.find((r: any) => r.customerId === cust.id);
      if ((page + 1) * d.size >= d.total) break;
    }
    assert.ok(found, `未绑定筛选应含客户 ${custAlias}（id=${cust.id}）`);
  },
);

Then(
  '绑定清单默认分页形状正确',
  async function (this: FleexWorld) {
    const res = await this.client.empGet('/api/omp/employee-customer-bindings');
    mustOk(res, '绑定清单默认分页');
    const d = res.body.data as any;
    assert.ok(!Array.isArray(d), '绑定清单响应不应再为裸数组（A7 分页形状）');
    assert.ok(Array.isArray(d.items), 'items 应为数组');
    assert.equal(typeof d.total, 'number');
    assert.equal(d.page, 0, '默认 page 应为 0');
    assert.equal(d.size, 50, '默认 size 应为 50');
    assert.equal(d.items.length, Math.min(50, d.total));
  },
);

Then('绑定清单非法分页与筛选互斥均回 400', async function (this: FleexWorld) {
  const emp = this.p11Employees['责'];
  const cases = [
    '/api/omp/employee-customer-bindings?size=201',
    '/api/omp/employee-customer-bindings?size=0',
    '/api/omp/employee-customer-bindings?page=-1',
    `/api/omp/employee-customer-bindings?employeeId=${emp.id}&unboundOnly=true`,
  ];
  for (const path of cases) {
    const res = await this.client.empGet(path);
    assert.equal(
      res.status,
      400,
      `${path} 应回 400 明示不静默钳制，实际 ${res.status}：${JSON.stringify(res.body)}`,
    );
  }
});

// ------------------------------------------------------------ A8 候选全量

Then(
  '候选端点在 205 名夹具员工下全量下发不截断且收窄正确',
  { timeout: 60000 },
  async function (this: FleexWorld) {
    await insertCandidateEmployeesFixture({
      tenantId: seed.TENANT_ID,
      accountPrefix: CAND_PREFIX,
      count: 205,
    });
    candFixtureLive = true;
    try {
      const all = await this.client.empGet('/api/omp/employees/candidates');
      mustOk(all, '员工候选全量');
      const rows = all.body.data as any[];
      assert.ok(Array.isArray(rows), '候选响应应为数组（全量不分页）');
      const mine = rows.filter((r) => String(r.account).startsWith(CAND_PREFIX));
      assert.equal(
        mine.length,
        205,
        `夹具 205 名候选应全量下发不受 size=200 截断，实际 ${mine.length}（候选总行数 ${rows.length}）`,
      );
      assert.ok(rows.length > 200, `候选总行数应超 200，实际 ${rows.length}`);
      assert.equal(mine[204].account, `${CAND_PREFIX}204`, '尾行应为第 205 名');
      const ids = rows.map((r) => r.id as number);
      assert.deepEqual(ids, [...ids].sort((a, b) => a - b), '候选应 id 升序');
      for (const r of rows) {
        assert.ok(!('passwordHash' in r), `候选行不应含 passwordHash：${r.account}`);
      }
      const enabled = await this.client.empGet(
        '/api/omp/employees/candidates?status=ENABLED',
      );
      mustOk(enabled, '员工候选 status 收窄');
      const enabledMine = (enabled.body.data as any[]).filter((r) =>
        String(r.account).startsWith(CAND_PREFIX),
      );
      assert.equal(enabledMine.length, 204, 'status=ENABLED 应滤除首名停用夹具');
      const kw = await this.client.empGet(
        `/api/omp/employees/candidates?keyword=${encodeURIComponent(`${CAND_PREFIX}20`)}`,
      );
      mustOk(kw, '员工候选 keyword 收窄');
      const kwRows = kw.body.data as any[];
      assert.equal(kwRows.length, 5, `keyword 应收窄至 200–204 共 5 名，实际 ${kwRows.length}`);
      assert.equal(kwRows[4].account, `${CAND_PREFIX}204`);
    } finally {
      await deleteCandidateEmployeesFixture(CAND_PREFIX);
      candFixtureLive = false;
    }
    const after = await this.client.empGet(
      `/api/omp/employees/candidates?keyword=${encodeURIComponent(CAND_PREFIX)}`,
    );
    mustOk(after, '候选夹具清理后复查');
    assert.equal(
      (after.body.data as any[]).length,
      0,
      '夹具员工清理后候选不应残留（防污染后续卷）',
    );
  },
);

// ------------------------------------------------------------ A12 逐箱试算

Then(
  '逐箱试算 OMP 与 OMS 同值且省略空集与负值 400 口径正确',
  async function (this: FleexWorld) {
    assert.ok(this.wp07WarehouseId, '应先建隔离仓库');
    const base = {
      customerId: CID,
      warehouseId: this.wp07WarehouseId!,
      channelCode: 'USPS',
      businessDate: isoToday(),
      qty: 3,
      actualWeightKg: 63.5,
    };
    // 省略逐箱事实 = 空箱集：合格箱费不出线（不伪造箱数）。
    const omitted = await this.client.trialOutbound(base);
    mustOk(omitted, 'OMP 试算省略逐箱');
    assert.ok(
      !opLine(omitted.body.data, 'R61-合格箱费'),
      `省略 boxWeightsLb 时合格箱费不应出线，实际行：${JSON.stringify((omitted.body.data as any).lines)}`,
    );
    // 逐箱 [10,50,80]lb、上限 50（含等于）→ 2 箱合格 × 2 = 4，OMP/OMS 同值。
    const withBoxes = { ...base, boxWeightsLb: [10, 50, 80] };
    const omp = await this.client.trialOutbound(withBoxes);
    mustOk(omp, 'OMP 逐箱试算');
    const ompLine = opLine(omp.body.data, 'R61-合格箱费');
    assert.ok(ompLine, 'OMP 逐箱试算应含合格箱费行');
    assertAmount(ompLine.amount, 4, 'OMP 合格箱费（2 箱 × 2）');
    const oms = await this.client.omsTrialOutbound(seed.OMS_ACCOUNT, withBoxes);
    mustOk(oms, 'OMS 逐箱试算');
    const omsLine = opLine(oms.body.data, 'R61-合格箱费');
    assert.ok(omsLine, 'OMS 逐箱试算应含合格箱费行');
    assertAmount(omsLine.amount, 4, 'OMS 合格箱费（与 OMP 同值）');
    assertAmount(
      (oms.body.data as any).operationFeeTotal,
      Number((omp.body.data as any).operationFeeTotal),
      'OMS/OMP 操作费合计同值',
    );
    // 负逐箱重量：两端均 400 明示，不静默当 0 箱。
    const negative = { ...base, boxWeightsLb: [10, -1] };
    const ompNeg = await this.client.trialOutbound(negative);
    assert.equal(ompNeg.status, 400, `OMP 负逐箱应 400，实际 ${ompNeg.status}`);
    assert.ok(
      String((ompNeg.body as any).message ?? '').includes('逐箱重量不能为负'),
      `OMP 负逐箱文案应明示，实际：${JSON.stringify(ompNeg.body)}`,
    );
    const omsNeg = await this.client.omsTrialOutbound(seed.OMS_ACCOUNT, negative);
    assert.equal(omsNeg.status, 400, `OMS 负逐箱应 400，实际 ${omsNeg.status}`);
    assert.ok(
      String((omsNeg.body as any).message ?? '').includes('逐箱重量不能为负'),
      `OMS 负逐箱文案应明示，实际：${JSON.stringify(omsNeg.body)}`,
    );
  },
);

// ------------------------------------------------------------ A11 门槛构成

Then(
  '门槛构成试算 OMP 与 OMS 操作费同为 94.5 且处理费落 5 档',
  async function (this: FleexWorld) {
    assert.ok(this.wp07WarehouseId, '应先建隔离仓库');
    // frontend §69 夹具构成的操作费侧：89 件 × 1 + 处理费 5 档 + 0.5；
    // 票总重 29.993kg = 66.13lb 落 (60,120] 档得 5，误作 kg 数值
    // （29.993 落 (0,60]）得 2.5——本断言即该单位判别。
    const body = {
      customerId: CID,
      warehouseId: this.wp07WarehouseId!,
      channelCode: 'USPS',
      businessDate: isoToday(),
      qty: 89,
      actualWeightKg: 29.993,
    };
    const omp = await this.client.trialOutbound(body);
    mustOk(omp, 'OMP 门槛构成试算');
    const ompData = omp.body.data as any;
    assertAmount(opLine(ompData, 'R61-出库操作费')?.amount, 89, 'OMP 出库操作费 89×1');
    assertAmount(
      opLine(ompData, 'R61-出库处理费')?.amount,
      5,
      'OMP 出库处理费（66.13lb 落 60–120 档，非 kg 误读 2.5 档）',
    );
    assertAmount(opLine(ompData, 'R61-JDT订单处理费')?.amount, 0.5, 'OMP JDT 订单处理费');
    assertAmount(ompData.operationFeeTotal, 94.5, 'OMP 操作费构成 89+5+0.5');
    const oms = await this.client.omsTrialOutbound(seed.OMS_ACCOUNT, body);
    mustOk(oms, 'OMS 门槛构成试算');
    const omsData = oms.body.data as any;
    assertAmount(opLine(omsData, 'R61-出库处理费')?.amount, 5, 'OMS 出库处理费同档');
    assertAmount(omsData.operationFeeTotal, 94.5, 'OMS 操作费构成与 OMP 同值');
  },
);
