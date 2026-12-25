import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 96 轮 · 深挖八轮黑盒（backend/README §130）。
 * ① 充值审核：待审单带唯一银行流水号标记，OMP 审核后以
 *    keyword=单号查审计，RECHARGE_APPROVED 恰一条、归
 *    OPERATION、detail 含 docNo/amount/currency/customerId，
 *    响应全文不含流水号标记原文。
 * ② 方案废弃：唯一编码建草稿方案后确认废弃，keyword=编码
 *    查审计，PRICING_PLAN_CREATED 与 PRICING_PLAN_DISCARDED
 *    各恰一条，废弃条 detail 含 status=DISCARDED。
 * ③ 预警规则：WECOM_WEBHOOK 规则带唯一 webhook 路径标记，
 *    keyword=规则名查审计，WARNING_RULE_CREATED 恰一条、
 *    归 CONFIGURATION、detail 含 remindTargetPresent=true，
 *    响应全文不含 webhook 标记；删除后 WARNING_RULE_DELETED
 *    恰一条（规则收尾删除，不留启用残留）。
 * ④ 框架三错误：未知路径 404 NOT_FOUND、已存在路径方法不
 *    支持 405、媒体类型不支持 415，后两者 VALIDATION_FAILED；
 *    三者均为 {code,message,data} 信封、无 Spring 默认错误体
 *    字段（timestamp/status/error/path）。
 * 造景标记均带 RUN 唯一；金额 dummy。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const A = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;

let seq = 0;

interface AuditPage {
  items: any[];
  total: number;
  page: number;
  size: number;
}

async function queryAudit(
  world: FleexWorld,
  params: Record<string, string>,
): Promise<AuditPage> {
  const qs = new URLSearchParams({ size: '50', ...params }).toString();
  const res = await world.client.request(
    'GET',
    `/api/omp/audit-logs?${qs}`,
    undefined,
    await employeeToken(),
  );
  mustOk(res, `审计查询 ${qs}`);
  const data = res.body.data as AuditPage;
  assert.ok(Array.isArray(data.items), '审计响应应含 items 数组');
  return data;
}

function exactlyOne(page: AuditPage, action: string, label: string): any {
  const mine = page.items.filter((i) => i.action === action);
  assert.equal(
    mine.length,
    1,
    `${label} ${action} 应恰一条，实际 ${mine.length}：${JSON.stringify(page.items.map((i) => i.action))}`,
  );
  return mine[0];
}

// ------------------------------------------------------------ R96-01

Then(
  '充值审核审计语义正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    seq += 1;
    const serialMark = `R96SERIAL${RUN}${seq}`;
    const sub = await this.client.submitRecharge(A, CID, {
      currency: 'USD',
      amount: 13.13,
      serialNo: serialMark,
    });
    mustOk(sub, '建 R96 待审充值单');
    const order = sub.body.data as any;
    mustOk(await this.client.approveRecharge(order.id), '审核 R96 充值单');

    // §145 keyword 收窄（不搜 detail）：单号只在 detail，改 action+targetId 查询。
    const page = await queryAudit(this, {
      category: 'OPERATION',
      actorType: 'EMPLOYEE',
      action: 'RECHARGE_APPROVED',
      targetType: 'RechargeOrder',
      targetId: String(order.id),
    });
    const row = exactlyOne(page, 'RECHARGE_APPROVED', '充值审核审计');
    assert.equal(row.category, 'OPERATION');
    assert.equal(row.targetType, 'RechargeOrder');
    assert.equal(String(row.targetId), String(order.id));
    const detail = String(row.detail);
    assert.ok(detail.includes(`docNo=${order.docNo}`), `detail 应含单号：${detail}`);
    assert.ok(detail.includes('amount=13.13'), `detail 应含金额：${detail}`);
    assert.ok(detail.includes('currency=USD'), `detail 应含币种：${detail}`);
    assert.ok(detail.includes(`customerId=${CID}`), `detail 应含客户：${detail}`);
    assert.ok(
      !JSON.stringify(page.items).includes(serialMark),
      '银行流水号原文不得落审计',
    );
  },
);

// ------------------------------------------------------------ R96-02

Then(
  '方案废弃审计语义正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    seq += 1;
    const code = `R96PLAN${RUN}${seq}`;
    const created = await this.client.createPricingPlan({
      code,
      name: `QA 第 96 轮方案 ${code}`,
      type: 'RECEIVABLE',
      customerId: CID,
      warehouseId: seed.WAREHOUSE_ID,
      currency: 'USD',
      validFrom: '2035-01-01',
      validTo: '2035-12-31',
    });
    mustOk(created, '建 R96 草稿方案');
    const plan = created.body.data as any;
    const discarded = await this.client.discardPricingPlan(plan.id, true);
    mustOk(discarded, '废弃 R96 方案');
    assert.equal((discarded.body.data as any).status, 'DISCARDED', '方案应为已废弃终态');

    // §145 keyword 收窄：方案编码只在 detail，改 targetType+targetId 查询。
    const page = await queryAudit(this, {
      actorType: 'EMPLOYEE',
      targetType: 'PricingPlan',
      targetId: String(plan.id),
    });
    const createdRow = exactlyOne(page, 'PRICING_PLAN_CREATED', '方案创建审计');
    assert.equal(createdRow.targetType, 'PricingPlan');
    assert.equal(String(createdRow.targetId), String(plan.id));
    assert.ok(
      String(createdRow.detail).includes(`code=${code}`),
      `创建 detail 应含编码：${createdRow.detail}`,
    );
    const discardedRow = exactlyOne(page, 'PRICING_PLAN_DISCARDED', '方案废弃审计');
    assert.equal(discardedRow.targetType, 'PricingPlan');
    assert.equal(String(discardedRow.targetId), String(plan.id));
    assert.ok(
      String(discardedRow.detail).includes(`code=${code}`),
      `废弃 detail 应含编码：${discardedRow.detail}`,
    );
    assert.ok(
      String(discardedRow.detail).includes('status=DISCARDED'),
      `废弃 detail 应含终态：${discardedRow.detail}`,
    );
  },
);

// ------------------------------------------------------------ R96-03

Then(
  '预警规则审计语义正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    seq += 1;
    const name = `R96预警规则-${RUN}-${seq}`;
    const hookMark = `r96hook${RUN.toLowerCase()}${seq}`;
    const created = await this.client.createWarningRule({
      name,
      remindType: 'WECOM_WEBHOOK',
      remindTarget: `https://example.com/${hookMark}`,
      conditions: [{ code: 'INBOUND_DISCREPANCY' }],
      enabled: false,
    });
    mustOk(created, '建 R96 预警规则');
    const rule = created.body.data as any;

    try {
      // §145 keyword 收窄：规则名只在 detail，改 action+targetId 查询。
      const page = await queryAudit(this, {
        category: 'CONFIGURATION',
        actorType: 'EMPLOYEE',
        action: 'WARNING_RULE_CREATED',
        targetType: 'WarningRule',
        targetId: String(rule.id),
      });
      const row = exactlyOne(page, 'WARNING_RULE_CREATED', '预警规则创建审计');
      assert.equal(row.category, 'CONFIGURATION');
      assert.equal(row.targetType, 'WarningRule');
      assert.equal(String(row.targetId), String(rule.id));
      const detail = String(row.detail);
      assert.ok(detail.includes(`name=${name}`), `detail 应含规则名：${detail}`);
      assert.ok(
        detail.includes('remindType=WECOM_WEBHOOK'),
        `detail 应含提醒方式：${detail}`,
      );
      assert.ok(
        detail.includes('remindTargetPresent=true'),
        `detail 应只记目标是否配置：${detail}`,
      );
      assert.ok(
        !JSON.stringify(page.items).includes(hookMark),
        'webhook 目标原文不得落审计',
      );
    } finally {
      // 收尾删除（停用态创建，删除不留启用残留）；删除审计在下方复核。
      const deleted = await this.client.deleteWarningRule(rule.id);
      mustOk(deleted, '删除 R96 预警规则');
    }

    const after = await queryAudit(this, {
      category: 'CONFIGURATION',
      actorType: 'EMPLOYEE',
      action: 'WARNING_RULE_DELETED',
      targetType: 'WarningRule',
      targetId: String(rule.id),
    });
    const deletedRow = exactlyOne(after, 'WARNING_RULE_DELETED', '预警规则删除审计');
    assert.equal(deletedRow.category, 'CONFIGURATION');
    assert.equal(String(deletedRow.targetId), String(rule.id));
    assert.ok(
      !JSON.stringify(after.items).includes(hookMark),
      '删除后审计响应全文仍不得含 webhook 原文',
    );
  },
);

// ------------------------------------------------------------ R96-04

function assertEnvelope(
  status: number,
  body: any,
  wantStatus: number,
  wantCode: string,
  label: string,
): void {
  assert.equal(status, wantStatus, `${label} HTTP 应 ${wantStatus}，实际 ${status}：${JSON.stringify(body)}`);
  assert.equal(body?.code, wantCode, `${label} 信封 code 应 ${wantCode}：${JSON.stringify(body)}`);
  assert.equal(typeof body?.message, 'string', `${label} 信封应含 message 字符串`);
  assert.ok(body.message.length > 0, `${label} message 不得为空`);
  assert.ok('data' in body, `${label} 信封应含 data 字段`);
  for (const springField of ['timestamp', 'status', 'error', 'path']) {
    assert.ok(
      !(springField in body),
      `${label} 不得回 Spring 默认错误体字段 ${springField}：${JSON.stringify(body)}`,
    );
  }
}

Then(
  '框架三错误信封语义正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    const token = await employeeToken();
    const auth = { Authorization: `Bearer ${token}` };

    // 未知路径 → 404 NOT_FOUND
    const unknownPath = `/api/omp/r96-no-such-${RUN.toLowerCase()}`;
    const notFound = await fetch(`${this.client.base}${unknownPath}`, { headers: auth });
    assertEnvelope(notFound.status, await notFound.json(), 404, 'NOT_FOUND', '未知路径');

    // 已存在路径方法不支持 → 405 VALIDATION_FAILED（公告面无 DELETE）
    const notAllowed = await fetch(`${this.client.base}/api/omp/announcements`, {
      method: 'DELETE',
      headers: auth,
    });
    assertEnvelope(
      notAllowed.status,
      await notAllowed.json(),
      405,
      'VALIDATION_FAILED',
      '方法不支持',
    );

    // 媒体类型不支持 → 415 VALIDATION_FAILED（JSON 端点喂 text/plain）
    const unsupported = await fetch(`${this.client.base}/api/omp/announcements`, {
      method: 'POST',
      headers: { ...auth, 'Content-Type': 'text/plain' },
      body: 'r96',
    });
    assertEnvelope(
      unsupported.status,
      await unsupported.json(),
      415,
      'VALIDATION_FAILED',
      '媒体类型不支持',
    );
  },
);
