import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { employeeToken, omsToken } from '../../../lib/auth';
import { loadSeedEnv } from '../../../lib/seed-env';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 130 轮 · 深挖四十轮黑盒 step 定义。口径：backend/README
 * §160（充值凭证 summary 同形 maxCount=5、容量 breakdownBytes
 * 三分项，契约 OMP v1.0.65 / OMS v1.0.46）+ frontend §133。
 * 造景：0.01 dummy 待审充值单 + PDF 凭证，收尾 OMP 驳回。
 * 前端腿见 qa/e2e round130。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const A = seed.OMS_ACCOUNT;
const A2 = seed.OMS_ACCOUNT2;
const CID = seed.CUSTOMER_ID;
const PDF = Buffer.from('%PDF-1.7\n%fleex-qa-r130-voucher\n', 'utf8');
let seq = 0;

async function makeRecharge(world: FleexWorld): Promise<number> {
  seq += 1;
  const res = await world.client.submitRecharge(A, CID, {
    currency: 'USD',
    amount: 0.01,
    serialNo: `R130-${RUN}-${seq}`,
  });
  mustOk(res, '建 R130 待审充值单');
  return (res.body.data as any).id as number;
}

async function summaryOms(world: FleexWorld, id: number, account = A) {
  return world.client.request(
    'GET',
    `/api/oms/billing/recharges/${id}/voucher/summary?account=${encodeURIComponent(account)}`,
    undefined,
    await omsToken(account),
  );
}

async function summaryOmp(world: FleexWorld, id: number) {
  return world.client.request(
    'GET',
    `/api/omp/recharges/${id}/voucher/summary`,
    undefined,
    await employeeToken(),
  );
}

Then('充值凭证summary语义正确', { timeout: 240000 }, async function (this: FleexWorld) {
  const id = await makeRecharge(this);
  try {
    // 空集双端同数：count 0 / remaining 5 / maxCount 5 / 单文件 10MiB
    for (const [end, res] of [
      ['OMS', await summaryOms(this, id)],
      ['OMP', await summaryOmp(this, id)],
    ] as const) {
      mustOk(res, `${end} 凭证 summary 空集`);
      const s = res.body.data as any;
      assert.equal(s.count, 0, `${end} 空集 count`);
      assert.equal(s.totalSizeBytes, 0, `${end} 空集 totalSizeBytes`);
      assert.equal(s.maxCount, 5, `${end} maxCount=5`);
      assert.equal(s.maxFileSizeBytes, 10 * 1024 * 1024, `${end} 单文件上限 10MiB`);
      assert.equal(s.remainingCount, 5, `${end} 空集 remaining=5`);
    }

    // 上传两份：count/total 递增、remaining 5→4→3，双端同数
    for (let i = 1; i <= 2; i += 1) {
      const up = await this.client.uploadRechargeVoucher(A, id, `r130-voucher-${i}.pdf`, PDF);
      mustOk(up, `上传第 ${i} 份凭证`);
      const oms = await summaryOms(this, id);
      const omp = await summaryOmp(this, id);
      mustOk(oms, 'OMS summary 上传后');
      mustOk(omp, 'OMP summary 上传后');
      assert.deepEqual(omp.body.data, oms.body.data, '双端 summary 应同数');
      const s = oms.body.data as any;
      assert.equal(s.count, i, `count 应为 ${i}`);
      assert.equal(s.totalSizeBytes, PDF.length * i, 'totalSizeBytes 应逐份累加');
      assert.equal(s.remainingCount, 5 - i, `remaining 应递减至 ${5 - i}`);
    }

    // 定界：他客户 OMS 404、未知单双端 404
    assert.equal((await summaryOms(this, id, A2)).status, 404, '他客户 summary 应 404');
    assert.equal((await summaryOms(this, 999999999)).status, 404, '未知单 OMS summary 应 404');
    assert.equal((await summaryOmp(this, 999999999)).status, 404, '未知单 OMP summary 应 404');
  } finally {
    await this.client.rejectRecharge(id).catch(() => undefined);
  }
});

let annTok: string | undefined;

/** 公告管理员令牌（容量面要公告详情权限，qaauto 无 OMP-7 节点，同 R80 先例）。 */
async function annAdmin(world: FleexWorld): Promise<string> {
  if (annTok) return annTok;
  const admin = await employeeToken();
  const role = await world.client.request(
    'POST',
    '/api/omp/roles',
    {
      name: `R130公告角色-${RUN}`,
      ompPermissions: ['OMP-7.2.1', 'OMP-7.2.3', 'OMP-7.2.6'],
      wmsPermissions: [],
    },
    admin,
  );
  mustOk(role, '建 R130 公告角色');
  const account = `r130ann${RUN.toLowerCase()}`;
  const emp = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: 'R130公告员工', password: 'R130Emp!2345', roleId: (role.body.data as any).id },
    admin,
  );
  mustOk(emp, '建 R130 公告员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: 'R130Emp!2345' }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R130 公告员工登录 HTTP ${login.status}`);
  annTok = body.data.token as string;
  return annTok;
}

Then('容量水位分项语义正确', { timeout: 240000 }, async function (this: FleexWorld) {
  const capacity = async () => {
    const res = await this.client.request(
      'GET',
      '/api/omp/announcements/attachment-capacity',
      undefined,
      await annAdmin(this),
    );
    mustOk(res, '容量水位回读');
    return res.body.data as any;
  };
  const assertBreakdown = (cap: any, what: string) => {
    assert.ok(cap.breakdownBytes, `${what} 应下发 breakdownBytes：${JSON.stringify(cap)}`);
    const { announcement, voucher, ticket } = cap.breakdownBytes;
    for (const [k, v] of Object.entries({ announcement, voucher, ticket })) {
      assert.equal(typeof v, 'number', `${what} 分项 ${k} 应为数字`);
      assert.ok((v as number) >= 0, `${what} 分项 ${k} 不应为负`);
    }
    assert.equal(
      announcement + voucher + ticket,
      cap.usedBytes,
      `${what} 三分项和应等于 usedBytes（${announcement}+${voucher}+${ticket} vs ${cap.usedBytes}）`,
    );
  };

  const before = await capacity();
  assertBreakdown(before, '上传前');

  // 上传一份凭证：voucher 分项与 usedBytes 同步增加该文件字节，分项和仍=已用
  const id = await makeRecharge(this);
  try {
    const up = await this.client.uploadRechargeVoucher(A, id, 'r130-capacity.pdf', PDF);
    mustOk(up, '上传容量核验凭证');
    const after = await capacity();
    assertBreakdown(after, '上传后');
    assert.equal(
      after.breakdownBytes.voucher - before.breakdownBytes.voucher,
      PDF.length,
      'voucher 分项应增加凭证字节数',
    );
    assert.equal(after.usedBytes - before.usedBytes, PDF.length, 'usedBytes 应同步增加');
    assert.equal(
      after.breakdownBytes.announcement,
      before.breakdownBytes.announcement,
      'announcement 分项不应被凭证上传影响',
    );
    assert.equal(
      after.breakdownBytes.ticket,
      before.breakdownBytes.ticket,
      'ticket 分项不应被凭证上传影响',
    );
  } finally {
    await this.client.rejectRecharge(id).catch(() => undefined);
  }
});
