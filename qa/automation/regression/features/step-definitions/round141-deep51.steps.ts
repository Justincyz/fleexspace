import { Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import { startWebhookStub, stubRequestsTo } from '../../../lib/webhook-stub';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 141 轮 · 深挖五十一轮黑盒（backend §171）：① 无 SKU/位置
 * 映射库存回写明示 SKIPPED 带条数、不刷 lastInventorySyncAt
 * （映射核查前置于取令牌：补齐映射后同一连接才进未授权守卫
 * FAILED，实证顺序）；② Walmart 写面 2xx 体内 error 信封不
 * 假成功——QA 栈经 FLEEX_WALMART_API_HOST 指向本地假端点
 * （/v3/token 换短令牌成功、写面恒回 error 信封），库存回写
 * PARTIAL 逐项落接口异常队列、发货确认 FAILED 落点。假端点
 * 只提供可控对端响应，不冒充真实联通。主体 = REST 建具
 * OMP-11.7 权限员工（同第 64 轮先例）；After 解绑终态。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const EMP_PW = 'R141Emp!2345';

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
    { name: `R141平台角色-${RUN}-${seq}`, ompPermissions: ['OMP-11.7'], wmsPermissions: [] },
    admin,
  );
  mustOk(roleRes, '建 R141 平台角色');
  const account = `r141plat${RUN.toLowerCase()}${seq}`;
  const empRes = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: 'R141平台员工', password: EMP_PW, roleId: (roleRes.body.data as any).id },
    admin,
  );
  mustOk(empRes, '建 R141 平台员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R141 员工登录 HTTP ${login.status} ${JSON.stringify(body)}`);
  platToken = body.data.token as string;
  return platToken;
}

async function omp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await token(world));
}

async function createConn(
  world: FleexWorld,
  platformCode: string,
  shopCode: string,
): Promise<any> {
  const res = await omp(world, 'POST', '/api/omp/integration/platform-connections', {
    customerId: seed.CUSTOMER_ID,
    platformCode,
    shopCode,
    shopName: 'R141 Demo',
    warehouseIds: [seed.WAREHOUSE_ID],
    directRelease: false,
    defaultChannelCode: 'USPS',
  });
  mustOk(res, `登记平台连接 ${shopCode}`);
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
  if (!platToken) return;
  for (const id of createdConnIds.splice(0)) {
    await this.client
      .request('POST', `/api/omp/integration/platform-connections/${id}/disconnect`, undefined, platToken)
      .catch(() => undefined);
  }
});

// ------------------------------------------------------------ R141-01

Then('无映射库存回写跳过语义正确', { timeout: 120_000 }, async function (this: FleexWorld) {
  seq += 1;
  const shop = `r141-${RUN.toLowerCase()}-${seq}.myshopify.com`;
  const conn = await createConn(this, 'shopify', shop);
  const id = conn.id as number;
  const base = `/api/omp/integration/platform-connections/${id}`;
  assert.equal(conn.lastInventorySyncAt ?? null, null, '新建连接同步时间应为空');

  const enable = await omp(this, 'PUT', `${base}/sync-settings`, {
    inventorySyncEnabled: true, syncRatioPercent: 50,
  });
  mustOk(enable, '启用库存同步');

  // 无任何映射：SKIPPED 明示缺映射带条数，不假报成功、不刷时间，
  // 且不先取令牌（未授权连接也不得整轮 FAILED/500）。
  const push1 = await omp(this, 'POST', `${base}/push-inventory`);
  mustOk(push1, '无映射库存回写触发');
  const run1 = push1.body.data as any;
  assert.equal(run1.runType, 'INVENTORY_PUSH');
  assert.equal(run1.status, 'SKIPPED', JSON.stringify(run1));
  assert.ok(String(run1.errorMessage).includes('缺映射'), JSON.stringify(run1));
  assert.ok(String(run1.errorMessage).includes('位置映射 0 条'), JSON.stringify(run1));
  assert.ok(String(run1.errorMessage).includes('SKU 映射 0 条'), JSON.stringify(run1));
  assert.equal((await getConn(this, id)).lastInventorySyncAt ?? null, null,
    'SKIPPED 不得刷新 lastInventorySyncAt');

  // 只补位置映射：仍 SKIPPED，条数随实况（位置 1 / SKU 0）。
  const loc = await omp(this, 'PUT', `${base}/location-mappings`, {
    platformLocationId: `gid://shopify/Location/R141-${RUN}`,
    warehouseId: seed.WAREHOUSE_ID,
  });
  mustOk(loc, '位置映射维护');
  const push2 = await omp(this, 'POST', `${base}/push-inventory`);
  mustOk(push2, '缺 SKU 映射回写触发');
  const run2 = push2.body.data as any;
  assert.equal(run2.status, 'SKIPPED', JSON.stringify(run2));
  assert.ok(String(run2.errorMessage).includes('位置映射 1 条'), JSON.stringify(run2));
  assert.ok(String(run2.errorMessage).includes('SKU 映射 0 条'), JSON.stringify(run2));
  assert.equal((await getConn(this, id)).lastInventorySyncAt ?? null, null);

  // SKU 映射待审核（无产品）不算可用映射：仍 SKIPPED。
  const platSku = `R141-PLAT-SKU-${RUN}`;
  const pending = await omp(this, 'PUT', `${base}/sku-mappings`, {
    platformSku: platSku,
    platformInventoryItemId: 'gid://shopify/InventoryItem/R141',
  });
  mustOk(pending, 'SKU 映射待审核维护');
  assert.equal((pending.body.data as any).status, 'PENDING_REVIEW');
  const push3 = await omp(this, 'POST', `${base}/push-inventory`);
  mustOk(push3, '待审核映射回写触发');
  assert.equal((push3.body.data as any).status, 'SKIPPED', JSON.stringify(push3.body.data));
  assert.equal((await getConn(this, id)).lastInventorySyncAt ?? null, null);

  // 映射补齐（SKU 激活）后才进取令牌守卫：未授权 FAILED 明示，
  // 实证映射核查前置于令牌（此前无映射+无令牌整轮失败变 500）。
  const active = await omp(this, 'PUT', `${base}/sku-mappings`, {
    platformSku: platSku,
    platformInventoryItemId: 'gid://shopify/InventoryItem/R141',
    productId: seed.PRODUCT_ID_SKU,
  });
  mustOk(active, 'SKU 映射激活维护');
  assert.equal((active.body.data as any).status, 'ACTIVE');
  const push4 = await omp(this, 'POST', `${base}/push-inventory`);
  mustOk(push4, '映射齐备回写触发');
  const run4 = push4.body.data as any;
  assert.equal(run4.status, 'FAILED', JSON.stringify(run4));
  assert.ok(String(run4.errorMessage).includes('未授权'), JSON.stringify(run4));
  assert.equal((await getConn(this, id)).lastInventorySyncAt ?? null, null,
    'FAILED 不得刷新 lastInventorySyncAt');

  // 同步记录四轮形态齐备：SKIPPED×3 + FAILED×1。
  const runsRes = await omp(this, 'GET', `${base}/sync-runs`);
  mustOk(runsRes, '同步运行记录');
  const invRuns = (runsRes.body.data as any[]).filter((r) => r.runType === 'INVENTORY_PUSH');
  assert.equal(invRuns.filter((r) => r.status === 'SKIPPED').length, 3,
    `SKIPPED 应 3 轮：${JSON.stringify(invRuns.map((r) => r.status))}`);
  assert.equal(invRuns.filter((r) => r.status === 'FAILED').length, 1);
});

// ------------------------------------------------------------ R141-02

Then('写面错误信封失败落点语义正确', { timeout: 120_000 }, async function (this: FleexWorld) {
  await startWebhookStub();
  seq += 1;
  const shop = `r141partner${RUN.toLowerCase()}${seq}`;
  const conn = await createConn(this, 'walmart', shop);
  const id = conn.id as number;
  const base = `/api/omp/integration/platform-connections/${id}`;

  // 授权造景（QA142 改回真实路）：custom token 真实录入——
  // D-141-01 已由深挖五十二轮修复，录入成功路真库跑通；
  // Walmart 凭证 clientId:clientSecret 经假端点 /v3/token
  // 换短令牌校验。假端点只提供可控对端，不冒充真实联通。
  const entry = await omp(this, 'POST', `${base}/connect-custom-token`, {
    accessToken: 'r141-qa-client:r141-qa-secret',
  });
  mustOk(entry, 'custom token 真实录入');
  assert.equal((entry.body.data as any).status, 'AUTHORIZED', JSON.stringify(entry.body.data));
  assert.equal((await getConn(this, id)).status, 'AUTHORIZED');

  const platSku = `R141-WM-SKU-${RUN}`;
  const loc = await omp(this, 'PUT', `${base}/location-mappings`, {
    platformLocationId: `R141-NODE-${RUN}`,
    warehouseId: seed.WAREHOUSE_ID,
  });
  mustOk(loc, '位置映射维护');
  const sku = await omp(this, 'PUT', `${base}/sku-mappings`, {
    platformSku: platSku,
    productId: seed.PRODUCT_ID_SKU,
  });
  mustOk(sku, 'SKU 映射维护');
  assert.equal((sku.body.data as any).status, 'ACTIVE');
  const enable = await omp(this, 'PUT', `${base}/sync-settings`, {
    inventorySyncEnabled: true, syncRatioPercent: 100,
    thresholdQty: 0, thresholdAction: 'SYNC_SYSTEM',
  });
  mustOk(enable, '启用库存同步');

  const invBefore = stubRequestsTo('/v3/inventories/').length;
  // 写面 200 体内 error 信封：不得假成功——PARTIAL、accepted 0、
  // rejected ≥1，逐项落接口异常队列带平台 SKU。
  const push = await omp(this, 'POST', `${base}/push-inventory`);
  mustOk(push, '库存回写触发');
  const pushRun = push.body.data as any;
  assert.equal(pushRun.status, 'PARTIAL', JSON.stringify(pushRun));
  assert.equal(pushRun.accepted, 0, JSON.stringify(pushRun));
  assert.ok(pushRun.rejected >= 1, JSON.stringify(pushRun));
  assert.ok(stubRequestsTo('/v3/inventories/').length > invBefore,
    '假端点应收到库存写面请求');

  const orderId = `R141-PO-${RUN}`;
  const shipBefore = stubRequestsTo(`/v3/orders/${orderId}/shipping`).length;
  const ship = await omp(this, 'POST', `${base}/confirm-shipment`, {
    platformOrderId: orderId,
    carrierName: 'UPS',
    trackingNo: `R141TRK${RUN}`,
  });
  mustOk(ship, '发货确认触发');
  const shipRun = ship.body.data as any;
  assert.equal(shipRun.status, 'FAILED', JSON.stringify(shipRun));
  assert.equal(shipRun.accepted, 0, JSON.stringify(shipRun));
  assert.equal(shipRun.rejected, 1, JSON.stringify(shipRun));
  assert.ok(stubRequestsTo(`/v3/orders/${orderId}/shipping`).length > shipBefore,
    '假端点应收到发货确认写面请求');

  // 异常队列两落点：库存回写失败（带 SKU）+ 发货确认回传失败
  // （带平台单号），根因含信封错误文案，不静默。
  const excRes = await omp(this, 'GET', '/api/omp/integration/exceptions?status=OPEN');
  mustOk(excRes, '接口异常列表');
  const reasons = (excRes.body.data as any[]).map((e) => String(e.reason ?? ''));
  assert.ok(
    reasons.some((r) => r.includes('库存回写失败') && r.includes(platSku)),
    `库存写面信封失败应落异常队列：${JSON.stringify(reasons.slice(0, 5))}`,
  );
  assert.ok(
    reasons.some((r) => r.includes('发货确认回传失败') && r.includes(orderId)),
    `发货确认信封失败应落异常队列：${JSON.stringify(reasons.slice(0, 5))}`,
  );
});
