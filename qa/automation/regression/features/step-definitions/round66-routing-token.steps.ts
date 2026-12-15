import { Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';
import { DEMO_CREDENTIALS } from '../../../fixtures/scenarios';
import { trustDeviceForAdminAccount } from '../../../lib/db';

/**
 * 第 66 轮 · Shopify custom token + 多仓选仓 step 定义。
 * 口径：backend/README §96（custom token 录入先回读店铺校验、
 * 失败明示拒绝 token 不落库异常绑 backing 落点、密文永不
 * 回显、解绑清密；契约 OMP v1.0.39）+ §97（选仓只做美国、
 * 有货仓→zone 比较→同 zone 优先级、ROUTING_FAILED 异常
 * 落点不锁、留痕三字段；契约 OMP v1.0.40）+ frontend §77。
 * custom token 成功路需真实客户店铺 token，黑盒不可达，本卷
 * 只钉拒绝两态与守卫，不冒充已联通。选仓以演示客户 +
 * 自建隔离仓造景，After 停用配置恢复指定仓口径。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
let seq = 0;
const createdConnIds: number[] = [];
let routingTouched = false;

let r66Token: string | undefined;

/** 具 OMP-11.7 对接管理 + OMP-6.4 物流优选权限员工（qaauto 无此二节点，服务端真校验，同 R64 先例）。 */
async function token(world: FleexWorld): Promise<string> {
  if (r66Token) return r66Token;
  seq += 1;
  const admin = await employeeToken();
  const roleRes = await world.client.request(
    'POST', '/api/omp/roles',
    { name: `R66选仓平台角色-${RUN}-${seq}`, ompPermissions: ['OMP-11.7', 'OMP-6.4'], wmsPermissions: [] },
    admin,
  );
  mustOk(roleRes, '建 R66 角色');
  const account = `r66adm${RUN.toLowerCase()}${seq}`;
  const empRes = await world.client.request(
    'POST', '/api/omp/employees',
    { account, name: 'R66管理员', password: 'R66Adm!2345', roleId: (roleRes.body.data as any).id },
    admin,
  );
  mustOk(empRes, '建 R66 员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: 'R66Adm!2345' }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R66 员工登录 HTTP ${login.status} ${JSON.stringify(body)}`);
  r66Token = body.data.token as string;
  return r66Token;
}

async function omp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await token(world));
}

After(async function (this: FleexWorld) {
  for (const id of createdConnIds.splice(0)) {
    await omp(
      this, 'POST', `/api/omp/integration/platform-connections/${id}/disconnect`,
    ).catch(() => undefined);
  }
  if (routingTouched) {
    routingTouched = false;
    await omp(
      this, 'PUT',
      `/api/omp/warehouse-routing/config?customerId=${seed.CUSTOMER_ID}`,
      { enabled: false, carrierCode: 'USPS', priorityWarehouseIds: [] },
    ).catch(() => undefined);
  }
});

// ------------------------------------------------------------ R66-01

Then(
  'custom token 录入拒绝与异常落点正确',
  { timeout: 120_000 },
  async function (this: FleexWorld) {
    seq += 1;
    const shop = `r66-${RUN.toLowerCase()}-${seq}.myshopify.com`;
    const created = await omp(this, 'POST', '/api/omp/integration/platform-connections', {
      customerId: seed.CUSTOMER_ID,
      platformCode: 'shopify',
      shopCode: shop,
      shopName: 'R66 Demo',
      warehouseIds: [seed.WAREHOUSE_ID],
      directRelease: false,
      defaultChannelCode: 'USPS',
    });
    mustOk(created, '登记平台连接');
    const conn = created.body.data as any;
    createdConnIds.push(conn.id);
    assert.equal(conn.authMethod, 'OAUTH', JSON.stringify(conn));
    assert.equal(conn.hasWebhookSecret, false);
    const base = `/api/omp/integration/platform-connections/${conn.id}`;

    // 空 token → 400 明示不能为空。
    const blank = await omp(this, 'POST', `${base}/connect-custom-token`, {
      accessToken: '  ',
    });
    assert.equal(blank.status, 400, `空 token HTTP ${blank.status} ${JSON.stringify(blank.body)}`);
    assert.ok(String(blank.body.message).includes('不能为空'), JSON.stringify(blank.body));

    // 坏 token → 回读校验失败 401 明示未接入，token 原文不出现在响应。
    const fakeToken = `shpat_r66fake${RUN.toLowerCase()}${seq}`;
    const bad = await omp(this, 'POST', `${base}/connect-custom-token`, {
      accessToken: fakeToken,
      webhookSecret: 'r66-fake-secret',
    });
    assert.equal(bad.status, 401, `坏 token HTTP ${bad.status} ${JSON.stringify(bad.body)}`);
    assert.equal(bad.body.code, 'AUTH_FAILED');
    assert.ok(String(bad.body.message).includes('校验失败'), JSON.stringify(bad.body));
    assert.ok(!JSON.stringify(bad.body).includes(fakeToken), '响应不得回显 token 原文');

    // 状态不动：仍待授权、接入方式未切换、无 webhook secret 标记、视图无密文字段。
    const after = await omp(this, 'GET', base);
    mustOk(after, '连接详情回读');
    const view = after.body.data as any;
    assert.equal(view.status, 'PENDING_AUTHORIZATION', JSON.stringify(view));
    assert.equal(view.authMethod, 'OAUTH');
    assert.equal(view.hasWebhookSecret, false);
    assert.ok(!JSON.stringify(view).includes(fakeToken), '视图不得回显 token 原文');
    for (const k of ['accessTokenCipher', 'refreshTokenCipher', 'webhookSecretCipher']) {
      assert.ok(!(k in view), `视图不得含密文字段 ${k}`);
    }

    // 异常落点：接口异常队列登记校验失败（独立事务，同 D-64-01 口径）。
    const excRes = await omp(this, 'GET', '/api/omp/integration/exceptions?status=OPEN');
    mustOk(excRes, '接口异常列表');
    const exc = (excRes.body.data as any[]).find(
      (e) => String(e.reason ?? '').includes('custom app token 校验失败')
        && String(e.reason ?? '').includes(shop),
    );
    assert.ok(exc, '坏 token 应在接口异常队列登记落点');

    // 解绑后录入 → 409 明示须重新登记。
    mustOk(await omp(this, 'POST', `${base}/disconnect`), '解绑连接');
    const afterDisc = await omp(this, 'POST', `${base}/connect-custom-token`, {
      accessToken: fakeToken,
    });
    assert.equal(afterDisc.status, 409, `解绑后录入 HTTP ${afterDisc.status}`);
    assert.ok(String(afterDisc.body.message).includes('已解绑'), JSON.stringify(afterDisc.body));
  },
);

// ------------------------------------------------------------ R66-02

async function saveConfig(
  world: FleexWorld, body: Record<string, unknown>,
) {
  routingTouched = true;
  return omp(
    world, 'PUT',
    `/api/omp/warehouse-routing/config?customerId=${seed.CUSTOMER_ID}`, body,
  );
}

Then(
  '选仓配置与 zone 数据面守卫正确',
  async function (this: FleexWorld) {
    // 未配置客户（夹具客户三）→ 404 明示，不冒充已配置。
    const unconfigured = await omp(
      this, 'GET',
      `/api/omp/warehouse-routing/config?customerId=${seed.CUSTOMER3_ID}`,
    );
    assert.equal(unconfigured.status, 404,
      `未配置 HTTP ${unconfigured.status} ${JSON.stringify(unconfigured.body)}`);

    // 优先级重复仓 → 400；不存在仓 → 400/404 明示。
    const dup = await saveConfig(this, {
      enabled: true, carrierCode: 'USPS',
      priorityWarehouseIds: [seed.WAREHOUSE_ID, seed.WAREHOUSE_ID],
    });
    assert.equal(dup.status, 400, `优先级重复 HTTP ${dup.status} ${JSON.stringify(dup.body)}`);
    const ghost = await saveConfig(this, {
      enabled: true, carrierCode: 'USPS', priorityWarehouseIds: [99999999],
    });
    assert.ok([400, 404].includes(ghost.status),
      `不存在仓 HTTP ${ghost.status} ${JSON.stringify(ghost.body)}`);

    // 合法保存回读一致。
    const saved = await saveConfig(this, {
      enabled: false, carrierCode: 'USPS',
      priorityWarehouseIds: [seed.WAREHOUSE_ID],
    });
    mustOk(saved, '保存选仓配置');
    const read = await omp(
      this, 'GET',
      `/api/omp/warehouse-routing/config?customerId=${seed.CUSTOMER_ID}`,
    );
    mustOk(read, '选仓配置回读');
    assert.equal((read.body.data as any).enabled, false);
    assert.equal((read.body.data as any).carrierCode, 'USPS');
    assert.deepEqual((read.body.data as any).priorityWarehouseIds, [seed.WAREHOUSE_ID]);

    // zone 校验：zone 非正整数、邮编段起止倒置均 400 不落值。
    for (const row of [
      { zipFrom: '90000', zipTo: '99999', zone: 0 },
      { zipFrom: '99999', zipTo: '90000', zone: 2 },
    ]) {
      const bad = await omp(this, 'POST', '/api/omp/warehouse-routing/zones', {
        warehouseId: seed.WAREHOUSE_ID, carrierCode: 'R66X', ...row,
      });
      assert.equal(bad.status, 400, `zone 坏行 HTTP ${bad.status} ${JSON.stringify(bad.body)}`);
    }
    const empty = await omp(
      this, 'GET',
      `/api/omp/warehouse-routing/zones?warehouseId=${seed.WAREHOUSE_ID}&carrierCode=R66X`,
    );
    mustOk(empty, 'zone 查询');
    assert.equal((empty.body.data as any[]).length, 0, '坏行不得落值');

    // 整表导入：含坏行整表拒绝不落；全好行替换落值。
    const badImport = await omp(this, 'POST', '/api/omp/warehouse-routing/zones/import', {
      warehouseId: seed.WAREHOUSE_ID, carrierCode: 'R66X',
      rows: [
        { zipFrom: '90000', zipTo: '94999', zone: 2 },
        { zipFrom: '95000', zipTo: '99999', zone: -1 },
      ],
    });
    assert.equal(badImport.status, 400,
      `坏行导入 HTTP ${badImport.status} ${JSON.stringify(badImport.body)}`);
    const stillEmpty = await omp(
      this, 'GET',
      `/api/omp/warehouse-routing/zones?warehouseId=${seed.WAREHOUSE_ID}&carrierCode=R66X`,
    );
    assert.equal((stillEmpty.body.data as any[]).length, 0, '导入坏行须整表原子拒绝');

    const goodImport = await omp(this, 'POST', '/api/omp/warehouse-routing/zones/import', {
      warehouseId: seed.WAREHOUSE_ID, carrierCode: 'R66X',
      rows: [
        { zipFrom: '90000', zipTo: '94999', zone: 2 },
        { zipFrom: '95000', zipTo: '99999', zone: 3 },
      ],
    });
    mustOk(goodImport, 'zone 整表导入');
    const rows = await omp(
      this, 'GET',
      `/api/omp/warehouse-routing/zones?warehouseId=${seed.WAREHOUSE_ID}&carrierCode=R66X`,
    );
    assert.equal((rows.body.data as any[]).length, 2);

    // 再次导入整表替换（旧段不残留）。
    mustOk(await omp(this, 'POST', '/api/omp/warehouse-routing/zones/import', {
      warehouseId: seed.WAREHOUSE_ID, carrierCode: 'R66X',
      rows: [{ zipFrom: '90000', zipTo: '99999', zone: 5 }],
    }), 'zone 整表再导入');
    const replaced = await omp(
      this, 'GET',
      `/api/omp/warehouse-routing/zones?warehouseId=${seed.WAREHOUSE_ID}&carrierCode=R66X`,
    );
    const replacedRows = replaced.body.data as any[];
    assert.equal(replacedRows.length, 1, '整表替换旧段不得残留');
    assert.equal(replacedRows[0].zone, 5);
  },
);

// ------------------------------------------------------------ R66-03/04 造景
// 种子客户可用仓仅种子仓（候选集口径），双仓选仓以隔离客户造景：
// 可用仓 = 自建双仓、充值使可下单金额 > 0、自建产品双仓备货。

interface IsoFixture {
  customerId: number;
  account: string;
  productId: number;
  whA: number;
  whB: number;
}

async function buildWarehouse(world: FleexWorld): Promise<{ warehouseId: number; locationId: number }> {
  seq += 1;
  const code = `R66W${RUN.slice(-4)}${seq}`;
  const w = await world.client.createWarehouse({
    code, name: `R66 选仓隔离仓 ${code}`, currency: 'USD',
    timezone: 'America/New_York', address: '1 East Way',
  });
  mustOk(w, '建 R66 隔离仓');
  const warehouseId = w.body.data.id as number;
  const z = await world.client.createZone(warehouseId, `${code}-ZP`, 'POSITIVE');
  mustOk(z, '建正品库区');
  const loc = await world.client.createLocation(z.body.data.id, `${code}-KW01`);
  mustOk(loc, '建库位');
  return { warehouseId, locationId: loc.body.data.id as number };
}

async function stockIn(
  world: FleexWorld, fx: { account: string; customerId: number; productId: number },
  warehouseId: number, locationId: number, qty: number,
) {
  seq += 1;
  const created = await world.client.createInboundOrder(fx.account, {
    customerId: fx.customerId,
    warehouseId,
    arrivalType: 'CARTON',
    trackingNo: `R66-IN-${RUN}-${seq}`,
    lines: [{ productId: fx.productId, forecastQty: qty }],
  });
  mustOk(created, '建隔离仓入库单');
  const inboundId = created.body.data.id as number;
  mustOk(await world.client.submitInboundOrder(fx.account, inboundId), '提交入库单');
  mustOk(await world.client.approveInbound(inboundId), '审核入库单');
  const detail = await world.client.wmsInboundDetailIn(inboundId, warehouseId);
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
        mustOk(
          await world.client.completePutawayLine(po.id, line.id, locationId, rest),
          '完成上架',
        );
      }
    }
  }
}

async function buildIsoFixture(world: FleexWorld): Promise<IsoFixture> {
  const a = await buildWarehouse(world);
  const b = await buildWarehouse(world);
  seq += 1;
  const account = `r66c${RUN.toLowerCase()}${seq}`;
  const res = await omp(world, 'POST', '/api/omp/customers', {
    name: `R66选仓客户-${RUN}-${seq}`,
    adminAccount: account,
    adminPassword: DEMO_CREDENTIALS.omsPassword,
    email: `${account}@example.com`,
    phone: '13900000000',
    overseasWarehouseCustomer: true,
    productReviewExempt: true,
    usableWarehouseIds: [a.warehouseId, b.warehouseId],
  });
  mustOk(res, '建 R66 隔离客户');
  const customerId = (res.body.data as any).id as number;
  mustOk(await world.client.setCustomerStatus(customerId, 'ACTIVE'), '激活隔离客户');
  await trustDeviceForAdminAccount({
    tenantId: seed.TENANT_ID,
    customerId,
    deviceId: seed.OMS_DEVICE_ID ?? 'dev-automation-device',
  });
  // 充值审核使可下单金额 > 0（提交门槛①）。
  const serialNo = `R66-TOPUP-${RUN}-${seq}`;
  const sub = await world.client.submitRecharge(account, customerId, {
    currency: 'USD', amount: 500, serialNo,
  });
  mustOk(sub, '隔离客户充值');
  let rid = (sub.body.data as any)?.id as number | undefined;
  if (!rid) {
    const pend = await world.client.pendingRecharges();
    mustOk(pend, '待审核充值列表');
    rid = (pend.body.data as any[]).find((r) => r.serialNo === serialNo)?.id;
  }
  assert.ok(rid, '充值单应可查');
  mustOk(await world.client.approveRecharge(rid!), '审核充值');

  const dims = { weightKg: 0.5, lengthCm: 10, widthCm: 8, heightCm: 5 };
  const prod = await world.client.createOmsProduct(account, customerId, {
    sku: `R66-SKU-${RUN}-${seq}`, name: 'R66 选仓产品', ...dims,
  });
  mustOk(prod, '建隔离客户产品');
  const productId = prod.body.data.id as number;
  mustOk(await world.client.maintainProduct(productId, dims), '维护产品');

  const fx: IsoFixture = {
    customerId, account, productId, whA: a.warehouseId, whB: b.warehouseId,
  };
  await stockIn(world, fx, a.warehouseId, a.locationId, 5);
  await stockIn(world, fx, b.warehouseId, b.locationId, 5);
  return fx;
}

async function saveIsoConfig(
  world: FleexWorld, customerId: number, body: Record<string, unknown>,
) {
  return omp(
    world, 'PUT',
    `/api/omp/warehouse-routing/config?customerId=${customerId}`, body,
  );
}

async function setZone(world: FleexWorld, warehouseId: number, carrier: string, zone: number) {
  mustOk(await omp(world, 'POST', '/api/omp/warehouse-routing/zones', {
    warehouseId, carrierCode: carrier, zipFrom: '90000', zipTo: '99999', zone,
  }), `维护 zone 仓${warehouseId} ${carrier}=${zone}`);
}

async function submitIsoOrder(
  world: FleexWorld, fx: IsoFixture, warehouseId: number, qty: number,
  extra: Record<string, unknown> = {},
) {
  const created = await world.client.createOutboundOrderBody(fx.account, {
    ...world.client.outboundOrderBody(fx.customerId, fx.productId, qty),
    warehouseId,
    ...extra,
  });
  mustOk(created, '建出库单');
  const orderId = created.body.data.id as number;
  const sub = await world.client.submitOutboundOrder(fx.account, orderId);
  const view = await world.client.omsOrderView(fx.account, orderId);
  mustOk(view, '出库单回读');
  return { orderId, sub, order: (view.body.data as any).order as any };
}

Then(
  '多仓选仓 zone 比较与留痕正确',
  { timeout: 180_000 },
  async function (this: FleexWorld) {
    const fx = await buildIsoFixture(this);
    // 优先级 B 仓在前，但 A 仓 zone 更小（2 < 7）→ 选 A 仓。
    mustOk(await saveIsoConfig(this, fx.customerId, {
      enabled: true, carrierCode: 'USPS',
      priorityWarehouseIds: [fx.whB, fx.whA],
    }), '启用选仓配置');
    await setZone(this, fx.whA, 'USPS', 2);
    await setZone(this, fx.whB, 'USPS', 7);

    const first = await submitIsoOrder(this, fx, fx.whB, 1);
    assert.equal((first.sub.body.data as any)?.outcome, 'SUBMITTED',
      `提交应成功：${JSON.stringify(first.sub.body)}`);
    assert.equal(first.order.warehouseId, fx.whA,
      'zone 更小的 A 仓应胜过优先级在前的 B 仓');
    assert.equal(first.order.routingCarrier, 'USPS');
    assert.equal(first.order.routingZone, 2);
    assert.ok(String(first.order.routingTrace).includes('zone=7'),
      `留痕应含各仓 zone：${first.order.routingTrace}`);
    assert.ok(String(first.order.routingTrace).includes('zone=2'),
      `留痕应含选中 zone：${first.order.routingTrace}`);
    // 锁定落在选中仓：A 仓锁定 1、B 仓锁定 0。
    const stockA = await this.client.stockSummaryIn(fx.customerId, fx.whA, fx.productId);
    mustOk(stockA, 'A 仓库存汇总');
    const stockB = await this.client.stockSummaryIn(fx.customerId, fx.whB, fx.productId);
    mustOk(stockB, 'B 仓库存汇总');
    assert.equal((stockA.body.data as any).locked, 1,
      `A 仓应锁定 1：${JSON.stringify(stockA.body.data)}`);
    assert.equal((stockB.body.data as any).locked, 0,
      `B 仓不应锁定：${JSON.stringify(stockB.body.data)}`);

    // 同 zone（均为 2）→ 优先级定序：B 仓在前应选 B 仓。
    await setZone(this, fx.whB, 'USPS', 2);
    const second = await submitIsoOrder(this, fx, fx.whA, 1);
    assert.equal((second.sub.body.data as any)?.outcome, 'SUBMITTED',
      `同 zone 提交应成功：${JSON.stringify(second.sub.body)}`);
    assert.equal(second.order.warehouseId, fx.whB,
      '同 zone 应按优先级选 B 仓');
    assert.equal(second.order.routingZone, 2);
    assert.ok(String(second.order.routingTrace).length > 0, '同 zone 选仓应留痕');
  },
);

Then(
  '选仓异常落点与非美国跳过正确',
  { timeout: 180_000 },
  async function (this: FleexWorld) {
    const fx = await buildIsoFixture(this);
    mustOk(await saveIsoConfig(this, fx.customerId, {
      enabled: true, carrierCode: 'USPS',
      priorityWarehouseIds: [fx.whA, fx.whB],
    }), '启用选仓配置');
    await setZone(this, fx.whA, 'USPS', 2);
    await setZone(this, fx.whB, 'USPS', 7);

    // 无有货仓：申请量远超两仓可用 → ROUTING_FAILED 异常落点、不锁。
    const noStock = await submitIsoOrder(this, fx, fx.whA, 99999);
    assert.equal((noStock.sub.body.data as any)?.outcome, 'ROUTING_FAILED_ABNORMAL',
      `无有货仓 outcome：${JSON.stringify(noStock.sub.body)}`);
    assert.equal(noStock.order.omsStatus, 'ABNORMAL');
    const exc1 = await this.client.omsOpenExceptions(fx.account, fx.customerId);
    mustOk(exc1, 'OMS 异常队列');
    const routingExc = (exc1.body.data as any[]).filter(
      (e) => e.type === 'ROUTING_FAILED'
        && Number(e.outboundOrderId) === noStock.orderId,
    );
    assert.equal(routingExc.length, 1, '无有货仓应落一条 ROUTING_FAILED 异常');
    assert.ok(String(routingExc[0].reason).includes('无有货仓'),
      JSON.stringify(routingExc[0]));

    // 无 zone 数据：比较承运商切到无 zone 表的承运商 → 同样落异常。
    mustOk(await saveIsoConfig(this, fx.customerId, {
      enabled: true, carrierCode: 'R66NOZONE',
      priorityWarehouseIds: [fx.whA, fx.whB],
    }), '切无 zone 承运商');
    const noZone = await submitIsoOrder(this, fx, fx.whA, 1);
    assert.equal((noZone.sub.body.data as any)?.outcome, 'ROUTING_FAILED_ABNORMAL',
      `无 zone outcome：${JSON.stringify(noZone.sub.body)}`);
    assert.equal(noZone.order.omsStatus, 'ABNORMAL');

    // 非美国订单不进选仓：指定仓不变、留痕为空（后续校验口径不论）。
    mustOk(await saveIsoConfig(this, fx.customerId, {
      enabled: true, carrierCode: 'USPS',
      priorityWarehouseIds: [fx.whB, fx.whA],
    }), '恢复 USPS 选仓');
    const de = await submitIsoOrder(this, fx, fx.whB, 1, {
      recipientCountry: 'DE', recipientState: '', recipientCity: 'Berlin',
      recipientAddress: '1 Tor Str', recipientZip: '10115', currency: 'EUR',
    });
    assert.equal(de.order.warehouseId, fx.whB, '非美国订单维持指定仓');
    assert.equal(de.order.routingCarrier ?? null, null, '非美国订单不应有选仓留痕');
    assert.equal(de.order.routingTrace ?? null, null);
  },
);
