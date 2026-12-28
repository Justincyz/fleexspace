import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { employeeToken, omsToken } from '../../../lib/auth';
import { runSql } from '../../../lib/db';
import { loadSeedEnv } from '../../../lib/seed-env';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 134 轮 · 深挖四十四轮黑盒（backend §164）：① D-133-01
 * 出站守卫运营者白名单审核落地——QA 栈注入
 * -Dfleex.outbound.allowed-hosts=127.0.0.1,localhost（run-all/
 * run-e2e），黑盒验精确放行（保存+发送双面）、非白名单私网与
 * 后缀沾光（x.localhost）仍拒、结构校验（userinfo/ftp）不因
 * 白名单跳过且文案不回显；默认空=全拒为生产口径，QA 栈已注入
 * 白名单无法黑盒复现，由 backend DeepSweep44Test 覆盖、R133
 * 私网样本（避白名单主机）同栈照拒佐证。② 单号首创竞态——
 * WORK_TICKET 计数行删除造景（旧工单 doc_no 临时改名前缀避
 * 唯一约束、断言后还原，计数器还原原值），8 并发 OMS 建工单
 * 须全成功且单号全异（修复前撞唯一约束整事务 500）。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
let seq = 0;

async function emp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await employeeToken());
}

let intTok: string | undefined;
async function intg(world: FleexWorld, method: string, path: string, body?: unknown) {
  if (!intTok) {
    seq += 1;
    const role = await emp(world, 'POST', '/api/omp/roles', {
      name: `R134对接-${RUN}-${seq}`,
      ompPermissions: ['OMP-11.7'],
      wmsPermissions: [],
    });
    mustOk(role, '建 R134 对接角色');
    const account = `r134int${RUN.toLowerCase()}${seq}`;
    mustOk(await emp(world, 'POST', '/api/omp/employees', {
      account, name: 'R134对接', password: 'R134Int!2345', roleId: (role.body.data as any).id,
    }), '建 R134 对接员工');
    const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
      method: 'POST',
      headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
      body: JSON.stringify({ account, password: 'R134Int!2345' }),
    });
    const loginBody = (await login.json()) as any;
    assert.equal(login.status, 200, `R134 对接登录 ${JSON.stringify(loginBody)}`);
    intTok = loginBody.data.token as string;
  }
  return world.client.request(method, path, body, intTok);
}

function assertRejected(res: any, label: string) {
  assert.equal(res.status, 400, `${label} 应 400：${JSON.stringify(res.body)}`);
  assert.equal(res.body.code, 'VALIDATION_FAILED', `${label} 错误码`);
  assert.ok(!JSON.stringify(res.body).includes('user:pass'), `${label} 不得回显凭证`);
}

Then('白名单精确放行语义正确', { timeout: 180_000 }, async function (this: FleexWorld) {
  // callbackUrl 白名单主机保存放行（127.0.0.1 与 localhost 双样本）
  for (const url of ['http://127.0.0.1:18099/callback', 'http://localhost:18099/callback']) {
    seq += 1;
    const res = await intg(this, 'POST', '/api/omp/integration/connections', {
      customerId: seed.CUSTOMER_ID,
      sourceSystemCode: `R134ERP-${RUN}-${seq}`,
      environment: 'PRODUCTION',
      warehouseIds: [seed.WAREHOUSE_ID],
      directRelease: false,
      callbackUrl: url,
    });
    mustOk(res, `白名单 callbackUrl ${url} 保存放行`);
  }
  // webhook 白名单保存放行 + 发送期同受约束（不因守卫拒绝；
  // 目标端口无服务，连接失败可接受，原因不得是守卫口径）
  seq += 1;
  const rule = await emp(this, 'POST', '/api/omp/warning-rules', {
    name: `R134白名单规则-${RUN}-${seq}`,
    remindType: 'WECOM_WEBHOOK',
    remindTarget: 'https://127.0.0.1:9/hook?key=r134-allow',
    conditions: [{ code: 'INBOUND_DAMAGE' }],
  });
  mustOk(rule, '白名单 webhook 保存放行');
  const ruleId = (rule.body.data as any).id;
  try {
    const push = await emp(this, 'POST', `/api/omp/warning-rules/${ruleId}/test-push`);
    const text = JSON.stringify(push.body);
    assert.ok(
      !/不得指向|解析到|已拒绝发送/.test(text),
      `白名单主机发送期不得被守卫拒绝：${push.status} ${text}`,
    );
    assert.ok(!text.includes('r134-allow'), '发送结果不得回显 webhook key');
  } finally {
    await emp(this, 'DELETE', `/api/omp/warning-rules/${ruleId}`).catch(() => undefined);
  }
});

Then('非白名单仍拒绝语义正确', { timeout: 180_000 }, async function (this: FleexWorld) {
  const rejected = [
    'https://10.0.0.8/hook', // 非白名单私网
    'https://192.168.1.10/hook',
    'https://x.localhost/hook', // 后缀沾光不放行（精确匹配）
    'https://evil.localhost/hook',
    'https://user:pass@127.0.0.1/hook', // 结构校验不跳过
    'ftp://127.0.0.1/hook',
  ];
  for (const url of rejected) {
    seq += 1;
    const res = await emp(this, 'POST', '/api/omp/warning-rules', {
      name: `R134拒绝探针-${RUN}-${seq}`,
      remindType: 'WECOM_WEBHOOK',
      remindTarget: `${url}?key=r134`,
      conditions: [{ code: 'INBOUND_DAMAGE' }],
    });
    assertRejected(res, `webhook ${url}`);
  }
});

Then('并发首创单号全异语义正确', { timeout: 180_000 }, async function (this: FleexWorld) {
  const tid = seed.TENANT_ID;
  const origRows = (await runSql(
    `SELECT current_value FROM md_sequence_counter WHERE tenant_id=${tid} AND seq_name='WORK_TICKET'`,
  )) as string[];
  const orig = Number(origRows.map((s) => s.trim()).filter((s) => /^\d+$/.test(s)).pop() ?? 0);
  const tag = `R134并发首创-${RUN}`;
  try {
    // 造景：旧工单 doc_no 临时改名前缀避 (tenant,doc_no) 唯一
    // 约束，删计数行模拟序列表无行的首创竞态窗口
    await runSql(
      `UPDATE md_work_ticket SET doc_no='WOX' || substr(doc_no,3) WHERE tenant_id=${tid} AND doc_no LIKE 'WO%' RETURNING id`,
    );
    await runSql(
      `DELETE FROM md_sequence_counter WHERE tenant_id=${tid} AND seq_name='WORK_TICKET' RETURNING id`,
    );
    const token = await omsToken(seed.OMS_ACCOUNT);
    const results = await Promise.all(
      Array.from({ length: 8 }, (_, i) =>
        this.client.request(
          'POST',
          `/api/oms/tickets?account=${encodeURIComponent(seed.OMS_ACCOUNT)}`,
          {
            warehouseId: seed.WAREHOUSE_ID,
            category: 'GENERAL',
            priority: 'NORMAL',
            title: `${tag}-${i}`,
            description: 'R134 并发首创探针',
          },
          token,
        ),
      ),
    );
    for (const [i, res] of results.entries()) {
      mustOk(res, `并发建工单 #${i} 不得 500`);
    }
    const docNos = results.map((r) => (r.body.data as any).docNo as string);
    assert.ok(docNos.every((d) => /^WO\d{8}$/.test(d)), `单号形态 WO+8位：${docNos}`);
    assert.equal(new Set(docNos).size, 8, `并发首创单号须全异：${docNos}`);
  } finally {
    // 还原：本轮工单改名前缀让位、旧工单改回、计数器还原原值
    await runSql(
      `UPDATE md_work_ticket SET doc_no='WOY' || substr(doc_no,3) WHERE tenant_id=${tid} AND title LIKE '${tag}%' RETURNING id`,
    ).catch(() => undefined);
    await runSql(
      `UPDATE md_work_ticket SET doc_no='WO' || substr(doc_no,4) WHERE tenant_id=${tid} AND doc_no LIKE 'WOX%' RETURNING id`,
    ).catch(() => undefined);
    await runSql(
      `UPDATE md_sequence_counter SET current_value=${Math.max(orig, 8)} WHERE tenant_id=${tid} AND seq_name='WORK_TICKET' RETURNING id`,
    ).catch(() => undefined);
  }
});
