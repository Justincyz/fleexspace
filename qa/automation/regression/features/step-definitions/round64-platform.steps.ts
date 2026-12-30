import { Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import * as crypto from 'node:crypto';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';
import { runSql } from '../../../lib/db';

/**
 * 第 64 轮 · 平台层骨架 step 定义（D0017 B2）。
 * 口径：backend/README §92（连接六态/授权 state 哈希/webhook
 * 验签进池幂等/映射同步配对/同步运行六计数/解绑清令牌，契约
 * OMP v1.0.37 / integration v1.3.0）+ §93（未配置凭证
 * begin-authorization 明示 400 PLATFORM_NOT_CONFIGURED 且状态
 * 不残留 AUTHORIZING）+ frontend/README §75（管理面页面腿归
 * E2E omp-platform）。
 * 造景：QA 两栈后端只注入测试用 webhook secret
 * （FLEEX_SHOPIFY_CLIENT_SECRET，见 run-all.sh 注记），
 * client-id/redirect-uri 保持未配置——授权发起仍走未配置明示
 * 路径，webhook 好签名以同一 secret 复算 HMAC-SHA256 base64
 * 实证进池。真实授权回调换令牌/拉单成功路待真实凭证另包，
 * 本卷以未授权手动三触发的 FAILED/SKIPPED 运行记录实证守卫，
 * 不冒充已联通。主体 = REST 建具 OMP-11.7 权限员工（同第
 * 56 轮先例）；店铺标识 RUN 后缀隔离，After 解绑至终态。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const EMP_PW = 'R64Emp!2345';
const WEBHOOK_SECRET =
  process.env.FLEEX_QA_SHOPIFY_WEBHOOK_SECRET ?? 'fleex-qa-shopify-webhook-secret';

let seq = 0;
let platToken: string | undefined;
const createdConnIds: number[] = [];

async function token(world: FleexWorld): Promise<string> {
  if (platToken) return platToken;
  seq += 1;
  const admin = await employeeToken();
  const roleRes = await world.client.request(
    'POST',
    '/api/omp/roles',
    { name: `R64平台角色-${RUN}-${seq}`, ompPermissions: ['OMP-11.7'], wmsPermissions: [] },
    admin,
  );
  mustOk(roleRes, '建 R64 平台角色');
  const account = `r64plat${RUN.toLowerCase()}${seq}`;
  const empRes = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: 'R64平台员工', password: EMP_PW, roleId: (roleRes.body.data as any).id },
    admin,
  );
  mustOk(empRes, '建 R64 平台员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R64 员工登录 HTTP ${login.status} ${JSON.stringify(body)}`);
  platToken = body.data.token as string;
  return platToken;
}

async function omp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await token(world));
}

function shopCode(): string {
  seq += 1;
  return `r64-${RUN.toLowerCase()}-${seq}.myshopify.com`;
}

async function createConn(
  world: FleexWorld,
  shop: string,
  extra: Record<string, unknown> = {},
): Promise<any> {
  const res = await omp(world, 'POST', '/api/omp/integration/platform-connections', {
    customerId: seed.CUSTOMER_ID,
    platformCode: 'shopify',
    shopCode: shop,
    shopName: 'R64 Demo',
    warehouseIds: [seed.WAREHOUSE_ID],
    directRelease: false,
    defaultChannelCode: 'USPS',
    ...extra,
  });
  mustOk(res, `登记平台连接 ${shop}`);
  const view = res.body.data as any;
  createdConnIds.push(view.id);
  return view;
}

async function getConn(world: FleexWorld, id: number): Promise<any> {
  const res = await omp(world, 'GET', `/api/omp/integration/platform-connections/${id}`);
  mustOk(res, '平台连接详情');
  return res.body.data as any;
}

After(async function (this: FleexWorld) {
  // 连接无删除路径：本卷所建一律解绑至 DISABLED 终态（已解绑重复解绑合法，失败忽略）。
  if (!platToken) return;
  for (const id of createdConnIds.splice(0)) {
    await this.client
      .request('POST', `/api/omp/integration/platform-connections/${id}/disconnect`, undefined, platToken)
      .catch(() => undefined);
  }
});

// ------------------------------------------------------------ R64-01

Then(
  '平台连接登记授权状态机与未配置明示正确',
  async function (this: FleexWorld) {
    const shop = shopCode();
    // 登记：店铺标识大写输入归一小写、待授权、backing 已建、令牌不回显。
    const created = await createConn(this, shop.toUpperCase());
    assert.equal(created.status, 'PENDING_AUTHORIZATION', JSON.stringify(created));
    assert.equal(created.shopCode, shop, '店铺标识应归一小写');
    assert.ok(created.integrationConnectionId > 0, '应建 backing 订单池连接');
    assert.equal(created.tokenExpiresAt ?? null, null);
    assert.ok(!('accessTokenCipher' in created) && !('refreshTokenCipher' in created),
      '连接视图不得回显令牌密文字段');
    const id = created.id as number;

    // 重复登记同客户同平台同店铺 → 409 DUPLICATE_CODE。
    const dup = await omp(this, 'POST', '/api/omp/integration/platform-connections', {
      customerId: seed.CUSTOMER_ID,
      platformCode: 'shopify',
      shopCode: shop,
      warehouseIds: [seed.WAREHOUSE_ID],
    });
    assert.equal(dup.status, 409, `重复登记 HTTP ${dup.status} ${JSON.stringify(dup.body)}`);
    assert.equal(dup.body.code, 'DUPLICATE_CODE');

    // 未实现平台明示拒绝并带排期说明（第 67 轮套件口径更新：
    // 七平台已收官，原 TikTok 未实现腿改取虚构码 unknown_platform，
    // 同 backend §103 先例，断言强度不变）。
    const unknown = await omp(this, 'POST', '/api/omp/integration/platform-connections', {
      customerId: seed.CUSTOMER_ID,
      platformCode: 'unknown_platform',
      shopCode: shopCode(),
      warehouseIds: [seed.WAREHOUSE_ID],
    });
    assert.equal(unknown.status, 400, `未实现平台 HTTP ${unknown.status}`);
    assert.ok(String(unknown.body.message).includes('平台适配器未实现'), JSON.stringify(unknown.body));
    assert.ok(String(unknown.body.message).includes('TikTok'), '拒绝文案应带排期说明');

    // 无仓库范围登记 → 400 明示。
    const noWh = await omp(this, 'POST', '/api/omp/integration/platform-connections', {
      customerId: seed.CUSTOMER_ID,
      platformCode: 'shopify',
      shopCode: shopCode(),
      warehouseIds: [],
    });
    assert.equal(noWh.status, 400, `无仓范围 HTTP ${noWh.status}`);
    assert.ok(String(noWh.body.message).includes('仓库范围'), JSON.stringify(noWh.body));

    // 未配置应用凭证发起授权 → 400 PLATFORM_NOT_CONFIGURED 明示（§93），
    // 且事务回滚状态不残留 AUTHORIZING。
    const begin = await omp(
      this, 'POST', `/api/omp/integration/platform-connections/${id}/begin-authorization`);
    assert.equal(begin.status, 400, `未配置发起授权 HTTP ${begin.status} ${JSON.stringify(begin.body)}`);
    assert.equal(begin.body.code, 'PLATFORM_NOT_CONFIGURED');
    assert.ok(String(begin.body.message).includes('未配置'), JSON.stringify(begin.body));
    const afterBegin = await getConn(this, id);
    assert.equal(afterBegin.status, 'PENDING_AUTHORIZATION',
      '未配置拒绝后状态不得残留 AUTHORIZING');

    // OAuth 回调坏 state → 401 AUTH_FAILED 明示（state 哈希校验在服务层）。
    const cb = await fetch(
      `${this.client.base}/openapi/v1/platform-oauth/shopify/callback` +
        `?code=r64-code&state=wrong-state&shop=${encodeURIComponent(shop)}`);
    const cbBody = (await cb.json().catch(() => ({}))) as any;
    assert.equal(cb.status, 401, `坏 state 回调 HTTP ${cb.status} ${JSON.stringify(cbBody)}`);
    assert.equal(cbBody.code, 'AUTH_FAILED');
    assert.ok(String(cbBody.message).includes('state'), JSON.stringify(cbBody));

    // 解绑 → DISABLED、令牌到期字段清零；解绑后不可再授权 409。
    const disc = await omp(
      this, 'POST', `/api/omp/integration/platform-connections/${id}/disconnect`);
    mustOk(disc, '解绑平台连接');
    assert.equal((disc.body.data as any).status, 'DISABLED');
    assert.equal((disc.body.data as any).tokenExpiresAt ?? null, null);
    assert.equal((disc.body.data as any).refreshExpiresAt ?? null, null);
    const reauth = await omp(
      this, 'POST', `/api/omp/integration/platform-connections/${id}/begin-authorization`);
    assert.equal(reauth.status, 409, `解绑后再授权 HTTP ${reauth.status}`);
    assert.equal(reauth.body.code, 'ILLEGAL_STATE_TRANSITION');
    assert.ok(String(reauth.body.message).includes('已解绑'), JSON.stringify(reauth.body));
  },
);

// ------------------------------------------------------------ R64-02

function webhookBody(orderId: number, fulfillmentStatus: string | null): string {
  return JSON.stringify({
    id: orderId,
    name: `#R64-${orderId}`,
    fulfillment_status: fulfillmentStatus,
    financial_status: 'paid',
    location_id: 'gid://shopify/Location/9',
    total_price: '19.99',
    currency: 'USD',
    created_at: '2026-12-14T00:00:00Z',
    updated_at: '2026-12-14T02:00:00Z',
    shipping_address: {
      name: 'Buyer', country_code: 'US', province_code: 'CA',
      city: 'Los Angeles', address1: '1 Main', zip: '90210',
    },
    line_items: [
      { id: orderId * 10 + 1, sku: 'DEV-SKU-001', quantity: 1, name: 'Widget', price: '19.99' },
    ],
  });
}

async function sendWebhook(
  world: FleexWorld,
  shop: string,
  topic: string,
  eventId: string,
  body: string,
  signature?: string,
): Promise<{ status: number; body: any }> {
  const sig = signature ??
    crypto.createHmac('sha256', WEBHOOK_SECRET).update(body).digest('base64');
  const resp = await fetch(`${world.client.base}/openapi/v1/platform-webhooks/shopify`, {
    method: 'POST',
    headers: {
      'X-Shopify-Shop-Domain': shop,
      'X-Shopify-Topic': topic,
      'X-Shopify-Webhook-Id': eventId,
      'X-Shopify-Hmac-Sha256': sig,
      'Content-Type': 'application/json',
    },
    body,
  });
  const parsed = (await resp.json().catch(() => ({}))) as any;
  return { status: resp.status, body: parsed };
}

Then(
  '平台 webhook 验签进池幂等与解绑事件正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    const shop = shopCode();
    const conn = await createConn(this, shop);
    const id = conn.id as number;
    // 位置映射先行：平台位置 → 种子仓（进池仓库解析同源）。
    const loc = await omp(
      this, 'PUT', `/api/omp/integration/platform-connections/${id}/location-mappings`, {
        platformLocationId: 'gid://shopify/Location/9',
        warehouseId: seed.WAREHOUSE_ID,
      });
    mustOk(loc, '位置映射维护');

    seq += 1;
    const orderId = 640000000 + seq * 1000 + Math.floor(Math.random() * 900);
    const body = webhookBody(orderId, null);
    const evt = `r64-evt-${RUN}-${seq}`;

    // 坏签名 → 401 AUTH_FAILED（异常队列登记落点为缺陷
    // D-64-01 隔离腿 R64-05，见该场景注记）。
    const bad = await sendWebhook(this, shop, 'orders/create', evt, body, 'bad-signature');
    assert.equal(bad.status, 401, `坏签名 HTTP ${bad.status} ${JSON.stringify(bad.body)}`);
    assert.equal(bad.body.code, 'AUTH_FAILED');
    assert.ok(String(bad.body.message).includes('签名'), JSON.stringify(bad.body));

    // §144 webhook 连接状态门：非 AUTHORIZED 订单 webhook 明示忽略，
    // 进池造景按第 71/76/82 轮先例 DbTool 夹具置 AUTHORIZED（授权
    // 状态黑盒不可达、无真实店铺 token），断言强度不变。
    await runSql(
      `UPDATE int_platform_connection SET status='AUTHORIZED' WHERE id=${id} RETURNING id`,
    );

    // 好签名 → 进池 ACCEPTED / PENDING_RELEASE，池单来源 CHANNEL_STORE、
    // 业务身份键 = 平台:店铺:平台单号。
    const good = await sendWebhook(this, shop, 'orders/create', evt, body);
    assert.equal(good.status, 200, `好签名 HTTP ${good.status} ${JSON.stringify(good.body)}`);
    assert.equal(good.body.data.outcome, 'ACCEPTED', JSON.stringify(good.body.data));
    assert.equal(good.body.data.poolStatus, 'PENDING_RELEASE');
    assert.ok(String(good.body.data.poolDocNo).startsWith('POOL'));
    const poolRes = await omp(this, 'GET', '/api/omp/integration/order-pool');
    mustOk(poolRes, '订单池列表');
    const entry = (poolRes.body.data as any[]).find(
      (e) => e.externalOrderNo === String(orderId));
    assert.ok(entry, 'webhook 订单应进订单池');
    assert.equal(entry.sourceType, 'CHANNEL_STORE');
    assert.equal(entry.businessIdentityKey, `shopify:${shop}:${orderId}`);
    assert.equal(entry.status, 'PENDING_RELEASE');

    // 重复事件（同事件 id）→ DUPLICATE 幂等，不重进池。
    const dup = await sendWebhook(this, shop, 'orders/create', evt, body);
    assert.equal(dup.status, 200);
    assert.equal(dup.body.data.outcome, 'DUPLICATE', JSON.stringify(dup.body.data));
    assert.equal(dup.body.data.duplicate, true);

    // 已履约单硬排除不进池 → EXCLUDED。
    const doneBody = webhookBody(orderId + 1, 'fulfilled');
    const excluded = await sendWebhook(
      this, shop, 'orders/create', `${evt}-done`, doneBody);
    assert.equal(excluded.status, 200, JSON.stringify(excluded.body));
    assert.equal(excluded.body.data.outcome, 'EXCLUDED', JSON.stringify(excluded.body.data));
    const poolRes2 = await omp(this, 'GET', '/api/omp/integration/order-pool');
    assert.ok(!(poolRes2.body.data as any[]).some(
      (e) => e.externalOrderNo === String(orderId + 1)), '已履约单不得进池');

    // 未知主题好签名 → IGNORED_TOPIC 明示，不静默吞。
    const ignored = await sendWebhook(this, shop, 'products/update', `${evt}-prod`, '{}');
    assert.equal(ignored.status, 200);
    assert.equal(ignored.body.data.outcome, 'IGNORED_TOPIC', JSON.stringify(ignored.body.data));

    // 同步记录含 webhook 运行：进池轮 SUCCEEDED 六计数（fetched 1/accepted 1）、
    // 排除轮 excluded 1。
    const runsRes = await omp(
      this, 'GET', `/api/omp/integration/platform-connections/${id}/sync-runs`);
    mustOk(runsRes, '同步运行记录');
    const runs = runsRes.body.data as any[];
    const whRuns = runs.filter((r) => r.runType === 'WEBHOOK');
    assert.ok(whRuns.length >= 2, `webhook 运行记录应 ≥2，实际 ${whRuns.length}`);
    assert.ok(whRuns.some((r) => r.status === 'SUCCEEDED' && r.fetched === 1 && r.accepted === 1),
      `进池轮计数不符：${JSON.stringify(whRuns)}`);
    assert.ok(whRuns.some((r) => r.excluded === 1),
      `排除轮计数不符：${JSON.stringify(whRuns)}`);

    // 卸载事件 → DEAUTHORIZED，连接 DISABLED 令牌清零。
    const un = await sendWebhook(this, shop, 'app/uninstalled', `${evt}-un`, '{}');
    assert.equal(un.status, 200, JSON.stringify(un.body));
    assert.equal(un.body.data.outcome, 'DEAUTHORIZED');
    const after = await getConn(this, id);
    assert.equal(after.status, 'DISABLED');
    assert.equal(after.tokenExpiresAt ?? null, null);
  },
);

// ------------------------------------------------------------ R64-03

Then(
  '平台映射维护与同步设置守卫正确',
  async function (this: FleexWorld) {
    const shop = shopCode();
    const conn = await createConn(this, shop);
    const id = conn.id as number;
    const platSku = `R64-PLAT-SKU-${RUN}`;

    // SKU 映射无产品 → PENDING_REVIEW 待审核，不冒充已激活。
    const pending = await omp(
      this, 'PUT', `/api/omp/integration/platform-connections/${id}/sku-mappings`, {
        platformSku: platSku,
        platformInventoryItemId: 'gid://shopify/InventoryItem/1',
      });
    mustOk(pending, 'SKU 映射待审核维护');
    assert.equal((pending.body.data as any).status, 'PENDING_REVIEW');
    assert.equal((pending.body.data as any).productId ?? null, null);

    // 同键补产品 → ACTIVE + systemSku 回填，同键 upsert 不新增行。
    const active = await omp(
      this, 'PUT', `/api/omp/integration/platform-connections/${id}/sku-mappings`, {
        platformSku: platSku,
        platformInventoryItemId: 'gid://shopify/InventoryItem/2',
        productId: seed.PRODUCT_ID_SKU,
      });
    mustOk(active, 'SKU 映射激活维护');
    assert.equal((active.body.data as any).status, 'ACTIVE');
    assert.equal((active.body.data as any).systemSku, 'DEV-SKU-001');
    assert.equal((active.body.data as any).id, (pending.body.data as any).id,
      '同键 upsert 应更新原行');
    const skuList = await omp(
      this, 'GET', `/api/omp/integration/platform-connections/${id}/sku-mappings`);
    mustOk(skuList, 'SKU 映射列表');
    const mine = (skuList.body.data as any[]).filter((m) => m.platformSku === platSku);
    assert.equal(mine.length, 1, '同键映射只应一行');
    assert.equal(mine[0].platformInventoryItemId, 'gid://shopify/InventoryItem/2');

    // 不存在产品 → 404；空平台 SKU → 400。
    const noProduct = await omp(
      this, 'PUT', `/api/omp/integration/platform-connections/${id}/sku-mappings`, {
        platformSku: `${platSku}-X`, productId: 99999999,
      });
    assert.equal(noProduct.status, 404, `不存在产品 HTTP ${noProduct.status}`);
    const blankSku = await omp(
      this, 'PUT', `/api/omp/integration/platform-connections/${id}/sku-mappings`, {
        platformSku: ' ',
      });
    assert.equal(blankSku.status, 400, `空平台 SKU HTTP ${blankSku.status}`);

    // 位置映射 → ACTIVE；同键更新 code 不新增行；不存在仓 → 404。
    const locId = `gid://shopify/Location/R64-${RUN}`;
    const loc = await omp(
      this, 'PUT', `/api/omp/integration/platform-connections/${id}/location-mappings`, {
        platformLocationId: locId, warehouseId: seed.WAREHOUSE_ID,
      });
    mustOk(loc, '位置映射维护');
    assert.equal((loc.body.data as any).status, 'ACTIVE');
    assert.equal((loc.body.data as any).warehouseId, seed.WAREHOUSE_ID);
    const loc2 = await omp(
      this, 'PUT', `/api/omp/integration/platform-connections/${id}/location-mappings`, {
        platformLocationId: locId, platformLocationCode: 'R64-LOC', warehouseId: seed.WAREHOUSE_ID,
      });
    mustOk(loc2, '位置映射同键更新');
    assert.equal((loc2.body.data as any).id, (loc.body.data as any).id);
    const locList = await omp(
      this, 'GET', `/api/omp/integration/platform-connections/${id}/location-mappings`);
    assert.equal(
      (locList.body.data as any[]).filter((m) => m.platformLocationId === locId).length, 1);
    const noWh = await omp(
      this, 'PUT', `/api/omp/integration/platform-connections/${id}/location-mappings`, {
        platformLocationId: `${locId}-X`, warehouseId: 99999999,
      });
    assert.equal(noWh.status, 404, `不存在仓 HTTP ${noWh.status}`);

    // 同步设置比例越界（>1000 / <0）→ 400 明示且不落值。
    for (const ratio of [1001, -1]) {
      const bad = await omp(
        this, 'PUT', `/api/omp/integration/platform-connections/${id}/sync-settings`, {
          syncRatioPercent: ratio,
        });
      assert.equal(bad.status, 400, `比例 ${ratio} HTTP ${bad.status}`);
      assert.ok(String(bad.body.message).includes('0–1000%'), JSON.stringify(bad.body));
    }
    const before = await getConn(this, id);
    assert.notEqual(before.syncRatioPercent, 1001, '越界比例不得落值');

    // 合法设置落值回读：启用 + 比例 50 + 临界兜底三档之一。
    const saved = await omp(
      this, 'PUT', `/api/omp/integration/platform-connections/${id}/sync-settings`, {
        inventorySyncEnabled: true,
        inventoryMode: 'RATIO',
        syncRatioPercent: 50,
        thresholdQty: 3,
        thresholdAction: 'SYNC_FIXED',
        fixedQty: 5,
      });
    mustOk(saved, '同步设置保存');
    const view = saved.body.data as any;
    assert.equal(view.inventorySyncEnabled, true);
    assert.equal(view.syncRatioPercent, 50);
    assert.equal(view.thresholdQty, 3);
    assert.equal(view.thresholdAction, 'SYNC_FIXED');
    assert.equal(view.fixedQty, 5);
  },
);

// ------------------------------------------------------------ R64-04

Then(
  '平台手动三触发守卫与同步记录六计数正确',
  async function (this: FleexWorld) {
    const shop = shopCode();
    const conn = await createConn(this, shop);
    const id = conn.id as number;
    const base = `/api/omp/integration/platform-connections/${id}`;

    // 未授权拉单 → 运行记录 FAILED，错误明示未授权（不假报成功）。
    const pull = await omp(this, 'POST', `${base}/pull-orders`);
    mustOk(pull, '手动拉单触发');
    const pullRun = pull.body.data as any;
    assert.equal(pullRun.runType, 'ORDER_PULL');
    assert.equal(pullRun.status, 'FAILED', JSON.stringify(pullRun));
    assert.ok(String(pullRun.errorMessage).includes('未授权'), JSON.stringify(pullRun));

    // 库存未启用回写 → SKIPPED 明示开关未启用。
    const skipped = await omp(this, 'POST', `${base}/push-inventory`);
    mustOk(skipped, '手动库存回写触发');
    const skipRun = skipped.body.data as any;
    assert.equal(skipRun.runType, 'INVENTORY_PUSH');
    assert.equal(skipRun.status, 'SKIPPED', JSON.stringify(skipRun));
    assert.ok(String(skipRun.errorMessage).includes('未启用'), JSON.stringify(skipRun));

    // 启用后无映射回写 → SKIPPED 明示缺映射（第 141 轮口径
    // 更新，backend §171：映射核查前置于取令牌，未授权连接
    // 无映射不再整轮 FAILED；映射补齐后才进未授权守卫，见
    // R141-01 全程实证，断言强度不变）。
    const enable = await omp(this, 'PUT', `${base}/sync-settings`, {
      inventorySyncEnabled: true, syncRatioPercent: 50,
    });
    mustOk(enable, '启用库存同步');
    const push = await omp(this, 'POST', `${base}/push-inventory`);
    mustOk(push, '启用后库存回写触发');
    assert.equal((push.body.data as any).status, 'SKIPPED', JSON.stringify(push.body.data));
    assert.ok(String((push.body.data as any).errorMessage).includes('缺映射'));

    // 未授权发货确认 → FAILED，fetched 1 / rejected 1。
    const ship = await omp(this, 'POST', `${base}/confirm-shipment`, {
      platformOrderId: 'gid://shopify/Order/R64',
      platformFulfillmentRef: 'gid://shopify/FulfillmentOrder/R64',
      carrierName: 'UPS',
      trackingNo: `R64TRK${RUN}`,
    });
    mustOk(ship, '手动发货确认触发');
    const shipRun = ship.body.data as any;
    assert.equal(shipRun.runType, 'FULFILLMENT_CONFIRM');
    assert.equal(shipRun.status, 'FAILED', JSON.stringify(shipRun));
    assert.equal(shipRun.fetched, 1);
    assert.equal(shipRun.rejected, 1);

    // 同步记录四轮齐备，六计数（fetched/accepted/duplicates/held/
    // rejected/excluded）逐轮为数值且 finishedAt 落值。
    const runsRes = await omp(this, 'GET', `${base}/sync-runs`);
    mustOk(runsRes, '同步运行记录');
    const runs = runsRes.body.data as any[];
    assert.ok(runs.length >= 4, `同步记录应 ≥4 轮，实际 ${runs.length}`);
    for (const type of ['ORDER_PULL', 'INVENTORY_PUSH', 'FULFILLMENT_CONFIRM']) {
      assert.ok(runs.some((r) => r.runType === type), `缺 ${type} 运行记录`);
    }
    for (const r of runs) {
      for (const k of ['fetched', 'accepted', 'duplicates', 'held', 'rejected', 'excluded']) {
        assert.equal(typeof r[k], 'number', `运行 ${r.id} 六计数 ${k} 应为数值`);
      }
      assert.ok(r.finishedAt, `运行 ${r.id} 应落 finishedAt`);
    }

    // 解绑清令牌 → DISABLED，到期字段清零；解绑后拉单仍 FAILED 不复活。
    const disc = await omp(this, 'POST', `${base}/disconnect`);
    mustOk(disc, '解绑平台连接');
    assert.equal((disc.body.data as any).status, 'DISABLED');
    assert.equal((disc.body.data as any).tokenExpiresAt ?? null, null);
    assert.equal((disc.body.data as any).refreshExpiresAt ?? null, null);
    const pullAfter = await omp(this, 'POST', `${base}/pull-orders`);
    mustOk(pullAfter, '解绑后拉单触发');
    assert.equal((pullAfter.body.data as any).status, 'FAILED');
  },
);

// ------------------------------------------------------------ R64-05 转绿腿
// D-64-01 第 65 轮去隔离转绿：backend §94 raiseIndependent
// 独立事务登记，坏签名 401 + 异常登记落点断言原样保留。

Then(
  '平台 webhook 坏签名异常登记落点正确',
  async function (this: FleexWorld) {
    const shop = shopCode();
    await createConn(this, shop);
    seq += 1;
    const body = webhookBody(641000000 + seq, null);
    const bad = await sendWebhook(
      this, shop, 'orders/create', `r64-evt-${RUN}-${seq}-bad`, body, 'bad-signature');
    assert.equal(bad.status, 401, `坏签名 HTTP ${bad.status} ${JSON.stringify(bad.body)}`);
    const excRes = await omp(this, 'GET', '/api/omp/integration/exceptions?status=OPEN');
    mustOk(excRes, '接口异常列表');
    const exc = (excRes.body.data as any[]).find(
      (e) => String(e.reason ?? '').includes('webhook 验签失败'));
    assert.ok(exc, '坏签名应在接口异常队列登记落点（D-64-01）');
  },
);
