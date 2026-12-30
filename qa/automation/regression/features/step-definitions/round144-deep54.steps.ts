import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 144 轮 · 深挖五十四轮黑盒（backend §174）：
 * 充值 RC/账单 BL/通用费用 GF 单号此前时间戳+4 位随机，
 * 同秒并发可撞 (tenant_id, doc_no) 唯一约束整事务 500；
 * 改 SequenceAllocator 序列分配（后缀 6 位）后并发恒异。
 * 造景：演示客户并发提交充值（serialNo 各异避幂等）；
 * 通用费用经财务角色员工并发创建，再逐条生成账单并发核 BL。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const A = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;
const EMP_PW = 'R144Emp!2345';
const N = 24;

let seq = 0;
let finTok: string | undefined;

function assertDocNos(docNos: string[], prefix: string) {
  assert.equal(docNos.length, N, `${prefix} 应回 ${N} 个单号`);
  assert.equal(new Set(docNos).size, N, `${prefix} 并发单号须恒异：${docNos.join(',')}`);
  for (const no of docNos) {
    assert.match(no, new RegExp(`^${prefix}\\d{14}\\d{6}$`), `${prefix} 单号格式前缀+时间戳+6 位序列：${no}`);
  }
}

async function financeToken(world: FleexWorld): Promise<string> {
  if (finTok) return finTok;
  seq += 1;
  const admin = await employeeToken();
  const roleRes = await world.client.request(
    'POST',
    '/api/omp/roles',
    { name: `R144财务角色-${RUN}-${seq}`, ompPermissions: ['OMP-10.1.7', 'OMP-10.1.1'], wmsPermissions: [] },
    admin,
  );
  mustOk(roleRes, '建 R144 财务角色');
  const account = `r144fin${RUN.toLowerCase()}${seq}`;
  const empRes = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: 'R144财务员工', password: EMP_PW, roleId: (roleRes.body.data as any).id },
    admin,
  );
  mustOk(empRes, '建 R144 财务员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R144 财务员工登录 HTTP ${login.status}`);
  finTok = body.data.token as string;
  return finTok;
}

// ------------------------------------------------------------ R144-01

Then(
  '并发充值单号序列语义正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    seq += 1;
    const batch = seq;
    const results = await Promise.all(
      Array.from({ length: N }, (_, i) =>
        this.client.submitRecharge(A, CID, {
          amount: 0.01,
          currency: 'USD',
          serialNo: `R144-${RUN}-${batch}-${i}`,
        }),
      ),
    );
    for (const r of results) {
      assert.equal(r.status, 200, `并发充值应全 200，实际 ${r.status}：${JSON.stringify(r.body)}`);
    }
    assertDocNos(results.map((r) => (r.body.data as any).docNo as string), 'RC');
  },
);

// ------------------------------------------------------------ R144-02

Then(
  '并发通用费用账单单号序列语义正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    const tok = await financeToken(this);
    const fees = await Promise.all(
      Array.from({ length: N }, (_, i) =>
        this.client.request(
          'POST',
          '/api/omp/generic-fee-records',
          { customerId: CID, amount: 0.01, currency: 'USD', remark: `R144-${RUN}-${i}` },
          tok,
        ),
      ),
    );
    for (const r of fees) {
      assert.equal(r.status, 200, `并发通用费用应全 200，实际 ${r.status}：${JSON.stringify(r.body)}`);
    }
    assertDocNos(fees.map((r) => (r.body.data as any).docNo as string), 'GF');

    const admin = await employeeToken();
    const bills = await Promise.all(
      fees.map((f) =>
        this.client.request(
          'POST',
          '/api/omp/bills',
          { customerId: CID, feeDocIds: [], genericFeeRecordIds: [(f.body.data as any).id] },
          admin,
        ),
      ),
    );
    for (const r of bills) {
      assert.equal(r.status, 200, `并发账单应全 200，实际 ${r.status}：${JSON.stringify(r.body)}`);
    }
    assertDocNos(bills.map((r) => (r.body.data as any).docNo as string), 'BL');
  },
);
