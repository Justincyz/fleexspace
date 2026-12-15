import { When, Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 65 轮 · 残腿转化 step 定义（盘点 A24/A27/A28 数据面；
 * A26/A29 页面腿归 E2E round65-residual）。断言独立复写。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
let seq = 0;

async function feeDocs(world: FleexWorld): Promise<any[]> {
  const res = await world.client.feeDocuments(seed.CUSTOMER_ID);
  mustOk(res, '演示客户费用单列表');
  const rows = res.body.data as any[];
  assert.ok(Array.isArray(rows), '费用单列表应为数组');
  return rows;
}

function trSeq(docNo: string): { date: string; seq: number } {
  const m = /^TR#(\d{8})(\d{5})$/.exec(docNo);
  assert.ok(m, `费用单号形态应为 TR#yyyyMMdd+5 位流水，实际 ${docNo}`);
  return { date: m[1], seq: Number(m[2]) };
}

When('记录演示客户最新费用单号为 R65 基线', async function (this: FleexWorld) {
  const rows = await feeDocs(this);
  assert.ok(rows.length > 0, '应已有费用单');
  const sorted = [...rows].sort((a, b) => Number(a.id) - Number(b.id));
  this.r65FeeDocBase = sorted[sorted.length - 1];
});

Then(
  '新费用单号与 R65 基线 TR 流水恰相邻且全表单号唯一、审计面可查',
  async function (this: FleexWorld) {
    const rows = await feeDocs(this);
    const sorted = [...rows].sort((a, b) => Number(a.id) - Number(b.id));
    const latest = sorted[sorted.length - 1];
    assert.ok(this.r65FeeDocBase, '应先记录基线费用单');
    assert.notEqual(Number(latest.id), Number(this.r65FeeDocBase.id), '应生成新费用单');
    const base = trSeq(String(this.r65FeeDocBase.docNo));
    const next = trSeq(String(latest.docNo));
    assert.equal(next.date, base.date, '同日两单日期段一致');
    assert.equal(
      next.seq,
      base.seq + 1,
      `TR 流水应恰相邻（无故缺号）：基线 ${this.r65FeeDocBase.docNo} → 新单 ${latest.docNo}`,
    );
    const docNos = rows.map((r) => String(r.docNo));
    assert.equal(new Set(docNos).size, docNos.length, '费用单号全表唯一');
    // 审计查询面（A24 前置面）：按对象筛选可查、分页形状齐备
    const audit = await this.client.request(
      'GET',
      '/api/omp/audit-logs?page=0&size=5',
      undefined,
      await employeeToken(),
    );
    mustOk(audit, '审计日志查询面');
    const data = audit.body.data as any;
    assert.ok(
      Array.isArray(data?.items ?? data?.content ?? data),
      `审计面应回分页行集，实际 ${JSON.stringify(data).slice(0, 200)}`,
    );
  },
);

When('R65 桥接账单 {string} 至 WP09 别名面', function (this: FleexWorld, alias: string) {
  const bill = this.r51Bills[alias];
  assert.ok(bill?.id, `账单别名 ${alias} 应已生成`);
  this.wp09Bills[alias] = Number(bill.id);
});

// ------------------------------------------------------------ A28 白名单

function storedZip(entries: Array<[string, string]>): Buffer {
  const locals: Buffer[] = [];
  const centrals: Buffer[] = [];
  let offset = 0;
  for (const [name, content] of entries) {
    const nameBuf = Buffer.from(name, 'utf8');
    const data = Buffer.from(content, 'utf8');
    const local = Buffer.alloc(30);
    local.writeUInt32LE(0x04034b50, 0);
    local.writeUInt16LE(20, 4);
    local.writeUInt32LE(data.length, 18);
    local.writeUInt32LE(data.length, 22);
    local.writeUInt16LE(nameBuf.length, 26);
    locals.push(local, nameBuf, data);
    const central = Buffer.alloc(46);
    central.writeUInt32LE(0x02014b50, 0);
    central.writeUInt16LE(20, 4);
    central.writeUInt16LE(20, 6);
    central.writeUInt32LE(data.length, 20);
    central.writeUInt32LE(data.length, 24);
    central.writeUInt16LE(nameBuf.length, 28);
    central.writeUInt32LE(offset, 42);
    centrals.push(central, nameBuf);
    offset += 30 + nameBuf.length + data.length;
  }
  const centralSize = centrals.reduce((n, b) => n + b.length, 0);
  const eocd = Buffer.alloc(22);
  eocd.writeUInt32LE(0x06054b50, 0);
  eocd.writeUInt16LE(entries.length, 8);
  eocd.writeUInt16LE(entries.length, 10);
  eocd.writeUInt32LE(centralSize, 12);
  eocd.writeUInt32LE(offset, 16);
  return Buffer.concat([...locals, ...centrals, eocd]);
}

const WHITELIST: Array<{ ext: string; bytes: Buffer; contentType: string }> = [
  { ext: 'zip', bytes: storedZip([['a.txt', 'hello']]), contentType: 'application/zip' },
  {
    ext: 'rar',
    bytes: Buffer.concat([Buffer.from([0x52, 0x61, 0x72, 0x21, 0x1a, 0x07, 0x01, 0x00]), Buffer.from('r65')]),
    contentType: 'application/vnd.rar',
  },
  {
    ext: 'xlsx',
    bytes: storedZip([['[Content_Types].xml', '<Types/>'], ['xl/workbook.xml', '<workbook/>']]),
    contentType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
  },
  {
    ext: 'docx',
    bytes: storedZip([['[Content_Types].xml', '<Types/>'], ['word/document.xml', '<document/>']]),
    contentType: 'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
  },
  { ext: 'pdf', bytes: Buffer.from('%PDF-1.7\n%r65\n'), contentType: 'application/pdf' },
  {
    ext: 'png',
    bytes: Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), Buffer.from('r65')]),
    contentType: 'image/png',
  },
  { ext: 'jpeg', bytes: Buffer.from([0xff, 0xd8, 0xff, 0xe0, 0x00, 0x10]), contentType: 'image/jpeg' },
  { ext: 'jpg', bytes: Buffer.from([0xff, 0xd8, 0xff, 0xe1, 0x00, 0x10]), contentType: 'image/jpeg' },
  {
    ext: 'mp4',
    bytes: Buffer.concat([Buffer.from([0, 0, 0, 0x18]), Buffer.from('ftypisom'), Buffer.from('r65')]),
    contentType: 'video/mp4',
  },
];

/** 公告权限员工（同 r55 造景口径，独立 RUN 隔离）。 */
async function annToken(world: FleexWorld): Promise<string> {
  if (world.r65AnnToken) return world.r65AnnToken;
  seq += 1;
  const admin = await employeeToken();
  const role = await world.client.request(
    'POST',
    '/api/omp/roles',
    { name: `R65公告角色-${RUN}-${seq}`, ompPermissions: ['OMP-7.2.1', 'OMP-7.2.3', 'OMP-7.2.6'], wmsPermissions: [] },
    admin,
  );
  mustOk(role, '建 R65 公告角色');
  const account = `r65ann${RUN.toLowerCase()}${seq}`;
  const pw = 'R65Emp!2345';
  const emp = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: 'R65公告员', password: pw, roleId: (role.body.data as any).id },
    admin,
  );
  mustOk(emp, '建 R65 公告员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: pw }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R65 公告员登录 ${login.status}`);
  world.r65AnnToken = body.data.token as string;
  return world.r65AnnToken;
}

Then(
  'R65 白名单九类附件逐个上传均 READY 且扫描通过、探测类型正确',
  async function (this: FleexWorld) {
    assert.ok(this.r55AnnId, '应先建附件公告草稿');
    const token = await annToken(this);
    for (const item of WHITELIST) {
      const res = await this.client.uploadAnnouncementAttachment(
        this.r55AnnId!,
        `r65-${item.ext}.${item.ext}`,
        item.bytes,
        token,
      );
      mustOk(res, `上传白名单 ${item.ext}`);
      const view = res.body.data as any;
      assert.equal(view.status, 'READY', `${item.ext} 状态 ${view.status}`);
      assert.equal(view.scanStatus, 'PASSED', `${item.ext} 扫描 ${view.scanStatus}（clamd 真扫）`);
      assert.equal(view.contentType, item.contentType, `${item.ext} 探测类型 ${view.contentType}`);
      assert.equal(Number(view.sizeBytes), item.bytes.length, `${item.ext} 实际字节`);
    }
  },
);

Then(
  'R65 mp4 与 rar 文件头伪装上传均被拒原文含内容不一致',
  async function (this: FleexWorld) {
    assert.ok(this.r55AnnId, '应先建附件公告草稿');
    const token = await annToken(this);
    for (const ext of ['mp4', 'rar']) {
      const res = await this.client.uploadAnnouncementAttachment(
        this.r55AnnId!,
        `r65-fake.${ext}`,
        Buffer.from('%PDF-1.7\n%fake\n'),
        token,
      );
      assert.equal(res.status, 400, `伪装 ${ext} HTTP ${res.status} ${JSON.stringify(res.body)}`);
      assert.ok(
        String(res.body.message ?? '').includes('内容与扩展名不一致'),
        `伪装 ${ext} 原文：${res.body.message}`,
      );
    }
  },
);

// ------------------------------------------------------------ A27 隔离客户

import { Given } from '@cucumber/cucumber';
import { DEMO_CREDENTIALS } from '../../../fixtures/scenarios';
import { trustDeviceForAdminAccount } from '../../../lib/db';

Given('R65 隔离客户 {string} 已建（含 OMS 管理员）', { timeout: 90_000 }, async function (this: FleexWorld, alias: string) {
  seq += 1;
  const adminAccount = `r65c${RUN.toLowerCase()}${seq}`;
  const res = await this.client.request(
    'POST',
    '/api/omp/customers',
    {
      name: `R65客户${alias}-${RUN}`,
      adminAccount,
      adminPassword: DEMO_CREDENTIALS.omsPassword,
      email: `${adminAccount}@example.com`,
      phone: '13900000000',
      overseasWarehouseCustomer: true,
      usableWarehouseIds: [seed.WAREHOUSE_ID],
    },
    await employeeToken(),
  );
  mustOk(res, `建 R65 隔离客户 ${alias}`);
  const customerId = (res.body.data as any).id as number;
  mustOk(await this.client.setCustomerStatus(customerId, 'ACTIVE'), '激活 R65 隔离客户');
  await trustDeviceForAdminAccount({
    tenantId: seed.TENANT_ID,
    customerId,
    deviceId: seed.OMS_DEVICE_ID ?? 'dev-automation-device',
  });
  this.r51Customers[alias] = customerId;
  this.r65OmsAccount = adminAccount;
  this.r65CustomerId = customerId;
});

async function r65OmsBillRow(world: FleexWorld, alias: string): Promise<any | undefined> {
  const res = await world.client.omsListBills(world.r65OmsAccount!, world.r65CustomerId!);
  mustOk(res, 'R65 隔离客户 OMS 账单列表');
  return (res.body.data as any[]).find(
    (b) => Number(b.id) === Number(world.wp09Bills[alias]),
  );
}

Then('R65 隔离客户 OMS 账单 {string} 不可见', async function (this: FleexWorld, alias: string) {
  assert.equal(await r65OmsBillRow(this, alias), undefined, '审核前 OMS 不应看到账单');
});

Then(
  'R65 隔离客户 OMS 账单 {string} 状态为 {string}',
  async function (this: FleexWorld, alias: string, status: string) {
    const row = await r65OmsBillRow(this, alias);
    assert.ok(row, 'OMS 账单列表应含该账单');
    assert.equal(row.status, status, `OMS 账单状态实际 ${row.status}`);
  },
);

When('R65 隔离客户 OMS 确认账单 {string}', async function (this: FleexWorld, alias: string) {
  mustOk(
    await this.client.omsConfirmBill(this.r65OmsAccount!, this.wp09Bills[alias]),
    'R65 OMS 确认账单',
  );
});

Then(
  'R65 隔离客户 OMS 账单 {string} 核销金额进度与 OMP 一致',
  async function (this: FleexWorld, alias: string) {
    const omp = await this.client.getBill(this.wp09Bills[alias]);
    mustOk(omp, '账单详情');
    const row = await r65OmsBillRow(this, alias);
    assert.ok(row, 'OMS 账单列表应含该账单');
    const o = omp.body.data as any;
    assert.ok(
      Math.abs(Number(row.writtenOffAmount) - Number(o.writtenOffAmount)) < 0.00005,
      `OMS 已核销 ${row.writtenOffAmount} vs OMP ${o.writtenOffAmount}`,
    );
    assert.equal(row.writeOffState, o.writeOffState, '核销进度 OMS/OMP 一致');
    assert.equal(row.status, o.status, '状态 OMS/OMP 一致');
  },
);
