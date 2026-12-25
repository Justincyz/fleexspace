import { Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import { runSql } from '../../../lib/db';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 78 轮 · 审计日志 step 定义。口径：backend/README §112 +
 * frontend/README §84（页面腿归 E2E omp-round78）。批量出清/
 * 选仓配置/连接创建与设置全走 REST 黑盒触发留痕，再以
 * category/actorType/keyword 查询回读断言；存量敏感 detail
 * 黑盒无写入口——DbTool 夹具置行验回读脱敏兜底（backend
 * §112「存量 detail 不由迁移改写，回读脱敏兜底」），查询与
 * 断言全走 REST。敏感标记均为本卷 dummy 值。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const EMP_PW = 'R78Emp!2345';

let seq = 0;
let auditTok: string | undefined;
let auditAccount = '';
const connIds: number[] = [];

async function token(world: FleexWorld): Promise<string> {
  if (auditTok) return auditTok;
  seq += 1;
  const admin = await employeeToken();
  const roleRes = await world.client.request(
    'POST',
    '/api/omp/roles',
    {
      name: `R78审计角色-${RUN}-${seq}`,
      ompPermissions: ['OMP-11.7', 'OMP-6.4', 'OMP-11.1'],
      wmsPermissions: [],
    },
    admin,
  );
  mustOk(roleRes, '建 R78 角色');
  auditAccount = `r78audit${RUN.toLowerCase()}${seq}`;
  const empRes = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account: auditAccount, name: 'R78审计员工', password: EMP_PW, roleId: (roleRes.body.data as any).id },
    admin,
  );
  mustOk(empRes, '建 R78 员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account: auditAccount, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R78 员工登录 HTTP ${login.status}`);
  auditTok = body.data.token as string;
  return auditTok;
}

async function omp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await token(world));
}

After(async function (this: FleexWorld) {
  if (!auditTok) return;
  for (const id of connIds.splice(0)) {
    await this.client
      .request('POST', `/api/omp/integration/connections/${id}/disable`, undefined, auditTok)
      .catch(() => undefined);
  }
});

interface AuditPage {
  items: any[];
  total: number;
  page: number;
  size: number;
}

async function queryAudit(world: FleexWorld, params: Record<string, string>): Promise<AuditPage> {
  const qs = new URLSearchParams(params).toString();
  const res = await omp(world, 'GET', `/api/omp/audit-logs?${qs}`);
  mustOk(res, `审计查询 ${qs}`);
  const data = res.body.data as AuditPage;
  assert.ok(Array.isArray(data.items), '审计响应应含 items 数组');
  return data;
}

/** 触发一条批量汇总审计（不存在 id 逐条失败，汇总照常留痕）。 */
async function batchResolve(world: FleexWorld, resolution: string): Promise<void> {
  seq += 1;
  const res = await omp(world, 'POST', '/api/omp/integration/exceptions/batch-resolve', {
    ids: [999900000 + seq],
    resolution,
  });
  mustOk(res, '批量出清（审计造景）');
  assert.equal((res.body.data as any).failed, 1, '不存在 id 应逐条失败');
}

// ------------------------------------------------------------ R78-01

Then(
  '审计三类覆盖分类筛选正确',
  { timeout: 180000 },
  async function (this: FleexWorld) {
    await token(this);
    const resolutionMark = `R78-RESOLUTION-${RUN}`;
    const carrierMark = `R78CARRIER${RUN}`;
    const callbackMark = `r78-callback-${RUN.toLowerCase()}`;

    // BATCH：批量汇总只记计数/ID，不记 resolution 自由文本。
    await batchResolve(this, resolutionMark);

    // CONFIGURATION：选仓配置（停用态 + 本卷承运商标记，不影响选仓）。
    const customer3 = seed.CUSTOMER3_ID ?? seed.CUSTOMER_ID;
    const cfg = await omp(
      this,
      'PUT',
      `/api/omp/warehouse-routing/config?customerId=${customer3}`,
      { enabled: false, carrierCode: carrierMark, priorityWarehouseIds: [seed.WAREHOUSE_ID] },
    );
    mustOk(cfg, '保存选仓配置（审计造景）');

    // CONNECTION：连接创建 + 设置（回调地址带敏感标记，只记是否配置）。
    seq += 1;
    const created = await omp(this, 'POST', '/api/omp/integration/connections', {
      customerId: seed.CUSTOMER_ID,
      sourceSystemCode: `R78ERP-${RUN}-${seq}`,
      environment: 'PRODUCTION',
      warehouseIds: [seed.WAREHOUSE_ID],
      directRelease: false,
    });
    mustOk(created, '登记 R78 连接');
    const connId = (created.body.data as any).id as number;
    connIds.push(connId);
    const updated = await omp(this, 'PUT', `/api/omp/integration/connections/${connId}`, {
      directRelease: true,
      callbackUrl: `https://example.com/${callbackMark}?token=${callbackMark}`,
      warehouseIds: [seed.WAREHOUSE_ID],
    });
    mustOk(updated, '更新连接设置（审计造景）');

    // 分类筛选回读：三类各归其类、操作者与动作准确。
    const batch = await queryAudit(this, {
      category: 'BATCH',
      actorType: 'EMPLOYEE',
      keyword: auditAccount,
    });
    assert.equal(batch.total, 1, `BATCH 分类应恰本卷批量汇总一条：total=${batch.total}`);
    assert.equal(batch.items[0].action, 'BATCH_EXCEPTION_RESOLVE');
    assert.equal(batch.items[0].category, 'BATCH');
    assert.equal(batch.items[0].actorAccount, auditAccount);
    assert.ok(String(batch.items[0].detail).includes('total=1'), '批量汇总应记 total');
    assert.ok(String(batch.items[0].detail).includes('failed=1'), '批量汇总应记 failed');
    assert.ok(
      !String(batch.items[0].detail).includes(resolutionMark),
      '批量汇总不得记录 resolution 自由文本',
    );

    // §145 keyword 收窄（不搜 detail）：carrierMark 只在 detail，
    // 改按 action+操作者查询后客户端以 detail 标记定位本卷行。
    const configPage = await queryAudit(this, {
      category: 'CONFIGURATION',
      actorType: 'EMPLOYEE',
      action: 'WAREHOUSE_ROUTING_CONFIG_UPDATED',
      keyword: auditAccount,
      size: '200',
    });
    const configItems = configPage.items.filter((i: any) =>
      String(i.detail ?? '').includes(carrierMark),
    );
    assert.equal(configItems.length, 1, `CONFIGURATION 应恰选仓配置一条：${configItems.length}`);
    assert.equal(configItems[0].action, 'WAREHOUSE_ROUTING_CONFIG_UPDATED');
    assert.equal(configItems[0].category, 'CONFIGURATION');
    assert.equal(configItems[0].actorAccount, auditAccount);

    const conn = await queryAudit(this, {
      category: 'CONNECTION',
      actorType: 'EMPLOYEE',
      keyword: auditAccount,
      size: '50',
    });
    const actions = conn.items.map((i) => i.action);
    assert.ok(actions.includes('INTEGRATION_CONNECTION_CREATED'), `连接创建应留痕：${actions}`);
    assert.ok(
      actions.includes('INTEGRATION_CONNECTION_SETTINGS_UPDATED'),
      `连接设置应留痕：${actions}`,
    );
    assert.ok(
      conn.items.every((i) => i.category === 'CONNECTION'),
      'CONNECTION 筛选结果分类须全为 CONNECTION',
    );
    const settings = conn.items.find((i) => i.action === 'INTEGRATION_CONNECTION_SETTINGS_UPDATED');
    assert.ok(
      String(settings.detail).includes('callbackUrlConfigured=true'),
      '连接设置审计只记回调是否配置',
    );
    assert.ok(
      !JSON.stringify(conn.items).includes(callbackMark),
      '回调地址与其中敏感标记不得落审计原文',
    );
  },
);

// ------------------------------------------------------------ R78-02

Then(
  '审计存量敏感详情回读脱敏正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    await token(this);
    const actorMark = `r78-fixture-${RUN.toLowerCase()}`;
    const rawMarks = [
      `r78rawtoken${RUN.toLowerCase()}`,
      `r78rawpassword${RUN.toLowerCase()}`,
      `r78rawkey${RUN.toLowerCase()}`,
      `r78rawbearer${RUN.toLowerCase()}`,
    ];
    const detail =
      `token=${rawMarks[0]} password: ${rawMarks[1]} ` +
      `{"apiKey":"${rawMarks[2]}"} Authorization: Bearer ${rawMarks[3]}`;
    // 存量行夹具：黑盒无审计写入口，置行模拟迁移前存量 detail。
    const rows = await runSql(
      `INSERT INTO platform_audit_log (tenant_id, created_at, updated_at, created_by, updated_by, ` +
        `actor_type, actor_account, action, category, target_type, target_id, detail) ` +
        `VALUES (${seed.TENANT_ID}, now(), now(), '${actorMark}', '${actorMark}', ` +
        `'EMPLOYEE', '${actorMark}', 'PLATFORM_CUSTOM_TOKEN_CONNECTED', 'CONNECTION', ` +
        `'PlatformConnection', '78', '${detail}') RETURNING id`,
    );
    assert.ok(Number(rows[0]) > 0, `审计夹具应回 id：${rows}`);

    const page = await queryAudit(this, {
      category: 'CONNECTION',
      actorType: 'EMPLOYEE',
      keyword: actorMark,
    });
    assert.equal(page.total, 1, `夹具审计应恰一条：total=${page.total}`);
    const got = String(page.items[0].detail);
    assert.ok(got.includes('[REDACTED]'), `回读 detail 应含脱敏标记：${got}`);
    for (const raw of rawMarks) {
      assert.ok(!got.includes(raw), '敏感原文不得回显（token/password/apiKey/Bearer）');
      assert.ok(!JSON.stringify(page.items).includes(raw), '响应全文不得含敏感原文');
    }
  },
);

// ------------------------------------------------------------ R78-03

Then(
  '审计筛选组合校验正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    await token(this);
    await batchResolve(this, `R78-R03-${RUN}`);

    // category 大小写归一 + keyword 不分大小写包含。
    const lower = await queryAudit(this, {
      category: 'batch',
      actorType: 'EMPLOYEE',
      keyword: 'batch_exception_resolve',
      size: '50',
    });
    assert.ok(lower.total >= 1, '小写 category 应归一命中');
    assert.ok(
      lower.items.every((i) => i.category === 'BATCH'),
      '归一筛选结果分类须全为 BATCH',
    );
    assert.ok(
      lower.items.some((i) => i.actorAccount === auditAccount),
      'keyword 小写应命中本卷批量汇总',
    );

    // actorType 收窄：本卷批量汇总为 EMPLOYEE，SYSTEM 口径应为空。
    const system = await queryAudit(this, {
      category: 'BATCH',
      actorType: 'SYSTEM',
      keyword: auditAccount,
    });
    assert.equal(system.total, 0, 'actorType=SYSTEM 不应命中员工批量汇总');

    // 非法参数明示 400，不静默钳制。
    const badCases: Array<{ params: Record<string, string>; label: string }> = [
      { params: { category: 'BOGUS' }, label: '非法分类' },
      { params: { size: '201' }, label: 'size 超 200' },
      { params: { size: '0' }, label: 'size 为 0' },
      { params: { page: '-1' }, label: 'page 为负' },
      {
        params: { from: '2026-12-18T00:00:00Z', to: '2026-12-17T00:00:00Z' },
        label: '时间窗 from 晚于 to',
      },
    ];
    for (const c of badCases) {
      const qs = new URLSearchParams(c.params).toString();
      const res = await omp(this, 'GET', `/api/omp/audit-logs?${qs}`);
      assert.equal(res.status, 400, `${c.label} 应明示 400：HTTP ${res.status}`);
    }
  },
);

// ------------------------------------------------------------ R78-04

Then(
  '审计一般操作分页正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    await token(this);
    // 登录令牌签发为一般操作留痕（OPERATION）。
    const operation = await queryAudit(this, {
      category: 'OPERATION',
      actorType: 'EMPLOYEE',
      keyword: auditAccount,
      size: '50',
    });
    assert.ok(operation.total >= 1, 'OPERATION 应含本卷员工留痕');
    assert.ok(
      operation.items.every((i) => i.category === 'OPERATION'),
      'OPERATION 筛选结果分类须全为 OPERATION',
    );
    assert.ok(
      operation.items.some((i) => i.action === 'AUTH_TOKEN_ISSUED'),
      '登录签发应归 OPERATION 留痕',
    );

    // 分页：两条批量汇总后 size=1 两页 id 降序不重、total 一致。
    await batchResolve(this, `R78-R04-A-${RUN}`);
    await batchResolve(this, `R78-R04-B-${RUN}`);
    const p0 = await queryAudit(this, {
      category: 'BATCH',
      keyword: auditAccount,
      page: '0',
      size: '1',
    });
    const p1 = await queryAudit(this, {
      category: 'BATCH',
      keyword: auditAccount,
      page: '1',
      size: '1',
    });
    assert.ok(p0.total >= 2, `批量汇总应至少两条：total=${p0.total}`);
    assert.equal(p1.total, p0.total, '两页 total 口径一致');
    assert.equal(p0.items.length, 1);
    assert.equal(p1.items.length, 1);
    assert.equal(p0.page, 0);
    assert.equal(p0.size, 1);
    assert.ok(
      Number(p0.items[0].id) > Number(p1.items[0].id),
      '审计分页须 id 降序（最新在前）',
    );
  },
);
