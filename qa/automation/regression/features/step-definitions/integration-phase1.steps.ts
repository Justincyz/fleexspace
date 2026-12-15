import { When, Then, Before, After, AfterAll } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import * as crypto from 'node:crypto';
import * as http from 'node:http';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 56 轮 · 外部对接一期 ERP 推单通用管道全链 step 定义。
 * 依据：D0015 五项定案 + P0015 + 架构设计 §1.5/§2 + 契约
 * integration v1.0.0 / OMP v1.0.28 + backend/README §78/§79，
 * 断言独立复写。对接管理主体 = 经 REST 建的具 OMP-11.7 权限
 * 员工（qaauto 无此节点，服务端真校验——同第 55 轮身份造景
 * 先例）。回调替身为本机 HTTP 接收器（后端回调传输无 https
 * 强制；与企微 webhook 假端点分开，不冒充真实对方系统），
 * 回应码可切换（200 送达 / 400 不可重试类死信），签名头按
 * 契约口径复算校验。隔离：来源编码/外部单号/身份键/SKU 全带
 * RUN+序号唯一后缀；连接无删除路径，After 停用至终态。
 * dispatch 为租户级冲刷，计数不断言绝对值，只断言本场景
 * 消息状态跃迁与替身实际收到内容（相对口径）。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const EMP_PW = 'R56Emp!2345';
const STUB_PORT = Number(process.env.FLEEX_QA_CALLBACK_STUB_PORT ?? 18444);
const STUB_URL = `http://127.0.0.1:${STUB_PORT}/hook`;

let seq = 0;

// ------------------------------------------------------------ 回调替身

interface StubHit {
  headers: http.IncomingHttpHeaders;
  body: string;
}
const stubHits: StubHit[] = [];
let stubStatus = 200;
let stubServer: http.Server | undefined;

async function ensureStub(): Promise<void> {
  if (stubServer) return;
  stubServer = http.createServer((req, res) => {
    let data = '';
    req.on('data', (c) => (data += c));
    req.on('end', () => {
      stubHits.push({ headers: req.headers, body: data });
      res.writeHead(stubStatus, { 'Content-Type': 'application/json' });
      res.end('{}');
    });
  });
  await new Promise<void>((resolve, reject) => {
    stubServer!.once('error', reject);
    stubServer!.listen(STUB_PORT, '127.0.0.1', () => resolve());
  });
}

Before({ tags: '@integration-phase1' }, async function () {
  await ensureStub();
  stubHits.length = 0;
  stubStatus = 200;
});

// 替身服务器不关会吊住 cucumber 进程事件循环（首跑实证：汇总已出
// 进程不退），全套结束统一关闭。
AfterAll(async function () {
  if (stubServer) {
    const s = stubServer;
    stubServer = undefined;
    await new Promise<void>((resolve) => s.close(() => resolve()));
  }
});

After({ tags: '@integration-phase1' }, async function (this: FleexWorld) {
  // 连接无删除路径：一律停用至终态（已停用/待审核停用均合法，失败忽略）。
  if (this.r56Token) {
    for (const conn of Object.values(this.r56Conns)) {
      await this.client
        .request('POST', `/api/omp/integration/connections/${conn.id}/disable`, undefined, this.r56Token)
        .catch(() => undefined);
    }
  }
  stubStatus = 200;
});

// ------------------------------------------------------------ 权限员工造景

async function intToken(world: FleexWorld): Promise<string> {
  if (world.r56Token) return world.r56Token;
  seq += 1;
  const admin = await employeeToken();
  const roleRes = await world.client.request(
    'POST',
    '/api/omp/roles',
    { name: `R56对接角色-${RUN}-${seq}`, ompPermissions: ['OMP-11.7'], wmsPermissions: [] },
    admin,
  );
  mustOk(roleRes, '建 R56 对接角色');
  const account = `r56int${RUN.toLowerCase()}${seq}`;
  const empRes = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: 'R56对接员工', password: EMP_PW, roleId: (roleRes.body.data as any).id },
    admin,
  );
  mustOk(empRes, '建 R56 对接员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R56 员工登录 HTTP ${login.status} ${JSON.stringify(body)}`);
  world.r56Token = body.data.token as string;
  return world.r56Token;
}

async function omp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await intToken(world));
}

// ------------------------------------------------------------ 连接造景

async function createConnection(
  world: FleexWorld,
  alias: string,
  opts: { directRelease?: boolean; callbackUrl?: string } = {},
): Promise<void> {
  seq += 1;
  const source = `R56ERP-${RUN}-${alias}-${seq}`;
  const res = await omp(world, 'POST', '/api/omp/integration/connections', {
    customerId: seed.CUSTOMER_ID,
    sourceSystemCode: source,
    environment: 'PRODUCTION',
    warehouseIds: [seed.WAREHOUSE_ID],
    directRelease: opts.directRelease ?? false,
    ...(opts.callbackUrl ? { callbackUrl: opts.callbackUrl } : {}),
  });
  mustOk(res, `登记连接 ${alias}`);
  const view = res.body.data as any;
  world.r56Conns[alias] = { id: view.id, source };
  world.r56Attempt = res;
}

async function approveConnection(world: FleexWorld, alias: string): Promise<void> {
  const conn = world.r56Conns[alias];
  assert.ok(conn, `连接 ${alias} 未登记`);
  const res = await omp(world, 'POST', `/api/omp/integration/connections/${conn.id}/approve`);
  mustOk(res, `审核开通连接 ${alias}`);
  const issued = res.body.data as any;
  conn.appKey = issued.appKey;
  conn.secret = issued.secret;
  conn.callbackSecret = issued.callbackSecret;
  world.r56Attempt = res;
}

// ------------------------------------------------------------ 推单面

function sign(secret: string, ts: string, body: string): string {
  return crypto.createHmac('sha256', secret).update(`${ts}.${body}`).digest('hex');
}

async function openApi(
  world: FleexWorld,
  alias: string,
  method: string,
  path: string,
  bodyObj?: unknown,
  opts: { secretOverride?: string; signatureOverride?: string } = {},
) {
  const conn = world.r56Conns[alias];
  assert.ok(conn?.appKey && conn?.secret, `连接 ${alias} 未开通无凭证`);
  const body = bodyObj === undefined ? '' : JSON.stringify(bodyObj);
  const ts = String(Math.floor(Date.now() / 1000));
  const resp = await fetch(`${world.client.base}${path}`, {
    method,
    headers: {
      'X-App-Key': conn.appKey,
      'X-Timestamp': ts,
      'X-Signature': opts.signatureOverride ?? sign(opts.secretOverride ?? conn.secret, ts, body),
      ...(body ? { 'Content-Type': 'application/json' } : {}),
    },
    body: body || undefined,
  });
  const text = await resp.text();
  let parsed: any;
  try {
    parsed = JSON.parse(text);
  } catch {
    parsed = { message: text };
  }
  return { status: resp.status, body: parsed };
}

function extNo(alias: string): string {
  return `R56-${RUN}-${alias}`;
}

function orderBody(alias: string, qty: number, extra: Record<string, unknown> = {}) {
  return {
    externalOrderNo: extNo(alias),
    businessIdentityKey: `PLAT-${RUN}-${alias}`,
    platformOrderNo: `PLAT-${RUN}-${alias}`,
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
    lines: [{ externalSku: 'DEV-SKU-001', qty }],
    ...extra,
  };
}

async function pushOrder(world: FleexWorld, connAlias: string, orderAlias: string, bodyObj: unknown) {
  const res = await openApi(world, connAlias, 'POST', '/openapi/v1/orders', bodyObj);
  assert.equal(res.status, 200, `推单 ${orderAlias} HTTP ${res.status}：${JSON.stringify(res.body)}`);
  world.r56Receipt = res.body.data;
  if (res.body.data?.poolDocNo) {
    world.r56Pools[orderAlias] = { docNo: res.body.data.poolDocNo };
  }
  return res.body.data;
}

async function poolEntry(world: FleexWorld, orderAlias: string): Promise<any> {
  const res = await omp(world, 'GET', '/api/omp/integration/order-pool');
  mustOk(res, '订单池列表');
  const entry = (res.body.data as any[]).find((e) => e.externalOrderNo === extNo(orderAlias));
  assert.ok(entry, `订单池应有外部单 ${extNo(orderAlias)}`);
  world.r56Pools[orderAlias] = { id: entry.id, docNo: entry.docNo };
  return entry;
}

async function poolAction(world: FleexWorld, orderAlias: string, action: string, body?: unknown) {
  const entry = await poolEntry(world, orderAlias);
  const res = await omp(
    world,
    'POST',
    `/api/omp/integration/order-pool/${entry.id}/${action}`,
    body,
  );
  world.r56Attempt = res;
  return res;
}

async function exceptionsOf(world: FleexWorld, status: string): Promise<any[]> {
  const res = await omp(world, 'GET', `/api/omp/integration/exceptions?status=${status}`);
  mustOk(res, `接口异常列表 ${status}`);
  return res.body.data as any[];
}

async function messagesOf(world: FleexWorld, connAlias: string): Promise<any[]> {
  const res = await omp(world, 'GET', '/api/omp/integration/messages');
  mustOk(res, '回传消息列表');
  return (res.body.data as any[]).filter((m) => m.connectionId === world.r56Conns[connAlias].id);
}

// ------------------------------------------------------------ 连接步骤

When('登记对接连接 {string}（回调替身端点）', async function (this: FleexWorld, alias: string) {
  await createConnection(this, alias, { callbackUrl: STUB_URL });
});

When('登记并开通对接连接 {string}（回调替身端点）', async function (this: FleexWorld, alias: string) {
  await createConnection(this, alias, { callbackUrl: STUB_URL });
  await approveConnection(this, alias);
});

When('登记并开通对接连接 {string}（无回调端点）', async function (this: FleexWorld, alias: string) {
  await createConnection(this, alias);
  await approveConnection(this, alias);
});

When('登记并开通直通对接连接 {string}', async function (this: FleexWorld, alias: string) {
  await createConnection(this, alias, { directRelease: true });
  await approveConnection(this, alias);
});

Then('连接 {string} 为待审核且未签发凭证', async function (this: FleexWorld, alias: string) {
  const view = this.r56Attempt!.body.data as any;
  assert.equal(view.status, 'PENDING_REVIEW', `登记回读状态 ${view.status}`);
  assert.ok(!view.appKey, '待审核不应签发 AppKey');
  assert.ok(!('secret' in view), '登记回读不应含 secret 字段');
  assert.equal(view.sourceSystemCode, this.r56Conns[alias].source);
});

When('审核开通连接 {string}', async function (this: FleexWorld, alias: string) {
  await approveConnection(this, alias);
});

Then(
  '连接 {string} 已开通且凭证仅回执一次、列表不回显密钥',
  async function (this: FleexWorld, alias: string) {
    const issued = this.r56Attempt!.body.data as any;
    assert.equal(issued.connection.status, 'ACTIVE');
    assert.ok(issued.appKey && issued.secret && issued.callbackSecret, '开通回执应含三件凭证');
    const res = await omp(this, 'GET', '/api/omp/integration/connections');
    mustOk(res, '连接列表');
    const raw = JSON.stringify(res.body.data);
    assert.ok(raw.includes(issued.appKey), '列表应含 AppKey');
    assert.ok(!raw.includes(issued.secret), '列表不得回显 secret');
    assert.ok(!raw.includes(issued.callbackSecret), '列表不得回显 callbackSecret');
    const mine = (res.body.data as any[]).find((c) => c.id === this.r56Conns[alias].id);
    assert.equal(mine.status, 'ACTIVE');
    assert.deepEqual(mine.warehouseIds, [seed.WAREHOUSE_ID]);
  },
);

When('暂停连接 {string}', async function (this: FleexWorld, alias: string) {
  const res = await omp(this, 'POST', `/api/omp/integration/connections/${this.r56Conns[alias].id}/suspend`);
  mustOk(res, `暂停连接 ${alias}`);
  assert.equal((res.body.data as any).status, 'SUSPENDED');
});

When('恢复连接 {string}', async function (this: FleexWorld, alias: string) {
  const res = await omp(this, 'POST', `/api/omp/integration/connections/${this.r56Conns[alias].id}/activate`);
  mustOk(res, `恢复连接 ${alias}`);
  assert.equal((res.body.data as any).status, 'ACTIVE');
});

When('停用连接 {string}', async function (this: FleexWorld, alias: string) {
  const res = await omp(this, 'POST', `/api/omp/integration/connections/${this.r56Conns[alias].id}/disable`);
  mustOk(res, `停用连接 ${alias}`);
  assert.equal((res.body.data as any).status, 'DISABLED');
});

When('轮换连接 {string} 凭证', async function (this: FleexWorld, alias: string) {
  const conn = this.r56Conns[alias];
  (conn as any).oldSecret = conn.secret;
  const res = await omp(this, 'POST', `/api/omp/integration/connections/${conn.id}/rotate-secret`);
  mustOk(res, `轮换连接 ${alias} 凭证`);
  const issued = res.body.data as any;
  assert.equal(issued.appKey, conn.appKey, '轮换 AppKey 不变');
  assert.notEqual(issued.secret, (conn as any).oldSecret, '轮换后 secret 应变更');
  conn.secret = issued.secret;
  conn.callbackSecret = issued.callbackSecret;
});

Then('连接 {string} 存量池单仍可查', async function (this: FleexWorld, alias: string) {
  const entry = await poolEntry(this, '命1');
  assert.equal(entry.connectionId, this.r56Conns[alias].id);
  assert.equal(entry.status, 'PENDING_RELEASE', '停用后存量池单状态照常可查');
});

// ------------------------------------------------------------ 推单步骤

When(
  '向连接 {string} 签名推单 {string} 数量 {int}',
  async function (this: FleexWorld, connAlias: string, orderAlias: string, qty: number) {
    await pushOrder(this, connAlias, orderAlias, orderBody(orderAlias, qty));
  },
);

When(
  '尝试向连接 {string} 签名推单 {string}',
  async function (this: FleexWorld, connAlias: string, orderAlias: string) {
    this.r56Attempt = await openApi(this, connAlias, 'POST', '/openapi/v1/orders', orderBody(orderAlias, 1));
  },
);

When(
  '以错误签名向连接 {string} 推单 {string}',
  async function (this: FleexWorld, connAlias: string, orderAlias: string) {
    this.r56Attempt = await openApi(this, connAlias, 'POST', '/openapi/v1/orders', orderBody(orderAlias, 1), {
      signatureOverride: 'deadbeef',
    });
  },
);

When(
  '尝试以旧密钥向连接 {string} 推单 {string}',
  async function (this: FleexWorld, connAlias: string, orderAlias: string) {
    const oldSecret = (this.r56Conns[connAlias] as any).oldSecret as string;
    assert.ok(oldSecret, '应先轮换凭证留旧密钥');
    this.r56Attempt = await openApi(this, connAlias, 'POST', '/openapi/v1/orders', orderBody(orderAlias, 1), {
      secretOverride: oldSecret,
    });
  },
);

When(
  '向连接 {string} 以相同业务身份键推单 {string}',
  async function (this: FleexWorld, connAlias: string, orderAlias: string) {
    // 身份键与「单1」相同、外部单号不同：跨连接双通道同单去重（定案⑤）。
    const body = orderBody(orderAlias, 1, {
      businessIdentityKey: `PLAT-${RUN}-单1`,
      platformOrderNo: `PLAT-${RUN}-单1`,
    });
    await pushOrder(this, connAlias, orderAlias, body);
  },
);

When(
  '向连接 {string} 推缺业务身份键的单 {string}',
  async function (this: FleexWorld, connAlias: string, orderAlias: string) {
    const body: Record<string, unknown> = { ...orderBody(orderAlias, 1) };
    delete body.businessIdentityKey;
    await pushOrder(this, connAlias, orderAlias, body);
  },
);

When(
  '向连接 {string} 推未知 SKU 单 {string}',
  async function (this: FleexWorld, connAlias: string, orderAlias: string) {
    seq += 1;
    const sku = `R56-NEW-${RUN}-${seq}`;
    this.r56NewSku = sku;
    const body = orderBody(orderAlias, 1, {
      lines: [
        {
          externalSku: sku,
          qty: 1,
          declaredName: 'R56新品',
          declaredLengthCm: 10,
          declaredWidthCm: 10,
          declaredHeightCm: 10,
          declaredWeightKg: 0.5,
        },
      ],
    });
    await pushOrder(this, connAlias, orderAlias, body);
    const entry = await poolEntry(this, orderAlias);
    const detail = await omp(this, 'GET', `/api/omp/integration/order-pool/${entry.id}`);
    mustOk(detail, '池单详情');
    this.r56NewProductId = (detail.body.data as any).lines[0].productId;
    assert.ok(this.r56NewProductId, '未知 SKU 应自动建档并回填 productId');
  },
);

Then('推单回执为已接单进池待放行', function (this: FleexWorld) {
  assert.equal(this.r56Receipt.outcome, 'ACCEPTED', JSON.stringify(this.r56Receipt));
  assert.equal(this.r56Receipt.status, 'PENDING_RELEASE');
  assert.ok(String(this.r56Receipt.poolDocNo).startsWith('POOL'));
  assert.equal(this.r56Receipt.duplicate, false);
});

Then('推单回执为重复返回原池单', function (this: FleexWorld) {
  assert.equal(this.r56Receipt.outcome, 'DUPLICATE', JSON.stringify(this.r56Receipt));
  assert.equal(this.r56Receipt.duplicate, true);
  assert.equal(this.r56Receipt.poolDocNo, this.r56Pools['单1'].docNo);
});

Then('推单回执为内容冲突不覆盖原单', async function (this: FleexWorld) {
  assert.equal(this.r56Receipt.outcome, 'DUPLICATE_CONFLICT', JSON.stringify(this.r56Receipt));
  const entry = await poolEntry(this, '单1');
  assert.equal(entry.docNo, this.r56Pools['单1'].docNo);
  const detail = await omp(this, 'GET', `/api/omp/integration/order-pool/${entry.id}`);
  assert.equal((detail.body.data as any).lines[0].qty, 1, '冲突重推不得覆盖原单数量');
});

Then('推单回执为跨连接身份键去重冲突且指向原池单', function (this: FleexWorld) {
  assert.equal(this.r56Receipt.outcome, 'DUPLICATE_CONFLICT', JSON.stringify(this.r56Receipt));
  assert.equal(this.r56Receipt.poolDocNo, this.r56Pools['单1'].docNo);
});

Then('推单回执为结构化拒绝且错误含业务身份键', function (this: FleexWorld) {
  assert.equal(this.r56Receipt.outcome, 'REJECTED', JSON.stringify(this.r56Receipt));
  assert.ok(
    (this.r56Receipt.errors as string[]).some((e) => e.includes('businessIdentityKey')),
    `errors 应含 businessIdentityKey：${JSON.stringify(this.r56Receipt.errors)}`,
  );
});

Then('推单回执为直通自动放行已建出库单', function (this: FleexWorld) {
  assert.equal(this.r56Receipt.status, 'RELEASED', JSON.stringify(this.r56Receipt));
  assert.ok(String(this.r56Receipt.outboundDocNo).startsWith('OBS'));
});

Then('推单回执为挂起待 SKU 审核', function (this: FleexWorld) {
  assert.equal(this.r56Receipt.outcome, 'ACCEPTED_HELD', JSON.stringify(this.r56Receipt));
  assert.equal(this.r56Receipt.status, 'HELD_SKU_REVIEW');
});

Then('推单回执为取消拒绝明示走截单', function (this: FleexWorld) {
  assert.equal(this.r56Receipt.outcome, 'CANCEL_REJECTED', JSON.stringify(this.r56Receipt));
});

Then('对接尝试被以 {int} 拒绝', function (this: FleexWorld, status: number) {
  assert.equal(
    this.r56Attempt!.status,
    status,
    `期望 HTTP ${status}，实际 ${this.r56Attempt!.status}：${JSON.stringify(this.r56Attempt!.body)}`,
  );
});

// ------------------------------------------------------------ 订单池步骤

When('运营放行池单 {string}', async function (this: FleexWorld, orderAlias: string) {
  const res = await poolAction(this, orderAlias, 'release');
  mustOk(res, `放行池单 ${orderAlias}`);
});

When('尝试运营放行池单 {string}', async function (this: FleexWorld, orderAlias: string) {
  await poolAction(this, orderAlias, 'release');
});

Then(
  '池单 {string} 已放行且出库单号已回填',
  async function (this: FleexWorld, orderAlias: string) {
    const entry = await poolEntry(this, orderAlias);
    assert.equal(entry.status, 'RELEASED');
    assert.ok(String(entry.outboundDocNo).startsWith('OBS'), `出库单号 ${entry.outboundDocNo}`);
  },
);

When(
  '运营拒绝池单 {string} 原因 {string}',
  async function (this: FleexWorld, orderAlias: string, reason: string) {
    const res = await poolAction(this, orderAlias, 'reject', { reason });
    mustOk(res, `拒绝池单 ${orderAlias}`);
  },
);

When('尝试运营拒绝池单 {string} 原因 {string}', async function (this: FleexWorld, orderAlias: string, reason: string) {
  await poolAction(this, orderAlias, 'reject', { reason });
});

When('尝试以空原因拒绝池单 {string}', async function (this: FleexWorld, orderAlias: string) {
  await poolAction(this, orderAlias, 'reject', { reason: '  ' });
});

Then(
  '池单 {string} 已拒绝且原因带运营拒绝前缀',
  async function (this: FleexWorld, orderAlias: string) {
    const entry = await poolEntry(this, orderAlias);
    assert.equal(entry.status, 'REJECTED');
    assert.ok(
      String(entry.holdReason).startsWith('运营拒绝: '),
      `holdReason 应带运营拒绝前缀：${entry.holdReason}`,
    );
  },
);

Then(
  '池单 {string} 已拒绝且名下开放异常随单出清',
  async function (this: FleexWorld, orderAlias: string) {
    const entry = await poolEntry(this, orderAlias);
    assert.equal(entry.status, 'REJECTED');
    const open = await exceptionsOf(this, 'OPEN');
    assert.ok(
      !open.some((e) => e.poolEntryId === entry.id),
      `拒绝后名下 OPEN 异常应随单出清：${JSON.stringify(open.filter((e) => e.poolEntryId === entry.id))}`,
    );
    const resolved = await exceptionsOf(this, 'RESOLVED');
    assert.ok(
      resolved.some(
        (e) => e.poolEntryId === entry.id && String(e.resolution).includes('订单池运营拒绝出清'),
      ),
      '出清留痕应含订单池运营拒绝出清',
    );
  },
);

// ------------------------------------------------------------ SKU 审核解除

When('审核通过自动建档产品并入库上架 {int} 件', async function (this: FleexWorld, qty: number) {
  assert.ok(this.r56NewProductId, '应先推未知 SKU 单建档');
  const admin = await employeeToken();
  const approve = await this.client.request(
    'POST',
    `/api/omp/products/${this.r56NewProductId}/approve`,
    undefined,
    admin,
  );
  mustOk(approve, '审核通过自动建档产品');
  // 自动建档产品申报轨有值、实测轨待维护：收货前须完成 WMS 新品维护
  // （NEW_PRODUCT_MAINTENANCE_REQUIRED 阻塞收货，同 wp03 造数口径）。
  const maintain = await this.client.maintainProduct(this.r56NewProductId, {
    lengthCm: 10,
    widthCm: 10,
    heightCm: 10,
    weightKg: 0.5,
  });
  mustOk(maintain, '自动建档产品新品维护');
  // 入库链上架（预报→提交→审核→收货→结束→上架种子正品库位，同 wp03 口径）。
  const account = seed.OMS_ACCOUNT;
  const created = await this.client.createInboundOrder(account, {
    customerId: seed.CUSTOMER_ID,
    warehouseId: seed.WAREHOUSE_ID,
    arrivalType: 'CARTON',
    trackingNo: `R56-IN-${RUN}-${Date.now()}`,
    lines: [{ productId: this.r56NewProductId, forecastQty: qty }],
  });
  mustOk(created, '建入库预报单');
  const inboundId = (created.body.data as any).id as number;
  mustOk(await this.client.submitInboundOrder(account, inboundId), '提交入库单');
  mustOk(await this.client.approveInbound(inboundId), '审核入库单');
  const detail = await this.client.wmsInboundDetailIn(inboundId, seed.WAREHOUSE_ID);
  mustOk(detail, '入库详情');
  const lineId = (detail.body.data as any).lines[0].id as number;
  mustOk(await this.client.receiveInbound(inboundId, [{ lineId, qty }]), '收货');
  mustOk(await this.client.finishReceiving(inboundId), '结束收货');
  const locationId = await this.client.seedPositiveLocationId();
  const pos = await this.client.putawayOrders(inboundId);
  mustOk(pos, '上架单列表');
  for (const po of pos.body.data as any[]) {
    const lines = await this.client.putawayLines(po.id);
    mustOk(lines, '上架行列表');
    for (const line of lines.body.data as any[]) {
      const rest = line.plannedQty - line.doneQty;
      if (rest > 0) {
        mustOk(await this.client.completePutawayLine(po.id, line.id, locationId, rest), '完成上架');
      }
    }
  }
});

// ------------------------------------------------------------ 异常队列步骤

Then(
  '接口异常队列有该池单的 SKU 待审核落点',
  async function (this: FleexWorld) {
    const entry = await poolEntry(this, '挂1');
    const open = await exceptionsOf(this, 'OPEN');
    const hit = open.find((e) => e.poolEntryId === entry.id && e.type === 'SKU_PENDING_REVIEW');
    assert.ok(hit, `异常队列应有 SKU_PENDING_REVIEW 落点：${JSON.stringify(open)}`);
    assert.ok(hit.ownerAccount, '异常落点须绑责任人');
    (this as any).r56SkuExceptionId = hit.id;
  },
);

When('出清该池单的 SKU 待审核异常', async function (this: FleexWorld) {
  const id = (this as any).r56SkuExceptionId as number;
  assert.ok(id, '应先定位 SKU 待审核异常');
  const res = await omp(this, 'POST', `/api/omp/integration/exceptions/${id}/resolve`, {
    resolution: 'SKU 已审核上架，挂起解除',
  });
  mustOk(res, '出清 SKU 待审核异常');
  this.r56Attempt = res;
});

Then('该异常已出清留痕且重复出清回 409', async function (this: FleexWorld) {
  const view = this.r56Attempt!.body.data as any;
  assert.equal(view.status, 'RESOLVED');
  assert.ok(String(view.resolution).includes('SKU 已审核上架'));
  assert.ok(view.resolvedBy && view.resolvedAt, '出清须留痕责任人与时间');
  const again = await omp(this, 'POST', `/api/omp/integration/exceptions/${view.id}/resolve`, {
    resolution: '重复出清',
  });
  assert.equal(again.status, 409, `重复出清应 409：${JSON.stringify(again.body)}`);
});

// ------------------------------------------------------------ 回查/库存/取消

Then(
  '连接 {string} 状态回查 {string} 为已放行仓库处理中',
  async function (this: FleexWorld, connAlias: string, orderAlias: string) {
    const res = await openApi(this, connAlias, 'GET', `/openapi/v1/orders/${extNo(orderAlias)}`);
    assert.equal(res.status, 200, `状态回查 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    assert.equal(res.body.data.poolStatus, 'RELEASED');
    assert.equal(res.body.data.outboundOmsStatus, 'WAREHOUSE_PROCESSING');
    assert.ok(String(res.body.data.outboundDocNo).startsWith('OBS'));
  },
);

Then(
  '连接 {string} 状态回查 {string} 为待放行',
  async function (this: FleexWorld, connAlias: string, orderAlias: string) {
    const res = await openApi(this, connAlias, 'GET', `/openapi/v1/orders/${extNo(orderAlias)}`);
    assert.equal(res.status, 200, `状态回查 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    assert.equal(res.body.data.poolStatus, 'PENDING_RELEASE');
  },
);

Then('连接 {string} 库存查询种子 SKU 正品可用口径落值', async function (this: FleexWorld, connAlias: string) {
  const res = await openApi(
    this,
    connAlias,
    'GET',
    `/openapi/v1/inventory?warehouseCode=DEVWH01&skus=${encodeURIComponent('DEV-SKU-001')}`,
  );
  assert.equal(res.status, 200, `库存查询 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  const view = (res.body.data as any[])[0];
  assert.equal(view.caliber, 'POSITIVE_AVAILABLE');
  assert.equal(view.systemSku, 'DEV-SKU-001');
  assert.ok(view.positiveLocked >= 1, `放行锁定后正品锁定应 ≥1：${JSON.stringify(view)}`);
  assert.equal(view.positiveTotal, view.positiveAvailable + view.positiveLocked);
  assert.ok(view.dataTime, '库存视图须标注数据时间');
});

When(
  '连接 {string} 取消已提交单 {string}',
  async function (this: FleexWorld, connAlias: string, orderAlias: string) {
    const res = await openApi(this, connAlias, 'POST', `/openapi/v1/orders/${extNo(orderAlias)}/cancel`);
    assert.equal(res.status, 200, `取消 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    this.r56Receipt = res.body.data;
  },
);

// ------------------------------------------------------------ 回传/降级/死信

When('运营冲刷回传消息', async function (this: FleexWorld) {
  const res = await omp(this, 'POST', '/api/omp/integration/dispatch');
  mustOk(res, '冲刷回传消息');
  this.r56Dispatch = res.body.data;
});

function assertStubEvent(eventType: string, connSecret?: string): StubHit {
  const hit = stubHits.find((h) => h.headers['x-event-type'] === eventType);
  assert.ok(
    hit,
    `回调替身应收到 ${eventType}，实际事件：${stubHits.map((h) => h.headers['x-event-type']).join(',')}`,
  );
  assert.ok(hit.body.includes(eventType), `回调载荷应含事件类型 ${eventType}`);
  if (connSecret) {
    const ts = String(hit.headers['x-timestamp']);
    assert.equal(
      hit.headers['x-signature'],
      sign(connSecret, ts, hit.body),
      '回调签名应按契约口径可验',
    );
  }
  return hit;
}

Then('回调替身收到接单与放行事件且签名可验', function (this: FleexWorld) {
  const secret = this.r56Conns['甲'].callbackSecret;
  assertStubEvent('ORDER_ACCEPTED_TO_POOL', secret);
  assertStubEvent('ORDER_RELEASED', secret);
});

Then('回调替身收到拒绝事件且含拒绝原因', function (this: FleexWorld) {
  const hit = assertStubEvent('ORDER_REJECTED', this.r56Conns['拒'].callbackSecret);
  assert.ok(hit.body.includes('地址不完整'), `拒绝回传载荷应含拒绝原因：${hit.body}`);
});

Then('回传消息停在等待回调端点且不伪造送达', async function (this: FleexWorld) {
  const msgs = await messagesOf(this, '降');
  const hit = msgs.find((m) => m.externalRef === extNo('降1'));
  assert.ok(hit, '应有降1 回传消息');
  assert.equal(hit.status, 'WAITING_ENDPOINT');
  assert.ok(!hit.sentAt, '等待端点消息不得伪造送达时间');
  assert.equal(stubHits.length, 0, '无端点时替身不应收到任何回调');
});

When('为连接 {string} 配置回调替身端点且替身回 400', async function (this: FleexWorld, alias: string) {
  stubStatus = 400;
  const res = await omp(this, 'PUT', `/api/omp/integration/connections/${this.r56Conns[alias].id}`, {
    callbackUrl: STUB_URL,
  });
  mustOk(res, `为连接 ${alias} 配置回调端点`);
});

Then('回传消息进死信且异常队列有死信落点', async function (this: FleexWorld) {
  const msgs = await messagesOf(this, '降');
  const dead = msgs.find((m) => m.externalRef === extNo('降1') && m.status === 'DEAD_LETTER');
  assert.ok(dead, `消息应进死信：${JSON.stringify(msgs)}`);
  assert.ok(dead.ownerAccount, '死信须绑责任人');
  assert.ok(String(dead.lastError).includes('400'), `死信原因应含对方 400：${dead.lastError}`);
  this.r56DeadMsgId = dead.id;
  const open = await exceptionsOf(this, 'OPEN');
  assert.ok(
    open.some((e) => e.type === 'DEAD_LETTER' && e.connectionId === this.r56Conns['降'].id),
    '异常队列应有死信落点',
  );
});

When('替身恢复回 200 并重放死信消息', async function (this: FleexWorld) {
  stubStatus = 200;
  assert.ok(this.r56DeadMsgId, '应先定位死信消息');
  const res = await omp(this, 'POST', `/api/omp/integration/messages/${this.r56DeadMsgId}/replay`);
  mustOk(res, '重放死信消息');
});

Then('回调替身收到接单事件且死信消息已送达', async function (this: FleexWorld) {
  assertStubEvent('ORDER_ACCEPTED_TO_POOL', this.r56Conns['降'].callbackSecret);
  const msgs = await messagesOf(this, '降');
  const hit = msgs.find((m) => m.id === this.r56DeadMsgId);
  assert.equal(hit.status, 'SENT');
  assert.ok(hit.sentAt, '送达消息须有送达时间');
});

// ------------------------------------------------------------ 配对中心

When('为连接 {string} 维护外部仓码与外部 SKU 配对', async function (this: FleexWorld, alias: string) {
  const connId = this.r56Conns[alias].id;
  const wh = await omp(this, 'PUT', `/api/omp/integration/connections/${connId}/pairings`, {
    pairingType: 'WAREHOUSE',
    externalCode: `EXTWH-${RUN}`,
    internalRefId: seed.WAREHOUSE_ID,
    internalCode: 'DEVWH01',
  });
  mustOk(wh, '维护仓库配对');
  const sku = await omp(this, 'PUT', `/api/omp/integration/connections/${connId}/pairings`, {
    pairingType: 'SKU',
    externalCode: `EXTSKU-${RUN}`,
    internalRefId: seed.PRODUCT_ID_SKU,
    internalCode: 'DEV-SKU-001',
  });
  mustOk(sku, '维护 SKU 配对');
});

Then('连接 {string} 配对列表含仓码与 SKU 两件套', async function (this: FleexWorld, alias: string) {
  const res = await omp(this, 'GET', `/api/omp/integration/connections/${this.r56Conns[alias].id}/pairings`);
  mustOk(res, '配对列表');
  const rows = res.body.data as any[];
  assert.ok(rows.some((r) => r.pairingType === 'WAREHOUSE' && r.externalCode === `EXTWH-${RUN}`));
  assert.ok(rows.some((r) => r.pairingType === 'SKU' && r.externalCode === `EXTSKU-${RUN}`));
});

When(
  '向连接 {string} 以外部仓码与外部 SKU 推单 {string}',
  async function (this: FleexWorld, connAlias: string, orderAlias: string) {
    const body = orderBody(orderAlias, 1, {
      externalWarehouseCode: `EXTWH-${RUN}`,
      lines: [{ externalSku: `EXTSKU-${RUN}`, qty: 1 }],
    });
    await pushOrder(this, connAlias, orderAlias, body);
  },
);

When(
  '向连接 {string} 以未配对仓码推单 {string}',
  async function (this: FleexWorld, connAlias: string, orderAlias: string) {
    const body = orderBody(orderAlias, 1, { externalWarehouseCode: `NOWH-${RUN}` });
    await pushOrder(this, connAlias, orderAlias, body);
  },
);

Then('推单回执为结构化拒绝且错误含仓库', function (this: FleexWorld) {
  assert.equal(this.r56Receipt.outcome, 'REJECTED', JSON.stringify(this.r56Receipt));
  assert.ok(
    (this.r56Receipt.errors as string[]).some((e) => e.includes('仓库')),
    `errors 应含仓库：${JSON.stringify(this.r56Receipt.errors)}`,
  );
});

// ============================================================
// 第 60 轮 · 对接执行层补齐（盘点 A1/A2/A3，integration-exec 卷）
// 复用本文件连接/签名/替身造景；断言独立复写，依据契约
// integration v1.2.0 / OMP v1.0.32 + backend §85/§86。
// ============================================================

When(
  '登记并开通直通对接连接 {string}（无回调端点）',
  async function (this: FleexWorld, alias: string) {
    await createConnection(this, alias, { directRelease: true });
    await approveConnection(this, alias);
  },
);

When(
  '登记并开通直通对接连接 {string}（回调替身端点）',
  async function (this: FleexWorld, alias: string) {
    await createConnection(this, alias, { directRelease: true, callbackUrl: STUB_URL });
    await approveConnection(this, alias);
  },
);

// ------------------------------------------------------------ A1 限流

When(
  '向连接 {string} 突发库存查询 {int} 次',
  { timeout: 120_000 },
  async function (this: FleexWorld, alias: string, total: number) {
    // 新连接能力矩阵默认声明 600/分钟：并发突发打满令牌桶，
    // 超限应回 429 RATE_LIMITED（补充速率 10/秒，突发窗口内
    // 补回量远小于突发量，必有 429；不断言精确计数）。
    const path = '/openapi/v1/inventory?warehouseCode=DEVWH01&skus=DEV-SKU-001';
    let ok = 0;
    let limited = 0;
    let firstLimited: any;
    const batch = 60;
    for (let sent = 0; sent < total; sent += batch) {
      const n = Math.min(batch, total - sent);
      const results = await Promise.all(
        Array.from({ length: n }, () => openApi(this, alias, 'GET', path)),
      );
      for (const r of results) {
        if (r.status === 200) ok += 1;
        else if (r.status === 429) {
          limited += 1;
          firstLimited ??= r.body;
        } else {
          assert.fail(`突发查询出现非 200/429 状态 ${r.status}：${JSON.stringify(r.body)}`);
        }
      }
    }
    this.r60Burst = { ok, limited, firstLimited };
  },
);

Then('突发结果含 429 限流且上限与重试指引明示', function (this: FleexWorld) {
  const burst = this.r60Burst!;
  assert.ok(burst.ok > 0, '桶内请求应正常放行');
  assert.ok(burst.limited > 0, `突发打满 600 桶后应出现 429，实际 ok=${burst.ok}`);
  assert.equal(burst.firstLimited.code, 'RATE_LIMITED', JSON.stringify(burst.firstLimited));
  assert.ok(
    String(burst.firstLimited.message).includes('600'),
    `限流文案应明示上限 600：${burst.firstLimited.message}`,
  );
  assert.ok(
    String(burst.firstLimited.message).includes('秒后重试'),
    `限流文案应明示重试等待：${burst.firstLimited.message}`,
  );
});

Then('连接 {string} 库存查询仍正常', async function (this: FleexWorld, alias: string) {
  const res = await openApi(
    this,
    alias,
    'GET',
    '/openapi/v1/inventory?warehouseCode=DEVWH01&skus=DEV-SKU-001',
  );
  assert.equal(res.status, 200, `他连接配额隔离应不受洪泛影响：${JSON.stringify(res.body)}`);
});

When('以错误签名向连接 {string} 查询库存', async function (this: FleexWorld, alias: string) {
  this.r56Attempt = await openApi(
    this,
    alias,
    'GET',
    '/openapi/v1/inventory?warehouseCode=DEVWH01&skus=DEV-SKU-001',
    undefined,
    { signatureOverride: 'deadbeef' },
  );
});

// ------------------------------------------------------------ A3 费用回传

Then(
  '连接 {string} 费用明细拉取 {string} 为空',
  async function (this: FleexWorld, connAlias: string, orderAlias: string) {
    const res = await openApi(this, connAlias, 'GET', `/openapi/v1/orders/${extNo(orderAlias)}/fees`);
    assert.equal(res.status, 200, `费用拉取 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    assert.deepEqual(res.body.data, [], '未完成出库/未计费费用单不得回传伪造明细');
  },
);

When('完成池单 {string} 出库全链', { timeout: 60_000 }, async function (this: FleexWorld, orderAlias: string) {
  const entry = await poolEntry(this, orderAlias);
  assert.ok(entry.outboundDocNo, '池单应已放行回填出库单号');
  const list = await this.client.omsOutboundList(seed.OMS_ACCOUNT);
  assert.equal(list.status, 200, `OMS 出库列表 HTTP ${list.status}`);
  // OMS 出库列表行形 { order, waveCode }（契约 OMS v1.0.19+）。
  const row = (list.body.data as any[]).find((r) => r.order?.docNo === entry.outboundDocNo);
  assert.ok(row, `OMS 出库列表应含 ${entry.outboundDocNo}`);
  const orderId = row.order.id as number;
  // 状态自适应收尾（同 wp05 口径：建波→拣货→复核→打包→完成）。
  let viewRes = await this.client.wmsOrderView(orderId);
  assert.equal(viewRes.status, 200, `WMS 视图 HTTP ${viewRes.status}`);
  let view = viewRes.body.data as any;
  if (view.order.waveId === null || view.order.waveId === undefined) {
    const wave = await this.client.manualWave([orderId]);
    assert.equal(wave.status, 200, `建波次 HTTP ${wave.status}：${JSON.stringify(wave.body)}`);
    const picked = await this.client.completePicking(wave.body.data.id);
    assert.equal(picked.status, 200, `完成拣货 HTTP ${picked.status}：${JSON.stringify(picked.body)}`);
  } else if (view.order.wmsStatus === 'PICKING') {
    const picked = await this.client.completePicking(view.order.waveId);
    assert.equal(picked.status, 200, `完成拣货 HTTP ${picked.status}`);
  }
  viewRes = await this.client.wmsOrderView(orderId);
  view = viewRes.body.data as any;
  const line = (view.lines as any[])[0];
  for (let i = line.reviewedQty; i < line.confirmedQty; i++) {
    const scan = await this.client.reviewScan(orderId, line.sku);
    assert.equal(scan.status, 200, `复核扫码 HTTP ${scan.status}：${JSON.stringify(scan.body)}`);
  }
  viewRes = await this.client.wmsOrderView(orderId);
  view = viewRes.body.data as any;
  if (!(view.parcels as any[]).some((p) => p.status === 'PACKED')) {
    const packed = await this.client.packOrder(orderId, [
      { weightKg: 0.5, lengthCm: 10, widthCm: 8, heightCm: 5 },
    ]);
    assert.equal(packed.status, 200, `打包 HTTP ${packed.status}：${JSON.stringify(packed.body)}`);
  }
  const done = await this.client.completeOutbound(orderId);
  assert.equal(done.status, 200, `完成出库 HTTP ${done.status}：${JSON.stringify(done.body)}`);
});

Then(
  '连接 {string} 费用明细拉取 {string} 含已计费应收明细且成本行不对外',
  async function (this: FleexWorld, connAlias: string, orderAlias: string) {
    const res = await openApi(this, connAlias, 'GET', `/openapi/v1/orders/${extNo(orderAlias)}/fees`);
    assert.equal(res.status, 200, `费用拉取 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    const fees = res.body.data as any[];
    assert.ok(fees.length >= 1, `出库计费后应有费用明细：${JSON.stringify(fees)}`);
    const entry = await poolEntry(this, orderAlias);
    for (const fee of fees) {
      assert.equal(fee.externalOrderNo, extNo(orderAlias));
      assert.equal(fee.outboundDocNo, entry.outboundDocNo);
      assert.ok(['BILLED', 'POSTED'].includes(fee.status), `费用单状态 ${fee.status}`);
      assert.ok(fee.currency, '费用明细须带币种');
      assert.ok(Array.isArray(fee.lines) && fee.lines.length >= 1, '应收明细行不得为空');
      for (const l of fee.lines) {
        assert.ok(!String(l.feeItemName).includes('成本'), `成本行不对外：${l.feeItemName}`);
      }
      const lineSum = (fee.lines as any[]).reduce((s, l) => s + Number(l.amount), 0);
      const settle = fee.settlementAmount ?? fee.totalAmount;
      assert.ok(
        Math.abs(lineSum - Number(settle)) < 0.0001,
        `应收行合计 ${lineSum} 应等于结算额 ${settle}`,
      );
    }
    this.r60Fees = fees;
  },
);

Then('回调替身收到费用明细事件且与拉取面同单同额', async function (this: FleexWorld) {
  const hit = assertStubEvent('FEE_DETAIL_REPORTED', this.r56Conns['费'].callbackSecret);
  const fee = this.r60Fees![0];
  assert.ok(hit.body.includes(fee.feeDocNo), `回传载荷应含费用单号 ${fee.feeDocNo}：${hit.body}`);
  assert.ok(hit.body.includes(extNo('费1')), '回传载荷应含外部单号');
  const msgs = await messagesOf(this, '费');
  this.r60FeeMsgCount = msgs.filter((m) => m.messageType === 'FEE_DETAIL_REPORTED').length;
  assert.ok(this.r60FeeMsgCount >= 1, '回传消息列表应有费用明细事件');
});

Then('费用回传消息不重复入队', async function (this: FleexWorld) {
  const msgs = await messagesOf(this, '费');
  const now = msgs.filter((m) => m.messageType === 'FEE_DETAIL_REPORTED').length;
  assert.equal(now, this.r60FeeMsgCount, '同内容重复 dispatch 不得重复入队费用回传');
});

// ------------------------------------------------------------ A2 预报池

function forecastIdentity(alias: string): string {
  return `FC-${RUN}-${alias}`;
}

function inboundForecastBody(alias: string, qty: number, extra: Record<string, unknown> = {}) {
  return {
    externalForecastNo: extNo(alias),
    businessIdentityKey: forecastIdentity(alias),
    externalWarehouseCode: 'DEVWH01',
    trackingNo: `TRK-${RUN}-${alias}`,
    arrivalType: 'CARTON',
    lines: [{ externalSku: 'DEV-SKU-001', qty }],
    ...extra,
  };
}

function returnForecastBody(alias: string, qty: number, extra: Record<string, unknown> = {}) {
  return {
    externalForecastNo: extNo(alias),
    businessIdentityKey: forecastIdentity(alias),
    externalWarehouseCode: 'DEVWH01',
    trackingNo: `RTRK-${RUN}-${alias}`,
    returnType: 'BUYER',
    lines: [{ externalSku: 'DEV-SKU-001', qty }],
    ...extra,
  };
}

async function pushForecast(
  world: FleexWorld,
  connAlias: string,
  kind: 'inbound' | 'return',
  alias: string,
  bodyObj: unknown,
) {
  const path = kind === 'inbound' ? '/openapi/v1/inbound-forecasts' : '/openapi/v1/return-forecasts';
  const res = await openApi(world, connAlias, 'POST', path, bodyObj);
  assert.equal(res.status, 200, `预报推单 ${alias} HTTP ${res.status}：${JSON.stringify(res.body)}`);
  world.r60ForecastReceipt = res.body.data;
  if (res.body.data?.poolDocNo) {
    world.r60Forecasts[alias] = { docNo: res.body.data.poolDocNo };
  }
  return res.body.data;
}

async function forecastEntry(world: FleexWorld, alias: string): Promise<any> {
  const res = await omp(world, 'GET', '/api/omp/integration/forecast-pool');
  mustOk(res, '预报池列表');
  const entry = (res.body.data as any[]).find((e) => e.externalForecastNo === extNo(alias));
  assert.ok(entry, `预报池应有外部预报 ${extNo(alias)}`);
  world.r60Forecasts[alias] = { id: entry.id, docNo: entry.docNo };
  return entry;
}

async function forecastAction(world: FleexWorld, alias: string, action: string, body?: unknown) {
  const entry = await forecastEntry(world, alias);
  const res = await omp(world, 'POST', `/api/omp/integration/forecast-pool/${entry.id}/${action}`, body);
  world.r56Attempt = res;
  return res;
}

When(
  '向连接 {string} 推入库预报 {string} 数量 {int}',
  async function (this: FleexWorld, connAlias: string, alias: string, qty: number) {
    await pushForecast(this, connAlias, 'inbound', alias, inboundForecastBody(alias, qty));
  },
);

When(
  '向连接 {string} 以相同身份键推入库预报 {string}',
  async function (this: FleexWorld, connAlias: string, alias: string) {
    await pushForecast(
      this,
      connAlias,
      'inbound',
      alias,
      inboundForecastBody(alias, 1, { businessIdentityKey: forecastIdentity('预1') }),
    );
  },
);

When(
  '向连接 {string} 推缺业务身份键的入库预报 {string}',
  async function (this: FleexWorld, connAlias: string, alias: string) {
    const body: Record<string, unknown> = { ...inboundForecastBody(alias, 1) };
    delete body.businessIdentityKey;
    await pushForecast(this, connAlias, 'inbound', alias, body);
  },
);

When(
  '向连接 {string} 以未配对仓码推入库预报 {string}',
  async function (this: FleexWorld, connAlias: string, alias: string) {
    await pushForecast(
      this,
      connAlias,
      'inbound',
      alias,
      inboundForecastBody(alias, 1, { externalWarehouseCode: `NOWH-${RUN}` }),
    );
  },
);

When(
  '向连接 {string} 推退件预报 {string} 数量 {int}',
  async function (this: FleexWorld, connAlias: string, alias: string, qty: number) {
    await pushForecast(this, connAlias, 'return', alias, returnForecastBody(alias, qty));
  },
);

When(
  '向连接 {string} 推服务商退件预报 {string}',
  async function (this: FleexWorld, connAlias: string, alias: string) {
    await pushForecast(
      this,
      connAlias,
      'return',
      alias,
      returnForecastBody(alias, 1, { returnType: 'PROVIDER' }),
    );
  },
);

When(
  '向连接 {string} 推未知 SKU 退件预报 {string}',
  async function (this: FleexWorld, connAlias: string, alias: string) {
    seq += 1;
    const sku = `R60-NEW-${RUN}-${seq}`;
    await pushForecast(
      this,
      connAlias,
      'return',
      alias,
      returnForecastBody(alias, 2, {
        returnType: 'PLATFORM',
        removalOrderNo: `RM-${RUN}`,
        lines: [
          {
            externalSku: sku,
            qty: 2,
            declaredName: 'R60新品',
            declaredLengthCm: 10,
            declaredWidthCm: 10,
            declaredHeightCm: 10,
            declaredWeightKg: 0.5,
          },
        ],
      }),
    );
  },
);

Then('预报回执为已接单进池待放行且未建核心单据', function (this: FleexWorld) {
  assert.equal(this.r60ForecastReceipt.outcome, 'ACCEPTED', JSON.stringify(this.r60ForecastReceipt));
  assert.equal(this.r60ForecastReceipt.forecastType, 'INBOUND');
  assert.equal(this.r60ForecastReceipt.status, 'PENDING_RELEASE');
  assert.ok(String(this.r60ForecastReceipt.poolDocNo).startsWith('FPOOL'));
  assert.ok(!this.r60ForecastReceipt.documentDocNo, '接单进池不得冒充已建核心单据');
});

Then('预报回执为重复返回原预报池单', function (this: FleexWorld) {
  assert.equal(this.r60ForecastReceipt.outcome, 'DUPLICATE', JSON.stringify(this.r60ForecastReceipt));
  assert.equal(this.r60ForecastReceipt.duplicate, true);
  assert.equal(this.r60ForecastReceipt.poolDocNo, this.r60Forecasts['预1'].docNo);
});

Then('预报回执为内容冲突不覆盖原预报', async function (this: FleexWorld) {
  assert.equal(
    this.r60ForecastReceipt.outcome,
    'DUPLICATE_CONFLICT',
    JSON.stringify(this.r60ForecastReceipt),
  );
  const entry = await forecastEntry(this, '预1');
  const detail = await omp(this, 'GET', `/api/omp/integration/forecast-pool/${entry.id}`);
  mustOk(detail, '预报池详情');
  assert.equal((detail.body.data as any).lines[0].qty, 10, '冲突重推不得覆盖原预报数量');
  assert.equal((detail.body.data as any).entry.arrivalType, 'CARTON');
});

Then('预报回执为跨连接身份键去重冲突且指向原预报池单', function (this: FleexWorld) {
  assert.equal(
    this.r60ForecastReceipt.outcome,
    'DUPLICATE_CONFLICT',
    JSON.stringify(this.r60ForecastReceipt),
  );
  assert.equal(this.r60ForecastReceipt.poolDocNo, this.r60Forecasts['预1'].docNo);
});

Then('预报回执为结构化拒绝且错误含业务身份键', function (this: FleexWorld) {
  assert.equal(this.r60ForecastReceipt.outcome, 'REJECTED', JSON.stringify(this.r60ForecastReceipt));
  assert.ok(
    (this.r60ForecastReceipt.errors as string[]).some((e) => e.includes('businessIdentityKey')),
    `errors 应含 businessIdentityKey：${JSON.stringify(this.r60ForecastReceipt.errors)}`,
  );
});

Then('预报回执为进池拦截拒绝且异常绑预报池落点', async function (this: FleexWorld) {
  assert.equal(this.r60ForecastReceipt.outcome, 'REJECTED', JSON.stringify(this.r60ForecastReceipt));
  assert.ok(String(this.r60ForecastReceipt.poolDocNo).startsWith('FPOOL'), '拦截拒绝须进池留落点');
  const entry = await forecastEntry(this, '预4');
  assert.equal(entry.status, 'REJECTED');
  const open = await exceptionsOf(this, 'OPEN');
  const hit = open.find((e) => e.forecastPoolEntryId === entry.id);
  assert.ok(hit, `异常队列应有预报池落点：${JSON.stringify(open)}`);
  assert.ok(!hit.poolEntryId, '预报异常不得混绑订单池落点');
  assert.ok(hit.ownerAccount, '异常落点须绑责任人');
});

Then(
  'OMP 预报池双筛选只含本场景待放行入库预报 {string}',
  async function (this: FleexWorld, alias: string) {
    const hit = await omp(
      this,
      'GET',
      '/api/omp/integration/forecast-pool?status=PENDING_RELEASE&forecastType=INBOUND',
    );
    mustOk(hit, '预报池双筛选');
    const rows = hit.body.data as any[];
    assert.ok(rows.some((e) => e.externalForecastNo === extNo(alias)), '双筛选应含待放行入库预报');
    assert.ok(
      rows.every((e) => e.status === 'PENDING_RELEASE' && e.forecastType === 'INBOUND'),
      '双筛选结果不得混入他状态/他类型',
    );
    const miss = await omp(
      this,
      'GET',
      '/api/omp/integration/forecast-pool?status=PENDING_RELEASE&forecastType=RETURN',
    );
    mustOk(miss, '预报池类型筛选');
    assert.ok(
      !(miss.body.data as any[]).some((e) => e.externalForecastNo === extNo(alias)),
      '退件类型筛选不得含入库预报',
    );
  },
);

When('运营放行预报池单 {string}', async function (this: FleexWorld, alias: string) {
  const res = await forecastAction(this, alias, 'release');
  mustOk(res, `放行预报池单 ${alias}`);
});

When('尝试运营放行预报池单 {string}', async function (this: FleexWorld, alias: string) {
  await forecastAction(this, alias, 'release');
});

Then('预报池单 {string} 已放行且入库单号已回填', async function (this: FleexWorld, alias: string) {
  const entry = await forecastEntry(this, alias);
  assert.equal(entry.status, 'RELEASED');
  assert.ok(String(entry.documentDocNo).startsWith('IB'), `入库单号 ${entry.documentDocNo}`);
});

async function forecastStatus(
  world: FleexWorld,
  connAlias: string,
  kind: 'inbound' | 'return',
  alias: string,
) {
  const base = kind === 'inbound' ? 'inbound-forecasts' : 'return-forecasts';
  const res = await openApi(world, connAlias, 'GET', `/openapi/v1/${base}/${extNo(alias)}`);
  assert.equal(res.status, 200, `预报状态回查 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  return res.body.data;
}

Then(
  '连接 {string} 入库预报状态回查 {string} 为已放行待入库',
  async function (this: FleexWorld, connAlias: string, alias: string) {
    const view = await forecastStatus(this, connAlias, 'inbound', alias);
    assert.equal(view.poolStatus, 'RELEASED');
    assert.equal(view.documentStatus, 'SUBMITTED', '放行入库单应推进至待入库');
    assert.ok(String(view.documentDocNo).startsWith('IB'));
  },
);

When(
  '连接 {string} 取消入库预报 {string}',
  async function (this: FleexWorld, connAlias: string, alias: string) {
    const res = await openApi(
      this,
      connAlias,
      'POST',
      `/openapi/v1/inbound-forecasts/${extNo(alias)}/cancel`,
    );
    assert.equal(res.status, 200, `取消入库预报 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    this.r60ForecastReceipt = res.body.data;
  },
);

When(
  '连接 {string} 取消退件预报 {string}',
  async function (this: FleexWorld, connAlias: string, alias: string) {
    const res = await openApi(
      this,
      connAlias,
      'POST',
      `/openapi/v1/return-forecasts/${extNo(alias)}/cancel`,
    );
    assert.equal(res.status, 200, `取消退件预报 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    this.r60ForecastReceipt = res.body.data;
  },
);

Then('预报回执为已取消', function (this: FleexWorld) {
  assert.equal(this.r60ForecastReceipt.outcome, 'CANCELLED', JSON.stringify(this.r60ForecastReceipt));
  assert.equal(this.r60ForecastReceipt.status, 'CANCELLED');
});

Then(
  '连接 {string} 入库预报状态回查 {string} 为已取消且入库单连带取消',
  async function (this: FleexWorld, connAlias: string, alias: string) {
    const view = await forecastStatus(this, connAlias, 'inbound', alias);
    assert.equal(view.poolStatus, 'CANCELLED');
    assert.equal(view.documentStatus, 'CANCELLED', '已放行入库预报取消须连带取消入库单');
  },
);

Then('预报回执为重复取消返回原状态', function (this: FleexWorld) {
  assert.equal(this.r60ForecastReceipt.outcome, 'CANCELLED', JSON.stringify(this.r60ForecastReceipt));
  assert.equal(this.r60ForecastReceipt.duplicate, true);
});

Then('回调替身收到预报接单放行取消事件且签名可验', function (this: FleexWorld) {
  const secret = this.r56Conns['预'].callbackSecret;
  assertStubEvent('FORECAST_ACCEPTED_TO_POOL', secret);
  assertStubEvent('FORECAST_RELEASED', secret);
  assertStubEvent('FORECAST_CANCELLED', secret);
});

Then('预报回执为直通自动放行已建退件单', function (this: FleexWorld) {
  assert.equal(this.r60ForecastReceipt.outcome, 'ACCEPTED', JSON.stringify(this.r60ForecastReceipt));
  assert.equal(this.r60ForecastReceipt.forecastType, 'RETURN');
  assert.equal(this.r60ForecastReceipt.status, 'RELEASED');
  assert.ok(String(this.r60ForecastReceipt.documentDocNo).startsWith('RI'));
});

Then(
  '连接 {string} 退件预报状态回查 {string} 为已放行未到仓',
  async function (this: FleexWorld, connAlias: string, alias: string) {
    const view = await forecastStatus(this, connAlias, 'return', alias);
    assert.equal(view.poolStatus, 'RELEASED');
    assert.equal(view.documentStatus, 'FORECAST');
    assert.equal(view.arrivalStatus, 'NOT_ARRIVED');
  },
);

Then('预报回执为取消拒绝明示', function (this: FleexWorld) {
  assert.equal(
    this.r60ForecastReceipt.outcome,
    'CANCEL_REJECTED',
    JSON.stringify(this.r60ForecastReceipt),
  );
});

Then('预报回执为结构化拒绝且错误含服务商退件', function (this: FleexWorld) {
  assert.equal(this.r60ForecastReceipt.outcome, 'REJECTED', JSON.stringify(this.r60ForecastReceipt));
  assert.ok(
    (this.r60ForecastReceipt.errors as string[]).some((e) => e.includes('服务商退件')),
    `errors 应含服务商退件：${JSON.stringify(this.r60ForecastReceipt.errors)}`,
  );
});

Then('预报回执为挂起待 SKU 审核', function (this: FleexWorld) {
  assert.equal(
    this.r60ForecastReceipt.outcome,
    'ACCEPTED_HELD',
    JSON.stringify(this.r60ForecastReceipt),
  );
  assert.equal(this.r60ForecastReceipt.status, 'HELD_SKU_REVIEW');
});

Then('接口异常队列有该预报池单的 SKU 待审核落点', async function (this: FleexWorld) {
  const entry = await forecastEntry(this, '挂1');
  const open = await exceptionsOf(this, 'OPEN');
  const hit = open.find((e) => e.forecastPoolEntryId === entry.id && e.type === 'SKU_PENDING_REVIEW');
  assert.ok(hit, `异常队列应有预报池 SKU 待审核落点：${JSON.stringify(open)}`);
  assert.ok(!hit.poolEntryId, '预报异常不得混绑订单池落点');
  assert.ok(hit.ownerAccount, '异常落点须绑责任人');
});

When('尝试以空原因拒绝预报池单 {string}', async function (this: FleexWorld, alias: string) {
  await forecastAction(this, alias, 'reject', { reason: '  ' });
});

When(
  '运营拒绝预报池单 {string} 原因 {string}',
  async function (this: FleexWorld, alias: string, reason: string) {
    const res = await forecastAction(this, alias, 'reject', { reason });
    mustOk(res, `拒绝预报池单 ${alias}`);
  },
);

Then('预报池单 {string} 已拒绝且名下开放异常随单出清', async function (this: FleexWorld, alias: string) {
  const entry = await forecastEntry(this, alias);
  assert.equal(entry.status, 'REJECTED');
  assert.ok(
    String(entry.holdReason).startsWith('运营拒绝: '),
    `holdReason 应带运营拒绝前缀：${entry.holdReason}`,
  );
  const open = await exceptionsOf(this, 'OPEN');
  assert.ok(
    !open.some((e) => e.forecastPoolEntryId === entry.id),
    '拒绝后名下 OPEN 异常应随单出清',
  );
  const resolved = await exceptionsOf(this, 'RESOLVED');
  assert.ok(
    resolved.some(
      (e) => e.forecastPoolEntryId === entry.id && String(e.resolution).includes('预报池运营拒绝出清'),
    ),
    '出清留痕应含预报池运营拒绝出清且绑预报池落点',
  );
});

Then('回调替身收到预报拒绝与取消事件且含拒绝原因', function (this: FleexWorld) {
  const hit = assertStubEvent('FORECAST_REJECTED', this.r56Conns['挂'].callbackSecret);
  assert.ok(hit.body.includes('新品资料不全'), `拒绝回传载荷应含拒绝原因：${hit.body}`);
  assertStubEvent('FORECAST_CANCELLED', this.r56Conns['挂'].callbackSecret);
  assertStubEvent('FORECAST_HELD', this.r56Conns['挂'].callbackSecret);
});

Then('回传消息双落点分开不混义', async function (this: FleexWorld) {
  const entry = await forecastEntry(this, '挂1');
  const msgs = await messagesOf(this, '挂');
  const rejected = msgs.find((m) => m.messageType === 'FORECAST_REJECTED');
  assert.ok(rejected, `回传消息应有 FORECAST_REJECTED：${JSON.stringify(msgs)}`);
  assert.equal(rejected.forecastPoolEntryId, entry.id, '预报消息须绑预报池落点');
  assert.ok(!rejected.poolEntryId, '预报消息不得混绑订单池落点');
});
