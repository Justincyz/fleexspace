import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import * as crypto from 'node:crypto';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 143 轮 · 深挖五十三轮黑盒（backend §173）：
 * ① 订单池放行建单步失败落点——自建仓推单进池后停用该仓，
 *    放行被停用仓守卫拒绝（4xx 明示），池单落 RELEASE_HELD
 *    「建单受阻: …」、接口异常队列 OPEN RELEASE_BLOCKED 绑
 *    池单/仓库（此前只回原状态无落点）；仓恢复启用后重放行
 *    成功 RELEASED（落点可出清、不卡死）。
 * ② PDA 并发同 clientActionId——8 并发同键提交 REVIEW_SCAN
 *    未知单，全部 200 回同一 NEEDS_CONFIRM 回执（未知复核单据），恰一条
 *    duplicate=false、其余 duplicate=true（只执行一次，
 *    此前双执行撞日志唯一约束 500）。
 * 造景同第 101/93 轮口径，外部单号/序列号带 RUN 唯一，
 * 连接收尾停用、设备收尾停用。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const CID = seed.CUSTOMER_ID;
const EMP_PW = 'R143Emp!2345';

let seq = 0;
let intTok: string | undefined;

async function token(world: FleexWorld): Promise<string> {
  if (intTok) return intTok;
  seq += 1;
  const admin = await employeeToken();
  const roleRes = await world.client.request(
    'POST',
    '/api/omp/roles',
    { name: `R143对接角色-${RUN}-${seq}`, ompPermissions: ['OMP-11.7'], wmsPermissions: [] },
    admin,
  );
  mustOk(roleRes, '建 R143 对接角色');
  const account = `r143int${RUN.toLowerCase()}${seq}`;
  const empRes = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: 'R143对接员工', password: EMP_PW, roleId: (roleRes.body.data as any).id },
    admin,
  );
  mustOk(empRes, '建 R143 对接员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R143 对接员工登录 HTTP ${login.status}`);
  intTok = body.data.token as string;
  return intTok;
}

async function omp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await token(world));
}

// ------------------------------------------------------------ R143-01

Then(
  '放行建单受阻落点语义正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    seq += 1;
    const whCode = `R143WH${RUN}${seq}`;
    const whRes = await this.client.createWarehouse({
      code: whCode,
      name: `R143 场景仓 ${whCode}`,
      currency: 'USD',
      timezone: 'America/Los_Angeles',
    });
    mustOk(whRes, '建 R143 场景仓');
    const whId = (whRes.body.data as any).id as number;

    const connRes = await omp(this, 'POST', '/api/omp/integration/connections', {
      customerId: CID,
      sourceSystemCode: `R143ERP-${RUN}-${seq}`,
      environment: 'PRODUCTION',
      warehouseIds: [whId],
      directRelease: false,
    });
    mustOk(connRes, '登记 R143 连接');
    const connId = (connRes.body.data as any).id as number;
    try {
      const approved = await omp(this, 'POST', `/api/omp/integration/connections/${connId}/approve`);
      mustOk(approved, '开通 R143 连接');
      const { appKey, secret } = approved.body.data as any;

      const no = `R143-${RUN}-ORD-${seq}`;
      const payload = JSON.stringify({
        externalOrderNo: no,
        businessIdentityKey: `PLAT-${no}`,
        platformOrderNo: `PLAT-${no}`,
        externalWarehouseCode: whCode,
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
      });
      const ts = String(Math.floor(Date.now() / 1000));
      const signature = crypto.createHmac('sha256', secret).update(`${ts}.${payload}`).digest('hex');
      const push = await fetch(`${this.client.base}/openapi/v1/orders`, {
        method: 'POST',
        headers: {
          'X-App-Key': appKey,
          'X-Timestamp': ts,
          'X-Signature': signature,
          'Content-Type': 'application/json',
        },
        body: payload,
      });
      const receipt = (await push.json()) as any;
      assert.equal(push.status, 200, `推单 HTTP ${push.status}：${JSON.stringify(receipt)}`);
      assert.equal(receipt.data.status, 'PENDING_RELEASE', JSON.stringify(receipt.data));

      const list = await omp(this, 'GET', '/api/omp/integration/order-pool');
      mustOk(list, '订单池列表');
      const entry = (list.body.data as any[]).find((e) => e.externalOrderNo === no);
      assert.ok(entry, `订单池应有外部单 ${no}`);

      // 推单后停用仓：放行建单步被守卫拒绝，须落点不回原状态。
      mustOk(await this.client.updateWarehouse(whId, { enabled: false }), '停用 R143 场景仓');
      const release = await omp(this, 'POST', `/api/omp/integration/order-pool/${entry.id}/release`);
      assert.ok(
        release.status >= 400 && release.status < 500,
        `停用仓放行应 4xx 明示拒绝，实际 ${release.status}：${JSON.stringify(release.body)}`,
      );

      const detail = await omp(this, 'GET', `/api/omp/integration/order-pool/${entry.id}`);
      mustOk(detail, '订单池详情回读');
      const held = (detail.body.data as any).entry;
      assert.equal(held.status, 'RELEASE_HELD', `建单受阻须落 RELEASE_HELD：${JSON.stringify(held)}`);
      assert.ok(
        String(held.holdReason).startsWith('建单受阻: '),
        `holdReason 应带建单受阻前缀：${held.holdReason}`,
      );
      assert.ok(!held.outboundDocNo, '建单受阻不得回填出库单号');

      const excRes = await omp(this, 'GET', '/api/omp/integration/exceptions?status=OPEN');
      mustOk(excRes, '接口异常列表');
      const exc = (excRes.body.data as any[]).find(
        (e) => e.type === 'RELEASE_BLOCKED' && e.poolEntryId === entry.id,
      );
      assert.ok(exc, `异常队列应有绑池单的 RELEASE_BLOCKED：${JSON.stringify(excRes.body.data)}`);
      assert.equal(exc.warehouseId, whId, '异常应绑受阻仓库');
      assert.ok(String(exc.reason).includes(no), `异常 reason 应含外部单号：${exc.reason}`);

      // 仓恢复启用后重放行：建单步不再受阻（推进到提交步，
      // 本仓无库存走超量截断待确认口径），证明 RELEASE_HELD
      // 可重放行出清、不卡死在建单步。
      mustOk(await this.client.updateWarehouse(whId, { enabled: true }), '恢复启用 R143 场景仓');
      const retry = await omp(this, 'POST', `/api/omp/integration/order-pool/${entry.id}/release`);
      assert.ok(
        retry.status === 200 || String(retry.body.message).includes('超量截断'),
        `恢复后重放行应越过建单步，实际 ${retry.status}：${JSON.stringify(retry.body)}`,
      );
      const detail2 = await omp(this, 'GET', `/api/omp/integration/order-pool/${entry.id}`);
      mustOk(detail2, '重放行后详情回读');
      assert.ok(
        !String((detail2.body.data as any).entry.holdReason ?? '').startsWith('建单受阻'),
        `重放行后不得仍卡建单受阻：${JSON.stringify((detail2.body.data as any).entry)}`,
      );
    } finally {
      await this.client.updateWarehouse(whId, { enabled: false }).catch(() => undefined);
      await omp(this, 'POST', `/api/omp/integration/connections/${connId}/disable`).catch(
        () => undefined,
      );
    }
  },
);

// ------------------------------------------------------------ R143-02

Then(
  'PDA 并发同键幂等语义正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    seq += 1;
    const serial = `R143-${RUN}-${seq}`;
    const issued = await this.client.issuePdaBindToken(seed.WAREHOUSE_ID);
    mustOk(issued, 'OMP 签发绑定令牌');
    const reg = await this.client.registerPdaDevice({
      bindToken: (issued.body.data as any).bindToken,
      deviceSerial: serial,
      vendor: 'UROVO',
      model: 'DT50',
      appVersion: '1.0.0',
    });
    mustOk(reg, 'WMS 设备注册');
    const dev = {
      deviceId: (reg.body.data as any).deviceId as number,
      credential: (reg.body.data as any).deviceCredential as string,
    };
    try {
      const action = {
        clientActionId: `r143-${RUN}-act${seq}`,
        action: 'REVIEW_SCAN',
        barcode: `R143-NOPE-${RUN}`,
        outboundOrderId: 999999999,
      };
      const results = await Promise.all(
        Array.from({ length: 8 }, () => this.client.pdaSubmitAction(dev, action)),
      );
      for (const r of results) {
        assert.equal(r.status, 200, `并发同键应全 200 回回执，实际 ${r.status}：${JSON.stringify(r.body)}`);
        assert.equal((r.body.data as any).result, 'NEEDS_CONFIRM', JSON.stringify(r.body.data));
        assert.equal((r.body.data as any).clientActionId, action.clientActionId);
      }
      const fresh = results.filter((r) => (r.body.data as any).duplicate === false);
      const dups = results.filter((r) => (r.body.data as any).duplicate === true);
      assert.equal(fresh.length, 1, `并发同键只执行一次，duplicate=false 应恰一条，实际 ${fresh.length}`);
      assert.equal(dups.length, 7, `其余七条应 duplicate=true，实际 ${dups.length}`);
    } finally {
      await this.client.disablePdaDevice(dev.deviceId).catch(() => undefined);
    }
  },
);
