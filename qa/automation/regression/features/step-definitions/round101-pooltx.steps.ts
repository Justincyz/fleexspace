import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import * as crypto from 'node:crypto';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 101 轮 · 池放行并发黑盒（backend/README §133）。
 * 订单池/预报池 release/reject 同持池单行锁串行化：
 * ①③ 并发双放行双双 200 RELEASED 且回同一核心单号，
 *    订单池另断言库存锁定相对基线恰 +成单量一次（双建单
 *    必双锁/撞序号，此为黑盒可观测面），收尾截单直取消
 *    释放锁定回基线。
 * ④⑤ 放行 vs 拒绝并发恰一方 200 推进状态机、另一 4xx
 *    明示，池单终态与胜方一致；拒绝胜则无核心单号回填、
 *    订单池锁定不动，放行胜则恰锁一次并收尾截单。
 * 造景：经 REST 建具 OMP-11.7 对接员工+连接（同第 56 轮
 * 口径），openapi 签名推单进池（非直通）；外部单号/身份键
 * 全带 RUN+序号唯一。连接收尾停用。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const A = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;
const PID = seed.PRODUCT_ID_SKU;
const EMP_PW = 'R101Emp!2345';

let seq = 0;
let intTok: string | undefined;
const conns: { id: number }[] = [];

async function token(world: FleexWorld): Promise<string> {
  if (intTok) return intTok;
  seq += 1;
  const admin = await employeeToken();
  const roleRes = await world.client.request(
    'POST',
    '/api/omp/roles',
    { name: `R101对接角色-${RUN}-${seq}`, ompPermissions: ['OMP-11.7'], wmsPermissions: [] },
    admin,
  );
  mustOk(roleRes, '建 R101 对接角色');
  const account = `r101int${RUN.toLowerCase()}${seq}`;
  const empRes = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: 'R101对接员工', password: EMP_PW, roleId: (roleRes.body.data as any).id },
    admin,
  );
  mustOk(empRes, '建 R101 对接员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R101 对接员工登录 HTTP ${login.status}`);
  intTok = body.data.token as string;
  return intTok;
}

async function omp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await token(world));
}

interface Conn {
  id: number;
  appKey: string;
  secret: string;
}

async function newConnection(world: FleexWorld): Promise<Conn> {
  seq += 1;
  const res = await omp(world, 'POST', '/api/omp/integration/connections', {
    customerId: CID,
    sourceSystemCode: `R101ERP-${RUN}-${seq}`,
    environment: 'PRODUCTION',
    warehouseIds: [seed.WAREHOUSE_ID],
    directRelease: false,
  });
  mustOk(res, '登记 R101 连接');
  const id = (res.body.data as any).id as number;
  const approved = await omp(world, 'POST', `/api/omp/integration/connections/${id}/approve`);
  mustOk(approved, '开通 R101 连接');
  const issued = approved.body.data as any;
  conns.push({ id });
  return { id, appKey: issued.appKey, secret: issued.secret };
}

async function openApi(world: FleexWorld, conn: Conn, path: string, bodyObj: unknown) {
  const body = JSON.stringify(bodyObj);
  const ts = String(Math.floor(Date.now() / 1000));
  const signature = crypto.createHmac('sha256', conn.secret).update(`${ts}.${body}`).digest('hex');
  const resp = await fetch(`${world.client.base}${path}`, {
    method: 'POST',
    headers: {
      'X-App-Key': conn.appKey,
      'X-Timestamp': ts,
      'X-Signature': signature,
      'Content-Type': 'application/json',
    },
    body,
  });
  const parsed = (await resp.json().catch(() => ({}))) as any;
  assert.equal(resp.status, 200, `openapi ${path} HTTP ${resp.status}：${JSON.stringify(parsed)}`);
  return parsed.data;
}

function extNo(tag: string): string {
  seq += 1;
  return `R101-${RUN}-${tag}-${seq}`;
}

async function pushOrderPool(world: FleexWorld, qty: number): Promise<any> {
  const conn = await newConnection(world);
  const no = extNo('ORD');
  const receipt = await openApi(world, conn, '/openapi/v1/orders', {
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
    lines: [{ externalSku: 'DEV-SKU-001', qty }],
  });
  assert.equal(receipt.status, 'PENDING_RELEASE', `推单应进池待放行：${JSON.stringify(receipt)}`);
  const list = await omp(world, 'GET', '/api/omp/integration/order-pool');
  mustOk(list, '订单池列表');
  const entry = (list.body.data as any[]).find((e) => e.externalOrderNo === no);
  assert.ok(entry, `订单池应有外部单 ${no}`);
  return entry;
}

async function pushForecastPool(
  world: FleexWorld,
  kind: 'inbound' | 'return',
  qty: number,
): Promise<any> {
  const conn = await newConnection(world);
  const no = extNo(kind === 'inbound' ? 'FCIN' : 'FCRT');
  const body =
    kind === 'inbound'
      ? {
          externalForecastNo: no,
          businessIdentityKey: `FC-${no}`,
          externalWarehouseCode: 'DEVWH01',
          trackingNo: `TRK-${no}`,
          arrivalType: 'CARTON',
          lines: [{ externalSku: 'DEV-SKU-001', qty }],
        }
      : {
          externalForecastNo: no,
          businessIdentityKey: `FC-${no}`,
          externalWarehouseCode: 'DEVWH01',
          trackingNo: `RTRK-${no}`,
          returnType: 'BUYER',
          lines: [{ externalSku: 'DEV-SKU-001', qty }],
        };
  const receipt = await openApi(
    world,
    conn,
    kind === 'inbound' ? '/openapi/v1/inbound-forecasts' : '/openapi/v1/return-forecasts',
    body,
  );
  assert.equal(receipt.status, 'PENDING_RELEASE', `预报应进池待放行：${JSON.stringify(receipt)}`);
  const list = await omp(world, 'GET', '/api/omp/integration/forecast-pool');
  mustOk(list, '预报池列表');
  const entry = (list.body.data as any[]).find((e) => e.externalForecastNo === no);
  assert.ok(entry, `预报池应有外部预报 ${no}`);
  return entry;
}

async function stock(world: FleexWorld) {
  const res = await world.client.stockSummary(CID, PID);
  mustOk(res, '种子产品库存汇总');
  return res.body.data as { total: number; available: number; locked: number };
}

/** 放行胜出收尾：按出库单号找单截单直取消，释放锁定。 */
async function interceptCancelByDocNo(world: FleexWorld, outboundDocNo: string) {
  const list = await world.client.omsOutboundList(A);
  mustOk(list, 'OMS 出库单列表');
  const hit = (list.body.data as any[]).find((r) => r.order?.docNo === outboundDocNo);
  assert.ok(hit, `OMS 列表应有出库单 ${outboundDocNo}`);
  const req = await world.client.requestInterception(hit.order.id, 'R101 收尾截单');
  mustOk(req, 'R101 收尾发起截单');
  const conf = await world.client.confirmInterception((req.body.data as any).id);
  mustOk(conf, 'R101 收尾确认截单');
}

async function disableConns(world: FleexWorld) {
  for (const c of conns.splice(0)) {
    await omp(world, 'POST', `/api/omp/integration/connections/${c.id}/disable`).catch(
      () => undefined,
    );
  }
}

Then(
  '订单池并发双放行语义正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    const qty = 2;
    const before = await stock(this);
    const entry = await pushOrderPool(this, qty);
    try {
      const results = await Promise.all([
        omp(this, 'POST', `/api/omp/integration/order-pool/${entry.id}/release`),
        omp(this, 'POST', `/api/omp/integration/order-pool/${entry.id}/release`),
      ]);
      for (const r of results) {
        assert.equal(
          r.status,
          200,
          `并发双放行双双应 200 幂等，实际 ${r.status}：${JSON.stringify(r.body)}`,
        );
        assert.equal(r.body.data?.status, 'RELEASED', '双放行均回 RELEASED');
      }
      const docNos = results.map((r) => r.body.data?.outboundDocNo);
      assert.ok(String(docNos[0]).startsWith('OBS'), `出库单号 ${docNos[0]}`);
      assert.equal(docNos[1], docNos[0], '并发双放行应回同一出库单不得双建单');

      const after = await stock(this);
      assert.equal(
        after.locked - before.locked,
        qty,
        `锁定应恰 +${qty} 一次不得双锁，实际变动 ${after.locked - before.locked}`,
      );

      const detail = await omp(this, 'GET', `/api/omp/integration/order-pool/${entry.id}`);
      mustOk(detail, '订单池详情回读');
      assert.equal((detail.body.data as any).entry.status, 'RELEASED');
      assert.equal((detail.body.data as any).entry.outboundDocNo, docNos[0]);

      await interceptCancelByDocNo(this, docNos[0]);
      const restored = await stock(this);
      assert.equal(restored.locked, before.locked, '截单取消后锁定应回基线');
    } finally {
      await disableConns(this);
    }
  },
);

Then(
  '预报池入库并发双放行语义正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    const entry = await pushForecastPool(this, 'inbound', 3);
    try {
      const results = await Promise.all([
        omp(this, 'POST', `/api/omp/integration/forecast-pool/${entry.id}/release`),
        omp(this, 'POST', `/api/omp/integration/forecast-pool/${entry.id}/release`),
      ]);
      for (const r of results) {
        assert.equal(
          r.status,
          200,
          `预报并发双放行双双应 200 幂等，实际 ${r.status}：${JSON.stringify(r.body)}`,
        );
        assert.equal(r.body.data?.status, 'RELEASED', '双放行均回 RELEASED');
      }
      const docNos = results.map((r) => r.body.data?.documentDocNo);
      assert.ok(String(docNos[0]).startsWith('IB'), `入库单号 ${docNos[0]}`);
      assert.equal(docNos[1], docNos[0], '并发双放行应回同一入库单不得双建单');

      const detail = await omp(this, 'GET', `/api/omp/integration/forecast-pool/${entry.id}`);
      mustOk(detail, '预报池详情回读');
      assert.equal((detail.body.data as any).entry.status, 'RELEASED');
      assert.equal((detail.body.data as any).entry.documentDocNo, docNos[0]);
    } finally {
      await disableConns(this);
    }
  },
);

Then(
  '预报池退件并发双放行语义正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    const entry = await pushForecastPool(this, 'return', 1);
    try {
      const results = await Promise.all([
        omp(this, 'POST', `/api/omp/integration/forecast-pool/${entry.id}/release`),
        omp(this, 'POST', `/api/omp/integration/forecast-pool/${entry.id}/release`),
      ]);
      for (const r of results) {
        assert.equal(
          r.status,
          200,
          `退件预报并发双放行双双应 200 幂等，实际 ${r.status}：${JSON.stringify(r.body)}`,
        );
        assert.equal(r.body.data?.status, 'RELEASED', '双放行均回 RELEASED');
      }
      const docNos = results.map((r) => r.body.data?.documentDocNo);
      assert.ok(docNos[0], '退件单号应回填');
      assert.equal(docNos[1], docNos[0], '并发双放行应回同一退件单不得双建单');

      const detail = await omp(this, 'GET', `/api/omp/integration/forecast-pool/${entry.id}`);
      mustOk(detail, '预报池详情回读');
      assert.equal((detail.body.data as any).entry.status, 'RELEASED');
      assert.equal((detail.body.data as any).entry.documentDocNo, docNos[0]);
    } finally {
      await disableConns(this);
    }
  },
);

Then(
  '订单池放行拒绝并发语义正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    const qty = 2;
    const before = await stock(this);
    const entry = await pushOrderPool(this, qty);
    try {
      const [release, reject] = await Promise.all([
        omp(this, 'POST', `/api/omp/integration/order-pool/${entry.id}/release`),
        omp(this, 'POST', `/api/omp/integration/order-pool/${entry.id}/reject`, {
          reason: 'R101 并发拒绝探针',
        }),
      ]);
      const winners = [release, reject].filter((r) => r.status === 200);
      const losers = [release, reject].filter((r) => r.status !== 200);
      assert.equal(
        winners.length,
        1,
        `放行 vs 拒绝恰一方推进，实际放行 ${release.status} / 拒绝 ${reject.status}`,
      );
      assert.equal(losers.length, 1, '放行 vs 拒绝恰一方被拦');
      assert.ok(
        losers[0].status >= 400 && losers[0].status < 500,
        `败方应 4xx 明示，实际 ${losers[0].status}：${JSON.stringify(losers[0].body)}`,
      );

      const detail = await omp(this, 'GET', `/api/omp/integration/order-pool/${entry.id}`);
      mustOk(detail, '订单池详情回读');
      const final = (detail.body.data as any).entry;
      const after = await stock(this);
      if (release.status === 200) {
        assert.equal(final.status, 'RELEASED', '放行胜终态应 RELEASED');
        assert.ok(String(final.outboundDocNo).startsWith('OBS'), `出库单号 ${final.outboundDocNo}`);
        assert.equal(
          after.locked - before.locked,
          qty,
          `放行胜锁定应恰 +${qty} 一次，实际变动 ${after.locked - before.locked}`,
        );
        await interceptCancelByDocNo(this, final.outboundDocNo);
        const restored = await stock(this);
        assert.equal(restored.locked, before.locked, '截单取消后锁定应回基线');
      } else {
        assert.equal(final.status, 'REJECTED', '拒绝胜终态应 REJECTED');
        assert.ok(!final.outboundDocNo, '拒绝胜不得回填出库单号（不得双推进建单）');
        assert.ok(
          String(final.holdReason).startsWith('运营拒绝: '),
          `holdReason 应带运营拒绝前缀：${final.holdReason}`,
        );
        assert.equal(after.locked, before.locked, '拒绝胜锁定应不动');
      }
    } finally {
      await disableConns(this);
    }
  },
);

Then(
  '预报池放行拒绝并发语义正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    const entry = await pushForecastPool(this, 'inbound', 3);
    try {
      const [release, reject] = await Promise.all([
        omp(this, 'POST', `/api/omp/integration/forecast-pool/${entry.id}/release`),
        omp(this, 'POST', `/api/omp/integration/forecast-pool/${entry.id}/reject`, {
          reason: 'R101 并发拒绝探针',
        }),
      ]);
      const winners = [release, reject].filter((r) => r.status === 200);
      const losers = [release, reject].filter((r) => r.status !== 200);
      assert.equal(
        winners.length,
        1,
        `放行 vs 拒绝恰一方推进，实际放行 ${release.status} / 拒绝 ${reject.status}`,
      );
      assert.equal(losers.length, 1, '放行 vs 拒绝恰一方被拦');
      assert.ok(
        losers[0].status >= 400 && losers[0].status < 500,
        `败方应 4xx 明示，实际 ${losers[0].status}：${JSON.stringify(losers[0].body)}`,
      );

      const detail = await omp(this, 'GET', `/api/omp/integration/forecast-pool/${entry.id}`);
      mustOk(detail, '预报池详情回读');
      const final = (detail.body.data as any).entry;
      if (release.status === 200) {
        assert.equal(final.status, 'RELEASED', '放行胜终态应 RELEASED');
        assert.ok(String(final.documentDocNo).startsWith('IB'), `入库单号 ${final.documentDocNo}`);
      } else {
        assert.equal(final.status, 'REJECTED', '拒绝胜终态应 REJECTED');
        assert.ok(!final.documentDocNo, '拒绝胜不得回填入库单号（不得双推进建单）');
        assert.ok(
          String(final.holdReason).startsWith('运营拒绝: '),
          `holdReason 应带运营拒绝前缀：${final.holdReason}`,
        );
      }
    } finally {
      await disableConns(this);
    }
  },
);
