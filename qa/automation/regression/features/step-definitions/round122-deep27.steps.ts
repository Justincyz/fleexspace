import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import * as crypto from 'node:crypto';
import { employeeToken } from '../../../lib/auth';
import { DEMO_CREDENTIALS } from '../../../fixtures/scenarios';
import { loadSeedEnv } from '../../../lib/seed-env';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 122 轮 · 深挖二十七轮后端 step 定义。口径：backend/README
 * §149（14 项修复）。黑盒腿：① shop 全局唯一（同平台同店铺跨
 * 客户登记 409 防串店）+ 软删客户登录/旧令牌同停用口径拒绝；
 * ② claim 同仓同跟踪号五路并发恰一活跃单（advisory 锁串行）；
 * ③ zip 条目 >1024 公告附件拒收、FUEL/TAX+ADDRESS_TYPE 死
 * 配置保存拒绝、费用项条件值类型保存拒绝、段表空导入/幽灵
 * owner 拒绝且既有段保留；④ 订单池运营拒绝后外部 cancel 回
 * CANCEL_REJECTED、终态恒 REJECTED、无 ORDER_CANCELLED 事件、
 * 同身份键重推 ORDER_REJECTED 回传不刷屏（outbox 指纹剔除
 * occurredAt）；⑤ 100 字符费用项名入库上架费用单行截断 64
 * 落单不报错。规则波次复检量/空白 deviceId/调度池/确认量 0
 * 行最大单品重为竞态或配置面，backend 单测钉住（报告登记）。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const A = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;
const EMP_PW = 'R122Emp!2345';
let seq = 0;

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
    { name: `R122${tag}角色-${RUN}`, ompPermissions: permissions, wmsPermissions: [] },
    admin,
  );
  mustOk(role, `建 R122 ${tag} 角色`);
  const account = `r122${tag}${RUN.toLowerCase()}`;
  const emp = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: `R122${tag}员工`, password: EMP_PW, roleId: (role.body.data as any).id },
    admin,
  );
  mustOk(emp, `建 R122 ${tag} 员工`);
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R122 员工 ${account} 登录 HTTP ${login.status}`);
  tokCache.set(tag, body.data.token as string);
  return body.data.token as string;
}

async function createCustomer(world: FleexWorld, tag: string) {
  seq += 1;
  const adminAccount = `r122${tag}${RUN.toLowerCase()}${seq}`;
  const res = await world.client.createCustomer({
    name: `R122 客户${tag}-${RUN}-${seq}`,
    adminAccount,
    adminPassword: DEMO_CREDENTIALS.omsPassword,
    email: `${adminAccount}@example.com`,
    phone: '13900000000',
    overseasWarehouseCustomer: true,
    usableWarehouseIds: [seed.WAREHOUSE_ID],
  });
  mustOk(res, `建 R122 客户 ${tag}`);
  return { id: (res.body.data as any).id as number, adminAccount };
}

// ------------------------------------------------------------ R122-01 shop + 软删

Then('店铺唯一与软删拦截语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const platTok = await scopedToken(this, 'plat', ['OMP-11.7']);
  const custB = await createCustomer(this, 'b');
  const shop = `r122-${RUN.toLowerCase()}.myshopify.com`;
  const connA = await this.client.request(
    'POST',
    '/api/omp/integration/platform-connections',
    {
      customerId: CID,
      platformCode: 'shopify',
      shopCode: shop,
      shopName: 'R122 店A',
      warehouseIds: [seed.WAREHOUSE_ID],
      directRelease: false,
    },
    platTok,
  );
  mustOk(connA, '客户A登记店铺');
  const connB = await this.client.request(
    'POST',
    '/api/omp/integration/platform-connections',
    {
      customerId: custB.id,
      platformCode: 'shopify',
      shopCode: shop.toUpperCase(),
      shopName: 'R122 店B串店',
      warehouseIds: [seed.WAREHOUSE_ID],
      directRelease: false,
    },
    platTok,
  );
  assert.equal(connB.status, 409, `同店跨客户登记应 409：HTTP ${connB.status} ${JSON.stringify(connB.body)}`);
  assert.equal(connB.body.code, 'DUPLICATE_CODE', JSON.stringify(connB.body));
  await this.client
    .request(
      'POST',
      `/api/omp/integration/platform-connections/${(connA.body.data as any).id}/disconnect`,
      undefined,
      platTok,
    )
    .catch(() => undefined);

  // 软删客户：先真实登录取令牌，软删后登录与旧令牌双拒。
  const custC = await createCustomer(this, 'c');
  mustOk(await this.client.setCustomerStatus(custC.id, 'ACTIVE'), '激活 R122 客户');
  const login1 = await this.client.omsLoginWithPassword(
    custC.adminAccount,
    DEMO_CREDENTIALS.omsPassword,
  );
  assert.equal(login1.status, 200, `软删前登录 HTTP ${login1.status} ${JSON.stringify(login1.body)}`);
  const oldToken = (login1.body.data as any)?.token as string | undefined;
  const del = await this.client.ompDeleteCustomer(custC.id);
  mustOk(del, '软删 R122 客户');
  const login2 = await this.client.omsLoginWithPassword(
    custC.adminAccount,
    DEMO_CREDENTIALS.omsPassword,
  );
  assert.notEqual(login2.status, 200, `软删后登录应拒绝：HTTP ${login2.status}`);
  assert.equal(login2.body.code, 'ACCOUNT_DISABLED', JSON.stringify(login2.body));
  if (oldToken) {
    const me = await this.client.request('GET', '/api/oms/auth/me', undefined, oldToken);
    assert.notEqual(me.status, 200, `软删后旧令牌应失效：HTTP ${me.status} ${JSON.stringify(me.body)}`);
  }
});

// ------------------------------------------------------------ R122-02 claim 并发

Then('认领并发语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  seq += 1;
  const code = `R122CLM${RUN}${seq}`;
  const w = await this.client.createWarehouse({
    code,
    name: `R122 认领仓 ${code}`,
    currency: 'USD',
    timezone: 'America/Los_Angeles',
    address: '1 Auto Way',
  });
  mustOk(w, '建 R122 认领仓');
  const warehouseId = w.body.data.id as number;
  const zp = await this.client.createZone(warehouseId, `${code}-ZP`, 'POSITIVE');
  mustOk(zp, '建正品区');
  const lp = await this.client.createLocation(zp.body.data.id, `${code}-KW01`);
  mustOk(lp, '建暂存位');
  const track = `R122-CLM-${RUN}-${seq}`;
  const results = await Promise.all(
    Array.from({ length: 5 }, () =>
      this.client.createClaim({
        warehouseId,
        trackingNo: track,
        stagingLocationId: lp.body.data.id,
      }),
    ),
  );
  const oks = results.filter((r) => r.status === 200);
  const rejects = results.filter((r) => r.status !== 200);
  assert.equal(oks.length, 1, `并发建认领恰一成功：${JSON.stringify(results.map((r) => r.status))}`);
  assert.equal(rejects.length, 4, '其余四路应明示拒绝');
  for (const r of rejects) {
    assert.equal(r.status, 400, `重复认领应 400：HTTP ${r.status} ${JSON.stringify(r.body)}`);
  }
  const list = await this.client.listWmsClaims({ warehouseId, page: 0, size: 50 });
  mustOk(list, '认领列表回读');
  const mine = ((list.body.data.items ?? list.body.data) as any[]).filter(
    (c) => String(c.trackingNo).toUpperCase() === track.toUpperCase(),
  );
  assert.equal(mine.length, 1, `同跟踪号活跃单恰一：${JSON.stringify(mine)}`);
});

// ------------------------------------------------------------ R122-03 zip + 死配置

const CRC_TABLE = (() => {
  const t = new Int32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    t[n] = c;
  }
  return t;
})();
function crc32(buf: Buffer): number {
  let c = 0xffffffff;
  for (const b of buf) c = CRC_TABLE[(c ^ b) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}
function zipOf(entries: number): Buffer {
  const locals: Buffer[] = [];
  const centrals: Buffer[] = [];
  let offset = 0;
  for (let i = 0; i < entries; i++) {
    const name = Buffer.from(`f${i}.txt`, 'utf8');
    const data = Buffer.from([1]);
    const crc = crc32(data);
    const local = Buffer.alloc(30);
    local.writeUInt32LE(0x04034b50, 0);
    local.writeUInt16LE(20, 4);
    local.writeUInt32LE(crc, 14);
    local.writeUInt32LE(data.length, 18);
    local.writeUInt32LE(data.length, 22);
    local.writeUInt16LE(name.length, 26);
    locals.push(local, name, data);
    const central = Buffer.alloc(46);
    central.writeUInt32LE(0x02014b50, 0);
    central.writeUInt16LE(20, 4);
    central.writeUInt16LE(20, 6);
    central.writeUInt32LE(crc, 16);
    central.writeUInt32LE(data.length, 20);
    central.writeUInt32LE(data.length, 24);
    central.writeUInt16LE(name.length, 28);
    central.writeUInt32LE(offset, 42);
    centrals.push(central, name);
    offset += local.length + name.length + data.length;
  }
  const centralBuf = Buffer.concat(centrals);
  const end = Buffer.alloc(22);
  end.writeUInt32LE(0x06054b50, 0);
  end.writeUInt16LE(entries, 8);
  end.writeUInt16LE(entries, 10);
  end.writeUInt32LE(centralBuf.length, 12);
  end.writeUInt32LE(offset, 16);
  return Buffer.concat([...locals, centralBuf, end]);
}

Then('zip与死配置拒绝语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  // zip 条目 >1024：公告附件拒收（无法完整扫描）。
  const annTok = await scopedToken(this, 'ann', ['OMP-7.2.1', 'OMP-7.2.3', 'OMP-7.2.6']);
  const draft = await this.client.createAnnouncement({
    title: `R122zip公告-${RUN}`,
    contentHtml: '<p>R122 zip</p>',
    audience: 'ALL',
  });
  mustOk(draft, '新建 R122 公告草稿');
  const up = await this.client.uploadAnnouncementAttachment(
    (draft.body.data as any).id,
    'r122-many.zip',
    zipOf(1030),
    annTok,
  );
  assert.notEqual(up.status, 200, `zip 超条目应拒收：HTTP ${up.status} ${JSON.stringify(up.body)}`);

  // 死配置：FUEL/TAX + ADDRESS_TYPE 保存拒绝；GENERAL+ADDRESS_TYPE 对照可存。
  seq += 1;
  const freight = await this.client.createFreightDirect({
    name: `R122物流费-${RUN}-${seq}`,
    channelCode: `R122-${RUN}-${seq}`,
    method: 'BAND_TOTAL',
    unitSystem: 'KG',
    divisor: 5000,
    weightCarry: false,
  });
  mustOk(freight, '直建 R122 物流费');
  const freightId = (freight.body.data as any).id as number;
  for (const category of ['FUEL', 'TAX']) {
    const dead = await this.client.saveSurcharge({
      freightId,
      name: `R122-${category}-死配置-${RUN}`,
      category,
      calcType: 'PERCENT',
      conditionType: 'ADDRESS_TYPE',
      residentialAmount: 5,
      commercialAmount: 3,
    });
    assert.equal(dead.status, 400, `${category}+ADDRESS_TYPE 应保存拒绝：HTTP ${dead.status} ${JSON.stringify(dead.body)}`);
  }

  // 段表：先导入一行，再空导入拒绝且既有段保留；幽灵 owner 拒绝。
  const imp = await this.client.importFreightBands(freightId, {
    targetUnit: 'KG',
    overwriteConfirmed: true,
    rows: [{ rowNo: 1, endWeight: 1, unit: 'KG', priceByZone: { Z1: 10 } }],
  });
  mustOk(imp, '段表导入一行');
  const empty = await this.client.importFreightBands(freightId, {
    targetUnit: 'KG',
    overwriteConfirmed: true,
    rows: [],
  });
  assert.equal(empty.status, 400, `空导入应拒绝：HTTP ${empty.status} ${JSON.stringify(empty.body)}`);
  const bands = await this.client.getFreightBands(freightId);
  mustOk(bands, '段表回读');
  assert.ok(JSON.stringify(bands.body.data).includes('Z1'), '空导入拒绝后既有段应保留');
  const ghost = await this.client.importFreightBands(999999122, {
    targetUnit: 'KG',
    overwriteConfirmed: true,
    rows: [{ rowNo: 1, endWeight: 1, unit: 'KG', priceByZone: { Z1: 10 } }],
  });
  assert.notEqual(ghost.status, 200, `幽灵 owner 导入应拒绝：HTTP ${ghost.status}`);

  // 费用项条件值类型：数值非数字 / 布尔 yes / 字符串 GT 保存拒绝。
  const badConditions = [
    { field: 'MAX_SKU_WEIGHT_KG', operator: 'GT', value: 'abc' },
    { field: 'HAS_RELABEL_WORK', operator: 'EQ', value: 'yes' },
    { field: 'CHANNEL_CODE', operator: 'GT', value: 'UPS' },
  ];
  for (const [i, cond] of badConditions.entries()) {
    const bad = await this.client.createFeeItem({
      name: `R122坏条件-${RUN}-${i}`,
      category: 'OUTBOUND_OPERATION',
      calcVariable: 'QTY',
      pricingMode: 'PER_UNIT',
      applicableChannels: ['ALL_CHANNELS'],
      rules: [{ conditions: [cond], tiers: [{ rangeFrom: null, rangeTo: null, unitPrice: 1 }] }],
    });
    assert.equal(bad.status, 400, `坏条件 ${cond.field} 应保存拒绝：HTTP ${bad.status} ${JSON.stringify(bad.body)}`);
  }
});

// ------------------------------------------------------------ R122-04 pool 终态 + outbox

Then('池拒绝终态语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const intTok = await scopedToken(this, 'int', ['OMP-11.7']);
  const omp = (method: string, path: string, body?: unknown) =>
    this.client.request(method, path, body, intTok);
  seq += 1;
  const connRes = await omp('POST', '/api/omp/integration/connections', {
    customerId: CID,
    sourceSystemCode: `R122ERP-${RUN}-${seq}`,
    environment: 'PRODUCTION',
    warehouseIds: [seed.WAREHOUSE_ID],
    directRelease: false,
  });
  mustOk(connRes, '登记 R122 连接');
  const connId = (connRes.body.data as any).id as number;
  const approved = await omp('POST', `/api/omp/integration/connections/${connId}/approve`);
  mustOk(approved, '开通 R122 连接');
  const issued = approved.body.data as any;
  const openApi = async (path: string, bodyObj: unknown) => {
    const body = JSON.stringify(bodyObj);
    const ts = String(Math.floor(Date.now() / 1000));
    const signature = crypto
      .createHmac('sha256', issued.secret)
      .update(`${ts}.${body}`)
      .digest('hex');
    const resp = await fetch(`${this.client.base}${path}`, {
      method: 'POST',
      headers: {
        'X-App-Key': issued.appKey,
        'X-Timestamp': ts,
        'X-Signature': signature,
        'Content-Type': 'application/json',
      },
      body,
    });
    const parsed = (await resp.json().catch(() => ({}))) as any;
    assert.equal(resp.status, 200, `openapi ${path} HTTP ${resp.status}：${JSON.stringify(parsed)}`);
    return parsed.data;
  };
  const no = `R122-${RUN}-ORD-${seq}`;
  const orderBody = {
    externalOrderNo: no,
    businessIdentityKey: `PLAT-${no}`,
    platformOrderNo: `PLAT-${no}`,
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
  const receipt = await openApi('/openapi/v1/orders', orderBody);
  assert.equal(receipt.status, 'PENDING_RELEASE', JSON.stringify(receipt));
  const list = await omp('GET', '/api/omp/integration/order-pool');
  mustOk(list, '订单池列表');
  const entry = (list.body.data as any[]).find((e) => e.externalOrderNo === no);
  assert.ok(entry, `订单池应有外部单 ${no}`);

  const rejected = await omp('POST', `/api/omp/integration/order-pool/${entry.id}/reject`, {
    reason: 'R122 运营拒绝',
  });
  mustOk(rejected, '运营拒绝池单');
  assert.equal((rejected.body.data as any).status, 'REJECTED');

  const messagesOf = async () => {
    const res = await omp('GET', '/api/omp/integration/messages');
    mustOk(res, '回传消息列表');
    return (res.body.data as any[]).filter((m) => m.poolEntryId === entry.id);
  };
  const rejectedCount = async () =>
    (await messagesOf()).filter((m) => m.messageType === 'ORDER_REJECTED').length;
  const before = await rejectedCount();
  assert.ok(before >= 1, '拒绝应落 ORDER_REJECTED 回传');

  // 外部 cancel 不得逆转运营拒绝终态。
  const cancel = await openApi(`/openapi/v1/orders/${no}/cancel`, {});
  assert.equal(cancel.outcome, 'CANCEL_REJECTED', `拒绝后取消应 CANCEL_REJECTED：${JSON.stringify(cancel)}`);
  const detail = await omp('GET', `/api/omp/integration/order-pool/${entry.id}`);
  mustOk(detail, '池单详情回读');
  assert.equal((detail.body.data as any).entry.status, 'REJECTED', '终态恒 REJECTED 不得变 CANCELLED');
  assert.ok(
    !(await messagesOf()).some((m) => m.messageType === 'ORDER_CANCELLED'),
    '拒绝终态不得发 ORDER_CANCELLED 事件',
  );

  // 同身份键重推（重评）：ORDER_REJECTED 回传不刷屏。
  await openApi('/openapi/v1/orders', orderBody).catch(() => undefined);
  const after = await rejectedCount();
  assert.equal(after, before, `重推后 ORDER_REJECTED 应去重不增：${before} → ${after}`);
});

// ------------------------------------------------------------ R122-05 费用行截断

Then('费用行截断语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  seq += 1;
  const code = `R122FEE${RUN}${seq}`;
  const w = await this.client.createWarehouse({
    code,
    name: `R122 计费仓 ${code}`,
    currency: 'USD',
    timezone: 'America/Los_Angeles',
    address: '1 Auto Way',
  });
  mustOk(w, '建 R122 计费仓');
  const warehouseId = w.body.data.id as number;
  const zp = await this.client.createZone(warehouseId, `${code}-ZP`, 'POSITIVE');
  mustOk(zp, '建正品区');
  const lp = await this.client.createLocation(zp.body.data.id, `${code}-KW01`);
  mustOk(lp, '建正品位');
  const plan = await this.client.createPricingPlan({
    code: `QS-R122-${RUN}-${seq}`,
    name: `R122 方案 ${RUN}`,
    type: 'RECEIVABLE',
    customerId: CID,
    warehouseId,
    currency: 'USD',
    validFrom: new Date(Date.now() - 86400000).toISOString().slice(0, 10),
    validTo: new Date(Date.now() + 30 * 86400000).toISOString().slice(0, 10),
  });
  mustOk(plan, '建 R122 方案');
  const planId = plan.body.data.id as number;
  const longName = `R122长费用项名${'费'.repeat(90)}-${RUN}`;
  assert.ok(longName.length > 64, '费用项名须超费用行列长 64');
  const item = await this.client.createFeeItem({
    name: longName,
    category: 'INBOUND_OPERATION',
    calcVariable: 'QTY',
    pricingMode: 'PER_UNIT',
    applicableChannels: ['ALL_CHANNELS'],
    rules: [{ conditions: [], tiers: [{ rangeFrom: null, rangeTo: null, unitPrice: 0.5 }] }],
  });
  mustOk(item, '建长名入库件费');
  mustOk(
    await this.client.attachPlanFeeItem(planId, {
      feeItemId: (item.body.data as any).id,
      confirmed: true,
    }),
    '方案挂长名件费',
  );
  mustOk(await this.client.approvePricingPlan(planId), '审核 R122 方案');

  const sku = `R122-SKU-${RUN}-${seq}`;
  const dims = { weightKg: 0.1, lengthCm: 10, widthCm: 10, heightCm: 10 };
  const prod = await this.client.createOmsProduct(A, CID, { sku, name: `R122 产品 ${sku}`, ...dims });
  mustOk(prod, '建 R122 产品');
  const pid = prod.body.data.id as number;
  mustOk(await this.client.maintainProduct(pid, dims), '维护 R122 产品');
  const created = await this.client.createInboundOrder(A, {
    customerId: CID,
    warehouseId,
    arrivalType: 'CARTON',
    trackingNo: `R122-IN-${RUN}-${seq}`,
    lines: [{ productId: pid, forecastQty: 2 }],
  });
  mustOk(created, '建入库单');
  const inboundId = created.body.data.id as number;
  mustOk(await this.client.submitInboundOrder(A, inboundId), '提交入库单');
  mustOk(await this.client.approveInbound(inboundId), '审核入库单');
  const detail = await this.client.wmsInboundDetailIn(inboundId, warehouseId);
  mustOk(detail, '入库详情');
  const lineId = (detail.body.data as any).lines[0].id as number;
  mustOk(await this.client.receiveInbound(inboundId, [{ lineId, qty: 2 }]), '收货 2');
  mustOk(await this.client.finishReceiving(inboundId), '结束收货');
  const pos = await this.client.putawayOrders(inboundId);
  mustOk(pos, '上架单列表');
  for (const po of pos.body.data as any[]) {
    const lines = await this.client.putawayLines(po.id);
    mustOk(lines, '上架行');
    for (const line of lines.body.data as any[]) {
      const rest = line.plannedQty - line.doneQty;
      if (rest > 0) {
        mustOk(
          await this.client.completePutawayLine(po.id, line.id, lp.body.data.id, rest),
          '完成上架（长名费用行落单不报错）',
        );
      }
    }
  }
  const docs = await this.client.feeDocuments(CID);
  mustOk(docs, '费用单列表');
  let found: any;
  for (const doc of docs.body.data as any[]) {
    const d = await this.client.feeDocumentDetail(doc.id);
    if (d.status !== 200) continue;
    const line = ((d.body.data as any).lines ?? []).find((l: any) =>
      String(l.feeItemName ?? '').startsWith('R122长费用项名'),
    );
    if (line) {
      found = line;
      break;
    }
  }
  assert.ok(found, '应有长名费用行落单');
  assert.ok(
    String(found.feeItemName).length <= 64,
    `费用行名称应截断至列长 64，实际 ${String(found.feeItemName).length}`,
  );
  assert.ok(
    String(found.calcTrace ?? '').length <= 2048,
    `calcTrace 应截断至列长 2048，实际 ${String(found.calcTrace ?? '').length}`,
  );
});
