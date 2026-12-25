import { Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import * as crypto from 'node:crypto';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';
import { runSql } from '../../../lib/db';

/**
 * 第 68 轮 · 自动发货确认 + A27 隔离 step 定义。
 * 口径：backend/README §105（出库完成自动发货确认回传：
 * CHANNEL_STORE 平台单逐包裹 tracking 回传、失败入
 * int_message PLATFORM_SHIPMENT_CONFIRM 重试队列指数退避
 * + 接口异常落点、绝不阻断出库完成、dedup 防重复确认、
 * ERP 单维持 ORDER_SHIPPED 回调不重复）+ §104 A27
 * （通用费用租户隔离腿黑盒转化）。
 * 造景：QA 栈只注入测试用 Shopify webhook secret、连接无
 * 真实店铺 token——好签名 webhook 进池 → 放行 → WMS 收尾
 * 出库（波次/复核/打包带 tracking/完成），自动确认即时
 * 尝试必然失败，黑盒实证触发/重试队列/异常落点/不阻断；
 * 成功回传路需真实客户店铺 token，登记未覆盖不冒充。
 * 主体 = REST 建具 OMP-11.7 权限员工（同第 64/67 轮先例）；
 * 店铺/外部单号 RUN 后缀隔离，After 解绑/停用至终态。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toLowerCase();
const EMP_PW = 'R68Emp!2345';
const WEBHOOK_SECRET =
  process.env.FLEEX_QA_SHOPIFY_WEBHOOK_SECRET ?? 'fleex-qa-shopify-webhook-secret';

let seq = 0;
let intTok: string | undefined;
const createdPlatformConnIds: number[] = [];
const createdErpConnIds: number[] = [];

async function token(world: FleexWorld): Promise<string> {
  if (intTok) return intTok;
  seq += 1;
  const admin = await employeeToken();
  const roleRes = await world.client.request(
    'POST',
    '/api/omp/roles',
    {
      name: `R68对接角色-${RUN}-${seq}`,
      ompPermissions: ['OMP-11.7', 'OMP-10.1.7', 'OMP-10.1.1'],
      wmsPermissions: [],
    },
    admin,
  );
  mustOk(roleRes, '建 R68 角色');
  const account = `r68int${RUN}${seq}`;
  const empRes = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: 'R68对接员工', password: EMP_PW, roleId: (roleRes.body.data as any).id },
    admin,
  );
  mustOk(empRes, '建 R68 员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R68 员工登录 HTTP ${login.status} ${JSON.stringify(body)}`);
  intTok = body.data.token as string;
  return intTok;
}

async function omp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await token(world));
}

After(async function (this: FleexWorld) {
  if (!intTok) return;
  for (const id of createdPlatformConnIds.splice(0)) {
    await this.client
      .request('POST', `/api/omp/integration/platform-connections/${id}/disconnect`, undefined, intTok)
      .catch(() => undefined);
  }
  for (const id of createdErpConnIds.splice(0)) {
    await this.client
      .request('POST', `/api/omp/integration/connections/${id}/disable`, undefined, intTok)
      .catch(() => undefined);
  }
});

// ------------------------------------------------------------ 共用造景

async function messages(world: FleexWorld): Promise<any[]> {
  const res = await omp(world, 'GET', '/api/omp/integration/messages');
  mustOk(res, '回传消息列表');
  return res.body.data as any[];
}

/** afterCommit 消费与完成响应存在竞态——轮询等自动确认消息落队列（上限 90s，§144 授权夹具后 attempt 同事务、负载下放宽等待不断言）。 */
async function awaitConfirmMessages(world: FleexWorld, poolId: number): Promise<any[]> {
  for (let i = 0; i < 90; i++) {
    const msgs = (await messages(world)).filter(
      (m) => m.messageType === 'PLATFORM_SHIPMENT_CONFIRM' && m.poolEntryId === poolId,
    );
    if (msgs.length > 0) return msgs;
    await new Promise((r) => setTimeout(r, 1000));
  }
  return [];
}

async function exceptions(world: FleexWorld): Promise<any[]> {
  const res = await omp(world, 'GET', '/api/omp/integration/exceptions?status=OPEN');
  mustOk(res, '接口异常列表');
  return res.body.data as any[];
}

async function poolEntryByExternal(world: FleexWorld, externalOrderNo: string): Promise<any> {
  const res = await omp(world, 'GET', '/api/omp/integration/order-pool');
  mustOk(res, '订单池列表');
  const entry = (res.body.data as any[]).find((e) => e.externalOrderNo === externalOrderNo);
  assert.ok(entry, `订单池应有外部单 ${externalOrderNo}`);
  return entry;
}

/** WMS 收尾：建波 → 拣货 → 复核扫码 → 打包带 tracking → 完成出库。 */
async function finishOutbound(world: FleexWorld, outboundOrderId: number, trackingNo: string) {
  const viewRes = await world.client.wmsOrderView(outboundOrderId);
  assert.equal(viewRes.status, 200, `WMS 视图 HTTP ${viewRes.status}`);
  let view = viewRes.body.data as any;
  if (view.order.waveId === null || view.order.waveId === undefined) {
    const wave = await world.client.manualWave([outboundOrderId]);
    assert.equal(wave.status, 200, `建波 HTTP ${wave.status}：${JSON.stringify(wave.body)}`);
    const picked = await world.client.completePicking(wave.body.data.id);
    assert.equal(picked.status, 200, `拣货 HTTP ${picked.status}：${JSON.stringify(picked.body)}`);
  } else if (view.order.wmsStatus === 'PICKING') {
    const picked = await world.client.completePicking(view.order.waveId);
    assert.equal(picked.status, 200, `拣货 HTTP ${picked.status}：${JSON.stringify(picked.body)}`);
  }
  view = (await world.client.wmsOrderView(outboundOrderId)).body.data as any;
  const line = (view.lines as any[])[0];
  for (let i = line.reviewedQty; i < line.confirmedQty; i++) {
    const scan = await world.client.reviewScan(outboundOrderId, line.sku);
    assert.equal(scan.status, 200, `复核扫码 HTTP ${scan.status}：${JSON.stringify(scan.body)}`);
  }
  const packed = await world.client.packOrder(outboundOrderId, [
    { weightKg: 0.5, lengthCm: 10, widthCm: 8, heightCm: 5, trackingNo },
  ]);
  assert.equal(packed.status, 200, `打包 HTTP ${packed.status}：${JSON.stringify(packed.body)}`);
  const done = await world.client.completeOutbound(outboundOrderId);
  assert.equal(
    done.status,
    200,
    `完成出库不得被自动确认失败阻断 HTTP ${done.status}：${JSON.stringify(done.body)}`,
  );
  return done.body.data as any;
}

/** 池单视图只回填 outboundDocNo——经 WMS 处理队列按单号反查出库单 id。 */
async function outboundIdByDocNo(world: FleexWorld, docNo: string): Promise<number> {
  const res = await world.client.processingQueue();
  assert.equal(res.status, 200, `处理队列 HTTP ${res.status}`);
  const row = (res.body.data as any[]).find((r) => (r.order ?? r).docNo === docNo);
  assert.ok(row, `处理队列应含出库单 ${docNo}`);
  return (row.order ?? row).id as number;
}

/** Shopify 好签名 webhook 进池 → 放行，返回池单 + 出库单 id。 */
async function platformOrderReleased(
  world: FleexWorld,
): Promise<{ externalOrderNo: string; pool: any; outboundOrderId: number }> {
  seq += 1;
  const shop = `r68-${RUN}-${seq}.myshopify.com`;
  const connRes = await omp(world, 'POST', '/api/omp/integration/platform-connections', {
    customerId: seed.CUSTOMER_ID,
    platformCode: 'shopify',
    shopCode: shop,
    shopName: 'R68 Demo',
    warehouseIds: [seed.WAREHOUSE_ID],
    directRelease: false,
    defaultChannelCode: 'USPS',
  });
  mustOk(connRes, '登记 Shopify 连接');
  const conn = connRes.body.data as any;
  createdPlatformConnIds.push(conn.id);
  const loc = await omp(
    world,
    'PUT',
    `/api/omp/integration/platform-connections/${conn.id}/location-mappings`,
    { platformLocationId: 'gid://shopify/Location/9', warehouseId: seed.WAREHOUSE_ID },
  );
  mustOk(loc, '位置映射维护');
  // §144 webhook 连接状态门：进池造景 DbTool 夹具置 AUTHORIZED
  // + CUSTOM_TOKEN + 开发占位密钥假令牌密文（第 82 轮先例，授权
  // 状态黑盒不可达）；仅置状态无令牌时自动确认 attempt 解密空
  // 密文使事务 rollback-only、消息整单回滚（本轮实证），假令牌
  // 使确认走真实外呼失败路入重试队列，断言强度不变。
  const key = Buffer.from('ZmxlZXhEZXZQbGFjZWhvbGRlcktleURvTm90VXNlMDA=', 'base64');
  const iv = crypto.randomBytes(12);
  const cipher = crypto.createCipheriv('aes-256-gcm', key, iv);
  const ct = Buffer.concat([
    cipher.update(`r68-fake-token-${RUN}`, 'utf8'),
    cipher.final(),
    cipher.getAuthTag(),
  ]);
  const fakeCipher = Buffer.concat([iv, ct]).toString('base64');
  await runSql(
    `UPDATE int_platform_connection SET status='AUTHORIZED', auth_method='CUSTOM_TOKEN', ` +
      `access_token_cipher='${fakeCipher}' WHERE id=${conn.id} RETURNING id`,
  );

  const orderId = 680000000 + seq * 1000 + Math.floor(Math.random() * 900);
  const body = JSON.stringify({
    id: orderId,
    name: `#R68-${orderId}`,
    fulfillment_status: null,
    financial_status: 'paid',
    location_id: 'gid://shopify/Location/9',
    total_price: '19.99',
    currency: 'USD',
    created_at: '2026-12-15T00:00:00Z',
    updated_at: '2026-12-15T02:00:00Z',
    shipping_address: {
      name: 'Buyer', country_code: 'US', province_code: 'CA',
      city: 'Los Angeles', address1: '1 Main', zip: '90210',
    },
    line_items: [
      { id: orderId * 10 + 1, sku: 'DEV-SKU-001', quantity: 1, name: 'Widget', price: '19.99' },
    ],
  });
  const sig = crypto.createHmac('sha256', WEBHOOK_SECRET).update(body).digest('base64');
  const resp = await fetch(`${world.client.base}/openapi/v1/platform-webhooks/shopify`, {
    method: 'POST',
    headers: {
      'X-Shopify-Shop-Domain': shop,
      'X-Shopify-Topic': 'orders/create',
      'X-Shopify-Webhook-Id': `r68-evt-${RUN}-${seq}`,
      'X-Shopify-Hmac-Sha256': sig,
      'Content-Type': 'application/json',
    },
    body,
  });
  const parsed = (await resp.json().catch(() => ({}))) as any;
  assert.equal(resp.status, 200, `webhook 进池 HTTP ${resp.status} ${JSON.stringify(parsed)}`);
  assert.equal(parsed.data.outcome, 'ACCEPTED', JSON.stringify(parsed.data));

  const pool = await poolEntryByExternal(world, String(orderId));
  assert.equal(pool.sourceType, 'CHANNEL_STORE', '池单来源应为 CHANNEL_STORE');
  const rel = await omp(world, 'POST', `/api/omp/integration/order-pool/${pool.id}/release`);
  mustOk(rel, '放行平台池单');
  const released = await poolEntryByExternal(world, String(orderId));
  assert.ok(released.outboundDocNo, `放行应回填出库单号：${JSON.stringify(released)}`);
  return {
    externalOrderNo: String(orderId),
    pool: released,
    outboundOrderId: await outboundIdByDocNo(world, released.outboundDocNo),
  };
}

// ------------------------------------------------------------ R68-01

Then(
  '平台单自动确认失败重试落点正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    const { externalOrderNo, pool, outboundOrderId } = await platformOrderReleased(this);
    const trackingNo = `R68TRK-${RUN}-1`;
    const done = await finishOutbound(this, outboundOrderId, trackingNo);
    assert.equal(done.omsStatus, 'SHIPPED', `出库应完成 SHIPPED：${JSON.stringify(done)}`);

    // 自动确认消息恰一条：PENDING 重试队列、已尝试 ≥1、nextRetryAt 落值、未伪造送达。
    const msgs = await awaitConfirmMessages(this, pool.id);
    assert.equal(msgs.length, 1, `自动确认消息应恰一条：${JSON.stringify(msgs)}`);
    const msg = msgs[0];
    assert.equal(msg.status, 'PENDING', `无真实 token 确认失败应停重试队列：${JSON.stringify(msg)}`);
    assert.ok(msg.attempts >= 1, `应已即时尝试 ≥1 次，实际 ${msg.attempts}`);
    assert.ok(msg.nextRetryAt, '重试消息应落 nextRetryAt（指数退避）');
    assert.ok(!msg.sentAt, '失败消息不得伪造送达时间');
    assert.ok(msg.lastError, '失败消息应明示 lastError');
    assert.ok(msg.ownerAccount, '重试消息须绑责任人（异常必有落点）');

    // 接口异常队列有发货确认失败落点。
    const open = await exceptions(this);
    assert.ok(
      open.some(
        (e) =>
          String(e.reason ?? '').includes('发货确认回传失败') &&
          String(e.reason ?? '').includes(externalOrderNo),
      ),
      `异常队列应有发货确认失败落点（含平台单号）：${JSON.stringify(open.slice(0, 5))}`,
    );

    // 平台单不重复发 ERP ORDER_SHIPPED 回调（dispatch 冲刷后仍无）。
    const disp = await omp(this, 'POST', '/api/omp/integration/dispatch');
    mustOk(disp, '冲刷回传消息');
    const shipped = (await messages(this)).filter(
      (m) => m.messageType === 'ORDER_SHIPPED' && m.poolEntryId === pool.id,
    );
    assert.equal(shipped.length, 0, `平台单不得重复 ORDER_SHIPPED：${JSON.stringify(shipped)}`);
  },
);

// ------------------------------------------------------------ R68-02

Then(
  '平台单自动确认防重复正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    const { pool, outboundOrderId } = await platformOrderReleased(this);
    await finishOutbound(this, outboundOrderId, `R68TRK-${RUN}-2`);
    const before = await awaitConfirmMessages(this, pool.id);
    assert.equal(before.length, 1, `自动确认消息应恰一条：${JSON.stringify(before)}`);
    const attemptsBefore = before[0].attempts as number;

    // 未到期（退避 30s 起）连续 dispatch 两轮：不重复入队、不提前重试。
    for (let i = 0; i < 2; i++) {
      const disp = await omp(this, 'POST', '/api/omp/integration/dispatch');
      mustOk(disp, '冲刷回传消息');
    }
    const after = (await messages(this)).filter(
      (m) => m.messageType === 'PLATFORM_SHIPMENT_CONFIRM' && m.poolEntryId === pool.id,
    );
    assert.equal(after.length, 1, `dedup 后消息仍恰一条：${JSON.stringify(after)}`);
    assert.equal(
      after[0].attempts,
      attemptsBefore,
      `未到期不得提前重试：${attemptsBefore} → ${after[0].attempts}`,
    );
    assert.equal(after[0].status, 'PENDING');
  },
);

// ------------------------------------------------------------ R68-03

Then(
  'ERP 单不触发平台确认正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    seq += 1;
    const source = `R68ERP-${RUN}-${seq}`;
    const connRes = await omp(this, 'POST', '/api/omp/integration/connections', {
      customerId: seed.CUSTOMER_ID,
      sourceSystemCode: source,
      environment: 'PRODUCTION',
      warehouseIds: [seed.WAREHOUSE_ID],
      directRelease: false,
    });
    mustOk(connRes, '登记 ERP 连接');
    const connId = (connRes.body.data as any).id as number;
    createdErpConnIds.push(connId);
    const approve = await omp(this, 'POST', `/api/omp/integration/connections/${connId}/approve`);
    mustOk(approve, '审核开通 ERP 连接');
    const issued = approve.body.data as any;

    const externalOrderNo = `R68-${RUN}-erp${seq}`;
    const bodyObj = {
      externalOrderNo,
      businessIdentityKey: `R68ERP-${RUN}-${seq}`,
      platformOrderNo: `R68ERP-${RUN}-${seq}`,
      externalWarehouseCode: 'DEVWH01',
      externalChannelCode: 'USPS',
      recipientName: 'Buyer',
      recipientCountry: 'US',
      recipientState: 'CA',
      recipientCity: 'Los Angeles',
      recipientAddress: '1 Main St',
      recipientZip: '90210',
      declaredAmount: 19.99,
      declaredCurrency: 'USD',
      lines: [{ externalSku: 'DEV-SKU-001', qty: 1 }],
    };
    const body = JSON.stringify(bodyObj);
    const ts = String(Math.floor(Date.now() / 1000));
    const signature = crypto
      .createHmac('sha256', issued.secret)
      .update(`${ts}.${body}`)
      .digest('hex');
    const resp = await fetch(`${this.client.base}/openapi/v1/orders`, {
      method: 'POST',
      headers: {
        'X-App-Key': issued.appKey,
        'X-Timestamp': ts,
        'X-Signature': signature,
        'Content-Type': 'application/json',
      },
      body,
    });
    const receipt = (await resp.json().catch(() => ({}))) as any;
    assert.equal(resp.status, 200, `ERP 推单 HTTP ${resp.status} ${JSON.stringify(receipt)}`);

    const pool = await poolEntryByExternal(this, externalOrderNo);
    assert.notEqual(pool.sourceType, 'CHANNEL_STORE', 'ERP 池单来源不应为 CHANNEL_STORE');
    const rel = await omp(this, 'POST', `/api/omp/integration/order-pool/${pool.id}/release`);
    mustOk(rel, '放行 ERP 池单');
    const released = await poolEntryByExternal(this, externalOrderNo);
    await finishOutbound(
      this,
      await outboundIdByDocNo(this, released.outboundDocNo),
      `R68TRK-${RUN}-erp`,
    );

    const disp = await omp(this, 'POST', '/api/omp/integration/dispatch');
    mustOk(disp, '冲刷回传消息');
    const all = await messages(this);
    const confirms = all.filter(
      (m) => m.messageType === 'PLATFORM_SHIPMENT_CONFIRM' && m.poolEntryId === pool.id,
    );
    assert.equal(confirms.length, 0, `ERP 单不得触发平台确认：${JSON.stringify(confirms)}`);
    const shipped = all.filter(
      (m) => m.messageType === 'ORDER_SHIPPED' && m.poolEntryId === pool.id,
    );
    assert.ok(shipped.length >= 1, `ERP 单 ORDER_SHIPPED 回调应照发：${JSON.stringify(shipped)}`);
  },
);

// ------------------------------------------------------------ R68-04

Then(
  '通用费用租户隔离黑盒正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    // 本租户建一条通用费用（OMP-10.1.7 身份同 R68 角色）。
    const created = await omp(this, 'POST', '/api/omp/generic-fee-records', {
      customerId: seed.CUSTOMER_ID,
      amount: 88,
      currency: 'USD',
      remark: `R68隔离腿-${RUN}`,
    });
    mustOk(created, '建通用费用记录');
    const record = created.body.data as any;
    assert.equal(record.status, 'UNBILLED');

    const tok = await token(this);
    const forgedTenant = String(seed.TENANT_ID + 999999);
    // 跨租户头错配读详情：令牌租户为准——要么明示拒绝，要么回本租户记录；
    // 绝不允许以伪造租户头串读/串改（回值若成功必须是同一条本租户记录）。
    const detailResp = await fetch(
      `${this.client.base}/api/omp/generic-fee-records/${record.id}`,
      { headers: { Authorization: `Bearer ${tok}`, 'X-Tenant-Id': forgedTenant } },
    );
    const detailBody = (await detailResp.json().catch(() => ({}))) as any;
    if (detailResp.status === 200) {
      assert.equal(detailBody.data.id, record.id, '错配头下回值必须是本租户同一记录');
      assert.equal(detailBody.data.docNo, record.docNo);
    } else {
      assert.ok(
        [400, 401, 403, 404].includes(detailResp.status),
        `跨租户头错配应明示拒绝，实际 HTTP ${detailResp.status} ${JSON.stringify(detailBody)}`,
      );
    }
    // 跨租户头错配作废：服务端以令牌租户为准、伪造 X-Tenant-Id
    // 被忽略（首跑实证）——作废以本租户身份成功，伪造头不能把
    // 动作导向他租户；隔离口径 = 租户只认令牌、不认自报头。
    const voidResp = await fetch(
      `${this.client.base}/api/omp/generic-fee-records/${record.id}/void`,
      {
        method: 'POST',
        headers: {
          Authorization: `Bearer ${tok}`,
          'X-Tenant-Id': forgedTenant,
          'Content-Type': 'application/json',
        },
        body: JSON.stringify({ reason: '越权作废' }),
      },
    );
    const voidBody = (await voidResp.json().catch(() => ({}))) as any;
    assert.equal(
      voidResp.status,
      200,
      `伪造租户头应被忽略、作废以令牌租户执行 HTTP ${voidResp.status} ${JSON.stringify(voidBody)}`,
    );
    assert.equal(voidBody.data.id, record.id, '作废对象必须是本租户同一记录');
    assert.equal(voidBody.data.status, 'VOIDED');

    // 以不存在/他租户客户 id 建单 → 404 拒绝（客户不属本租户）。
    const crossCreate = await omp(this, 'POST', '/api/omp/generic-fee-records', {
      customerId: seed.CUSTOMER_ID + 999999,
      amount: 10,
      currency: 'USD',
      remark: '跨租户建单',
    });
    assert.equal(
      crossCreate.status,
      404,
      `他客户建单应 404：HTTP ${crossCreate.status} ${JSON.stringify(crossCreate.body)}`,
    );

    // 列表按他客户筛选为空；本租户记录未被动过，随后正常作废收尾。
    const list = await omp(
      this,
      'GET',
      `/api/omp/generic-fee-records?customerId=${seed.CUSTOMER_ID + 999999}`,
    );
    mustOk(list, '他客户通用费用列表');
    assert.equal((list.body.data as any[]).length, 0, '他客户列表应为空');
    const reread = await omp(this, 'GET', `/api/omp/generic-fee-records/${record.id}`);
    mustOk(reread, '回读通用费用记录');
    assert.equal(
      reread.body.data.status,
      'VOIDED',
      '记录状态应为令牌租户作废后的 VOIDED（伪造头未导向他租户）',
    );
  },
);

// ------------------------------------------------------------ R69-01 到期重试

Then(
  '平台单自动确认到期重试正确',
  { timeout: 180000 },
  async function (this: FleexWorld) {
    const { pool, outboundOrderId } = await platformOrderReleased(this);
    await finishOutbound(this, outboundOrderId, `R69TRK-${RUN}-1`);
    const before = await awaitConfirmMessages(this, pool.id);
    assert.equal(before.length, 1, `自动确认消息应恰一条：${JSON.stringify(before)}`);
    const attemptsBefore = before[0].attempts as number;
    assert.ok(before[0].nextRetryAt, '应落 nextRetryAt');
    // 等到退避到期（30s 起）+ 余量，再 dispatch 冲刷。
    const waitMs = Math.max(0, new Date(before[0].nextRetryAt).getTime() - Date.now()) + 2000;
    await new Promise((r) => setTimeout(r, Math.min(waitMs, 120000)));
    const disp = await omp(this, 'POST', '/api/omp/integration/dispatch');
    mustOk(disp, '到期冲刷回传消息');
    const after = (await messages(this)).filter(
      (m) => m.messageType === 'PLATFORM_SHIPMENT_CONFIRM' && m.poolEntryId === pool.id,
    );
    assert.equal(after.length, 1, `到期重试后消息仍恰一条：${JSON.stringify(after)}`);
    assert.ok(
      (after[0].attempts as number) > attemptsBefore,
      `到期应重试、attempts 递增：${attemptsBefore} → ${after[0].attempts}`,
    );
    assert.equal(after[0].status, 'PENDING', '无真实 token 重试仍失败应停队列');
    assert.ok(!after[0].sentAt, '不得伪造送达');
    assert.ok(after[0].nextRetryAt, '重试后应落新的 nextRetryAt（退避递增）');
  },
);
