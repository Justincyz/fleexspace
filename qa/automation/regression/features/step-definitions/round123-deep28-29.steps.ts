import { Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import * as crypto from 'node:crypto';
import { employeeToken, omsToken } from '../../../lib/auth';
import { DEMO_CREDENTIALS } from '../../../fixtures/scenarios';
import { loadSeedEnv } from '../../../lib/seed-env';
import { runSql, trustDeviceForAdminAccount } from '../../../lib/db';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 123 轮 · 深挖二十八/二十九轮黑盒 step 定义。口径：
 * frontend/README §119 + backend/README §150（迁移 42）。
 * 黑盒腿：① 计费并发整表替换（费用项规则/仓租表首建终态恰
 * A 或 B 非并集、燃油重叠追加恰一成）；② 平台延时规则到期
 * 复检逐单隔离（禁用单清痕+异常落点、同批有效单并发
 * apply-due 只应用一次）；③ OMP 重置密码吊销旧令牌；
 * ④ 二次验证错码 5 次锁定（第 6 次仍拒、attempt_count=5
 * 落库核对迁移 42 列）；⑤ PDA 绑定令牌并发恰一注册 +
 * REVIEW_SCAN 下游拒绝回 REJECTED 回执（非 500）+ 重发
 * duplicate。前端腿见 qa/e2e round123 卷。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const A = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;
const WH = seed.WAREHOUSE_ID;
const EMP_PW = 'R123Emp!2345';
let seq = 0;

function allMonths(rate: number): Record<string, number> {
  const out: Record<string, number> = {};
  for (let m = 1; m <= 12; m++) out[String(m)] = rate;
  return out;
}

async function createCustomer(world: FleexWorld, tag: string) {
  seq += 1;
  const adminAccount = `r123${tag}${RUN.toLowerCase()}${seq}`;
  const res = await world.client.createCustomer({
    name: `R123 客户${tag}-${RUN}-${seq}`,
    adminAccount,
    adminPassword: DEMO_CREDENTIALS.omsPassword,
    email: `${adminAccount}@example.com`,
    phone: '13900000000',
    overseasWarehouseCustomer: true,
    usableWarehouseIds: [WH],
  });
  mustOk(res, `建 R123 客户 ${tag}`);
  const id = (res.body.data as any).id as number;
  mustOk(await world.client.setCustomerStatus(id, 'ACTIVE'), '激活 R123 客户');
  return { id, adminAccount };
}

// ------------------------------------------------------------ R123-01 计费并发

Then('计费并发整表替换语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  // 费用项规则整表替换：两路各 20 条规则并发 PUT，终态恰 A 或 B 非并集
  const feeBody = (price: number) => ({
    name: `R123并发费用项-${RUN}`,
    category: 'OUTBOUND_OPERATION',
    calcVariable: 'QTY',
    pricingMode: 'PER_UNIT',
    rules: Array.from({ length: 20 }, () => ({
      conditions: [],
      tiers: [{ rangeFrom: null, rangeTo: null, unitPrice: price }],
    })),
    applicableChannels: ['ALL_CHANNELS'],
  });
  const created = await this.client.createFeeItem(feeBody(1));
  mustOk(created, '建 R123 费用项');
  const feeId = (created.body.data as any).id as number;
  const [putA, putB] = await Promise.all([
    this.client.updateFeeItem(feeId, feeBody(2)),
    this.client.updateFeeItem(feeId, feeBody(3)),
  ]);
  mustOk(putA, '费用项并发替换 A');
  mustOk(putB, '费用项并发替换 B');
  const feeBack = await this.client.getFeeItem(feeId);
  mustOk(feeBack, '费用项回读');
  const rules = (feeBack.body.data as any).rules as any[];
  assert.equal(rules.length, 20, `规则终态应恰 20 条非并集 40，实际 ${rules.length}`);
  const prices = new Set(rules.map((r) => Number(r.tiers[0].unitPrice)));
  assert.equal(prices.size, 1, `规则单价应整表一致（恰 A 或 B），实际 ${[...prices]}`);
  assert.ok([2, 3].includes([...prices][0]), `终态单价应为 A(2) 或 B(3)，实际 ${[...prices]}`);

  // 仓租表首建并发：无表方案两路同时保存，终态恰一档非并集
  seq += 1;
  const whRes = await this.client.createWarehouse({
    code: `R123${RUN}${seq}`,
    name: `R123 隔离仓 ${RUN}-${seq}`,
    currency: 'USD',
    timezone: 'America/Los_Angeles',
    address: '1 Auto Way',
  });
  mustOk(whRes, '建 R123 隔离仓');
  const plan = await this.client.createPricingPlan({
    code: `QS-R123-${RUN}-${seq}`,
    name: `R123 方案 ${RUN}`,
    type: 'RECEIVABLE',
    customerId: CID,
    warehouseId: (whRes.body.data as any).id,
    currency: 'USD',
    // 相对日期（QA177）：须今日生效，禁止写死日历日期跨年过期。
    validFrom: new Date(Date.now() - 365 * 86400000).toISOString().slice(0, 10),
    validTo: new Date(Date.now() + 1825 * 86400000).toISOString().slice(0, 10),
  });
  mustOk(plan, '建 R123 方案');
  const planId = (plan.body.data as any).id as number;
  const rentBody = (rate: number, fromAge: number) => ({
    inventoryType: 'PRODUCT',
    tiers: [{ fromAgeDays: fromAge, toAgeDays: null, monthlyRates: allMonths(rate) }],
  });
  const [rentA, rentB] = await Promise.all([
    this.client.saveRentTable(planId, rentBody(1, 1)),
    this.client.saveRentTable(planId, rentBody(2, 31)),
  ]);
  mustOk(rentA, '仓租表首建并发 A');
  mustOk(rentB, '仓租表首建并发 B');
  const rentBack = await this.client.getRentTable(planId, 'PRODUCT');
  mustOk(rentBack, '仓租表回读');
  const tiers = (rentBack.body.data as any).tiers as any[];
  assert.equal(tiers.length, 1, `仓租档终态应恰 1 档非并集，实际 ${tiers.length}：${JSON.stringify(tiers)}`);
  assert.ok([1, 31].includes(Number(tiers[0].fromAgeDays)),
    `仓租档应恰 A(1) 或 B(31)，实际 ${tiers[0].fromAgeDays}`);

  // 燃油重叠追加并发：同期间两路追加恰一成、败者 400 明示
  const fuel = await this.client.createFuelRateTable({
    sourceCode: `R123-${RUN}`,
    name: `R123燃油表-${RUN}`,
  });
  mustOk(fuel, '建 R123 燃油表');
  const fuelId = (fuel.body.data as any).id as number;
  const appends = await Promise.all([
    this.client.appendFuelRateRow(fuelId, { periodFrom: '2026-03-01', periodTo: '2026-03-31', ratePct: 10 }),
    this.client.appendFuelRateRow(fuelId, { periodFrom: '2026-03-15', periodTo: '2026-04-15', ratePct: 11 }),
  ]);
  const statuses = appends.map((r) => r.status).sort((x, y) => x - y);
  assert.deepEqual(statuses, [200, 400],
    `燃油重叠追加并发应恰一成一拒，实际 ${JSON.stringify(appends.map((r) => [r.status, r.body]))}`);
  const rows = await this.client.listFuelRateRows(fuelId);
  mustOk(rows, '燃油行回读');
  assert.equal((rows.body.data as any[]).length, 1, '燃油行终态应恰 1 行');
});

// ------------------------------------------------------------ R123-02 平台复检

let intTok: string | undefined;
const connIds: number[] = [];
const ruleIds: number[] = [];

async function oms(world: FleexWorld, method: string, path: string, body?: unknown) {
  const tok = await omsToken(A);
  const sep = path.includes('?') ? '&' : '?';
  return world.client.request(method, `${path}${sep}account=${encodeURIComponent(A)}`, body, tok);
}

async function intToken(world: FleexWorld): Promise<string> {
  if (intTok) return intTok;
  seq += 1;
  const admin = await employeeToken();
  const roleRes = await world.client.request('POST', '/api/omp/roles',
    { name: `R123对接角色-${RUN}-${seq}`, ompPermissions: ['OMP-11.7'], wmsPermissions: [] }, admin);
  mustOk(roleRes, '建 R123 角色');
  const account = `r123int${RUN.toLowerCase()}${seq}`;
  const empRes = await world.client.request('POST', '/api/omp/employees',
    { account, name: 'R123对接员工', password: EMP_PW, roleId: (roleRes.body.data as any).id }, admin);
  mustOk(empRes, '建 R123 员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R123 员工登录 HTTP ${login.status}`);
  intTok = body.data.token as string;
  return intTok;
}

function ruleBody(name: string, scope: string, conditions: unknown, channel: string) {
  return {
    customerId: CID, name, enabled: true, delayHours: 2,
    applyScope: scope, conditions, deliveryMode: 'DROP_SHIPPING',
    warehouseId: WH, channelCode: channel,
    labelType: 'WAREHOUSE_LABEL', autoAudit: false,
  };
}

After(async function (this: FleexWorld) {
  for (const id of ruleIds.splice(0)) {
    await oms(this, 'DELETE', `/api/oms/platform-order-rules/${id}?customerId=${CID}`)
      .catch(() => undefined);
  }
  if (intTok) {
    for (const id of connIds.splice(0)) {
      await this.client.request('POST', `/api/omp/integration/connections/${id}/disable`, undefined, intTok)
        .catch(() => undefined);
    }
  }
});

Then('平台延时规则复检语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const ruleA = await oms(this, 'POST', '/api/oms/platform-order-rules',
    ruleBody(`R123加州延时-${RUN}`, 'CONDITIONS', { recipientCountries: ['US'], recipientZips: ['90'] }, 'UPS'));
  mustOk(ruleA, '建 R123 规则A');
  ruleIds.push((ruleA.body.data as any).id);
  const ruleB = await oms(this, 'POST', '/api/oms/platform-order-rules',
    ruleBody(`R123兜底延时-${RUN}`, 'ALL', {}, 'USPS'));
  mustOk(ruleB, '建 R123 规则B');
  ruleIds.push((ruleB.body.data as any).id);

  const tok = await intToken(this);
  seq += 1;
  const connRes = await this.client.request('POST', '/api/omp/integration/connections', {
    customerId: CID, sourceSystemCode: `R123ERP-${RUN}-${seq}`,
    environment: 'PRODUCTION', warehouseIds: [WH], directRelease: false,
  }, tok);
  mustOk(connRes, '登记 R123 连接');
  const connId = (connRes.body.data as any).id as number;
  connIds.push(connId);
  const issued = await this.client.request('POST', `/api/omp/integration/connections/${connId}/approve`, undefined, tok);
  mustOk(issued, '开通 R123 连接');
  const cred = issued.body.data as any;

  const push = async (zip: string) => {
    seq += 1;
    const externalOrderNo = `R123-${RUN}-${seq}`;
    const body = JSON.stringify({
      externalOrderNo,
      businessIdentityKey: `PLAT-${externalOrderNo}`,
      platformOrderNo: `PLAT-${externalOrderNo}`,
      recipientName: 'Buyer', recipientCountry: 'US', recipientState: 'CA',
      recipientCity: 'Los Angeles', recipientAddress: '1 Main St',
      recipientZip: zip, declaredAmount: 19.99, declaredCurrency: 'USD',
      lines: [{ externalSku: 'DEV-SKU-001', qty: 1 }],
    });
    const ts = String(Math.floor(Date.now() / 1000));
    const sig = crypto.createHmac('sha256', cred.secret).update(`${ts}.${body}`).digest('hex');
    const resp = await fetch(`${this.client.base}/openapi/v1/orders`, {
      method: 'POST',
      headers: { 'X-App-Key': cred.appKey, 'X-Timestamp': ts, 'X-Signature': sig, 'Content-Type': 'application/json' },
      body,
    });
    const json = (await resp.json()) as any;
    assert.equal(resp.status, 200, `R123 推单 HTTP ${resp.status}：${JSON.stringify(json)}`);
    return externalOrderNo;
  };
  const poolEntry = async (externalOrderNo: string) => {
    const list = await this.client.request('GET', '/api/omp/integration/order-pool', undefined, tok);
    mustOk(list, '订单池列表');
    const entry = (list.body.data as any[]).find((e) => e.externalOrderNo === externalOrderNo);
    assert.ok(entry, `订单池应有外部单 ${externalOrderNo}`);
    return entry;
  };

  const orderA = await push('90210');
  const orderB = await push('10001');
  const beforeA = await poolEntry(orderA);
  const beforeB = await poolEntry(orderB);
  assert.equal(beforeA.matchedRuleId, (ruleA.body.data as any).id, 'A 单应命中规则A');
  assert.equal(beforeB.matchedRuleId, (ruleB.body.data as any).id, 'B 单应命中规则B');

  // 到期前禁用规则A：到期复检应清痕+落点，不得应用
  mustOk(await oms(this, 'POST', '/api/oms/platform-order-rules/batch-status',
    { customerId: CID, ruleIds: [(ruleA.body.data as any).id], enabled: false }), '禁用规则A');
  await runSql(
    `UPDATE int_order_pool SET rule_due_at = now() - interval '60 seconds' ` +
    `WHERE id IN (${beforeA.id}, ${beforeB.id}) RETURNING id;`);

  const runs = await Promise.all([0, 1, 2, 3].map(() =>
    oms(this, 'POST', '/api/oms/platform-order-rules/apply-due', { customerId: CID })));
  for (const r of runs) mustOk(r, '并发 apply-due');
  const appliedSum = runs.reduce((s, r) => s + Number((r.body.data as any).applied ?? 0), 0);
  assert.equal(appliedSum, 1, `并发 apply-due 只应应用有效单 1 次，实际合计 ${appliedSum}`);

  const afterA = await poolEntry(orderA);
  assert.ok(!afterA.warehouseId, `禁用规则单不得分仓：${afterA.warehouseId}`);
  assert.ok(!afterA.matchedRuleId, `禁用规则单应清命中痕：${afterA.matchedRuleId}`);
  assert.ok(!afterA.ruleDueAt, `禁用规则单应清到期痕：${afterA.ruleDueAt}`);
  const afterB = await poolEntry(orderB);
  assert.equal(afterB.warehouseId, WH, '有效单应分仓');
  assert.equal(afterB.channelCode, 'USPS', '有效单应分物流');

  const exc = await this.client.request('GET', '/api/omp/integration/exceptions', undefined, tok);
  mustOk(exc, '接口异常列表');
  const landing = (exc.body.data as any[]).find(
    (e) => Number(e.poolEntryId) === Number(beforeA.id) && e.status === 'OPEN');
  assert.ok(landing, `禁用规则单应有 OPEN 异常落点，异常集：${JSON.stringify((exc.body.data as any[]).map((e) => [e.poolEntryId, e.status, e.reason]))}`);
});

// ------------------------------------------------------------ R123-03 重置吊销

Then('重置吊销语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const cust = await createCustomer(this, 'rst');
  const deviceId = `r123-dev-${RUN.toLowerCase()}`;
  await trustDeviceForAdminAccount({ tenantId: seed.TENANT_ID, customerId: cust.id, deviceId });
  const login = await this.client.omsLoginWithPassword(cust.adminAccount, DEMO_CREDENTIALS.omsPassword, deviceId);
  mustOk(login, '重置前登录');
  const oldToken = (login.body.data as any).token as string;
  assert.ok(oldToken, '重置前应取令牌');
  const meBefore = await this.client.request('GET', '/api/oms/auth/me', undefined, oldToken);
  assert.equal(meBefore.status, 200, `重置前旧令牌应可用：HTTP ${meBefore.status}`);

  mustOk(await this.client.ompResetOmsAccountPassword(cust.id, cust.adminAccount, 'R123Tmp!2345'), 'OMP 重置密码');
  const meAfter = await this.client.request('GET', '/api/oms/auth/me', undefined, oldToken);
  assert.equal(meAfter.status, 401, `重置后旧令牌应 401 吊销，实际 HTTP ${meAfter.status}：${JSON.stringify(meAfter.body)}`);
});

// ------------------------------------------------------------ R123-04 错码锁定

Then('错码锁定语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const cust = await createCustomer(this, 'vfy');
  const begin = await this.client.omsLoginBeginRaw(
    cust.adminAccount, DEMO_CREDENTIALS.omsPassword, `r123-untrusted-${RUN.toLowerCase()}`);
  mustOk(begin, '新设备 begin');
  assert.equal((begin.body.data as any).stage, 'VERIFICATION_REQUIRED',
    `新设备应二次验证：${JSON.stringify(begin.body.data)}`);
  const challengeId = (begin.body.data as any).challengeId as number;
  assert.ok(challengeId, '应回 challengeId');

  const verify = (code: string) => fetch(`${this.client.base}/api/oms/auth/login/verify`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ challengeId, code }),
  }).then(async (r) => ({ status: r.status, body: (await r.json()) as any }));

  for (let i = 1; i <= 5; i++) {
    const res = await verify('000000');
    assert.equal(res.status, 400, `第 ${i} 次错码应 400，实际 ${res.status}：${JSON.stringify(res.body)}`);
    assert.equal(res.body.code, 'VERIFICATION_FAILED', JSON.stringify(res.body));
  }
  const sixth = await verify('000000');
  assert.equal(sixth.status, 400, `锁定后第 6 次仍应 400，实际 ${sixth.status}`);
  assert.equal(sixth.body.code, 'VERIFICATION_FAILED', JSON.stringify(sixth.body));

  const rows = await runSql(
    `SELECT attempt_count || ':' || status FROM oms_verification_challenge WHERE id=${challengeId}`);
  assert.equal(rows[0], '5:EXPIRED', `挑战应 attempt_count=5 且 EXPIRED（迁移42），实际 ${rows[0]}`);
});

// ------------------------------------------------------------ R123-05 PDA

Then('PDA并发拒绝语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const issued = await this.client.issuePdaBindToken(WH);
  mustOk(issued, '签发 R123 绑定令牌');
  const bindToken = (issued.body.data as any).bindToken as string;
  const regs = await Promise.all(Array.from({ length: 8 }, (_, i) =>
    this.client.registerPdaDevice({
      bindToken,
      deviceSerial: `R123-${RUN}-${i}`,
      vendor: 'UROVO',
      model: 'DT50',
      appVersion: '1.0.0',
    })));
  const ok = regs.filter((r) => r.status === 200);
  assert.equal(ok.length, 1,
    `绑定令牌并发注册应恰一成功，实际 ${regs.map((r) => r.status)}`);
  const winner = ok[0].body.data as any;
  const device = { deviceId: winner.deviceId, credential: winner.deviceCredential };
  try {
    const clientActionId = `r123-review-${RUN.toLowerCase()}`;
    const body = { clientActionId, action: 'REVIEW_SCAN', barcode: 'NOPE-SKU', refId: 999999999 };
    const first = await this.client.pdaRequest('POST', '/api/wms/pda/scan/actions', body, device);
    assert.equal(first.status, 200, `扫码拒绝应回 200 回执非 500，实际 ${first.status}：${JSON.stringify(first.body)}`);
    assert.equal((first.body.data as any).result, 'REJECTED', JSON.stringify(first.body.data));
    assert.equal((first.body.data as any).duplicate, false, JSON.stringify(first.body.data));
    const again = await this.client.pdaRequest('POST', '/api/wms/pda/scan/actions', body, device);
    assert.equal(again.status, 200, `重发应回原回执，实际 ${again.status}`);
    assert.equal((again.body.data as any).result, 'REJECTED', JSON.stringify(again.body.data));
    assert.equal((again.body.data as any).duplicate, true, JSON.stringify(again.body.data));
  } finally {
    await this.client.disablePdaDevice(winner.deviceId).catch(() => undefined);
  }
});
