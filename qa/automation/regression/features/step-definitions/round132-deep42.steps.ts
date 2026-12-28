import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import * as zlib from 'node:zlib';
import { employeeToken } from '../../../lib/auth';
import { runSql } from '../../../lib/db';
import { loadSeedEnv } from '../../../lib/seed-env';
import { DEMO_CREDENTIALS } from '../../../fixtures/scenarios';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 132 轮 · 深挖四十二轮黑盒（backend §162）：① 账单导出补
 * 通用费用明细段——含冲减负行，明细和=账单总额，任务中心导出
 * 计数含通用费用行；② bind-token 清理调度面——QA 栈 run-all
 * 注入快速 cron + cleanup-retention-days=0，故意不注入
 * cleanup-dry-run，调度审计行须 dryRun=true/deleted=0 且终态
 * 令牌仍在列（默认开只报不删，D0020）。断言全走 REST。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const WH = seed.WAREHOUSE_ID;
let seq = 0;

async function emp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await employeeToken());
}

/** 通用费用创建须财务节点（qaauto 无 OMP-10，R51 先例）：建角色/员工本人令牌。 */
let finTok: string | undefined;
async function fin(world: FleexWorld, method: string, path: string, body?: unknown) {
  if (!finTok) {
    seq += 1;
    const role = await emp(world, 'POST', '/api/omp/roles', {
      name: `R132财务-${RUN}-${seq}`,
      ompPermissions: ['OMP-10.1.7', 'OMP-10.1.1'],
      wmsPermissions: [],
    });
    mustOk(role, '建 R132 财务角色');
    const account = `r132fin${RUN.toLowerCase()}${seq}`;
    mustOk(await emp(world, 'POST', '/api/omp/employees', {
      account, name: 'R132财务', password: 'R132Fin!2345', roleId: (role.body.data as any).id,
    }), '建 R132 财务员工');
    const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
      method: 'POST',
      headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
      body: JSON.stringify({ account, password: 'R132Fin!2345' }),
    });
    const loginBody = (await login.json()) as any;
    assert.equal(login.status, 200, `R132 财务登录 ${JSON.stringify(loginBody)}`);
    finTok = loginBody.data.token as string;
  }
  return world.client.request(method, path, body, finTok);
}

/** xlsx（zip）内 sheet1.xml 原文：中央目录定位后 inflate。 */
function sheetXml(base64: string): string {
  const buf = Buffer.from(base64, 'base64');
  assert.ok(buf.length > 0 && buf[0] === 0x50 && buf[1] === 0x4b, '导出文件应为 xlsx（PK 头）');
  let eocd = -1;
  for (let i = buf.length - 22; i >= 0; i--) {
    if (buf.readUInt32LE(i) === 0x06054b50) { eocd = i; break; }
  }
  assert.ok(eocd >= 0, 'xlsx 应含 zip 中央目录');
  let off = buf.readUInt32LE(eocd + 16);
  const count = buf.readUInt16LE(eocd + 10);
  for (let n = 0; n < count; n++) {
    assert.equal(buf.readUInt32LE(off), 0x02014b50, '中央目录项签名');
    const method = buf.readUInt16LE(off + 10);
    const compSize = buf.readUInt32LE(off + 20);
    const nameLen = buf.readUInt16LE(off + 28);
    const extraLen = buf.readUInt16LE(off + 30);
    const commentLen = buf.readUInt16LE(off + 32);
    const localOff = buf.readUInt32LE(off + 42);
    const name = buf.toString('utf8', off + 46, off + 46 + nameLen);
    if (name.endsWith('sheet1.xml')) {
      const lNameLen = buf.readUInt16LE(localOff + 26);
      const lExtraLen = buf.readUInt16LE(localOff + 28);
      const dataStart = localOff + 30 + lNameLen + lExtraLen;
      const comp = buf.subarray(dataStart, dataStart + compSize);
      const raw = method === 8 ? zlib.inflateRawSync(comp) : comp;
      return raw.toString('utf8');
    }
    off += 46 + nameLen + extraLen + commentLen;
  }
  assert.fail('xlsx 内未找到 sheet1.xml');
}

// ---------------------------------------------------------- R132-01
Then('账单导出通用费用明细语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  seq += 1;
  const adminAccount = `r132c${RUN.toLowerCase()}${seq}`;
  const cust = await emp(this, 'POST', '/api/omp/customers', {
    name: `R132客户-${RUN}`,
    adminAccount,
    adminPassword: DEMO_CREDENTIALS.omsPassword,
    email: `${adminAccount}@example.com`,
    phone: '13900000000',
    overseasWarehouseCustomer: true,
    usableWarehouseIds: [WH],
  });
  mustOk(cust, '建 R132 客户');
  const customerId = (cust.body.data as any).id as number;

  const fees: any[] = [];
  for (const [amount, remark] of [[120.5, `头程海运费R132-${RUN}`], [-20.5, `冲减R132-${RUN}`]] as const) {
    const res = await fin(this, 'POST', '/api/omp/generic-fee-records', {
      customerId, amount, currency: 'USD', remark,
    });
    mustOk(res, `记通用费用 ${remark}`);
    fees.push(res.body.data);
  }

  const billRes = await emp(this, 'POST', '/api/omp/bills', {
    customerId, feeDocIds: [], genericFeeRecordIds: fees.map((f) => f.id),
  });
  mustOk(billRes, '生成账单');
  const bill = billRes.body.data as any;
  assert.equal(Number(bill.totalAmount), 100, `账单总额应为 100，实际 ${bill.totalAmount}`);

  const taskRes = await emp(this, 'POST', `/api/omp/bills/${bill.id}/export`, {});
  mustOk(taskRes, '导出账单');
  const task = taskRes.body.data as any;
  assert.equal(task.type, 'BILL_EXPORT');
  assert.equal(task.status, 'SUCCESS', `导出任务应 SUCCESS：${JSON.stringify(task.failureReason ?? '')}`);
  assert.equal(Number(task.docCount), 2, `导出计数须含通用费用 2 行，实际 ${task.docCount}`);

  const sheet = sheetXml(String(task.fileContent ?? ''));
  assert.ok(sheet.includes('通用费用单号'), '导出须含通用费用明细段');
  for (const f of fees) {
    assert.ok(sheet.includes(String(f.docNo)), `导出须含通用费用单号 ${f.docNo}`);
  }
  assert.ok(sheet.includes(`头程海运费R132-${RUN}`), '导出须含通用费用备注');
  // 明细金额逐行回读求和 = 总额（含冲减负行）
  const amounts = [...sheet.matchAll(/<t>(-?\d+\.\d+)<\/t>/g)].map((m) => Number(m[1]));
  assert.ok(amounts.includes(120.5), `明细须含 120.5000，实际 ${amounts}`);
  assert.ok(amounts.includes(-20.5), `明细须含冲减 -20.5000，实际 ${amounts}`);
  const detailSum = amounts.filter((a) => a === 120.5 || a === -20.5)
    .reduce((s, a) => s + a, 0);
  assert.equal(detailSum, Number(bill.totalAmount), '通用费用明细和须等于账单总额');
});

// ---------------------------------------------------------- R132-02
async function issueToken(world: FleexWorld): Promise<number> {
  const issued = await world.client.issuePdaBindToken(WH);
  mustOk(issued, '签发绑定令牌');
  const list = await emp(world, 'GET', `/api/omp/pda/bind-tokens?warehouseId=${WH}&size=200`);
  mustOk(list, 'ACTIVE 令牌列表');
  const items = (list.body.data as any).items as any[];
  return Number(items.reduce((a, b) => (Number(b.id) > Number(a.id) ? b : a)).id);
}

async function tokenIds(world: FleexWorld, status: string): Promise<number[]> {
  const res = await emp(world, 'GET', `/api/omp/pda/bind-tokens?warehouseId=${WH}&status=${status}&size=200`);
  mustOk(res, `令牌列表 ${status}`);
  return ((res.body.data as any).items as any[]).map((t) => Number(t.id));
}

Then('bind-token清理调度dry-run默认语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const active = await issueToken(this);
  const expired = await issueToken(this);
  await runSql(
    `UPDATE wms_pda_bind_token SET expires_at = now() - interval '1 hour' WHERE id = ${expired} RETURNING id`,
  );
  const startedAt = Date.now();

  // 调度 cron QA 栈缩至每 10 秒、retention 注入 0、dry-run 不注入：
  // 等一轮调度审计行出现，须 dryRun=true、retentionDays=0、deleted=0
  let schedRow: any;
  for (let i = 0; i < 30 && !schedRow; i++) {
    const audit = await this.client.listAuditLogs({ action: 'PDA_BIND_TOKEN_CLEANUP', actorAccount: 'scheduler', size: 50 });
    mustOk(audit, '清理审计回读');
    const rows = (audit.body.data as any).items as any[];
    schedRow = rows.find((r) => {
      const detail = String(r.detail ?? '');
      const at = Date.parse(String(r.createdAt ?? r.occurredAt ?? ''));
      return detail.includes('retentionDays=0') && (!Number.isNaN(at) ? at >= startedAt - 60000 : true);
    });
    if (!schedRow) await new Promise((r) => setTimeout(r, 2000));
  }
  assert.ok(schedRow, '调度应产生 PDA_BIND_TOKEN_CLEANUP 审计行（retentionDays=0）');
  const detail = String(schedRow.detail ?? '');
  assert.ok(detail.includes('dryRun=true'), `调度 dry-run 须默认开：${detail}`);
  assert.ok(detail.includes('deleted=0'), `调度 dry-run 不得真删：${detail}`);
  assert.ok(
    (await tokenIds(this, 'EXPIRED')).includes(expired),
    '调度 dry-run 后过期令牌仍在列',
  );
  assert.ok((await tokenIds(this, 'ACTIVE')).includes(active), '活跃令牌永不删');
});
