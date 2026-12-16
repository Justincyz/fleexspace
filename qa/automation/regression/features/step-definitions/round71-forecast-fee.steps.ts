import { Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import * as crypto from 'node:crypto';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import { inventoryRows, runSql } from '../../../lib/db';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 71 轮 · 预报费用回调 + 库存自动回写 step 定义。
 * 口径：backend/README §108。预报费用全链黑盒（ERP 签名
 * 推预报 → 放行 → 收货上架计费 → dispatch 回传 + 拉取面
 * + dedup）；库存回写连接登记/映射/开关走 REST，授权
 * 状态 DbTool 夹具置 AUTHORIZED（QA 栈无真实店铺 token，
 * 黑盒不可达登记），回写失败实证防抖合并/重试/异常落点；
 * 成功回写路登记未覆盖不冒充。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toLowerCase();
const EMP_PW = 'R71Emp!2345';

let seq = 0;
let intTok: string | undefined;
const platformConnIds: number[] = [];
const erpConnIds: number[] = [];

async function token(world: FleexWorld): Promise<string> {
  if (intTok) return intTok;
  seq += 1;
  const admin = await employeeToken();
  const roleRes = await world.client.request(
    'POST',
    '/api/omp/roles',
    {
      name: `R71对接角色-${RUN}-${seq}`,
      ompPermissions: ['OMP-11.7'],
      wmsPermissions: [],
    },
    admin,
  );
  mustOk(roleRes, '建 R71 角色');
  const account = `r71int${RUN}${seq}`;
  const empRes = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: 'R71对接员工', password: EMP_PW, roleId: (roleRes.body.data as any).id },
    admin,
  );
  mustOk(empRes, '建 R71 员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R71 员工登录 HTTP ${login.status} ${JSON.stringify(body)}`);
  intTok = body.data.token as string;
  return intTok;
}

async function omp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await token(world));
}

After(async function (this: FleexWorld) {
  if (!intTok) return;
  for (const id of platformConnIds.splice(0)) {
    await this.client
      .request('POST', `/api/omp/integration/platform-connections/${id}/disconnect`, undefined, intTok)
      .catch(() => undefined);
  }
  for (const id of erpConnIds.splice(0)) {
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

async function erpConnection(world: FleexWorld): Promise<{ id: number; appKey: string; secret: string }> {
  seq += 1;
  const connRes = await omp(world, 'POST', '/api/omp/integration/connections', {
    customerId: seed.CUSTOMER_ID,
    sourceSystemCode: `R71ERP-${RUN}-${seq}`,
    environment: 'PRODUCTION',
    warehouseIds: [seed.WAREHOUSE_ID],
    directRelease: false,
  });
  mustOk(connRes, '登记 ERP 连接');
  const id = (connRes.body.data as any).id as number;
  erpConnIds.push(id);
  const approve = await omp(world, 'POST', `/api/omp/integration/connections/${id}/approve`);
  mustOk(approve, '审核开通 ERP 连接');
  const issued = approve.body.data as any;
  return { id, appKey: issued.appKey, secret: issued.secret };
}

async function openApi(
  world: FleexWorld,
  conn: { appKey: string; secret: string },
  method: string,
  path: string,
  bodyObj?: unknown,
) {
  const body = bodyObj === undefined ? '' : JSON.stringify(bodyObj);
  const ts = String(Math.floor(Date.now() / 1000));
  const signature = crypto.createHmac('sha256', conn.secret).update(`${ts}.${body}`).digest('hex');
  const resp = await fetch(`${world.client.base}${path}`, {
    method,
    headers: {
      'X-App-Key': conn.appKey,
      'X-Timestamp': ts,
      'X-Signature': signature,
      'Content-Type': 'application/json',
    },
    body: method === 'GET' ? undefined : body,
  });
  const parsed = (await resp.json().catch(() => ({}))) as any;
  return { status: resp.status, body: parsed };
}

async function forecastEntry(world: FleexWorld, externalForecastNo: string): Promise<any> {
  const res = await omp(world, 'GET', '/api/omp/integration/forecast-pool');
  mustOk(res, '预报池列表');
  const entry = (res.body.data as any[]).find((e) => e.externalForecastNo === externalForecastNo);
  assert.ok(entry, `预报池应有外部预报 ${externalForecastNo}`);
  return entry;
}

/** 平台连接登记 + SKU/位置映射；syncEnabled 按需开。返回连接 id 与 shop。 */
async function platformShop(
  world: FleexWorld,
  syncEnabled: boolean,
): Promise<{ id: number; shop: string }> {
  seq += 1;
  const shop = `r71-${RUN}-${seq}.myshopify.com`;
  const connRes = await omp(world, 'POST', '/api/omp/integration/platform-connections', {
    customerId: seed.CUSTOMER_ID,
    platformCode: 'shopify',
    shopCode: shop,
    shopName: 'R71 Demo',
    warehouseIds: [seed.WAREHOUSE_ID],
    directRelease: false,
    defaultChannelCode: 'USPS',
  });
  mustOk(connRes, '登记 Shopify 连接');
  const id = (connRes.body.data as any).id as number;
  platformConnIds.push(id);
  mustOk(
    await omp(world, 'PUT', `/api/omp/integration/platform-connections/${id}/sku-mappings`, {
      platformSku: 'DEV-SKU-001',
      platformProductId: 'prod-1',
      platformVariantId: 'var-1',
      platformInventoryItemId: 'inv-item-1',
      productId: seed.PRODUCT_ID_SKU,
    }),
    'SKU 映射维护',
  );
  mustOk(
    await omp(world, 'PUT', `/api/omp/integration/platform-connections/${id}/location-mappings`, {
      platformLocationId: 'gid://shopify/Location/9',
      warehouseId: seed.WAREHOUSE_ID,
    }),
    '位置映射维护',
  );
  if (syncEnabled) {
    const settings = await omp(
      world,
      'PUT',
      `/api/omp/integration/platform-connections/${id}/sync-settings`,
      { inventorySyncEnabled: true },
    );
    mustOk(settings, '启用店铺库存同步');
    assert.equal(settings.body.data.inventorySyncEnabled, true);
  }
  return { id, shop };
}

function inventoryPushMessages(msgs: any[], shop: string): any[] {
  return msgs.filter(
    (m) => m.messageType === 'PLATFORM_INVENTORY_PUSH' && String(m.externalRef ?? '').includes(shop),
  );
}

/** 库存正品变动：调整种子产品库存 +1（经 WMS 调整面，真实库存作业）。 */
async function bumpInventory(world: FleexWorld): Promise<void> {
  const rows = await inventoryRows(seed.TENANT_ID, seed.CUSTOMER_ID, seed.WAREHOUSE_ID, seed.PRODUCT_ID_SKU);
  const row = rows.find((r) => r.available > 0) ?? rows[0];
  assert.ok(row, '种子产品应有库存账本行');
  const res = await world.client.adjustInventory(row.id, 1, `R71-ADJ-${RUN}-${++seq}`);
  mustOk(res, '库存调整 +1');
}


/**
 * R71-01 造景补应收（第 72 轮）：种子方案无入库费用项，上架
 * 费用单无应收行——D-71-01 修复后正确不回传/不入拉取面，
 * 回传与 dedup 腿无从实证。给种子客户现行方案挂一项入库
 * 操作费（幂等：已挂同名项跳过），使上架计费产应收行。
 * 本卷为套件末卷，挂载不影响后续场景口径。
 */
async function ensureInboundReceivableFee(world: FleexWorld): Promise<void> {
  const plans = await world.client.listPricingPlans();
  mustOk(plans, '方案列表');
  const items = (plans.body.data.items ?? plans.body.data) as any[];
  const plan = items.find(
    (pl) =>
      pl.customerId === seed.CUSTOMER_ID &&
      pl.warehouseId === seed.WAREHOUSE_ID &&
      ['ACTIVE', 'APPROVED'].includes(pl.status),
  );
  assert.ok(plan, `种子客户现行方案应存在：${JSON.stringify(items.map((i) => [i.customerId, i.warehouseId, i.status]))}`);
  const detail = await world.client.getPricingPlan(plan.id);
  mustOk(detail, '方案详情');
  const attached = ((detail.body.data as any).feeItems ?? []) as any[];
  if (attached.some((f) => f.feeItemName === 'R71入库上架费')) return;
  const created = await world.client.createFeeItem({
    name: 'R71入库上架费',
    category: 'INBOUND_OPERATION',
    calcVariable: 'QTY',
    pricingMode: 'PER_UNIT',
    applicableChannels: ['ALL_CHANNELS'],
    rules: [{ tiers: [{ rangeFrom: null, rangeTo: null, unitPrice: 0.5 }] }],
  });
  mustOk(created, '建 R71 入库上架费');
  const attach = await world.client.attachPlanFeeItem(plan.id, {
    feeItemId: created.body.data.id,
  });
  mustOk(attach, '挂载 R71 入库上架费');
}

// ------------------------------------------------------------ R71-01

Then(
  '入库预报费用回调拉取去重正确',
  { timeout: 180000 },
  async function (this: FleexWorld) {
    await ensureInboundReceivableFee(this);
    const conn = await erpConnection(this);
    seq += 1;
    const externalForecastNo = `R71-IB-${RUN}-${seq}`;
    const push = await openApi(this, conn, 'POST', '/openapi/v1/inbound-forecasts', {
      externalForecastNo,
      businessIdentityKey: `R71FC-${RUN}-${seq}`,
      externalWarehouseCode: 'DEVWH01',
      trackingNo: `R71TRK-${RUN}-${seq}`,
      arrivalType: 'CARTON',
      lines: [{ externalSku: 'DEV-SKU-001', qty: 3 }],
    });
    assert.equal(push.status, 200, `推入库预报 HTTP ${push.status} ${JSON.stringify(push.body)}`);

    // 计费前拉取为空（未计费不回传、不伪造明细）。
    const before = await openApi(
      this,
      conn,
      'GET',
      `/openapi/v1/inbound-forecasts/${externalForecastNo}/fees`,
    );
    assert.equal(before.status, 200, `预报费用拉取 HTTP ${before.status}`);
    assert.deepEqual(before.body.data, [], '计费前预报费用拉取应为空');

    const entry = await forecastEntry(this, externalForecastNo);
    const rel = await omp(this, 'POST', `/api/omp/integration/forecast-pool/${entry.id}/release`);
    mustOk(rel, '放行入库预报');
    const released = await forecastEntry(this, externalForecastNo);
    assert.ok(released.documentDocNo, `放行应回填入库单号：${JSON.stringify(released)}`);

    // 入库收货上架计费全链。
    const list = await this.client.ompInboundOrders({ customerId: seed.CUSTOMER_ID, size: 100 });
    mustOk(list, 'OMP 入库列表');
    const items = (list.body.data.items ?? list.body.data) as any[];
    const inbound = items.find((r) => (r.order ?? r).docNo === released.documentDocNo);
    assert.ok(inbound, `入库列表应含 ${released.documentDocNo}`);
    const inboundId = (inbound.order ?? inbound).id as number;
    const detail = await this.client.wmsInboundDetail(inboundId);
    mustOk(detail, 'WMS 入库详情');
    const lineId = (detail.body.data as any).lines[0].id as number;
    mustOk(await this.client.receiveInbound(inboundId, [{ lineId, qty: 3 }]), '收货');
    mustOk(await this.client.finishReceiving(inboundId), '结束收货');
    const pos = await this.client.putawayOrders(inboundId);
    mustOk(pos, '上架单列表');
    const po = (pos.body.data as any[])[0];
    assert.ok(po, '应生成上架单');
    const plines = await this.client.putawayLines(po.id);
    mustOk(plines, '上架行列表');
    const pline = (plines.body.data as any[])[0];
    const locationId = await this.client.seedPositiveLocationId();
    mustOk(
      await this.client.completePutawayLine(po.id, pline.id, locationId, 3),
      '完成上架',
    );

    // dispatch 同步预报费用回传。
    const disp = await omp(this, 'POST', '/api/omp/integration/dispatch');
    mustOk(disp, '冲刷回传消息');

    const feeMsgs = (await messages(this)).filter(
      (m) => m.messageType === 'FEE_DETAIL_REPORTED' && m.forecastPoolEntryId === entry.id,
    );
    assert.ok(feeMsgs.length >= 1, `预报费用回传消息应入队：${JSON.stringify(feeMsgs)}`);
    for (const m of feeMsgs) {
      assert.ok(!m.poolEntryId, '预报费用落点绑预报池、不混订单池');
    }

    // 拉取面含已计费应收明细、成本行不对外。
    const after = await openApi(
      this,
      conn,
      'GET',
      `/openapi/v1/inbound-forecasts/${externalForecastNo}/fees`,
    );
    assert.equal(after.status, 200, `预报费用拉取 HTTP ${after.status} ${JSON.stringify(after.body)}`);
    const fees = after.body.data as any[];
    assert.ok(fees.length >= 1, `上架计费后应有预报费用明细：${JSON.stringify(fees)}`);
    for (const fee of fees) {
      assert.ok(['BILLED', 'POSTED'].includes(fee.status), `费用单状态 ${fee.status}`);
      assert.ok(
        Array.isArray(fee.lines) && fee.lines.length >= 1,
        `应收明细行不得为空（无应收行费用单不得对外回传）：${JSON.stringify(fee)}`,
      );
      for (const l of fee.lines) {
        assert.ok(!String(l.feeItemName).includes('成本'), `成本行不对外：${l.feeItemName}`);
      }
    }

    // dedup：同内容重复 dispatch 不重复入队。
    const countBefore = feeMsgs.length;
    const disp2 = await omp(this, 'POST', '/api/omp/integration/dispatch');
    mustOk(disp2, '重复冲刷回传消息');
    const feeMsgs2 = (await messages(this)).filter(
      (m) => m.messageType === 'FEE_DETAIL_REPORTED' && m.forecastPoolEntryId === entry.id,
    );
    assert.equal(feeMsgs2.length, countBefore, '同内容重复 dispatch 不得重复入队预报费用回传');
  },
);

// ------------------------------------------------------------ R71-02

Then(
  '退件预报费用拉取面正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    const conn = await erpConnection(this);
    seq += 1;
    const externalForecastNo = `R71-RT-${RUN}-${seq}`;
    const push = await openApi(this, conn, 'POST', '/openapi/v1/return-forecasts', {
      externalForecastNo,
      businessIdentityKey: `R71FC-${RUN}-rt${seq}`,
      externalWarehouseCode: 'DEVWH01',
      trackingNo: `R71RTRK-${RUN}-${seq}`,
      returnType: 'BUYER',
      lines: [{ externalSku: 'DEV-SKU-001', qty: 1 }],
    });
    assert.equal(push.status, 200, `推退件预报 HTTP ${push.status} ${JSON.stringify(push.body)}`);

    const fees = await openApi(
      this,
      conn,
      'GET',
      `/openapi/v1/return-forecasts/${externalForecastNo}/fees`,
    );
    assert.equal(fees.status, 200, `退件预报费用拉取 HTTP ${fees.status}`);
    assert.deepEqual(fees.body.data, [], '未计费退件预报费用拉取应为空');

    const unknown = await openApi(
      this,
      conn,
      'GET',
      `/openapi/v1/return-forecasts/R71-UNKNOWN-${RUN}/fees`,
    );
    assert.equal(
      unknown.status,
      404,
      `未知退件预报费用拉取应明示 404：HTTP ${unknown.status} ${JSON.stringify(unknown.body)}`,
    );
  },
);

// ------------------------------------------------------------ R71-03

Then(
  '库存同步未启用不入队正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    const { shop } = await platformShop(this, false);
    await bumpInventory(this);
    await new Promise((r) => setTimeout(r, 2000));
    const msgs = inventoryPushMessages(await messages(this), shop);
    assert.equal(msgs.length, 0, `同步开关未启用不得入队自动回写：${JSON.stringify(msgs)}`);
  },
);

// ------------------------------------------------------------ R71-04

Then(
  '库存自动回写防抖失败重试正确',
  { timeout: 180000 },
  async function (this: FleexWorld) {
    const { id, shop } = await platformShop(this, true);
    // 授权状态黑盒不可达（无真实店铺 token）——DbTool 夹具置
    // AUTHORIZED，登记见第 71 轮报告；其余全走 REST/真实作业。
    await runSql(
      `UPDATE int_platform_connection SET status='AUTHORIZED' WHERE id=${id} RETURNING id`,
    );

    await bumpInventory(this);
    // afterCommit 消费竞态——轮询等回写消息入队（上限 15s）。
    let msgs: any[] = [];
    for (let i = 0; i < 20 && msgs.length === 0; i++) {
      msgs = inventoryPushMessages(await messages(this), shop);
      if (msgs.length === 0) await new Promise((r) => setTimeout(r, 500));
    }
    assert.equal(msgs.length, 1, `库存变动应自动入队回写恰一条：${JSON.stringify(msgs)}`);
    assert.equal(msgs[0].status, 'PENDING', '防抖窗口内应停 PENDING 未到期执行');
    assert.ok(msgs[0].nextRetryAt, '防抖消息应落到期时间');
    assert.ok(!msgs[0].sentAt, '防抖窗口内不得伪造送达');

    // 窗口内再次变动合并同一条，不重复入队。
    await bumpInventory(this);
    await new Promise((r) => setTimeout(r, 2000));
    const merged = inventoryPushMessages(await messages(this), shop);
    assert.equal(merged.length, 1, `防抖窗口内多变动应合并一条：${JSON.stringify(merged)}`);

    // 等防抖到期（QA 栈 debounce=5s，run-all 注入）后 dispatch：
    // 无真实 token 回写必然失败——停重试队列、attempts 递增、
    // 异常落点、不伪造送达。
    const waitMs = Math.max(0, new Date(merged[0].nextRetryAt).getTime() - Date.now()) + 2000;
    await new Promise((r) => setTimeout(r, Math.min(waitMs, 90000)));
    const disp = await omp(this, 'POST', '/api/omp/integration/dispatch');
    mustOk(disp, '到期冲刷回传消息');
    const after = inventoryPushMessages(await messages(this), shop);
    assert.equal(after.length, 1, `到期执行后消息仍恰一条：${JSON.stringify(after)}`);
    assert.equal(after[0].status, 'PENDING', '无真实 token 回写失败应停重试队列');
    assert.ok(after[0].attempts >= 1, `到期应已尝试 ≥1 次，实际 ${after[0].attempts}`);
    assert.ok(after[0].lastError, '失败消息应明示 lastError');
    assert.ok(!after[0].sentAt, '失败不得伪造送达');
    assert.ok(after[0].ownerAccount, '重试消息须绑责任人（异常必有落点）');

    const excRes = await omp(this, 'GET', '/api/omp/integration/exceptions?status=OPEN');
    mustOk(excRes, '接口异常列表');
    const open = excRes.body.data as any[];
    assert.ok(
      open.some((e) => String(e.reason ?? '').includes('库存回写')),
      `异常队列应有库存回写失败落点：${JSON.stringify(open.slice(0, 5))}`,
    );
  },
);
