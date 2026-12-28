import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { employeeToken, omsToken } from '../../../lib/auth';
import { runSql } from '../../../lib/db';
import { loadSeedEnv } from '../../../lib/seed-env';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 129 轮 · 深挖三十八/三十九轮黑盒 step 定义。口径：
 * backend/README §158（bind-token 列表/撤销、OMP-7.12 权限节点、
 * 工单附件 summary，契约 OMP v1.0.63 / OMS v1.0.44 / WMS
 * v1.0.35，迁移 51）+ §159（menu-catalog PDA 菜单行、公告附件
 * summary，契约 OMP v1.0.64 / OMS v1.0.45）+ frontend §131/§132。
 * 过期令牌以 DbTool 回拨 expires_at 摆位、他租户令牌直插夹具行
 * （黑盒不可达面，同既有先例），断言全走 REST；夹具行用后删除。
 * 前端腿见 qa/e2e round129。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const A = seed.OMS_ACCOUNT;
const A2 = seed.OMS_ACCOUNT2;
const CID = seed.CUSTOMER_ID;
const WH = seed.WAREHOUSE_ID;
const EMP_PW = 'R129Emp!2345';
const PDF = Buffer.from('%PDF-1.7\n%fleex-qa-r129\n', 'utf8');
let seq = 0;

async function emp(world: FleexWorld, method: string, path: string, body?: unknown, token?: string) {
  return world.client.request(method, path, body, token ?? (await employeeToken()));
}

async function oms(
  world: FleexWorld,
  method: string,
  path: string,
  body?: unknown,
  account = A,
) {
  const sep = path.includes('?') ? '&' : '?';
  return world.client.request(
    method,
    `${path}${sep}account=${encodeURIComponent(account)}`,
    body,
    await omsToken(account),
  );
}

function assertRejected(res: any, what: string) {
  assert.ok(
    res.status >= 400 && res.status < 500,
    `${what} 应 4xx 明示拒绝，实际 ${res.status}：${JSON.stringify(res.body)}`,
  );
}

/** 签发令牌并经 ACTIVE 列表定位其 id（签发回执只回明文/仓/过期）。 */
async function issueToken(world: FleexWorld) {
  const issued = await world.client.issuePdaBindToken(WH);
  mustOk(issued, 'OMP 签发绑定令牌');
  const plaintext = (issued.body.data as any).bindToken as string;
  assert.ok(plaintext && plaintext.length >= 20, '签发明文应回一次');
  const list = await emp(world, 'GET', `/api/omp/pda/bind-tokens?warehouseId=${WH}&size=200`);
  mustOk(list, 'ACTIVE 令牌列表');
  const items = (list.body.data as any).items as any[];
  // 最新签发在前或按 id 最大取本枚（同仓并发旧枚不干扰：取最大 id）
  const mine = items.reduce((a, b) => (Number(b.id) > Number(a.id) ? b : a));
  return { id: Number(mine.id), plaintext };
}

async function listTokens(world: FleexWorld, query: string) {
  const res = await emp(world, 'GET', `/api/omp/pda/bind-tokens?${query}`);
  mustOk(res, `令牌列表 ${query}`);
  return (res.body.data as any).items as any[];
}

async function register(world: FleexWorld, bindToken: string, serial: string) {
  return world.client.registerPdaDevice({
    bindToken,
    deviceSerial: serial,
    vendor: 'PHONE',
    model: 'Pixel',
    appVersion: '1.0.0',
  });
}

// ---------------------------------------------------------- R129-01
Then('bind-token四状态语义正确', { timeout: 240000 }, async function (this: FleexWorld) {
  seq += 1;
  const active = await issueToken(this);
  const consumed = await issueToken(this);
  const revoked = await issueToken(this);
  const expired = await issueToken(this);

  const reg = await register(this, consumed.plaintext, `R129-${RUN}-${seq}-c`);
  mustOk(reg, '消费令牌注册设备');
  const deviceId = Number((reg.body.data as any).deviceId);
  try {
    mustOk(await emp(this, 'POST', `/api/omp/pda/bind-tokens/${revoked.id}/revoke`, {}), '撤销令牌');
    // 过期摆位：回拨 expires_at（24h TTL 黑盒不可达，同时间流逝先例）
    await runSql(
      `UPDATE wms_pda_bind_token SET expires_at = now() - interval '1 hour' WHERE id = ${expired.id} RETURNING id`,
    );

    // 默认列表只列 ACTIVE：本枚在列，其余三态不在列
    const def = await listTokens(this, `warehouseId=${WH}&size=200`);
    const defIds = def.map((t) => Number(t.id));
    assert.ok(defIds.includes(active.id), '默认列表应含 ACTIVE 令牌');
    for (const [id, st] of [
      [consumed.id, 'CONSUMED'],
      [revoked.id, 'REVOKED'],
      [expired.id, 'EXPIRED'],
    ] as const) {
      assert.ok(!defIds.includes(id), `默认列表不得含 ${st} 令牌`);
    }
    assert.ok(def.every((t) => t.status === 'ACTIVE'), '默认列表全 ACTIVE');

    // 四状态逐一回查 + 元数据不回显明文/哈希
    const byStatus: Record<string, number> = {
      ACTIVE: active.id,
      CONSUMED: consumed.id,
      REVOKED: revoked.id,
      EXPIRED: expired.id,
    };
    const plaintexts = [active, consumed, revoked, expired].map((t) => t.plaintext);
    for (const [status, id] of Object.entries(byStatus)) {
      const items = await listTokens(this, `warehouseId=${WH}&status=${status}&size=200`);
      const row = items.find((t) => Number(t.id) === id);
      assert.ok(row, `${status} 回查应含令牌 ${id}`);
      assert.equal(row.status, status);
      assert.equal(Number(row.warehouseId), WH);
      assert.ok(!('bindToken' in row) && !('tokenHash' in row), `${status} 行不得含明文/哈希字段`);
      const flat = JSON.stringify(row);
      assert.ok(plaintexts.every((p) => !flat.includes(p)), `${status} 行不得回显任一明文`);
      assert.ok(items.every((t) => t.status === status), `${status} 筛选不得混入他态`);
    }
    const consumedRow = (await listTokens(this, `warehouseId=${WH}&status=CONSUMED&size=200`)).find(
      (t) => Number(t.id) === consumed.id,
    );
    assert.equal(Number(consumedRow.consumedDeviceId), deviceId, '已消费行应留痕消费设备');
    assert.ok(consumedRow.consumedAt, '已消费行应留痕消费时刻');
    const revokedRow = (await listTokens(this, `warehouseId=${WH}&status=REVOKED&size=200`)).find(
      (t) => Number(t.id) === revoked.id,
    );
    assert.ok(revokedRow.revokedAt && revokedRow.revokedBy, '已撤销行应留痕撤销人/时刻');

    // 非法状态明示拒绝；他仓筛选不串仓
    assertRejected(
      await emp(this, 'GET', `/api/omp/pda/bind-tokens?status=BOGUS&size=10`),
      '非法状态筛选',
    );
    const otherWh = await listTokens(this, `warehouseId=999999999&size=200`);
    assert.ok(!otherWh.some((t) => Number(t.id) === active.id), '他仓筛选不得含本仓令牌');
  } finally {
    await this.client.disablePdaDevice(deviceId).catch(() => undefined);
    await emp(this, 'POST', `/api/omp/pda/bind-tokens/${active.id}/revoke`, {}).catch(() => undefined);
  }
});

// ---------------------------------------------------------- R129-02
Then('bind-token撤销语义正确', { timeout: 240000 }, async function (this: FleexWorld) {
  seq += 1;
  // 撤销即失效：撤销后注册拒绝；重复撤销幂等回同态
  const t = await issueToken(this);
  const first = await emp(this, 'POST', `/api/omp/pda/bind-tokens/${t.id}/revoke`, {});
  mustOk(first, '撤销有效令牌');
  assert.equal(first.body.data.status, 'REVOKED');
  assert.ok(first.body.data.revokedAt && first.body.data.revokedBy, '撤销回执应留痕');
  const regAfter = await register(this, t.plaintext, `R129-${RUN}-${seq}-revoked`);
  assertRejected(regAfter, '已撤销令牌注册');
  const again = await emp(this, 'POST', `/api/omp/pda/bind-tokens/${t.id}/revoke`, {});
  mustOk(again, '重复撤销幂等');
  assert.equal(again.body.data.status, 'REVOKED');
  // 撤销时刻同值（首回执纳秒精度、回读微秒截断，按毫秒比对）
  assert.equal(
    Date.parse(again.body.data.revokedAt),
    Date.parse(first.body.data.revokedAt),
    '幂等撤销不得改写撤销时刻',
  );

  // 已消费拒绝撤销
  const c = await issueToken(this);
  const reg = await register(this, c.plaintext, `R129-${RUN}-${seq}-consumed`);
  mustOk(reg, '消费令牌注册');
  const deviceId = Number((reg.body.data as any).deviceId);
  try {
    assertRejected(
      await emp(this, 'POST', `/api/omp/pda/bind-tokens/${c.id}/revoke`, {}),
      '已消费令牌撤销',
    );
    // 已过期拒绝撤销
    const e = await issueToken(this);
    await runSql(
      `UPDATE wms_pda_bind_token SET expires_at = now() - interval '1 hour' WHERE id = ${e.id} RETURNING id`,
    );
    assertRejected(
      await emp(this, 'POST', `/api/omp/pda/bind-tokens/${e.id}/revoke`, {}),
      '已过期令牌撤销',
    );
    // 未知 id 404
    const unknown = await emp(this, 'POST', '/api/omp/pda/bind-tokens/999999999/revoke', {});
    assert.equal(unknown.status, 404, `未知令牌撤销应 404，实际 ${unknown.status}`);

    // 他租户令牌：直插夹具行（黑盒不可达），撤销 404 且列表不可见
    const rows = await runSql(
      `INSERT INTO wms_pda_bind_token (tenant_id, created_at, updated_at, warehouse_id, token_hash, expires_at)
       VALUES (999999999, now(), now(), ${WH}, repeat('a', 64), now() + interval '1 day') RETURNING id`,
    );
    const foreignId = Number(String(rows).match(/\d+/)?.[0]);
    assert.ok(foreignId > 0, `他租户夹具行应落库，实际 ${rows}`);
    try {
      const foreign = await emp(this, 'POST', `/api/omp/pda/bind-tokens/${foreignId}/revoke`, {});
      assert.equal(foreign.status, 404, `他租户令牌撤销应 404，实际 ${foreign.status}`);
      const def = await listTokens(this, `warehouseId=${WH}&size=200`);
      assert.ok(!def.some((x) => Number(x.id) === foreignId), '他租户令牌不得出现在本租户列表');
    } finally {
      await runSql(`DELETE FROM wms_pda_bind_token WHERE id = ${foreignId} RETURNING id`);
    }
  } finally {
    await this.client.disablePdaDevice(deviceId).catch(() => undefined);
  }
});

// ---------------------------------------------------------- R129-03
async function employeeWithPermissions(
  world: FleexWorld,
  alias: string,
  ompPermissions: string[],
): Promise<string> {
  seq += 1;
  const admin = await employeeToken();
  const roleRes = await world.client.request(
    'POST',
    '/api/omp/roles',
    { name: `R129菜单角色-${alias}-${RUN}-${seq}`, ompPermissions, wmsPermissions: [] },
    admin,
  );
  mustOk(roleRes, `建 R129 角色 ${alias}`);
  const account = `r129${alias}${RUN.toLowerCase()}${seq}`;
  const empRes = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: `R129员工${alias}`, password: EMP_PW, roleId: (roleRes.body.data as any).id },
    admin,
  );
  mustOk(empRes, `建 R129 员工 ${alias}`);
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R129 员工 ${alias} 登录 HTTP ${login.status}`);
  return body.data.token as string;
}

Then('PDA菜单授权语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const menusOf = async (token: string) => {
    const res = await emp(this, 'GET', '/api/omp/auth/menus', undefined, token);
    mustOk(res, '员工菜单装配');
    return JSON.stringify(res.body.data);
  };

  // 授予 OMP-7.12 本级：菜单行可见（code/路径/权限码在册）
  const granted = await employeeWithPermissions(this, 'pda', ['OMP-7.12']);
  const grantedMenus = await menusOf(granted);
  assert.ok(grantedMenus.includes('omp.system.pda-devices'), '授予 OMP-7.12 菜单应含 PDA 设备管理行');
  assert.ok(grantedMenus.includes('/tools/pda-devices'), 'PDA 菜单行路径应在册');
  assert.ok(grantedMenus.includes('OMP-7.12'), 'PDA 菜单行应绑权限 OMP-7.12');
  const me = await emp(this, 'GET', '/api/omp/auth/me', undefined, granted);
  mustOk(me, '员工 /me');
  assert.ok(JSON.stringify(me.body.data).includes('OMP-7.12'), '/me 权限集应含 OMP-7.12');

  // 未授予（仅邻节点 OMP-7.9）：PDA 菜单行不可见
  const ungranted = await employeeWithPermissions(this, 'nopda', ['OMP-7.9']);
  const ungrantedMenus = await menusOf(ungranted);
  assert.ok(!ungrantedMenus.includes('omp.system.pda-devices'), '未授予 OMP-7.12 不得见 PDA 菜单行');

  // 父级 OMP-7 同链覆盖：可见
  const parent = await employeeWithPermissions(this, 'parent', ['OMP-7']);
  const parentMenus = await menusOf(parent);
  assert.ok(parentMenus.includes('omp.system.pda-devices'), '授予父级 OMP-7 应同链覆盖 PDA 菜单行');
});

// ---------------------------------------------------------- R129-04
async function uploadTicketAtt(world: FleexWorld, ticketId: number, fileName: string) {
  const form = new FormData();
  form.append('file', new Blob([new Uint8Array(PDF)]), fileName);
  const resp = await fetch(
    `${world.client.base}/api/oms/tickets/${ticketId}/attachments?account=${encodeURIComponent(A)}`,
    { method: 'POST', headers: { Authorization: `Bearer ${await omsToken(A)}` }, body: form },
  );
  const body = (await resp.json()) as any;
  return { status: resp.status, body };
}

Then('工单附件summary语义正确', { timeout: 240000 }, async function (this: FleexWorld) {
  seq += 1;
  const created = await oms(this, 'POST', '/api/oms/tickets', {
    warehouseId: WH,
    category: 'GENERAL',
    priority: 'NORMAL',
    title: `R129 summary ${RUN}-${seq}`,
    description: 'R129 summary 说明',
  });
  mustOk(created, 'OMS 建工单');
  const id = Number(created.body.data.id);

  const summary = async (end: 'oms' | 'omp' | 'wms', account = A, warehouseId = WH) => {
    if (end === 'oms') return oms(this, 'GET', `/api/oms/tickets/${id}/attachments/summary`, undefined, account);
    if (end === 'wms') return emp(this, 'GET', `/api/wms/tickets/${id}/attachments/summary?warehouseId=${warehouseId}`);
    return emp(this, 'GET', `/api/omp/tickets/${id}/attachments/summary`);
  };
  const expectSummary = async (count: number, what: string) => {
    for (const end of ['oms', 'omp', 'wms'] as const) {
      const res = await summary(end);
      mustOk(res, `${end} 工单 summary ${what}`);
      const d = res.body.data;
      assert.equal(d.count, count, `${end} ${what} count`);
      assert.equal(d.totalSizeBytes, count * PDF.length, `${end} ${what} totalSizeBytes`);
      assert.equal(d.maxCount, 10, `${end} ${what} maxCount`);
      assert.equal(d.maxFileSizeBytes, 10 * 1024 * 1024, `${end} ${what} maxFileSizeBytes`);
      assert.equal(d.remainingCount, 10 - count, `${end} ${what} remainingCount 递减`);
    }
  };

  await expectSummary(0, '空单');
  mustOk(await uploadTicketAtt(this, id, 'one.pdf'), '上传第一份');
  await expectSummary(1, '一份后');
  mustOk(await uploadTicketAtt(this, id, 'two.pdf'), '上传第二份');
  await expectSummary(2, '两份后');

  // 定界：他客户/他仓/未知工单统一 404
  assert.equal((await summary('oms', A2)).status, 404, '他客户 summary 应 404');
  assert.equal((await summary('wms', A, 999999999)).status, 404, '他仓 summary 应 404');
  const unknown = await emp(this, 'GET', '/api/omp/tickets/999999999/attachments/summary');
  assert.equal(unknown.status, 404, '未知工单 summary 应 404');
});

// ---------------------------------------------------------- R129-05
Then('公告附件summary语义正确', { timeout: 240000 }, async function (this: FleexWorld) {
  seq += 1;
  // 公告管理员（详情+编辑+新建三节点，同第 55 轮造景口径）
  const admin = await employeeWithPermissions(this, 'ann', ['OMP-7.2.1', 'OMP-7.2.3', 'OMP-7.2.6']);
  const created = await this.client.createAnnouncement({
    title: `R129summary公告-${RUN}-${seq}`,
    contentHtml: '<p>R129 summary</p>',
    audience: 'SPECIFIC',
    targetCustomerIds: [CID],
  });
  mustOk(created, '新建定向公告草稿');
  const id = Number(created.body.data.id);
  try {
    const ompSummary = () =>
      emp(this, 'GET', `/api/omp/announcements/${id}/attachments/summary`, undefined, admin);
    const omsSummary = (account: string) =>
      oms(this, 'GET', `/api/oms/announcements/${id}/attachments/summary`, undefined, account);

    let res = await ompSummary();
    mustOk(res, 'OMP 草稿 summary 空');
    assert.equal(res.body.data.count, 0);
    assert.equal(res.body.data.remainingCount, 10);
    assert.equal(res.body.data.maxCount, 10);
    assert.equal(res.body.data.maxFileSizeBytes, 10 * 1024 * 1024);

    // 草稿未发布：OMS 受众面不可见统一 404
    assert.equal((await omsSummary(A)).status, 404, '草稿 OMS summary 应 404');

    mustOk(await this.client.uploadAnnouncementAttachment(id, 'one.pdf', PDF, admin), '上传第一份');
    res = await ompSummary();
    mustOk(res, 'OMP summary 一份后');
    assert.equal(res.body.data.count, 1);
    assert.equal(res.body.data.totalSizeBytes, PDF.length);
    assert.equal(res.body.data.remainingCount, 9, '剩余递减 10→9');
    mustOk(await this.client.uploadAnnouncementAttachment(id, 'two.pdf', PDF, admin), '上传第二份');
    res = await ompSummary();
    mustOk(res, 'OMP summary 两份后');
    assert.equal(res.body.data.count, 2);
    assert.equal(res.body.data.totalSizeBytes, 2 * PDF.length);
    assert.equal(res.body.data.remainingCount, 8, '剩余递减 9→8');

    // 发布后受众客户可见同数、非受众 404
    mustOk(await this.client.publishAnnouncement(id), '发布公告');
    const mine = await omsSummary(A);
    mustOk(mine, '受众 OMS summary');
    assert.equal(mine.body.data.count, 2);
    assert.equal(mine.body.data.remainingCount, 8);
    assert.equal((await omsSummary(A2)).status, 404, '非受众 OMS summary 应 404');

    // 未知公告双端 404
    const unknownOmp = await emp(
      this, 'GET', '/api/omp/announcements/999999999/attachments/summary', undefined, admin,
    );
    assert.equal(unknownOmp.status, 404, '未知公告 OMP summary 应 404');
    const unknownOms = await oms(this, 'GET', '/api/oms/announcements/999999999/attachments/summary');
    assert.equal(unknownOms.status, 404, '未知公告 OMS summary 应 404');
  } finally {
    await this.client.discardAnnouncement(id).catch(() => undefined);
  }
});
