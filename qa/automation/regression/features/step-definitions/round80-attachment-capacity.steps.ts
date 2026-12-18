import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { employeeToken } from '../../../lib/auth';
import { loadSeedEnv } from '../../../lib/seed-env';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 80 轮 · 附件容量 step 定义。口径：backend/README §114 +
 * frontend/README §86。QA 栈阈值注入 4MiB（run-all.sh
 * FLEEX_ANNOUNCEMENT_ATTACHMENT_TENANT_CAPACITY_BYTES），
 * 本卷上传 3.4MiB 达 WARN（≥80%）后巡检去重、再传超限
 * 拒收。造景与断言全走 REST 黑盒；已用为全租户累计，
 * 断言以增量与等级为准，不假设初始为零。
 */
const RUN = Date.now().toString(36).toUpperCase();
const LIMIT = 4 * 1024 * 1024;
const BIG = Math.floor(3.4 * 1024 * 1024);
const OVER = 1024 * 1024;

const seed = loadSeedEnv();
const EMP_PW = 'R80Emp!2345';
let seq = 0;
let adminTok: string | undefined;

/** 公告管理员（详情+编辑+新建三节点；qaauto 无 OMP-7 节点，同第 55 轮先例）。 */
async function annAdmin(world: FleexWorld): Promise<string> {
  if (adminTok) return adminTok;
  const admin = await employeeToken();
  const role = await world.client.request('POST', '/api/omp/roles',
    { name: `R80公告角色-${RUN}`, ompPermissions: ['OMP-7.2.1', 'OMP-7.2.3', 'OMP-7.2.6'], wmsPermissions: [] }, admin);
  mustOk(role, '建 R80 公告角色');
  const account = `r80ann${RUN.toLowerCase()}`;
  const emp = await world.client.request('POST', '/api/omp/employees',
    { account, name: 'R80公告员工', password: EMP_PW, roleId: (role.body.data as any).id }, admin);
  mustOk(emp, '建 R80 公告员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R80 公告员工登录 HTTP ${login.status}`);
  adminTok = body.data.token as string;
  return adminTok;
}
let annId: number | undefined;
let usedBeforeBig: number | undefined;

function pdfOf(size: number): Buffer {
  const b = Buffer.alloc(size, 0x20);
  Buffer.from('%PDF-1.7\n%fleex-qa-r80\n', 'utf8').copy(b);
  return b;
}

async function capacity(world: FleexWorld): Promise<any> {
  const res = await world.client.request(
    'GET',
    '/api/omp/announcements/attachment-capacity',
    undefined,
    await annAdmin(world),
  );
  mustOk(res, '读附件容量水位');
  return res.body.data as any;
}

async function ensureBigUpload(world: FleexWorld): Promise<void> {
  if (annId !== undefined) return;
  seq += 1;
  const draft = await world.client.createAnnouncement({
    title: `R80容量公告-${RUN}-${seq}`,
    contentHtml: '<p>R80 容量</p>',
    audience: 'ALL',
  });
  mustOk(draft, '新建 R80 容量公告草稿');
  annId = (draft.body.data as any).id as number;
  usedBeforeBig = (await capacity(world)).usedBytes as number;
  const up = await world.client.uploadAnnouncementAttachment(
    annId,
    'r80-big.pdf',
    pdfOf(BIG),
    await annAdmin(world),
  );
  mustOk(up, '上传 R80 大附件达告警水位');
}

Then('附件容量水位与巡检去重正确', async function (this: FleexWorld) {
  await ensureBigUpload(this);
  const cap = await capacity(this);
  assert.equal(cap.limitBytes, LIMIT, `QA 栈阈值应为注入的 4MiB，实际 ${cap.limitBytes}`);
  assert.ok(
    cap.usedBytes >= (usedBeforeBig ?? 0) + BIG,
    `已用应含大附件：before=${usedBeforeBig} now=${cap.usedBytes}`,
  );
  assert.ok(
    cap.level === 'WARN' || cap.level === 'EXCEEDED',
    `达 80% 水位等级应 WARN/EXCEEDED，实际 ${cap.level} ratio=${cap.usageRatio}`,
  );
  assert.ok(cap.usageRatio >= 0.8, `占比应 ≥0.8，实际 ${cap.usageRatio}`);

  const patrol = async () => {
    const res = await this.client.request(
      'POST',
      '/api/omp/announcements/attachment-capacity/patrol',
      {},
      await annAdmin(this),
    );
    mustOk(res, '手动容量巡检');
    return res.body.data as any;
  };
  const first = await patrol();
  assert.equal(first.level, cap.level, '巡检等级应与水位面一致');
  const second = await patrol();
  assert.equal(second.alertRaised, false, '24h 内二次巡检应去重不重复落告警');
});

Then('附件容量超限拒收正确', async function (this: FleexWorld) {
  await ensureBigUpload(this);
  const before = await capacity(this);
  const res = await this.client.uploadAnnouncementAttachment(
    annId!,
    'r80-over.pdf',
    pdfOf(OVER),
    await annAdmin(this),
  );
  assert.equal(res.status, 400, `超限上传应 400，实际 ${res.status}：${JSON.stringify(res.body)}`);
  const text = JSON.stringify(res.body);
  assert.ok(
    text.includes(String(before.limitBytes)) || /容量|上限|超/.test(text),
    `拒收应明示容量上限，实际 ${text}`,
  );
  const after = await capacity(this);
  assert.equal(after.usedBytes, before.usedBytes, '拒收后已用不变（不落对象不落行）');
});

Then('附件容量水位面形状正确', async function (this: FleexWorld) {
  const cap = await capacity(this);
  for (const k of ['tenantId', 'usedBytes', 'limitBytes', 'warnBytes', 'usageRatio', 'level', 'uploadBlocked']) {
    assert.ok(k in cap, `水位面应含 ${k}`);
  }
  assert.equal(cap.warnBytes, Math.ceil(cap.limitBytes * 0.8), '告警水位应为阈值 80%');
  const ratio = cap.usedBytes / cap.limitBytes;
  assert.ok(Math.abs(cap.usageRatio - ratio) < 0.01, `占比应与已用/阈值一致：${cap.usageRatio} vs ${ratio}`);
  assert.equal(cap.uploadBlocked, cap.usedBytes >= cap.limitBytes, '阻上传标记应与超限一致');
  const expectLevel = cap.usedBytes >= cap.limitBytes ? 'EXCEEDED' : cap.usedBytes >= cap.warnBytes ? 'WARN' : 'NORMAL';
  assert.equal(cap.level, expectLevel, '等级应与水位一致');
});
