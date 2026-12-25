import { Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import * as crypto from 'node:crypto';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import { runSql } from '../../../lib/db';
import { DEMO_CREDENTIALS } from '../../../fixtures/scenarios';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 118 轮 · 深挖二十一轮黑盒 REST 面（backend/README §146）。
 * 造景全走 REST（隔离客户/仓/方案/连接带 RUN 唯一标记），两处
 * 黑盒不可达触发条件按既有先例 DbTool 夹具摆位、断言全走 REST：
 * ① Shopify 连接置 AUTHORIZED（第 64/71/76/82 轮先例，无真实
 *    店铺 token 授权状态黑盒不可达）；
 * ② 仓租毒丸户：方案+库存行 customer_id 改指不存在客户（存量坏
 *    数据形态，REST 创建现已 404 拦截幽灵客户、无法经 REST 造出）。
 * ① 方案并发重叠：隔离客户两路并发建重叠方案恰一成、败者
 *    PLAN_OVERLAP 明示；幽灵客户建方案 404、validFrom>validTo 400。
 * ② 仓租毒丸：正常户照常出单恰 0.01，毒丸户不落半成品单、
 *    RENT_DAILY_FAILED 预警恰一条含 rentDate/sourceRef；重跑
 *    不重复出单、预警不刷屏。收尾毒丸方案置 DISCARDED 出清。
 * ③ 凭证并发：存量 4 份双并发上传恰一成封顶 5、败者明示上限。
 * ④ 取消传播：进池单 orders/cancelled → CANCELLED 池单取消；
 *    无存量取消单 EXCLUDED 不进池。
 * ⑤ REJECTED 重评：位置未配对进池 REJECTED，补配对后重推同
 *    docNo 原地转 PENDING_RELEASE + 重评审计行；运营拒绝终态
 *    重推 DUPLICATE 不复活。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const A = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;
const EMP_PW = 'R118Emp!2345';
const WEBHOOK_SECRET =
  process.env.FLEEX_QA_SHOPIFY_WEBHOOK_SECRET ?? 'fleex-qa-shopify-webhook-secret';
const GHOST = 999118001;

let seq = 0;
let platTok: string | undefined;
const createdConnIds: number[] = [];

const iso = (d: Date) => d.toISOString().slice(0, 10);
function daysFromNow(n: number): string {
  const d = new Date();
  d.setDate(d.getDate() + n);
  return iso(d);
}
function allMonths(rate: number): Record<string, number> {
  const out: Record<string, number> = {};
  for (let m = 1; m <= 12; m++) out[String(m)] = rate;
  return out;
}

async function platToken(world: FleexWorld): Promise<string> {
  if (platTok) return platTok;
  const admin = await employeeToken();
  seq += 1;
  const roleRes = await world.client.request(
    'POST',
    '/api/omp/roles',
    { name: `R118角色-${RUN}-${seq}`, ompPermissions: ['OMP-11.7'], wmsPermissions: [] },
    admin,
  );
  mustOk(roleRes, '建 R118 角色');
  const account = `r118emp${RUN.toLowerCase()}${seq}`;
  const empRes = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: 'R118员工', password: EMP_PW, roleId: (roleRes.body.data as any).id },
    admin,
  );
  mustOk(empRes, '建 R118 员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R118 员工登录 ${JSON.stringify(body)}`);
  platTok = body.data.token as string;
  return platTok;
}

async function omp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await platToken(world));
}

After(async function (this: FleexWorld) {
  for (const id of createdConnIds.splice(0)) {
    await this.client
      .request(
        'POST',
        `/api/omp/integration/platform-connections/${id}/disconnect`,
        undefined,
        await platToken(this),
      )
      .catch(() => undefined);
  }
});

// ------------------------------------------------------------ R118-01

Then('方案并发重叠语义正确', { timeout: 120000 }, async function (this: FleexWorld) {
  seq += 1;
  const admin = `r118adm${RUN.toLowerCase()}${seq}`;
  const created = await this.client.createCustomer({
    name: `R118客户-${RUN}-${seq}`,
    adminAccount: admin,
    adminPassword: DEMO_CREDENTIALS.omsPassword,
    email: `${admin}@example.com`,
    phone: '13900000000',
    overseasWarehouseCustomer: true,
    usableWarehouseIds: [seed.WAREHOUSE_ID],
  });
  mustOk(created, '建 R118 隔离客户');
  const custId = (created.body.data as any).id as number;

  const planBody = (tag: string, from: string, to: string) => ({
    code: `QS-R118-${tag}-${RUN}-${seq}`,
    name: `R118 方案 ${tag}`,
    type: 'RECEIVABLE',
    customerId: custId,
    warehouseId: seed.WAREHOUSE_ID,
    currency: 'USD',
    validFrom: from,
    validTo: to,
  });
  const [r1, r2] = await Promise.all([
    this.client.createPricingPlan(planBody('A', '2027-01-01', '2027-12-31')),
    this.client.createPricingPlan(planBody('B', '2027-06-01', '2028-05-31')),
  ]);
  const results = [r1, r2];
  const ok = results.filter((r) => r.status === 200);
  const rejected = results.filter((r) => r.status !== 200);
  assert.equal(ok.length, 1, `并发重叠建方案应恰一成：${JSON.stringify(results.map((r) => [r.status, r.body.code]))}`);
  assert.equal(rejected.length, 1, '败者应恰一路被拒');
  assert.equal(
    rejected[0].body.code,
    'PLAN_OVERLAP',
    `败者应 PLAN_OVERLAP 明示：${JSON.stringify(rejected[0].body)}`,
  );

  // 幽灵客户建方案 404（§146 创建要求客户存在）
  const ghost = await this.client.createPricingPlan({
    ...planBody('G', '2027-01-01', '2027-12-31'),
    customerId: GHOST,
  });
  assert.equal(ghost.status, 404, `幽灵客户建方案应 404，实际 ${ghost.status}：${JSON.stringify(ghost.body)}`);

  // validFrom > validTo 400
  const inverted = await this.client.createPricingPlan(
    planBody('I', '2028-06-01', '2028-01-01'),
  );
  assert.equal(inverted.status, 400, `有效期倒置应 400，实际 ${inverted.status}：${JSON.stringify(inverted.body)}`);

  // 收尾废弃胜者方案
  const winnerId = (ok[0].body.data as any).id as number;
  await this.client.discardPricingPlan(winnerId, true).catch(() => undefined);
});

// ------------------------------------------------------------ R118-02

interface IsoCtx {
  warehouseId: number;
  posLoc: number;
  planId: number;
}

async function buildIso(world: FleexWorld, tag: string): Promise<IsoCtx> {
  seq += 1;
  const code = `R118${tag}${RUN}${seq}`;
  const w = await world.client.createWarehouse({
    code,
    name: `R118 隔离仓 ${code}`,
    currency: 'USD',
    timezone: 'America/Los_Angeles',
    address: '1 Auto Way',
  });
  mustOk(w, '建 R118 隔离仓');
  const warehouseId = w.body.data.id as number;
  const zp = await world.client.createZone(warehouseId, `${code}-ZP`, 'POSITIVE');
  mustOk(zp, '建正品区');
  const lp = await world.client.createLocation(zp.body.data.id, `${code}-KW01`);
  mustOk(lp, '建正品位');
  const plan = await world.client.createPricingPlan({
    code: `QS-R118-${tag}-${RUN}-${seq}`,
    name: `R118 仓租方案 ${tag}`,
    type: 'RECEIVABLE',
    customerId: CID,
    warehouseId,
    currency: 'USD',
    validFrom: daysFromNow(-1),
    validTo: daysFromNow(30),
  });
  mustOk(plan, '建 R118 仓租方案');
  const planId = plan.body.data.id as number;
  mustOk(await world.client.approvePricingPlan(planId), '审核 R118 仓租方案');
  mustOk(
    await world.client.saveRentTable(planId, {
      inventoryType: 'PRODUCT',
      tiers: [{ fromAgeDays: 1, toAgeDays: null, monthlyRates: allMonths(1) }],
    }),
    '保存 R118 仓租表',
  );
  return { warehouseId, posLoc: lp.body.data.id, planId };
}

async function inboundPutaway(world: FleexWorld, ctx: IsoCtx, sku: string, qty: number) {
  const dims = { weightKg: 0.1, lengthCm: 10, widthCm: 10, heightCm: 10 };
  const prod = await world.client.createOmsProduct(A, CID, { sku, name: `R118 产品 ${sku}`, ...dims });
  mustOk(prod, `建产品 ${sku}`);
  const pid = prod.body.data.id as number;
  mustOk(await world.client.maintainProduct(pid, dims), `维护产品 ${sku}`);
  seq += 1;
  const created = await world.client.createInboundOrder(A, {
    customerId: CID,
    warehouseId: ctx.warehouseId,
    arrivalType: 'CARTON',
    trackingNo: `R118-IN-${RUN}-${seq}`,
    lines: [{ productId: pid, forecastQty: qty }],
  });
  mustOk(created, '建入库单');
  const inboundId = created.body.data.id as number;
  mustOk(await world.client.submitInboundOrder(A, inboundId), '提交入库单');
  mustOk(await world.client.approveInbound(inboundId), '审核入库单');
  const detail = await world.client.wmsInboundDetailIn(inboundId, ctx.warehouseId);
  mustOk(detail, '入库详情');
  const lineId = (detail.body.data as any).lines[0].id as number;
  mustOk(await world.client.receiveInbound(inboundId, [{ lineId, qty }]), '收货');
  mustOk(await world.client.finishReceiving(inboundId), '结束收货');
  const pos = await world.client.putawayOrders(inboundId);
  mustOk(pos, '上架单列表');
  for (const po of pos.body.data as any[]) {
    const lines = await world.client.putawayLines(po.id);
    mustOk(lines, '上架行');
    for (const line of lines.body.data as any[]) {
      const rest = line.plannedQty - line.doneQty;
      if (rest > 0) {
        mustOk(await world.client.completePutawayLine(po.id, line.id, ctx.posLoc, rest), '完成上架');
      }
    }
  }
}

Then('仓租毒丸隔离语义正确', { timeout: 240000 }, async function (this: FleexWorld) {
  const good = await buildIso(this, 'G');
  await inboundPutaway(this, good, `R118-SKU-G-${RUN}`, 10);
  const poison = await buildIso(this, 'P');
  await inboundPutaway(this, poison, `R118-SKU-P-${RUN}`, 10);

  // 毒丸夹具：方案与该仓库存行 customer_id 改指不存在客户（存量坏数据）
  await runSql(
    `UPDATE bl_pricing_plan SET customer_id=${GHOST} WHERE id=${poison.planId} RETURNING id`,
  );
  await runSql(
    `UPDATE inv_inventory SET customer_id=${GHOST} WHERE warehouse_id=${poison.warehouseId} RETURNING id`,
  );

  const rentDate = daysFromNow(0);
  try {
    mustOk(await this.client.runRentSettlement(rentDate), '仓租日结（含毒丸户）');

    // 正常户照常出单恰一张 0.01（10 件 × 0.001CBM × 1.0/30 天档同 §137 口径）
    const docsRes = await this.client.feeDocuments(CID);
    mustOk(docsRes, '费用单列表');
    const goodDocs = (docsRes.body.data as any[]).filter(
      (d) =>
        d.sourceType === 'RENT' &&
        Number(d.warehouseId) === good.warehouseId &&
        String(d.businessDate) === rentDate,
    );
    assert.equal(goodDocs.length, 1, `毒丸户不得阻断正常户仓租出单，实际 ${goodDocs.length} 张`);
    assert.ok(
      Math.abs(Number(goodDocs[0].totalAmount) - 0.01) < 1e-9,
      `正常户仓租应 0.01，实际 ${goodDocs[0].totalAmount}`,
    );

    // 毒丸户失败落预警队列恰一条，含 rentDate 与 sourceRef
    const warnRes = await this.client.listWarnings({
      customerId: GHOST,
      warningType: 'RENT_DAILY_FAILED',
      handled: false,
    });
    mustOk(warnRes, '毒丸预警列表');
    const warnings = (warnRes.body.data as any[]).filter((w) =>
      String(w.message ?? '').includes(`sourceRef=${poison.warehouseId}@${rentDate}#PRODUCT`),
    );
    assert.equal(warnings.length, 1, `仓租失败预警应恰一条：${JSON.stringify(warnRes.body.data)}`);
    assert.ok(
      String(warnings[0].message).includes(rentDate),
      `预警应含 rentDate：${warnings[0].message}`,
    );

    // 重跑：正常户不重复出单、毒丸预警不刷屏
    mustOk(await this.client.runRentSettlement(rentDate), '仓租日结重跑');
    const docs2 = await this.client.feeDocuments(CID);
    mustOk(docs2, '费用单列表（重跑后）');
    const goodDocs2 = (docs2.body.data as any[]).filter(
      (d) =>
        d.sourceType === 'RENT' &&
        Number(d.warehouseId) === good.warehouseId &&
        String(d.businessDate) === rentDate,
    );
    assert.equal(goodDocs2.length, 1, '重跑不得重复出单');
    const warn2 = await this.client.listWarnings({
      customerId: GHOST,
      warningType: 'RENT_DAILY_FAILED',
      handled: false,
    });
    mustOk(warn2, '毒丸预警列表（重跑后）');
    const warnings2 = (warn2.body.data as any[]).filter((w) =>
      String(w.message ?? '').includes(`sourceRef=${poison.warehouseId}@${rentDate}#PRODUCT`),
    );
    assert.equal(warnings2.length, 1, '同日重跑失败预警须去重，不得刷屏');
  } finally {
    // 出清毒丸方案，后续卷日结不再重试本单元
    await runSql(
      `UPDATE bl_pricing_plan SET status='DISCARDED' WHERE id=${poison.planId} RETURNING id`,
    ).catch(() => undefined);
  }
});

// ------------------------------------------------------------ R118-03

const PDF = Buffer.from(
  '%PDF-1.4\n1 0 obj<</Type/Catalog/Pages 2 0 R>>endobj\n' +
    '2 0 obj<</Type/Pages/Kids[3 0 R]/Count 1>>endobj\n' +
    '3 0 obj<</Type/Page/Parent 2 0 R/MediaBox[0 0 612 792]>>endobj\n' +
    'trailer<</Root 1 0 R>>\n%%EOF\n',
  'utf8',
);

Then('凭证并发上限语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  seq += 1;
  const res = await this.client.submitRecharge(A, CID, {
    amount: 10,
    currency: 'USD',
    serialNo: `R118-SERIAL-${RUN}-${seq}`,
  });
  mustOk(res, 'OMS 提交充值');
  const id = (res.body.data as any).id as number;
  try {
    for (let i = 1; i <= 4; i += 1) {
      mustOk(await this.client.uploadRechargeVoucher(A, id, `r118-${i}.pdf`, PDF), `上传第 ${i} 份凭证`);
    }
    const [u1, u2] = await Promise.all([
      this.client.uploadRechargeVoucher(A, id, 'r118-5a.pdf', PDF),
      this.client.uploadRechargeVoucher(A, id, 'r118-5b.pdf', PDF),
    ]);
    const results = [u1, u2];
    const ok = results.filter((r) => r.status === 200);
    const rejected = results.filter((r) => r.status !== 200);
    assert.equal(ok.length, 1, `存量 4 份双并发上传应恰一成：${JSON.stringify(results.map((r) => r.status))}`);
    assert.equal(rejected.length, 1, '败者应恰一路被拒');
    assert.ok(
      String(rejected[0].body.message ?? '').includes('最多 5'),
      `败者应明示上限，原文 ${JSON.stringify(rejected[0].body)}`,
    );
    const list = await this.client.listRechargeVouchersOms(A, id);
    mustOk(list, '凭证清单回读');
    assert.equal((list.body.data as any[]).length, 5, '清单应恰封顶 5 份，不得超上限');
  } finally {
    await this.client.rejectRecharge(id).catch(() => undefined);
  }
});

// ------------------------------------------------------------ 平台共用

async function createAuthorizedConn(world: FleexWorld, tag: string) {
  seq += 1;
  const shop = `r118-${tag}-${RUN.toLowerCase()}-${seq}.myshopify.com`;
  const connRes = await omp(world, 'POST', '/api/omp/integration/platform-connections', {
    customerId: CID,
    platformCode: 'shopify',
    shopCode: shop,
    shopName: 'R118 Demo',
    warehouseIds: [seed.WAREHOUSE_ID],
    directRelease: false,
    defaultChannelCode: 'USPS',
  });
  mustOk(connRes, '登记 Shopify 连接');
  const conn = connRes.body.data as any;
  createdConnIds.push(conn.id);
  // 授权状态黑盒不可达（无真实店铺 token），DbTool 夹具置 AUTHORIZED（第 64 轮先例）
  await runSql(`UPDATE int_platform_connection SET status='AUTHORIZED' WHERE id=${conn.id} RETURNING id`);
  return { shop, connId: conn.id as number };
}

function webhookBody(orderId: number, extra: Record<string, unknown> = {}): string {
  return JSON.stringify({
    id: orderId,
    name: `#R118-${orderId}`,
    fulfillment_status: null,
    financial_status: 'paid',
    location_id: 'gid://shopify/Location/9',
    total_price: '19.99',
    currency: 'USD',
    created_at: '2026-12-24T00:00:00Z',
    updated_at: '2026-12-24T02:00:00Z',
    shipping_address: {
      name: 'Buyer', country_code: 'US', province_code: 'CA',
      city: 'Los Angeles', address1: '1 Main', zip: '90210',
    },
    line_items: [
      { id: orderId * 10 + 1, sku: 'DEV-SKU-001', quantity: 1, name: 'Widget', price: '19.99' },
    ],
    ...extra,
  });
}

async function sendWebhook(
  world: FleexWorld,
  shop: string,
  topic: string,
  eventId: string,
  payload: string,
) {
  const sig = crypto.createHmac('sha256', WEBHOOK_SECRET).update(payload).digest('base64');
  const resp = await fetch(`${world.client.base}/openapi/v1/platform-webhooks/shopify`, {
    method: 'POST',
    headers: {
      'X-Shopify-Shop-Domain': shop,
      'X-Shopify-Topic': topic,
      'X-Shopify-Webhook-Id': eventId,
      'X-Shopify-Hmac-Sha256': sig,
      'Content-Type': 'application/json',
    },
    body: payload,
  });
  return { status: resp.status, body: (await resp.json().catch(() => ({}))) as any };
}

async function poolEntry(world: FleexWorld, externalOrderNo: string) {
  const res = await omp(world, 'GET', '/api/omp/integration/order-pool');
  mustOk(res, '订单池列表');
  return (res.body.data as any[]).find((e) => e.externalOrderNo === externalOrderNo);
}

// ------------------------------------------------------------ R118-04

Then('平台取消传播语义正确', { timeout: 120000 }, async function (this: FleexWorld) {
  const { shop, connId } = await createAuthorizedConn(this, 'cxl');
  const loc = await omp(
    this, 'PUT', `/api/omp/integration/platform-connections/${connId}/location-mappings`, {
      platformLocationId: 'gid://shopify/Location/9',
      warehouseId: seed.WAREHOUSE_ID,
    });
  mustOk(loc, '位置映射维护');

  seq += 1;
  const orderId = 118000000 + seq * 1000 + Math.floor(Math.random() * 900);
  const created = await sendWebhook(
    this, shop, 'orders/create', `r118-evt-${RUN}-${seq}`, webhookBody(orderId));
  assert.equal(created.status, 200, JSON.stringify(created.body));
  assert.equal(created.body.data.outcome, 'ACCEPTED', JSON.stringify(created.body.data));
  assert.equal(created.body.data.poolStatus, 'PENDING_RELEASE');
  const docNo = created.body.data.poolDocNo as string;

  // 平台取消传播：orders/cancelled 同单 → 池单 CANCELLED（同 docNo）
  const cancelled = await sendWebhook(
    this, shop, 'orders/cancelled', `r118-evt-${RUN}-${seq}-cxl`,
    webhookBody(orderId, { cancelled_at: '2026-12-24T03:00:00Z' }));
  assert.equal(cancelled.status, 200, JSON.stringify(cancelled.body));
  assert.equal(
    cancelled.body.data.outcome, 'CANCELLED',
    `取消传播应回 CANCELLED：${JSON.stringify(cancelled.body.data)}`,
  );
  assert.equal(cancelled.body.data.poolDocNo, docNo, '取消应落同一池单');
  const entry = await poolEntry(this, String(orderId));
  assert.ok(entry, '池单应仍可回读');
  assert.equal(entry.status, 'CANCELLED', `池单状态应 CANCELLED，实际 ${entry.status}`);

  // 无存量取消单：EXCLUDED 计数排除、不进池
  const unknownId = orderId + 500;
  const unknown = await sendWebhook(
    this, shop, 'orders/cancelled', `r118-evt-${RUN}-${seq}-unk`,
    webhookBody(unknownId, { cancelled_at: '2026-12-24T03:00:00Z' }));
  assert.equal(unknown.status, 200, JSON.stringify(unknown.body));
  assert.equal(
    unknown.body.data.outcome, 'EXCLUDED',
    `无存量取消应 EXCLUDED：${JSON.stringify(unknown.body.data)}`,
  );
  assert.ok(!(await poolEntry(this, String(unknownId))), '无存量取消单不得进池');
});

// ------------------------------------------------------------ R118-05

Then('REJECTED重评语义正确', { timeout: 120000 }, async function (this: FleexWorld) {
  const { shop, connId } = await createAuthorizedConn(this, 'ree');
  // 不先配位置映射：warehouseCode 落平台位置 id 不在连接仓范围 → 摄入 REJECTED 落池
  seq += 1;
  const orderId = 118500000 + seq * 1000 + Math.floor(Math.random() * 900);
  const first = await sendWebhook(
    this, shop, 'orders/create', `r118-evt-${RUN}-${seq}`, webhookBody(orderId));
  assert.equal(first.status, 200, JSON.stringify(first.body));
  assert.equal(
    first.body.data.outcome, 'REJECTED',
    `位置未配对摄入应 REJECTED：${JSON.stringify(first.body.data)}`,
  );
  const docNo = first.body.data.poolDocNo as string;
  assert.ok(docNo, `REJECTED 应落池单 docNo：${JSON.stringify(first.body.data)}`);
  const rejectedEntry = await poolEntry(this, String(orderId));
  assert.ok(rejectedEntry, 'REJECTED 池单应可回读');
  assert.equal(rejectedEntry.status, 'REJECTED');

  // 配对修复后重推（新事件 id）：原地重评同 docNo 转 PENDING_RELEASE
  const loc = await omp(
    this, 'PUT', `/api/omp/integration/platform-connections/${connId}/location-mappings`, {
      platformLocationId: 'gid://shopify/Location/9',
      warehouseId: seed.WAREHOUSE_ID,
    });
  mustOk(loc, '补位置映射');
  const second = await sendWebhook(
    this, shop, 'orders/create', `r118-evt-${RUN}-${seq}-re`, webhookBody(orderId));
  assert.equal(second.status, 200, JSON.stringify(second.body));
  assert.equal(
    second.body.data.outcome, 'ACCEPTED',
    `配对修复重推应重评进池：${JSON.stringify(second.body.data)}`,
  );
  assert.equal(second.body.data.poolDocNo, docNo, '重评应保留原 docNo 原地推进');
  assert.equal(second.body.data.poolStatus, 'PENDING_RELEASE');
  const entry = await poolEntry(this, String(orderId));
  assert.equal(entry.status, 'PENDING_RELEASE', `池单应转待放行，实际 ${entry.status}`);

  // 重评审计行
  const audit = await this.client.listAuditLogs({
    action: 'INTEGRATION_ORDER_REEVALUATED',
    size: 50,
  });
  mustOk(audit, '重评审计回读');
  const rows = (audit.body.data as any).items as any[];
  assert.ok(
    rows.some((r) => String(r.detail ?? '').includes(docNo) || String(r.targetId ?? '') === String(entry.id)),
    `应有 INTEGRATION_ORDER_REEVALUATED 审计行指向本单：${JSON.stringify(rows.slice(0, 3))}`,
  );

  // 运营拒绝终态不复活：新单进池 → OMP 拒绝 → 重推 DUPLICATE 仍 REJECTED
  seq += 1;
  const orderId2 = 118600000 + seq * 1000 + Math.floor(Math.random() * 900);
  const created2 = await sendWebhook(
    this, shop, 'orders/create', `r118-evt-${RUN}-${seq}`, webhookBody(orderId2));
  assert.equal(created2.body.data.outcome, 'ACCEPTED', JSON.stringify(created2.body.data));
  const entry2 = await poolEntry(this, String(orderId2));
  mustOk(
    await omp(this, 'POST', `/api/omp/integration/order-pool/${entry2.id}/reject`, {
      reason: 'R118 运营拒绝',
    }),
    '运营拒绝池单',
  );
  const repush = await sendWebhook(
    this, shop, 'orders/create', `r118-evt-${RUN}-${seq}-re`, webhookBody(orderId2));
  assert.equal(repush.status, 200, JSON.stringify(repush.body));
  assert.equal(
    repush.body.data.outcome, 'DUPLICATE',
    `运营拒绝终态重推应 DUPLICATE 不复活：${JSON.stringify(repush.body.data)}`,
  );
  const entry2After = await poolEntry(this, String(orderId2));
  assert.equal(entry2After.status, 'REJECTED', '运营拒绝池单应维持 REJECTED 终态');
});
