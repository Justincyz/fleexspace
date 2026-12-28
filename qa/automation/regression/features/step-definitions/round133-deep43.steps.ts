import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { employeeToken } from '../../../lib/auth';
import { runSql } from '../../../lib/db';
import { loadSeedEnv } from '../../../lib/seed-env';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 133 轮 · 深挖四十三轮黑盒（backend §163）：出站 SSRF 守卫
 * （OutboundUrlGuard）+ 重算意外异常落点。断言全走 REST；
 * 发送期/重算造景经 runSql 改存量行模拟 rebinding/坏数据，
 * 断言后还原。QA 栈白名单仅 127.0.0.1/localhost（假端点），
 * 本轮私网样本避开白名单主机（10/172.16/192.168/169.254/
 * [::1]/0.0.0.0），验的是守卫本体而非白名单。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
let seq = 0;

async function emp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await employeeToken());
}

/** 对接管理须 OMP-11.7（qaauto 无此节点，R56 先例）：建角色/员工本人令牌。 */
let intTok: string | undefined;
async function intg(world: FleexWorld, method: string, path: string, body?: unknown) {
  if (!intTok) {
    seq += 1;
    const role = await emp(world, 'POST', '/api/omp/roles', {
      name: `R133对接-${RUN}-${seq}`,
      ompPermissions: ['OMP-11.7'],
      wmsPermissions: [],
    });
    mustOk(role, '建 R133 对接角色');
    const account = `r133int${RUN.toLowerCase()}${seq}`;
    mustOk(await emp(world, 'POST', '/api/omp/employees', {
      account, name: 'R133对接', password: 'R133Int!2345', roleId: (role.body.data as any).id,
    }), '建 R133 对接员工');
    const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
      method: 'POST',
      headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
      body: JSON.stringify({ account, password: 'R133Int!2345' }),
    });
    const loginBody = (await login.json()) as any;
    assert.equal(login.status, 200, `R133 对接登录 ${JSON.stringify(loginBody)}`);
    intTok = loginBody.data.token as string;
  }
  return world.client.request(method, path, body, intTok);
}

const PRIVATE_URLS = [
  'http://10.0.0.8:8080/hook',
  'http://172.16.0.8/hook',
  'http://192.168.1.10:8080/hook',
  'https://169.254.169.254/latest/meta-data/',
  'http://[::1]:18080/hook',
  'http://0.0.0.0/hook',
  'http://100.64.0.8/hook',
  'ftp://example.com/hook',
  'https://user:pass@example.com/hook',
];

function assertRejected(res: any, label: string) {
  assert.equal(res.status, 400, `${label} 应 400：${JSON.stringify(res.body)}`);
  assert.equal(res.body.code, 'VALIDATION_FAILED', `${label} 错误码`);
  assert.ok(
    !JSON.stringify(res.body).includes('user:pass'),
    `${label} 拒绝文案不得回显凭证`,
  );
}

Then('callbackUrl私网保存拒绝语义正确', { timeout: 180_000 }, async function (this: FleexWorld) {
  for (const url of PRIVATE_URLS) {
    seq += 1;
    const res = await intg(this, 'POST', '/api/omp/integration/connections', {
      customerId: seed.CUSTOMER_ID,
      sourceSystemCode: `R133ERP-${RUN}-${seq}`,
      environment: 'PRODUCTION',
      warehouseIds: [seed.WAREHOUSE_ID],
      directRelease: false,
      callbackUrl: url,
    });
    assertRejected(res, `callbackUrl ${url}`);
  }
  // 公网 https 放行（保存期不解析 DNS）
  seq += 1;
  const ok = await intg(this, 'POST', '/api/omp/integration/connections', {
    customerId: seed.CUSTOMER_ID,
    sourceSystemCode: `R133ERP-OK-${RUN}-${seq}`,
    environment: 'PRODUCTION',
    warehouseIds: [seed.WAREHOUSE_ID],
    directRelease: false,
    callbackUrl: 'https://erp.example.com/callback',
  });
  mustOk(ok, '公网 callbackUrl 创建');
  const connId = (ok.body.data as any).id;
  // 更新面同口径：改指向私网拒绝、原值不变
  const upd = await intg(this, 'PUT', `/api/omp/integration/connections/${connId}`, {
    callbackUrl: 'http://192.168.1.10:8080/callback',
  });
  assertRejected(upd, 'callbackUrl 更新指向内网');
  const list = await intg(this, 'GET', '/api/omp/integration/connections');
  mustOk(list, '连接列表');
  const mine = (list.body.data as any[]).find((c) => c.id === connId);
  assert.ok(mine, '连接应在列');
  assert.ok(
    !String(mine.callbackUrl ?? '').includes('192.168'),
    `更新被拒后 callbackUrl 不得落私网值：${mine.callbackUrl}`,
  );
});

Then('webhook私网保存拒绝语义正确', { timeout: 180_000 }, async function (this: FleexWorld) {
  for (const url of PRIVATE_URLS) {
    seq += 1;
    const res = await emp(this, 'POST', '/api/omp/warning-rules', {
      name: `R133私网探针-${RUN}-${seq}`,
      remindType: 'WECOM_WEBHOOK',
      remindTarget: url.includes('?') ? url : `${url}?key=r133`,
      conditions: [{ code: 'INBOUND_DAMAGE' }],
    });
    assertRejected(res, `webhook ${url}`);
  }
  seq += 1;
  const ok = await emp(this, 'POST', '/api/omp/warning-rules', {
    name: `R133公网规则-${RUN}-${seq}`,
    remindType: 'WECOM_WEBHOOK',
    remindTarget: 'https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=r133-public',
    conditions: [{ code: 'INBOUND_DAMAGE' }],
  });
  mustOk(ok, '公网 webhook 创建');
  const ruleId = (ok.body.data as any).id;
  await emp(this, 'DELETE', `/api/omp/warning-rules/${ruleId}`).catch(() => undefined);
});

Then('发送期私网拒绝语义正确', { timeout: 180_000 }, async function (this: FleexWorld) {
  // 存量/rebinding 造景：公网保存后 DB 直改指向私网（模拟 DNS
  // rebinding 解析到内网的等价落点），发送期须拒绝且不真发。
  seq += 1;
  const ok = await emp(this, 'POST', '/api/omp/warning-rules', {
    name: `R133发送期探针-${RUN}-${seq}`,
    remindType: 'WECOM_WEBHOOK',
    remindTarget: 'https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=r133-send',
    conditions: [{ code: 'INBOUND_DAMAGE' }],
  });
  mustOk(ok, '发送期探针规则创建');
  const ruleId = (ok.body.data as any).id;
  try {
    await runSql(
      `UPDATE platform_warning_rule SET remind_target='https://10.255.255.1/hook?key=r133-send' WHERE id=${ruleId} RETURNING id`,
    );
    const res = await emp(this, 'POST', `/api/omp/warning-rules/${ruleId}/test-push`);
    const text = JSON.stringify(res.body);
    assert.ok(
      res.status !== 200 || !(res.body.data as any)?.success,
      `发送期私网目标不得报成功：${res.status} ${text}`,
    );
    assert.ok(
      /不得指向|解析到|已拒绝发送/.test(text),
      `拒绝原因须明示守卫口径：${text}`,
    );
    assert.ok(!text.includes('r133-send'), '拒绝文案不得回显 webhook key');
  } finally {
    await emp(this, 'DELETE', `/api/omp/warning-rules/${ruleId}`).catch(() => undefined);
  }
});

Then('重算意外异常落点语义正确', { timeout: 180_000 }, async function (this: FleexWorld) {
  // NOT_FOUND 维持 404 语义
  const missing = await emp(this, 'POST', '/api/omp/fee-documents/999999999/recalculate', {});
  assert.equal(missing.status, 404, `不存在费用单重算应 404：${JSON.stringify(missing.body)}`);

  const list = await emp(
    this,
    'GET',
    `/api/omp/fee-documents?customerId=${seed.CUSTOMER_ID}`,
  );
  mustOk(list, '费用单列表');
  const docs = list.body.data as any[];
  const doc = docs.find((d) => d.status === 'BILLED' && !d.adjusted) ?? docs[0];
  assert.ok(doc, '种子应有费用单');
  const before = await emp(this, 'GET', `/api/omp/fee-documents/${doc.id}`);
  mustOk(before, '费用单详情（前）');
  const beforeTotal = (before.body.data as any).settlementAmount;

  // 存量坏数据造景：business_date 置空 → resolvePlan 意外异常
  const orig = await runSql(
    `SELECT business_date FROM in_fee_document WHERE id=${doc.id}`,
  );
  try {
    await runSql(`UPDATE in_fee_document SET business_date=NULL WHERE id=${doc.id} RETURNING id`);
    const res = await emp(this, 'POST', `/api/omp/fee-documents/${doc.id}/recalculate`, {});
    mustOk(res, '重算意外异常不抛给调用方');
    const task = res.body.data as any;
    assert.equal(task.status, 'FAILED', `任务须 FAILED：${JSON.stringify(task)}`);
    assert.ok(
      String(task.failureReason ?? '').includes('意外失败'),
      `失败原因须明示意外失败：${task.failureReason}`,
    );
    // 任务中心可查落点
    const tasks = await emp(this, 'GET', '/api/omp/tasks?type=RECALCULATION');
    mustOk(tasks, '任务中心列表');
    assert.ok(
      (tasks.body.data as any[]).some((t) => t.id === task.id && t.status === 'FAILED'),
      '任务中心须有该 FAILED 记录',
    );
    // 原单未变更
    const after = await emp(this, 'GET', `/api/omp/fee-documents/${doc.id}`);
    mustOk(after, '费用单详情（后）');
    assert.equal(
      (after.body.data as any).settlementAmount,
      beforeTotal,
      '意外失败后原费用单金额不得变更',
    );
  } finally {
    const v = (orig as string[]).map((s) => s.trim()).filter(Boolean).pop();
    if (v && v !== 'NULL' && /^\d{4}-\d{2}-\d{2}/.test(v)) {
      await runSql(
        `UPDATE in_fee_document SET business_date='${v.slice(0, 10)}' WHERE id=${doc.id} RETURNING id`,
      );
    }
  }
});
