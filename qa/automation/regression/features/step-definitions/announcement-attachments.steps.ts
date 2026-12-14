import { When, Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { omsToken } from '../../../lib/auth';
import { runSql } from '../../../lib/db';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 55 轮 · 公告附件文件体全链 step 定义。
 * 依据：D0014 + 规格 §10.4 第 7 条 + 契约 OMP/OMS v1.0.26 +
 * backend/README §76 + frontend/README §60，断言独立复写。
 * 上传主体 = 经 REST 建的具公告权限员工（OMP-7.2.1/7.2.3/7.2.6；
 * qaauto 无 OMP-7 节点，附件三操作服务端真校验——同 P0011 权限腿
 * 身份造景先例）。存量 LEGACY 行为 DbTool 夹具直插（迁移回填黑盒
 * 不可达，feature 头登记，After 删除夹具行）。
 * 隔离：标题 RUN 后缀、After 废弃至终态；角色/员工 RUN 后缀隔离。
 */
const seed = loadSeedEnv();
const A = seed.OMS_ACCOUNT;
const B = seed.OMS_ACCOUNT2;
const CUST1 = seed.CUSTOMER_ID;
const RUN = Date.now().toString(36).toUpperCase();
const EMP_PW = 'R55Emp!2345';
const PDF = Buffer.from('%PDF-1.7\n%fleex-qa-r55\n', 'utf8');

let seq = 0;

/** 最小 stored zip（无压缩）：本地头 + 中央目录 + EOCD，CRC 置 0（服务端只查目录结构）。 */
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

function xlsxBytes(): Buffer {
  return storedZip([
    ['[Content_Types].xml', '<Types/>'],
    ['xl/workbook.xml', '<workbook/>'],
  ]);
}

function encryptedZipBytes(): Buffer {
  const bytes = Buffer.from(storedZip([['a.txt', 'hello']]));
  bytes[6] |= 0x01; // 本地头通用标志加密位
  for (let i = 0; i + 4 <= bytes.length; i++) {
    if (bytes[i] === 0x50 && bytes[i + 1] === 0x4b && bytes[i + 2] === 0x01 && bytes[i + 3] === 0x02) {
      bytes[i + 8] |= 0x01; // 中央目录头通用标志加密位
    }
  }
  return bytes;
}

// ------------------------------------------------------------ 权限员工造景

async function ensureEmployee(
  world: FleexWorld,
  alias: string,
  ompPermissions: string[],
): Promise<string> {
  const existing = world.r55Employees[alias];
  if (existing?.token) return existing.token;
  seq += 1;
  const roleRes = await world.client.request(
    'POST',
    '/api/omp/roles',
    { name: `R55公告角色-${alias}-${RUN}-${seq}`, ompPermissions, wmsPermissions: [] },
    await adminToken(world),
  );
  mustOk(roleRes, `建 R55 角色 ${alias}`);
  const account = `r55${alias}${RUN.toLowerCase()}${seq}`;
  const empRes = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: `R55员工${alias}`, password: EMP_PW, roleId: (roleRes.body.data as any).id },
    await adminToken(world),
  );
  mustOk(empRes, `建 R55 员工 ${alias}`);
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R55 员工 ${alias} 登录 HTTP ${login.status} ${JSON.stringify(body)}`);
  const token = body.data.token as string;
  world.r55Employees[alias] = { account, token };
  return token;
}

async function adminToken(world: FleexWorld): Promise<string> {
  const { employeeToken } = await import('../../../lib/auth');
  return employeeToken();
}

/** 公告管理员（详情+编辑+新建三节点齐备）——本卷默认上传/追溯主体。 */
function annAdminToken(world: FleexWorld): Promise<string> {
  return ensureEmployee(world, 'admin', ['OMP-7.2.1', 'OMP-7.2.3', 'OMP-7.2.6']);
}

// ------------------------------------------------------------ 公告造景

async function createDraft(world: FleexWorld, body: Record<string, unknown>): Promise<number> {
  seq += 1;
  const res = await world.client.createAnnouncement({
    title: `R55附件公告-${RUN}-${seq}`,
    contentHtml: '<p>R55 附件全链</p>',
    ...body,
  });
  mustOk(res, '新建附件公告草稿');
  const id = (res.body.data as any).id as number;
  world.r55AnnIds.push(id);
  world.r55AnnId = id;
  return id;
}

async function uploadOk(
  world: FleexWorld,
  fileName: string,
  bytes: Buffer,
  token?: string,
): Promise<any> {
  const res = await world.client.uploadAnnouncementAttachment(
    world.r55AnnId!,
    fileName,
    bytes,
    token ?? (await annAdminToken(world)),
  );
  mustOk(res, `上传附件 ${fileName}`);
  world.r55AttView = res.body.data;
  world.r55AttId = (res.body.data as any).id as number;
  world.r55AttBytes = bytes;
  return res.body.data;
}

async function omsDownload(world: FleexWorld, account: string, attId?: number) {
  return world.client.downloadAnnouncementAttachmentRaw(
    `/api/oms/announcements/${world.r55AnnId}/attachments/${attId ?? world.r55AttId}/download?account=${encodeURIComponent(account)}`,
    await omsToken(account),
  );
}

async function ompTraceDownload(world: FleexWorld, token?: string) {
  return world.client.downloadAnnouncementAttachmentRaw(
    `/api/omp/announcements/${world.r55AnnId}/attachments/${world.r55AttId}/download`,
    token ?? (await annAdminToken(world)),
  );
}

When('新建定向客户一附件公告草稿', async function (this: FleexWorld) {
  await createDraft(this, { audience: 'SPECIFIC', targetCustomerIds: [CUST1] });
});

When('新建全员附件公告草稿', async function (this: FleexWorld) {
  await createDraft(this, { audience: 'ALL' });
});

When('发布附件公告', async function (this: FleexWorld) {
  const res = await this.client.publishAnnouncement(this.r55AnnId!);
  mustOk(res, '发布附件公告');
  this.r55AttView = res.body.data;
});

When('废弃附件公告', async function (this: FleexWorld) {
  const res = await this.client.discardAnnouncement(this.r55AnnId!);
  mustOk(res, '废弃附件公告');
});

// ------------------------------------------------------------ 上传/移除

When('向附件公告上传 PDF 附件 {string}', async function (this: FleexWorld, fileName: string) {
  await uploadOk(this, fileName, PDF);
});

When('向附件公告上传真 xlsx 附件', async function (this: FleexWorld) {
  await uploadOk(this, '真表.xlsx', xlsxBytes());
});

When('向附件公告连续上传 10 个 PDF 附件', async function (this: FleexWorld) {
  for (let i = 0; i < 10; i++) {
    const view = await uploadOk(this, `f${i}.pdf`, PDF);
    if (i === 0) this.r55AttId = view.id as number;
  }
});

When('移除附件公告的第一个附件', async function (this: FleexWorld) {
  const res = await this.client.removeAnnouncementAttachment(
    this.r55AnnId!,
    this.r55AttId!,
    await annAdminToken(this),
  );
  mustOk(res, '移除草稿附件');
  this.r55Attempt = res;
});

const UPLOAD_ATTEMPTS: Record<string, [string, () => Buffer]> = {
  fakePng: ['fake.png', () => PDF],
  doubleExt: ['a.exe.pdf', () => PDF],
  exe: ['a.exe', () => PDF],
  empty: ['empty.pdf', () => Buffer.alloc(0)],
  fakeXlsx: ['fake.xlsx', () => storedZip([['a.txt', 'x']])],
  encZip: ['secret.zip', () => encryptedZipBytes()],
  big: [
    'big.pdf',
    () => {
      const b = Buffer.alloc(10 * 1024 * 1024 + 1);
      PDF.copy(b);
      return b;
    },
  ],
};

async function attemptUpload(world: FleexWorld, key: string) {
  const [fileName, make] = UPLOAD_ATTEMPTS[key];
  world.r55Attempt = await world.client.uploadAnnouncementAttachment(
    world.r55AnnId!,
    fileName,
    make(),
    await annAdminToken(world),
  );
}

When('尝试上传改名伪装附件（PDF 内容改 png 名）', async function (this: FleexWorld) {
  await attemptUpload(this, 'fakePng');
});
When('尝试上传双扩展名附件', async function (this: FleexWorld) {
  await attemptUpload(this, 'doubleExt');
});
When('尝试上传白名单外附件', async function (this: FleexWorld) {
  await attemptUpload(this, 'exe');
});
When('尝试上传空文件附件', async function (this: FleexWorld) {
  await attemptUpload(this, 'empty');
});
When('尝试上传非 OOXML 容器 xlsx 附件', async function (this: FleexWorld) {
  await attemptUpload(this, 'fakeXlsx');
});
When('尝试上传加密 zip 附件', async function (this: FleexWorld) {
  await attemptUpload(this, 'encZip');
});
When('尝试上传实际字节超过 10MB 的附件', async function (this: FleexWorld) {
  await attemptUpload(this, 'big');
});
When('尝试向附件公告再上传一个 PDF', async function (this: FleexWorld) {
  this.r55Attempt = await this.client.uploadAnnouncementAttachment(
    this.r55AnnId!,
    'f10.pdf',
    PDF,
    await annAdminToken(this),
  );
});
When('尝试向已发布附件公告再上传 PDF', async function (this: FleexWorld) {
  this.r55Attempt = await this.client.uploadAnnouncementAttachment(
    this.r55AnnId!,
    'b.pdf',
    PDF,
    await annAdminToken(this),
  );
});
When('尝试移除已发布附件公告的附件', async function (this: FleexWorld) {
  this.r55Attempt = await this.client.removeAnnouncementAttachment(
    this.r55AnnId!,
    this.r55AttId!,
    await annAdminToken(this),
  );
});

// ------------------------------------------------------------ 存量夹具

When('新建全员附件公告草稿并植入存量附件行', { timeout: 60_000 }, async function (this: FleexWorld) {
  const id = await createDraft(this, { audience: 'ALL' });
  const rows = await runSql(
    `INSERT INTO platform_announcement_attachment ` +
      `(tenant_id, created_at, updated_at, announcement_id, sort_order, file_name, extension, ` +
      `size_bytes, status, scan_status, scan_detail) VALUES (${seed.TENANT_ID}, now(), now(), ${id}, 0, ` +
      `'旧附件.pdf', 'pdf', 2048, 'LEGACY_UNAVAILABLE', 'NOT_SCANNED', 'R55夹具') RETURNING id`,
  );
  assert.ok(rows.length > 0, '存量夹具行应插入成功');
  this.r55LegacyAttId = Number(rows[0].split('|')[0].trim());
  assert.ok(this.r55LegacyAttId > 0, `存量夹具 id 应落值，实际 ${rows[0]}`);
});

// ------------------------------------------------------------ 权限门

When('以无公告权限员工尝试上传附件', async function (this: FleexWorld) {
  const token = await ensureEmployee(this, 'noperm', ['OMP-15']);
  this.r55Attempt = await this.client.uploadAnnouncementAttachment(
    this.r55AnnId!,
    'a.pdf',
    PDF,
    token,
  );
});

When('以公告编辑员工上传 PDF 附件', async function (this: FleexWorld) {
  const token = await ensureEmployee(this, 'editor', ['OMP-7.2.3']);
  await uploadOk(this, 'a.pdf', PDF, token);
});

When('以公告编辑员工尝试追溯下载该附件', async function (this: FleexWorld) {
  const token = await ensureEmployee(this, 'editor', ['OMP-7.2.3']);
  this.r55Download = await ompTraceDownload(this, token);
});

When('以公告详情员工追溯下载该附件', async function (this: FleexWorld) {
  const token = await ensureEmployee(this, 'viewer', ['OMP-7.2.1']);
  this.r55Download = await ompTraceDownload(this, token);
});

When('以公告详情员工尝试移除该附件', async function (this: FleexWorld) {
  const token = await ensureEmployee(this, 'viewer', ['OMP-7.2.1']);
  this.r55Attempt = await this.client.removeAnnouncementAttachment(
    this.r55AnnId!,
    this.r55AttId!,
    token,
  );
});

// ------------------------------------------------------------ 断言

Then('上传回读为 READY 且扫描如实未扫描、类型大小落值、无存储键', function (this: FleexWorld) {
  const v = this.r55AttView;
  assert.equal(v?.status, 'READY', '上传后附件应 READY');
  assert.equal(v?.scanStatus, 'NOT_SCANNED', '首发无扫描服务应如实 NOT_SCANNED、不伪造通过');
  assert.equal(v?.contentType, 'application/pdf', '服务端探测内容类型应落值');
  assert.equal(v?.sizeBytes, PDF.length, '实际字节大小应落值');
  assert.equal(v?.downloadable, true, 'READY 应可下载');
  assert.ok(!('storageKey' in v), 'storageKey 永不回前端');
});

Then('上传回读为 READY', function (this: FleexWorld) {
  assert.equal(this.r55AttView?.status, 'READY', '上传后附件应 READY');
  assert.equal(this.r55AttView?.downloadable, true, 'READY 应可下载');
});

Then('客户一下载该附件回 404（草稿不可下载）', async function (this: FleexWorld) {
  const dl = await omsDownload(this, A);
  assert.equal(dl.status, 404, `草稿期 OMS 下载应 404，实际 ${dl.status}`);
});

Then('客户一下载该附件字节一致且安全头齐备', async function (this: FleexWorld) {
  const dl = await omsDownload(this, A);
  assert.equal(dl.status, 200, `受众内下载应 200，实际 ${dl.status} ${dl.bytes.toString('utf8')}`);
  assert.ok(dl.bytes.equals(this.r55AttBytes!), '下载字节应与上传原文逐字节一致');
  assert.equal(dl.headers['x-content-type-options'], 'nosniff', '应带 nosniff');
  assert.equal(dl.headers['content-type'], 'application/pdf', 'Content-Type 应为服务端探测值');
  assert.ok(
    (dl.headers['content-disposition'] ?? '').startsWith('attachment'),
    `应为 attachment 下载，实际 ${dl.headers['content-disposition']}`,
  );
  assert.ok(
    (dl.headers['cache-control'] ?? '').includes('no-store'),
    `应私有 no-store，实际 ${dl.headers['cache-control']}`,
  );
});

Then('客户二下载该附件回 404（受众外不泄露）', async function (this: FleexWorld) {
  const dl = await omsDownload(this, B);
  assert.equal(dl.status, 404, `受众外下载应统一 404，实际 ${dl.status}`);
});

Then('客户一下载该附件回 404（废弃立即失权）', async function (this: FleexWorld) {
  const dl = await omsDownload(this, A);
  assert.equal(dl.status, 404, `废弃后 OMS 下载应立即 404，实际 ${dl.status}`);
});

Then('OMP 追溯下载该附件字节一致（废弃后仍可追溯）', async function (this: FleexWorld) {
  const dl = await ompTraceDownload(this);
  assert.equal(dl.status, 200, `废弃后 OMP 追溯下载应 200，实际 ${dl.status}`);
  assert.ok(dl.bytes.equals(this.r55AttBytes!), '追溯下载字节应一致');
});

Then(
  '附件尝试被以 {int} 拒绝且文案为 {string}',
  function (this: FleexWorld, status: number, message: string) {
    const res = this.r55Attempt;
    assert.ok(res, '应先执行附件尝试动作');
    assert.equal(res.status, status, `尝试应回 ${status}，实际 ${res.status} ${JSON.stringify(res.body)}`);
    assert.equal(res.body.message, message, '拒绝文案应逐字一致');
  },
);

Then('附件尝试被以 {int} 拒绝', function (this: FleexWorld, status: number) {
  const res = this.r55Attempt;
  assert.ok(res, '应先执行附件尝试动作');
  assert.equal(res.status, status, `尝试应回 ${status}，实际 ${res.status} ${JSON.stringify(res.body)}`);
});

Then(
  '附件尝试被以 {int} 拒绝且错误码为 {string}',
  function (this: FleexWorld, status: number, code: string) {
    const res = this.r55Attempt;
    assert.ok(res, '应先执行附件尝试动作');
    assert.equal(res.status, status, `尝试应回 ${status}，实际 ${res.status}`);
    assert.equal(res.body.code, code, `错误码应为 ${code}，实际 ${res.body.code}`);
  },
);

Then('移除回读为 REMOVED 且不可下载、清单回读 9 个', async function (this: FleexWorld) {
  const v = this.r55Attempt?.body.data as any;
  assert.equal(v?.status, 'REMOVED', '草稿移除应留痕 REMOVED');
  assert.equal(v?.downloadable, false, 'REMOVED 不可下载');
  const res = await this.client.getAnnouncement(this.r55AnnId!);
  mustOk(res, '回读附件公告详情');
  assert.equal(
    (res.body.data as any).attachments.length,
    9,
    '移除后清单应不再呈现该附件（10 → 9）',
  );
});

Then('公告回读存量附件为 LEGACY_UNAVAILABLE 且不可下载', function (this: FleexWorld) {
  const atts = (this.r55AttView as any)?.attachments as any[];
  assert.ok(Array.isArray(atts) && atts.length === 1, '发布回读应含存量附件一行');
  assert.equal(atts[0].status, 'LEGACY_UNAVAILABLE', '存量行状态应为 LEGACY_UNAVAILABLE');
  assert.equal(atts[0].downloadable, false, '存量行不可下载（不伪造入口）');
});

Then('客户一下载存量附件回 404', async function (this: FleexWorld) {
  const dl = await omsDownload(this, A, this.r55LegacyAttId);
  assert.equal(dl.status, 404, `存量附件下载应 404，实际 ${dl.status}`);
});

Then('客户一公告区该公告附件呈现不可用', async function (this: FleexWorld) {
  const res = await this.client.omsAnnouncements(A);
  mustOk(res, '客户一公告区');
  const row = (res.body.data as any[]).find((r) => r.id === this.r55AnnId);
  assert.ok(row, '客户一公告区应含该已发布公告');
  assert.equal(row.attachments?.length, 1, 'OMS 面应呈现存量附件一行');
  assert.equal(row.attachments[0].downloadable, false, 'OMS 面存量附件应标不可用');
  assert.equal(row.attachments[0].status, 'LEGACY_UNAVAILABLE');
});

Then('追溯下载尝试回 403', function (this: FleexWorld) {
  assert.equal(this.r55Download?.status, 403, `无详情权限追溯下载应 403，实际 ${this.r55Download?.status}`);
  assert.equal(this.r55Download?.body?.code, 'FORBIDDEN');
});

Then('追溯下载字节一致', function (this: FleexWorld) {
  assert.equal(this.r55Download?.status, 200, `详情权限追溯下载应 200，实际 ${this.r55Download?.status}`);
  assert.ok(this.r55Download!.bytes.equals(this.r55AttBytes!), '追溯下载字节应一致');
});

// ------------------------------------------------------------ 清理

After({ tags: '@announcement-attachments', timeout: 60_000 }, async function (this: FleexWorld) {
  for (const id of this.r55AnnIds) {
    try {
      const res = await this.client.getAnnouncement(id);
      if ((res.body.data as any)?.status !== 'DISCARDED') {
        await this.client.discardAnnouncement(id);
      }
    } catch {
      // 清理尽力而为
    }
  }
  if (this.r55LegacyAttId) {
    try {
      await runSql(
        `DELETE FROM platform_announcement_attachment WHERE id = ${this.r55LegacyAttId} RETURNING id`,
      );
    } catch {
      // 同上
    }
  }
});
