import { Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 120 轮 · 深挖二十三/二十四轮黑盒 REST 面（backend/README §147）。
 * 造景全走 REST（RUN 唯一标记隔离）：
 * ① 公告附件两段式：存量 9 件双并发上传恰一成封顶 10、sortOrder
 *    不重复；发布后追加上传拒绝、移除已发布附件拒绝（文件体不删）。
 *    上传主体 = 具公告权限员工（OMP-7.2.1/7.2.3/7.2.6，第 55 轮先例）。
 * ② 计费校验矩阵：模板 divisor 省略保留默认 5000、显式 0 拒绝；
 *    直建 divisor=0 拒绝；附加费 PER_WEIGHT 缺额 / FIXED 负额 /
 *    EXTERNAL 燃油无费率表 / TAX 缺 ratePct 保存期 400 明示；
 *    合法 0 值（FIXED amount=0）放行不误伤。
 * ③ 保险基数死规则：TAX+INSURED_AMOUNT 启用保存拒绝、停用放行；
 *    燃油行 ratePct 负值拒绝、0 放行；方案 fuelPct 负值拒绝。
 * ④ 审计 actor：建角色落 PLATFORM_ROLE_CREATED（detail 只记权限
 *    计数）、建员工 EMPLOYEE_CREATED actor=创建者 qaauto 而非新员工。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const EMP_PW = 'R120Emp!2345';
const PDF = Buffer.from('%PDF-1.7\n%fleex-qa-r120\n', 'utf8');

let seq = 0;
let annTok: string | undefined;
const annIds: number[] = [];

async function annToken(world: FleexWorld): Promise<string> {
  if (annTok) return annTok;
  seq += 1;
  const admin = await employeeToken();
  const roleRes = await world.client.request(
    'POST',
    '/api/omp/roles',
    {
      name: `R120公告角色-${RUN}-${seq}`,
      ompPermissions: ['OMP-7.2.1', 'OMP-7.2.3', 'OMP-7.2.6'],
      wmsPermissions: [],
    },
    admin,
  );
  mustOk(roleRes, '建 R120 公告角色');
  const account = `r120ann${RUN.toLowerCase()}${seq}`;
  const empRes = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: 'R120公告员工', password: EMP_PW, roleId: (roleRes.body.data as any).id },
    admin,
  );
  mustOk(empRes, '建 R120 公告员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R120 公告员工登录 ${JSON.stringify(body)}`);
  annTok = body.data.token as string;
  return annTok;
}

After(async function (this: FleexWorld) {
  for (const id of annIds.splice(0)) {
    await this.client.discardAnnouncement(id).catch(() => undefined);
  }
});

function assertRejected(res: any, what: string): void {
  assert.ok(
    res.status >= 400 && res.status < 500,
    `${what} 应 4xx 明示拒绝，实际 ${res.status}：${JSON.stringify(res.body)}`,
  );
}

// ------------------------------------------------------------ R120-01

Then('公告附件两段式语义正确', { timeout: 300000 }, async function (this: FleexWorld) {
  seq += 1;
  const created = await this.client.createAnnouncement({
    title: `R120附件公告-${RUN}-${seq}`,
    contentHtml: '<p>R120 附件两段式</p>',
    audience: 'ALL',
  });
  mustOk(created, '新建 R120 公告草稿');
  const annId = (created.body.data as any).id as number;
  annIds.push(annId);
  const token = await annToken(this);

  for (let i = 1; i <= 9; i++) {
    const res = await this.client.uploadAnnouncementAttachment(
      annId,
      `r120-${i}.pdf`,
      PDF,
      token,
    );
    mustOk(res, `上传 R120 附件 ${i}/9`);
  }
  const [u1, u2] = await Promise.all([
    this.client.uploadAnnouncementAttachment(annId, 'r120-10a.pdf', PDF, token),
    this.client.uploadAnnouncementAttachment(annId, 'r120-10b.pdf', PDF, token),
  ]);
  const results = [u1, u2];
  const ok = results.filter((r) => r.status === 200);
  const rejected = results.filter((r) => r.status !== 200);
  assert.equal(
    ok.length,
    1,
    `存量 9 件双并发应恰一成封顶 10：${JSON.stringify(results.map((r) => [r.status, r.body.code]))}`,
  );
  assert.equal(rejected.length, 1, '败者应恰一路被拒');

  const detail = await this.client.getAnnouncement(annId);
  mustOk(detail, '回读 R120 公告详情');
  const atts = (detail.body.data as any).attachments as any[];
  assert.equal(atts.length, 10, `附件清单应恰 10 件，实际 ${atts.length}`);
  // sortOrder 视图未暴露（详情 attachments 行 sortOrder 为 null），
  // 黑盒以封顶恰 10 + 败者被拒钉两段式计数语义。

  mustOk(await this.client.publishAnnouncement(annId), '发布 R120 公告');

  // 发布后追加未经复检附件拒绝、移除已发布文件体拒绝
  assertRejected(
    await this.client.uploadAnnouncementAttachment(annId, 'r120-late.pdf', PDF, token),
    '发布后追加附件',
  );
  assertRejected(
    await this.client.removeAnnouncementAttachment(annId, atts[0].id, token),
    '移除已发布附件',
  );
  const after = await this.client.getAnnouncement(annId);
  mustOk(after, '发布后回读 R120 公告');
  assert.equal(
    ((after.body.data as any).attachments as any[]).length,
    10,
    '发布后附件清单应仍恰 10 件',
  );
});

// ------------------------------------------------------------ R120-02

Then('计费校验矩阵语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  seq += 1;
  // 模板 divisor 省略保留默认 5000；显式 0 拒绝
  const tpl = await this.client.saveFreightTemplate({
    name: `R120模板-${RUN}-${seq}`,
    method: 'BAND_TOTAL',
    unitSystem: 'KG',
    weightCarry: false,
  });
  mustOk(tpl, '建 R120 模板（divisor 省略）');
  assert.equal(
    Number((tpl.body.data as any).divisor),
    5000,
    `省略 divisor 应保留默认 5000，实际 ${(tpl.body.data as any).divisor}`,
  );
  assertRejected(
    await this.client.saveFreightTemplate({
      name: `R120模板零-${RUN}-${seq}`,
      method: 'BAND_TOTAL',
      unitSystem: 'KG',
      divisor: 0,
      weightCarry: false,
    }),
    '模板 divisor=0',
  );
  // 直建物流费 divisor=0 拒绝
  assertRejected(
    await this.client.createFreightDirect({
      name: `R120坏物流费-${RUN}-${seq}`,
      channelCode: `R120BAD-${RUN}-${seq}`,
      method: 'BAND_TOTAL',
      unitSystem: 'KG',
      divisor: 0,
      weightCarry: false,
    }),
    '直建 divisor=0',
  );

  const freight = await this.client.createFreightDirect({
    name: `R120物流费-${RUN}-${seq}`,
    channelCode: `R120-${RUN}-${seq}`,
    method: 'BAND_TOTAL',
    unitSystem: 'KG',
    divisor: 5000,
    weightCarry: false,
  });
  mustOk(freight, '直建 R120 物流费');
  const freightId = (freight.body.data as any).id as number;
  const surcharge = (extra: Record<string, unknown>) => ({
    freightId,
    name: `R120附加费-${RUN}-${seq}`,
    sortOrder: 1,
    ...extra,
  });

  assertRejected(
    await this.client.saveSurcharge(
      surcharge({ category: 'GENERAL', calcType: 'PER_WEIGHT' }),
    ),
    'PER_WEIGHT amount 缺失',
  );
  assertRejected(
    await this.client.saveSurcharge(
      surcharge({ category: 'GENERAL', calcType: 'FIXED', amount: -1 }),
    ),
    'FIXED amount 为负',
  );
  assertRejected(
    await this.client.saveSurcharge(
      surcharge({ category: 'FUEL', calcType: 'PERCENT', rateSource: 'EXTERNAL' }),
    ),
    'EXTERNAL 燃油无费率表',
  );
  assertRejected(
    await this.client.saveSurcharge(surcharge({ category: 'TAX', calcType: 'PERCENT' })),
    'TAX ratePct 缺失',
  );
  // 合法 0 值放行不误伤
  mustOk(
    await this.client.saveSurcharge(
      surcharge({ category: 'GENERAL', calcType: 'FIXED', amount: 0 }),
    ),
    'FIXED amount=0 合法放行',
  );
});

// ------------------------------------------------------------ R120-03

Then('保险死规则语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  seq += 1;
  const freight = await this.client.createFreightDirect({
    name: `R120保险物流费-${RUN}-${seq}`,
    channelCode: `R120INS-${RUN}-${seq}`,
    method: 'BAND_TOTAL',
    unitSystem: 'KG',
    divisor: 5000,
    weightCarry: false,
  });
  mustOk(freight, '直建 R120 保险物流费');
  const freightId = (freight.body.data as any).id as number;
  const insured = (enabled: boolean) => ({
    freightId,
    name: `R120保险附加费-${RUN}-${seq}`,
    category: 'TAX',
    calcType: 'PERCENT',
    ratePct: 10,
    pctBase: 'INSURED_AMOUNT',
    enabled,
    sortOrder: 1,
  });
  assertRejected(
    await this.client.saveSurcharge(insured(true)),
    'INSURED_AMOUNT 启用保存',
  );
  mustOk(await this.client.saveSurcharge(insured(false)), 'INSURED_AMOUNT 停用保存放行');

  // 燃油行 ratePct 负值拒绝、0 放行
  const fuel = await this.client.createFuelRateTable({
    sourceCode: `R120-${RUN}-${seq}`,
    name: `R120燃油表-${RUN}-${seq}`,
  });
  mustOk(fuel, '建 R120 燃油表');
  const fuelId = (fuel.body.data as any).id as number;
  assertRejected(
    await this.client.appendFuelRateRow(fuelId, { periodFrom: '2026-01-01', ratePct: -1 }),
    '燃油行 ratePct 为负',
  );
  mustOk(
    await this.client.appendFuelRateRow(fuelId, { periodFrom: '2026-01-01', ratePct: 0 }),
    '燃油行 ratePct=0 放行',
  );

  // 方案 fuelPct 负值拒绝
  assertRejected(
    await this.client.createPricingPlan({
      code: `QS-R120-${RUN}-${seq}`,
      name: `R120 方案 ${seq}`,
      type: 'RECEIVABLE',
      customerId: seed.CUSTOMER_ID,
      warehouseId: seed.WAREHOUSE_ID,
      currency: 'USD',
      validFrom: '2027-01-01',
      validTo: '2027-12-31',
      fuelPct: -5,
    }),
    '方案 fuelPct 为负',
  );
});

// ------------------------------------------------------------ R120-04

Then('角色员工审计语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  seq += 1;
  const admin = await employeeToken();
  const roleRes = await this.client.request(
    'POST',
    '/api/omp/roles',
    { name: `R120审计角色-${RUN}-${seq}`, ompPermissions: ['OMP-11.7'], wmsPermissions: [] },
    admin,
  );
  mustOk(roleRes, '建 R120 审计角色');
  const roleId = (roleRes.body.data as any).id as number;

  const account = `r120emp${RUN.toLowerCase()}${seq}`;
  const empRes = await this.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: 'R120审计员工', password: EMP_PW, roleId },
    admin,
  );
  mustOk(empRes, '建 R120 审计员工');
  const empId = (empRes.body.data as any).id as number;

  const roleAudit = await this.client.listAuditLogs({
    action: 'PLATFORM_ROLE_CREATED',
    targetId: roleId,
    size: 50,
  });
  mustOk(roleAudit, 'PLATFORM_ROLE_CREATED 审计回读');
  const roleRows = (roleAudit.body.data as any).items as any[];
  assert.equal(roleRows.length, 1, `建角色审计应恰一行：${JSON.stringify(roleRows)}`);
  assert.ok(
    String(roleRows[0].detail ?? '').includes('ompPermissionCount='),
    `建角色审计 detail 应只记权限计数：${JSON.stringify(roleRows[0])}`,
  );
  assert.equal(
    roleRows[0].actorAccount,
    'qaauto',
    `建角色审计 actor 应为创建者 qaauto：${JSON.stringify(roleRows[0])}`,
  );

  const empAudit = await this.client.listAuditLogs({
    action: 'EMPLOYEE_CREATED',
    targetId: empId,
    size: 50,
  });
  mustOk(empAudit, 'EMPLOYEE_CREATED 审计回读');
  const empRows = (empAudit.body.data as any).items as any[];
  assert.equal(empRows.length, 1, `建员工审计应恰一行：${JSON.stringify(empRows)}`);
  assert.equal(
    empRows[0].actorAccount,
    'qaauto',
    `建员工审计 actor 应为创建者 qaauto 而非新员工 ${account}：${JSON.stringify(empRows[0])}`,
  );
  assert.ok(
    String(empRows[0].detail ?? '').includes(`account=${account}`),
    `建员工审计 detail 应含新员工 account：${JSON.stringify(empRows[0])}`,
  );
});
