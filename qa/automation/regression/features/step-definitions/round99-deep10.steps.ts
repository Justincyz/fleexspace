import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 99 轮 · 深挖十轮黑盒（backend/README §131）。
 * ① 并发双提交同一出库草稿单：恰一 200/SUBMITTED、另一 4xx，
 *    锁定相对基线恰 +成单量一次（不得双锁）；收尾截单直取消
 *    释放锁定回基线。D-99-01 已修复（backend §132），第 100 轮
 *    去隔离原断言复跑。
 * ② 入库链造景至上架行后并发双完成同一行全量：后到者或
 *    4xx 拒绝、或按 PutawayService 既有幂等口径 200 直接
 *    返回已完成单；无论哪种，上架行 doneQty 恰全量、库存
 *    总量相对基线恰 +全量一次（不得丢失更新/双入账）。
 * ③ 提交后经通用费用账单把演示客户余额打负，再走波次→拣货
 *    →复核→称重→打包→出库完成：实扣落 BALANCE_NEGATIVE
 *    OPEN 异常挂已 SHIPPED 单；dispose RETURN_TO_PENDING
 *    只关异常（RESOLVED），单据 OMS/WMS 仍 SHIPPED 不复活。
 *    收尾充值恢复余额至造景前基线，不污染下游卷。
 * ④ 波次内标记异常→confirmAbnormal 落 OPEN 异常后，再次
 *    confirmAbnormal 须 4xx 拒绝（队列恰一张 OPEN），
 *    removeAbnormal 须 4xx 不得绕过处置；dispose
 *    RETURN_TO_PENDING 出清回 PENDING，收尾截单取消。
 * 造景坐标 = 演示客户/种子产品（相对基线断言，不钉绝对量）；
 * 财务员工经 REST 建角色+员工（同第 94 轮口径）。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const A = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;
const PID = seed.PRODUCT_ID_SKU;
const EMP_PW = 'R99Emp!2345';

let seq = 0;
let finTok: string | undefined;

function approx(a: number, b: number): boolean {
  return Math.abs(a - b) < 0.00005;
}

async function stock(world: FleexWorld) {
  const res = await world.client.stockSummary(CID, PID);
  mustOk(res, '种子产品库存汇总');
  return res.body.data as { total: number; available: number; locked: number };
}

async function balance(world: FleexWorld): Promise<number> {
  const res = await world.client.ompBalance(CID);
  mustOk(res, '演示客户余额');
  return Number(res.body.data);
}

async function openExceptionsOf(world: FleexWorld, orderId: number): Promise<any[]> {
  const res = await world.client.omsOpenExceptions(A, CID);
  mustOk(res, 'OMS 异常队列');
  return (res.body.data as any[]).filter(
    (e) => e.outboundOrderId === orderId && e.status === 'OPEN',
  );
}

async function orderStatuses(world: FleexWorld, orderId: number) {
  const res = await world.client.wmsOrderView(orderId);
  mustOk(res, 'WMS 订单视图');
  const order = (res.body.data as any).order;
  return { oms: order.omsStatus as string, wms: order.wmsStatus as string };
}

/** 截单直取消收尾：释放锁定、单据终态，不留处理队列残留。 */
async function interceptCancel(world: FleexWorld, orderId: number) {
  const req = await world.client.requestInterception(orderId, 'R99 收尾截单');
  mustOk(req, 'R99 收尾发起截单');
  const conf = await world.client.confirmInterception((req.body.data as any).id);
  mustOk(conf, 'R99 收尾确认截单');
}

async function financeToken(world: FleexWorld): Promise<string> {
  if (finTok) return finTok;
  seq += 1;
  const admin = await employeeToken();
  const roleRes = await world.client.request(
    'POST',
    '/api/omp/roles',
    {
      name: `R99fin角色-${RUN}-${seq}`,
      ompPermissions: ['OMP-10.1.7', 'OMP-10.1.1'],
      wmsPermissions: [],
    },
    admin,
  );
  mustOk(roleRes, '建 R99 财务角色');
  const account = `r99fin${RUN.toLowerCase()}${seq}`;
  const empRes = await world.client.request(
    'POST',
    '/api/omp/employees',
    {
      account,
      name: 'R99财务员工',
      password: EMP_PW,
      roleId: (roleRes.body.data as any).id,
    },
    admin,
  );
  mustOk(empRes, '建 R99 财务员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R99 财务员工登录 HTTP ${login.status}`);
  finTok = body.data.token as string;
  return finTok;
}

Then(
  '并发双提交出库语义正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    const qty = 2;
    const before = await stock(this);
    const created = await this.client.createOutboundOrder(A, CID, PID, qty);
    mustOk(created, '建 R99 出库草稿单');
    const orderId = (created.body.data as any).id as number;

    const results = await Promise.all([
      this.client.submitOutboundOrder(A, orderId),
      this.client.submitOutboundOrder(A, orderId),
    ]);
    const after = await stock(this);
    assert.equal(
      after.locked - before.locked,
      qty,
      `锁定应恰 +${qty} 一次不得双锁，实际变动 ${after.locked - before.locked}`,
    );
    assert.equal(
      before.available - after.available,
      qty,
      `可用应恰 -${qty} 一次，实际变动 ${after.available - before.available}`,
    );

    const ok = results.filter(
      (r) => r.status === 200 && r.body.data?.outcome === 'SUBMITTED',
    );
    const blocked = results.filter((r) => !(r.status === 200 && r.body.data?.outcome === 'SUBMITTED'));
    try {
      assert.equal(
        ok.length,
        1,
        `并发双提交恰一 SUBMITTED，实际 ${results.map((r) => `${r.status}/${r.body.data?.outcome ?? r.body.code}`)}`,
      );
      assert.equal(blocked.length, 1, '并发双提交恰一被拦下');
      assert.ok(
        blocked[0].status >= 400 && blocked[0].status < 500,
        `被拦提交应为 4xx 明示，实际 ${blocked[0].status}：${JSON.stringify(blocked[0].body)}`,
      );
    } finally {
      await interceptCancel(this, orderId);
      const restored = await stock(this);
      assert.equal(restored.locked, before.locked, '截单取消后锁定应回基线');
    }
  },
);

Then(
  '并发双上架完成语义正确',
  { timeout: 180000 },
  async function (this: FleexWorld) {
    seq += 1;
    const qty = 6;
    const before = await stock(this);
    const created = await this.client.createInboundOrder(A, {
      customerId: CID,
      warehouseId: seed.WAREHOUSE_ID,
      arrivalType: 'CARTON',
      trackingNo: `R99-IN-${RUN}-${seq}`,
      lines: [{ productId: PID, forecastQty: qty }],
    });
    mustOk(created, '建 R99 入库单');
    const inboundId = (created.body.data as any).id as number;
    mustOk(await this.client.submitInboundOrder(A, inboundId), '提交 R99 入库单');
    mustOk(await this.client.approveInbound(inboundId), '审核 R99 入库单');
    const detail = await this.client.wmsInboundDetail(inboundId);
    mustOk(detail, 'R99 入库详情');
    const lineId = (detail.body.data as any).lines[0].id as number;
    mustOk(await this.client.receiveInbound(inboundId, [{ lineId, qty }]), 'R99 收货');
    mustOk(await this.client.finishReceiving(inboundId), 'R99 结束收货');
    const pos = await this.client.putawayOrders(inboundId);
    mustOk(pos, 'R99 上架单列表');
    const po = (pos.body.data as any[])[0];
    assert.ok(po, '应生成上架单');
    const linesRes = await this.client.putawayLines(po.id);
    mustOk(linesRes, 'R99 上架行列表');
    const line = (linesRes.body.data as any[])[0];
    assert.ok(line, '应生成上架行');
    const locationId = await this.client.seedPositiveLocationId();

    const results = await Promise.all([
      this.client.completePutawayLine(po.id, line.id, locationId, qty),
      this.client.completePutawayLine(po.id, line.id, locationId, qty),
    ]);
    const ok = results.filter((r) => r.status === 200);
    assert.ok(
      ok.length >= 1,
      `并发双上架完成至少一成功，实际状态 ${results.map((r) => r.status)}`,
    );
    for (const r of results) {
      assert.ok(
        r.status === 200 || (r.status >= 400 && r.status < 500),
        `后到上架应幂等 200 或 4xx 明示，实际 ${r.status}：${JSON.stringify(r.body)}`,
      );
    }

    const linesAfter = await this.client.putawayLines(po.id);
    mustOk(linesAfter, '上架后行回读');
    assert.equal(
      (linesAfter.body.data as any[])[0].doneQty,
      qty,
      `上架行 doneQty 应恰全量 ${qty} 不得双计`,
    );
    const after = await stock(this);
    assert.equal(
      after.total - before.total,
      qty,
      `库存总量应恰 +${qty} 一次不得双入账/丢失，实际变动 ${after.total - before.total}`,
    );
  },
);

Then(
  '已发货单异常处置语义正确',
  { timeout: 180000 },
  async function (this: FleexWorld) {
    seq += 1;
    const balanceBefore = await balance(this);
    try {
      const created = await this.client.createOutboundOrder(A, CID, PID, 1);
      mustOk(created, '建 R99 已发货异常造景单');
      const orderId = (created.body.data as any).id as number;
      const submitted = await this.client.submitOutboundOrder(A, orderId);
      mustOk(submitted, '提交 R99 已发货异常造景单');
      assert.equal(submitted.body.data?.outcome, 'SUBMITTED', '造景单应提交成功');

      // 提交后把余额打负：通用费用生成账单出账扣款至约 -30
      const fin = await financeToken(this);
      const drain = Math.round((Math.max(balanceBefore, 0) + 30) * 100) / 100;
      const rec = await this.client.request(
        'POST',
        '/api/omp/generic-fee-records',
        { customerId: CID, amount: drain, currency: 'USD', remark: `R99-DRAIN-${RUN}-${seq}` },
        fin,
      );
      mustOk(rec, '记 R99 通用费用（打负余额造景）');
      const billRes = await this.client.request(
        'POST',
        '/api/omp/bills',
        {
          customerId: CID,
          feeDocIds: [],
          genericFeeRecordIds: [(rec.body.data as any).id],
        },
        await employeeToken(),
      );
      mustOk(billRes, '生成 R99 账单（打负余额造景）');
      const drained = await balance(this);
      assert.ok(drained < 0, `造景后余额应为负，实际 ${drained}`);

      const wave = await this.client.manualWave([orderId]);
      mustOk(wave, 'R99 手工建波次');
      mustOk(await this.client.completePicking((wave.body.data as any).id), 'R99 完成拣货');
      mustOk(await this.client.inspectOrder(orderId), 'R99 整单复核');
      mustOk(await this.client.weighOrder(orderId, 0.5), 'R99 称重');
      mustOk(
        await this.client.packOrder(orderId, [
          { weightKg: 0.5, lengthCm: 10, widthCm: 8, heightCm: 5 },
        ]),
        'R99 打包',
      );
      mustOk(await this.client.completeOutbound(orderId), 'R99 出库完成');

      const shipped = await orderStatuses(this, orderId);
      assert.equal(shipped.oms, 'SHIPPED', `出库后 OMS 应 SHIPPED，实际 ${shipped.oms}`);
      assert.equal(shipped.wms, 'SHIPPED', `出库后 WMS 应 SHIPPED，实际 ${shipped.wms}`);

      const open = await openExceptionsOf(this, orderId);
      const negative = open.filter((e) => e.type === 'BALANCE_NEGATIVE');
      assert.equal(
        negative.length,
        1,
        `实扣后应恰落一张 BALANCE_NEGATIVE OPEN 异常，实际 ${JSON.stringify(open.map((e) => e.type))}`,
      );

      const disposed = await this.client.disposeException(
        negative[0].id,
        'RETURN_TO_PENDING',
      );
      mustOk(disposed, '处置已发货单实扣异常');
      assert.equal(
        (disposed.body.data as any).status,
        'RESOLVED',
        '已发货单异常处置应能出清关单',
      );
      const afterDispose = await orderStatuses(this, orderId);
      assert.equal(
        afterDispose.oms,
        'SHIPPED',
        `处置不得复活已发货单 OMS，实际 ${afterDispose.oms}`,
      );
      assert.equal(
        afterDispose.wms,
        'SHIPPED',
        `处置不得复活已发货单 WMS，实际 ${afterDispose.wms}`,
      );
      assert.equal(
        (await openExceptionsOf(this, orderId)).length,
        0,
        '处置后该单 OPEN 异常应清零（无孤儿状态）',
      );
    } finally {
      // 恢复余额至造景前基线，不污染下游卷
      const current = await balance(this).catch(() => balanceBefore);
      const restore = Math.round((balanceBefore - current) * 100) / 100;
      if (restore > 0) {
        const sub = await this.client.submitRecharge(A, CID, {
          currency: 'USD',
          amount: restore,
          serialNo: `R99-RESTORE-${RUN}-${seq}`,
        });
        mustOk(sub, 'R99 恢复余额充值提交');
        mustOk(
          await this.client.approveRecharge((sub.body.data as any).id),
          'R99 恢复余额充值审核',
        );
        const restored = await balance(this);
        assert.ok(
          approx(restored, balanceBefore),
          `余额应恢复基线 ${balanceBefore}，实际 ${restored}`,
        );
      }
    }
  },
);

Then(
  '异常重复确认拒绝语义正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    const created = await this.client.createOutboundOrder(A, CID, PID, 1);
    mustOk(created, '建 R99 异常确认造景单');
    const orderId = (created.body.data as any).id as number;
    const submitted = await this.client.submitOutboundOrder(A, orderId);
    mustOk(submitted, '提交 R99 异常确认造景单');
    assert.equal(submitted.body.data?.outcome, 'SUBMITTED', '造景单应提交成功');
    const wave = await this.client.manualWave([orderId]);
    mustOk(wave, 'R99 手工建波次');
    mustOk(await this.client.markAbnormalInWave(orderId), 'R99 波次内标记异常');

    mustOk(await this.client.confirmAbnormal(orderId, 'R99 库位无货'), '首次确认异常');
    const open = await openExceptionsOf(this, orderId);
    assert.equal(open.length, 1, `确认后 OPEN 异常恰一张，实际 ${open.length}`);

    const again = await this.client.confirmAbnormal(orderId, 'R99 重复确认');
    assert.ok(
      again.status >= 400 && again.status < 500,
      `重复确认应 4xx 拒绝，实际 ${again.status}：${JSON.stringify(again.body)}`,
    );
    assert.equal(
      (await openExceptionsOf(this, orderId)).length,
      1,
      '重复确认被拒后 OPEN 异常仍恰一张不得落第二张',
    );

    const bypass = await this.client.removeAbnormal(orderId);
    assert.ok(
      bypass.status >= 400 && bypass.status < 500,
      `有 OPEN 异常时 removeAbnormal 应 4xx 拒绝，实际 ${bypass.status}：${JSON.stringify(bypass.body)}`,
    );
    const held = await orderStatuses(this, orderId);
    assert.equal(held.wms, 'ABNORMAL_HOLD', `单据应仍异常挂起，实际 WMS ${held.wms}`);
    assert.equal(held.oms, 'ABNORMAL', `单据应仍异常态，实际 OMS ${held.oms}`);

    const disposed = await this.client.disposeException(open[0].id, 'RETURN_TO_PENDING');
    mustOk(disposed, '处置异常出清回待处理');
    const back = await orderStatuses(this, orderId);
    assert.equal(back.wms, 'PENDING', `处置后 WMS 应回 PENDING，实际 ${back.wms}`);
    assert.equal(
      (await openExceptionsOf(this, orderId)).length,
      0,
      '处置后 OPEN 异常应清零',
    );

    await interceptCancel(this, orderId);
  },
);
