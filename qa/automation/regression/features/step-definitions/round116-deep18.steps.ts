import { Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import * as crypto from 'node:crypto';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 116 轮 · 深挖十八轮黑盒 REST 面（backend/README §144）。
 * 造景全走 REST：财务/对接员工（OMP-10.1.7/10.1.1/11.7）记通用
 * 费用汇集账单、Shopify 待授权连接好签名 webhook、OMS 充值提交。
 * ① 同一通用费用 id 重复汇集 400 明示、余额不动、记录仍未出账；
 *    单份汇集总额恰 10、余额恰扣 10 一遍，BILL_GENERATED 审计行
 *    按 action+targetId 回读。
 * ② 核销 0.00001 舍入归零 400 明示无进展；9.99999 先舍入 10.0000
 *    全额核销 WRITTEN_OFF；+5/−5 零额账单审核→OMS 确认即
 *    WRITTEN_OFF 关闭（不出清孤儿）。
 * ③ 待授权连接好签名 orders/create → IGNORED_UNAUTHORIZED 明示、
 *    不进订单池、接口异常队列 OPEN 落点含店铺与状态；解绑主题
 *    仍放行 DEAUTHORIZED。
 * ④ 充值提交 RECHARGE_SUBMITTED 审计行回读，detail 不含银行
 *    流水号；收尾 OMP 驳回清理不入账。
 * 套件口径适配（§144 状态门）：第 64/68 轮 webhook 进池造景原以
 * 待授权连接进池，现按第 71/76/82 轮先例 DbTool 夹具置 AUTHORIZED，
 * 断言强度不变（见各文件注记）。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const A = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;
const EMP_PW = 'R116Emp!2345';
const WEBHOOK_SECRET =
  process.env.FLEEX_QA_SHOPIFY_WEBHOOK_SECRET ?? 'fleex-qa-shopify-webhook-secret';

let seq = 0;
let empTok: string | undefined;
const createdConnIds: number[] = [];

async function token(world: FleexWorld): Promise<string> {
  if (empTok) return empTok;
  const admin = await employeeToken();
  const roleRes = await world.client.request(
    'POST',
    '/api/omp/roles',
    {
      name: `R116角色-${RUN}`,
      ompPermissions: ['OMP-10.1.7', 'OMP-10.1.1', 'OMP-11.7'],
      wmsPermissions: [],
    },
    admin,
  );
  mustOk(roleRes, '建 R116 角色');
  const account = `r116emp${RUN.toLowerCase()}`;
  const empRes = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: 'R116员工', password: EMP_PW, roleId: (roleRes.body.data as any).id },
    admin,
  );
  mustOk(empRes, '建 R116 员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R116 员工登录 HTTP ${login.status} ${JSON.stringify(body)}`);
  empTok = body.data.token as string;
  return empTok;
}

async function omp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await token(world));
}

async function genericFee(world: FleexWorld, amount: number, remark: string): Promise<any> {
  const res = await omp(world, 'POST', '/api/omp/generic-fee-records', {
    customerId: CID,
    amount,
    currency: 'USD',
    remark,
  });
  mustOk(res, `记通用费用 ${remark}`);
  return res.body.data as any;
}

async function balance(world: FleexWorld): Promise<number> {
  const res = await world.client.ompBalance(CID);
  mustOk(res, 'OMP 余额回读');
  const data = res.body.data as any;
  return Number(data.balance ?? data.amount ?? data);
}

After(async function (this: FleexWorld) {
  if (!empTok) return;
  for (const id of createdConnIds.splice(0)) {
    await this.client
      .request('POST', `/api/omp/integration/platform-connections/${id}/disconnect`, undefined, empTok)
      .catch(() => undefined);
  }
});

// ------------------------------------------------------------ R116-01

Then(
  '账单重复汇集语义正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    const rec = await genericFee(this, 10, `R116-DUP-${RUN}`);
    const before = await balance(this);

    const dup = await this.client.request(
      'POST',
      '/api/omp/bills',
      { customerId: CID, feeDocIds: [], genericFeeRecordIds: [rec.id, rec.id] },
      await employeeToken(),
    );
    assert.equal(dup.status, 400, `重复 id 汇集应 400，实际 ${dup.status}：${JSON.stringify(dup.body)}`);
    assert.ok(
      String(dup.body.message).includes('不得重复'),
      `拒绝须明示不得重复：${JSON.stringify(dup.body)}`,
    );
    assert.equal(await balance(this), before, '重复汇集拒绝后余额不得变动（不双过账）');

    const bill = await this.client.request(
      'POST',
      '/api/omp/bills',
      { customerId: CID, feeDocIds: [], genericFeeRecordIds: [rec.id] },
      await employeeToken(),
    );
    mustOk(bill, '单份汇集生成账单');
    const billData = bill.body.data as any;
    assert.equal(Number(billData.totalAmount), 10, `账单总额应恰 10，实际 ${billData.totalAmount}`);
    assert.equal(await balance(this), before - 10, '通用费用出账应恰扣一遍 10');

    const audit = await this.client.listAuditLogs({
      action: 'BILL_GENERATED',
      targetType: 'Bill',
      targetId: billData.id,
      size: 50,
    });
    mustOk(audit, 'BILL_GENERATED 审计回读');
    const rows = (audit.body.data as any).items as any[];
    assert.equal(rows.length, 1, `账单生成审计应恰一行：${JSON.stringify(rows)}`);
    assert.ok(
      String(rows[0].detail ?? '').includes(billData.docNo),
      `审计 detail 应含账单号：${JSON.stringify(rows[0])}`,
    );
  },
);

// ------------------------------------------------------------ R116-02

Then(
  '核销舍入零账单语义正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    const rec = await genericFee(this, 10, `R116-WO-${RUN}`);
    const bill = await this.client.request(
      'POST',
      '/api/omp/bills',
      { customerId: CID, feeDocIds: [], genericFeeRecordIds: [rec.id] },
      await employeeToken(),
    );
    mustOk(bill, '生成核销账单');
    const billId = (bill.body.data as any).id as number;
    mustOk(await this.client.auditBill(billId), '审核账单');
    mustOk(await this.client.omsConfirmBill(A, billId), 'OMS 确认账单');

    const tiny = await this.client.writeOffBill(billId, 0.00001);
    assert.equal(tiny.status, 400, `微额核销舍入归零应 400，实际 ${tiny.status}：${JSON.stringify(tiny.body)}`);
    const mid = await this.client.getBill(billId);
    mustOk(mid, '微额拒绝后账单详情');
    assert.equal(Number((mid.body.data as any).writtenOffAmount ?? 0), 0, '微额拒绝后已核销额应仍 0');

    const done = await this.client.writeOffBill(billId, 9.99999);
    mustOk(done, '9.99999 先舍入后校验应全额核销');
    assert.equal(Number((done.body.data as any).writtenOffAmount), 10, '已核销额应舍入为 10.0000');
    assert.equal((done.body.data as any).status, 'WRITTEN_OFF', '核满应转 WRITTEN_OFF');

    // 零额账单：+5/−5 汇集总额 0，确认即关闭不出清孤儿。
    const plus = await genericFee(this, 5, `R116-ZERO-P-${RUN}`);
    const minus = await genericFee(this, -5, `R116-ZERO-M-${RUN}`);
    const zeroBill = await this.client.request(
      'POST',
      '/api/omp/bills',
      { customerId: CID, feeDocIds: [], genericFeeRecordIds: [plus.id, minus.id] },
      await employeeToken(),
    );
    mustOk(zeroBill, '生成零额账单');
    const zeroId = (zeroBill.body.data as any).id as number;
    assert.equal(Number((zeroBill.body.data as any).totalAmount), 0, '零额账单总额应恰 0');
    mustOk(await this.client.auditBill(zeroId), '审核零额账单');
    const closed = await this.client.omsConfirmBill(A, zeroId);
    mustOk(closed, 'OMS 确认零额账单');
    assert.equal(
      (closed.body.data as any).status,
      'WRITTEN_OFF',
      `零额账单确认即应 WRITTEN_OFF 关闭，实际 ${(closed.body.data as any).status}`,
    );
  },
);

// ------------------------------------------------------------ R116-03

Then(
  'webhook非授权语义正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    seq += 1;
    const shop = `r116-${RUN.toLowerCase()}-${seq}.myshopify.com`;
    const connRes = await omp(this, 'POST', '/api/omp/integration/platform-connections', {
      customerId: CID,
      platformCode: 'shopify',
      shopCode: shop,
      shopName: 'R116 Demo',
      warehouseIds: [seed.WAREHOUSE_ID],
      directRelease: false,
      defaultChannelCode: 'USPS',
    });
    mustOk(connRes, '登记待授权 Shopify 连接');
    const conn = connRes.body.data as any;
    createdConnIds.push(conn.id);
    assert.equal(conn.status, 'PENDING_AUTHORIZATION', JSON.stringify(conn));

    const orderId = 116000000 + seq * 1000 + Math.floor(Math.random() * 900);
    const body = JSON.stringify({
      id: orderId,
      name: `#R116-${orderId}`,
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
    });
    const send = async (topic: string, eventId: string, payload: string) => {
      const sig = crypto.createHmac('sha256', WEBHOOK_SECRET).update(payload).digest('base64');
      const resp = await fetch(`${this.client.base}/openapi/v1/platform-webhooks/shopify`, {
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
    };

    const ignored = await send('orders/create', `r116-evt-${RUN}-${seq}`, body);
    assert.equal(ignored.status, 200, `非授权 webhook HTTP ${ignored.status} ${JSON.stringify(ignored.body)}`);
    assert.equal(
      ignored.body.data.outcome,
      'IGNORED_UNAUTHORIZED',
      `非授权连接订单 webhook 应明示忽略：${JSON.stringify(ignored.body.data)}`,
    );

    const poolRes = await omp(this, 'GET', '/api/omp/integration/order-pool');
    mustOk(poolRes, '订单池列表');
    assert.ok(
      !(poolRes.body.data as any[]).some((e) => e.externalOrderNo === String(orderId)),
      '非授权忽略的订单不得进订单池',
    );

    const excRes = await omp(this, 'GET', '/api/omp/integration/exceptions?status=OPEN');
    mustOk(excRes, '接口异常列表');
    const exc = (excRes.body.data as any[]).find(
      (e) =>
        String(e.reason ?? '').includes('非已授权状态') &&
        String(e.reason ?? '').includes(shop),
    );
    assert.ok(exc, `非授权忽略应在接口异常队列登记落点（含店铺）：${JSON.stringify(excRes.body.data)}`);

    // 解绑主题仍放行（状态门例外）。
    const un = await send('app/uninstalled', `r116-evt-${RUN}-${seq}-un`, '{}');
    assert.equal(un.status, 200, JSON.stringify(un.body));
    assert.equal(un.body.data.outcome, 'DEAUTHORIZED', '解绑主题在非授权状态仍应放行');
  },
);

// ------------------------------------------------------------ R116-04

Then(
  '充值审计语义正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    seq += 1;
    const serial = `R116-SERIAL-${RUN}-${seq}`;
    const res = await this.client.submitRecharge(A, CID, {
      amount: 10,
      currency: 'USD',
      serialNo: serial,
    });
    mustOk(res, 'OMS 提交充值');
    const rechargeId = (res.body.data as any).id as number;

    const audit = await this.client.listAuditLogs({
      action: 'RECHARGE_SUBMITTED',
      targetId: rechargeId,
      size: 50,
    });
    mustOk(audit, 'RECHARGE_SUBMITTED 审计回读');
    const rows = (audit.body.data as any).items as any[];
    assert.equal(rows.length, 1, `充值提交审计应恰一行：${JSON.stringify(rows)}`);
    assert.ok(
      !String(rows[0].detail ?? '').includes(serial),
      `审计 detail 不得落银行流水号：${JSON.stringify(rows[0])}`,
    );

    mustOk(await this.client.rejectRecharge(rechargeId), '驳回充值清理');
  },
);
