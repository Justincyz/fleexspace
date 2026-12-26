import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { employeeToken } from '../../../lib/auth';
import { runSql } from '../../../lib/db';
import { loadSeedEnv } from '../../../lib/seed-env';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 121 轮 · 深挖二十五/二十六轮 step 定义。口径：backend/README
 * §148（自动确认 lease-CAS、容量含凭证体积、operator 真实化）+
 * frontend/README §118（页面腿归 E2E omp/oms-round121）。
 * ① operator：带 qaauto 令牌维护汇率/新建公告，审计 actor 与
 *    createdBy 恒 qaauto（omp-operator 退役；legacy 回落严格模式
 *    REST 不可达，backend 单测钉住）。
 * ② 容量共池：QA 栈阈值 4MiB（run-all.sh 注入），第 80 轮已填
 *    3.4MiB——凭证小文件上传成功则水位增量含其体积、再传
 *    「剩余+4KiB」公告附件必拒收且文案中性化；若水位已超限
 *    凭证本身被拒，同样实证双向互阻（分支断言、语义不变）。
 * ③ 并发 dispatch：DbTool 直落到期 PENDING 自动确认消息
 *    夹具（本卷字母序先于第 68 轮、无存量可复用；同第 118
 *    轮摆位先例），三路并发 dispatch 后 attempts
 *    恰 +1、消息恒一条（lease-CAS 恰一认领）。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const EMP_PW = 'R121Emp!2345';

async function loginAs(world: FleexWorld, account: string): Promise<string> {
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R121 员工 ${account} 登录 HTTP ${login.status}`);
  return body.data.token as string;
}

const tokCache = new Map<string, string>();
async function scopedToken(
  world: FleexWorld,
  tag: string,
  permissions: string[],
): Promise<string> {
  const cached = tokCache.get(tag);
  if (cached) return cached;
  const admin = await employeeToken();
  const role = await world.client.request(
    'POST',
    '/api/omp/roles',
    { name: `R121${tag}角色-${RUN}`, ompPermissions: permissions, wmsPermissions: [] },
    admin,
  );
  mustOk(role, `建 R121 ${tag} 角色`);
  const account = `r121${tag}${RUN.toLowerCase()}`;
  const emp = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: `R121${tag}员工`, password: EMP_PW, roleId: (role.body.data as any).id },
    admin,
  );
  mustOk(emp, `建 R121 ${tag} 员工`);
  const tok = await loginAs(world, account);
  tokCache.set(tag, tok);
  return tok;
}

// ------------------------------------------------------------ R121-01 operator

Then('operator落痕语义正确', { timeout: 120000 }, async function (this: FleexWorld) {
  // 汇率维护（qaauto 令牌）：审计 actor = qaauto，非退役 omp-operator。
  const up = await this.client.saveExchangeRate({
    fromCurrency: 'CHF',
    toCurrency: 'JPY',
    rate: 170.5,
  });
  mustOk(up, '维护 CHF->JPY 汇率');
  const rateId = (up.body.data as any).id;
  const logs = await this.client.exchangeRateOperationLogs({ size: 200 });
  assert.equal(logs.status, 200, `汇率操作日志 HTTP ${logs.status}`);
  const mine = ((logs.body.data.items as any[]) ?? []).filter(
    (i) => String(i.targetId) === String(rateId) && i.action === 'EXCHANGE_RATE_UPDATED',
  );
  assert.ok(mine.length >= 1, `应有 EXCHANGE_RATE_UPDATED 留痕：${JSON.stringify(mine)}`);
  for (const row of mine) {
    assert.equal(row.actorAccount, 'qaauto', `带令牌落痕应为员工账号，实际 ${row.actorAccount}`);
  }

  // 公告新建（qaauto 令牌）：createdBy = qaauto。
  const draft = await this.client.createAnnouncement({
    title: `R121落痕公告-${RUN}`,
    contentHtml: '<p>R121 operator</p>',
    audience: 'ALL',
  });
  mustOk(draft, '新建 R121 落痕公告');
  assert.equal(
    (draft.body.data as any).createdBy,
    'qaauto',
    `公告 createdBy 应为员工账号，实际 ${(draft.body.data as any).createdBy}`,
  );
});

// ------------------------------------------------------------ R121-02 容量共池

function pdfOf(size: number): Buffer {
  const b = Buffer.alloc(size, 0x20);
  Buffer.from('%PDF-1.7\n%fleex-qa-r121\n', 'utf8').copy(b);
  return b;
}

Then('容量共池语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const annTok = await scopedToken(this, 'ann', ['OMP-7.2.1', 'OMP-7.2.3', 'OMP-7.2.6']);
  const capacity = async () => {
    const res = await this.client.request(
      'GET',
      '/api/omp/announcements/attachment-capacity',
      undefined,
      annTok,
    );
    mustOk(res, '读附件容量水位');
    return res.body.data as any;
  };
  const cap0 = await capacity();
  assert.equal(cap0.limitBytes, 4 * 1024 * 1024, `QA 栈阈值应为 4MiB，实际 ${cap0.limitBytes}`);

  const recharge = await this.client.submitRecharge(seed.OMS_ACCOUNT, seed.CUSTOMER_ID, {
    currency: 'USD',
    amount: 0.01,
    serialNo: `R121-${RUN}`,
  });
  mustOk(recharge, '建 R121 待审充值单');
  const rechargeId = (recharge.body.data as any).id as number;
  try {
    const VOUCHER = 4096;
    const up = await this.client.uploadRechargeVoucher(
      seed.OMS_ACCOUNT,
      rechargeId,
      'r121-voucher.pdf',
      pdfOf(VOUCHER),
    );
    if (up.status !== 200) {
      // 水位已超限：凭证被公告侧体积互阻，同样实证共池。
      const text = JSON.stringify(up.body);
      assert.ok(
        text.includes('附件卷租户容量已达上限'),
        `凭证拒收应为共池容量文案：HTTP ${up.status} ${text}`,
      );
      assert.ok(
        cap0.usedBytes + VOUCHER > cap0.limitBytes,
        `拒收前提应为已用+凭证超限：used=${cap0.usedBytes} limit=${cap0.limitBytes}`,
      );
      return;
    }
    const cap1 = await capacity();
    assert.ok(
      cap1.usedBytes >= cap0.usedBytes + VOUCHER,
      `凭证体积应计入水位：before=${cap0.usedBytes} after=${cap1.usedBytes} voucher=${VOUCHER}`,
    );

    // 公告附件传「剩余 + 4KiB」必拒收，文案中性化（不只说公告）。
    const draft = await this.client.createAnnouncement({
      title: `R121容量公告-${RUN}`,
      contentHtml: '<p>R121 容量共池</p>',
      audience: 'ALL',
    });
    mustOk(draft, '新建 R121 容量公告草稿');
    const remaining = cap1.limitBytes - cap1.usedBytes;
    const over = await this.client.uploadAnnouncementAttachment(
      (draft.body.data as any).id,
      'r121-over.pdf',
      pdfOf(Math.max(remaining, 0) + 4096),
      annTok,
    );
    assert.notEqual(over.status, 200, `超限公告附件应拒收：HTTP ${over.status}`);
    assert.ok(
      JSON.stringify(over.body).includes('附件卷租户容量已达上限'),
      `拒收文案应中性化共池口径：${JSON.stringify(over.body)}`,
    );
    const cap2 = await capacity();
    assert.equal(cap2.usedBytes, cap1.usedBytes, '拒收后已用不变');
  } finally {
    await this.client.rejectRecharge(rechargeId).catch(() => undefined);
  }
});

// ------------------------------------------------------------ R121-03 并发 dispatch

Then('并发dispatch语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const intTok = await scopedToken(this, 'int', ['OMP-11.7', 'OMP-10.1.7', 'OMP-10.1.1']);
  const messages = async () => {
    const res = await this.client.request(
      'GET',
      '/api/omp/integration/messages',
      undefined,
      intTok,
    );
    mustOk(res, '回传消息列表');
    return res.body.data as any[];
  };
  // DbTool 直落到期确认消息夹具（本卷字母序先于第 68 轮、无存量
  // 确认消息可复用；连接 id 指向不存在连接，尝试必失败退避，
  // 同第 118 轮摆位先例），断言全走 REST。
  const dedup = `R121-${RUN}:PLATFORM_SHIPMENT_CONFIRM:fixture`;
  const payload = JSON.stringify({
    platformConnectionId: 999999121,
    platformOrderId: `R121-${RUN}`,
    platformFulfillmentRef: null,
    carrierName: 'R121',
    trackingNo: `R121TRK-${RUN}`,
    lines: [{ externalSku: 'R121-SKU', qty: 1 }],
  }).replace(/'/g, "''");
  const inserted = await runSql(
    `INSERT INTO int_message (tenant_id, created_at, updated_at, created_by, updated_by, ` +
      `direction, connection_id, message_type, dedup_key, external_ref, status, ` +
      `payload_json, attempts, next_retry_at, owner_account) VALUES ` +
      `(${seed.TENANT_ID}, NOW(), NOW(), 'r121-fixture', 'r121-fixture', 'OUTBOUND', ` +
      `999999121, 'PLATFORM_SHIPMENT_CONFIRM', '${dedup}', 'R121-${RUN}', 'PENDING', ` +
      `'${payload}', 1, NOW() - INTERVAL '1 hour', 'r121-fixture') RETURNING id`,
  );
  const targetId = Number(String(inserted[0]).trim().split(/\s+/).pop());
  assert.ok(targetId > 0, `夹具消息应落表：${JSON.stringify(inserted)}`);
  const target = { id: targetId };
  const before = (await messages()).find((m) => m.id === target.id);
  const attemptsBefore = before.attempts as number;

  const results = await Promise.all([
    this.client.request('POST', '/api/omp/integration/dispatch', {}, intTok),
    this.client.request('POST', '/api/omp/integration/dispatch', {}, intTok),
    this.client.request('POST', '/api/omp/integration/dispatch', {}, intTok),
  ]);
  for (const r of results) mustOk(r, '并发 dispatch');

  const after = (await messages()).filter((m) => m.id === target.id);
  assert.equal(after.length, 1, '并发 dispatch 后消息恒一条');
  assert.equal(
    after[0].attempts,
    attemptsBefore + 1,
    `lease-CAS 恰一认领：attempts ${attemptsBefore} → ${after[0].attempts}`,
  );
  assert.equal(after[0].status, 'PENDING', '无真实 token 尝试仍失败应停队列');
  assert.ok(!after[0].sentAt, '不得伪造送达');
});
