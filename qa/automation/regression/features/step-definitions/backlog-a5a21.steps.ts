import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import type { FleexWorld } from '../support/world';
import type { ApiResult } from '../../../lib/api-client';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken, omsToken } from '../../../lib/auth';
import { DEMO_CREDENTIALS } from '../../../fixtures/scenarios';
import { mustOk } from './wp07.steps';

/**
 * 第 62 轮 · 盘点 A5 + A19/A20/A21 后端读面 step 定义。
 * 口径：backend/README §89（库存内核库位归属守卫四入口：
 * putaway 入账 / createTransfer 目标 / startStocktake 按库位 /
 * putawayBox 按箱，跨仓回 VALIDATION_FAILED「库位不属于该
 * 仓库」，本仓虚拟落点不豁免归属但照常放行）+ §90（OMP
 * 箱/退货库存、角色候选、OMS 通用费用明细三读面，契约
 * OMP v1.0.35 / OMS v1.0.30）。页面腿归 E2E
 * omp/oms-backlog-a14a21，本文件只核 REST 数据面。
 * 造景：隔离双仓 + 场景产品走 REST；通用费用财务身份同
 * generic-fee 卷（qaauto 无 OMP-10 节点，建角色/员工以
 * 本人令牌记账，场景内作废清理不留演示客户未作废记录）。
 */
const seed = loadSeedEnv();
const CID = seed.CUSTOMER_ID;
const A = seed.OMS_ACCOUNT;
const RUN = Date.now().toString(36);

function assertCrossWarehouseBlocked(res: ApiResult, where: string) {
  assert.equal(res.status, 400, `${where} 跨仓应回 400，实际 ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.code, 'VALIDATION_FAILED', `${where} 错误码实际 ${res.body.code}`);
  assert.ok(
    String(res.body.message ?? '').includes('库位不属于该仓库'),
    `${where} 文案应含「库位不属于该仓库」，实际 ${res.body.message}`,
  );
}

async function makeWarehouse(world: FleexWorld, code: string) {
  const w = await world.client.createWarehouse({
    code,
    name: `R62 隔离仓 ${code}`,
    currency: 'USD',
    timezone: 'America/Los_Angeles',
    address: '1 Auto Way',
  });
  mustOk(w, `建仓 ${code}`);
  const warehouseId = w.body.data.id as number;
  const z = await world.client.createZone(warehouseId, `${code}-ZP`, 'POSITIVE');
  mustOk(z, `建库区 ${code}`);
  const zoneId = z.body.data.id as number;
  const loc = await world.client.createLocation(zoneId, `${code}-L01`);
  mustOk(loc, `建库位 ${code}`);
  return { warehouseId, zoneId, locationId: loc.body.data.id as number };
}

async function makeProduct(world: FleexWorld, sku: string): Promise<number> {
  const res = await world.client.createOmsProduct(A, CID, {
    sku,
    name: `R62 产品 ${sku}`,
    lengthCm: 10,
    widthCm: 8,
    heightCm: 5,
    weightKg: 0.5,
  });
  mustOk(res, `建产品 ${sku}`);
  const productId = res.body.data.id as number;
  const m = await world.client.maintainProduct(productId, {
    lengthCm: 10,
    widthCm: 8,
    heightCm: 5,
    weightKg: 0.5,
  });
  mustOk(m, `新品维护 ${sku}`);
  return productId;
}

/** 入库预报→提交→审核→收货→结束收货，返回上架单行坐标。 */
async function inboundReadyToPutaway(
  world: FleexWorld,
  warehouseId: number,
  productId: number,
  qty: number,
  tracking: string,
  box?: { mark: string; barcode: string },
) {
  const created = await world.client.createInboundOrder(A, {
    customerId: CID,
    warehouseId,
    arrivalType: 'CARTON',
    trackingNo: tracking,
    lines: [{ productId, forecastQty: qty }],
  });
  mustOk(created, '建入库单');
  const inboundId = created.body.data.id as number;
  mustOk(await world.client.submitInboundOrder(A, inboundId), '提交入库单');
  mustOk(await world.client.approveInbound(inboundId), '审核入库单');
  if (box) {
    const recv = await world.client.receiveBox(inboundId, box.mark, productId, qty, {
      boxBarcode: box.barcode,
      asBox: true,
    });
    mustOk(recv, '按箱收货');
  } else {
    const detail = await world.client.wmsInboundDetailIn(inboundId, warehouseId);
    mustOk(detail, '入库详情');
    const lineId = (detail.body.data as any).lines[0].id as number;
    mustOk(await world.client.receiveInbound(inboundId, [{ lineId, qty }]), '收货');
  }
  mustOk(await world.client.finishReceiving(inboundId), '结束收货');
  const pos = await world.client.putawayOrders(inboundId);
  mustOk(pos, '上架单列表');
  const po = (pos.body.data as any[])[0];
  assert.ok(po, '应生成上架单');
  const lines = await world.client.putawayLines(po.id);
  mustOk(lines, '上架行列表');
  const line = (lines.body.data as any[])[0];
  assert.ok(line, '应生成上架行');
  return { inboundId, putawayOrderId: po.id as number, line };
}

Then(
  '跨仓库位四入口均被拦截且本仓虚拟库位上架放行',
  { timeout: 180_000 },
  async function (this: FleexWorld) {
    const whA = await makeWarehouse(this, `R62A${RUN}`.toUpperCase().slice(0, 20));
    const whB = await makeWarehouse(this, `R62B${RUN}`.toUpperCase().slice(0, 20));
    // 本仓虚拟库位（异常落点形态）：经 OMP 建库位面 systemVirtual=true。
    const vloc = await this.client.empPost(`/api/omp/zones/${whA.zoneId}/locations`, {
      code: `R62A${RUN}-VIR`.toUpperCase().slice(0, 24),
      systemVirtual: true,
    });
    mustOk(vloc, '建本仓虚拟库位');
    const virtualLocationId = vloc.body.data.id as number;
    assert.equal(vloc.body.data.systemVirtual, true, '虚拟库位标记应为真');

    const productId = await makeProduct(this, `R62-SKU-${RUN}`);

    // 入口一 putaway 入账：跨仓目标拦、账本不动；本仓普通位与虚拟位放行。
    const first = await inboundReadyToPutaway(
      this, whA.warehouseId, productId, 10, `R62-IN1-${RUN}`,
    );
    const blocked1 = await this.client.completePutawayLine(
      first.putawayOrderId, first.line.id, whB.locationId, 10,
    );
    assertCrossWarehouseBlocked(blocked1, '上架入账');
    const linesAfterBlock = await this.client.putawayLines(first.putawayOrderId);
    mustOk(linesAfterBlock, '拦截后上架行回读');
    assert.equal(
      (linesAfterBlock.body.data as any[])[0].doneQty, 0,
      '跨仓拦截后上架行 doneQty 应仍为 0',
    );
    const summary0 = await this.client.stockSummaryIn(CID, whA.warehouseId, productId);
    mustOk(summary0, '拦截后库存汇总');
    assert.equal(summary0.body.data.total, 0, '跨仓拦截后账本总量应为 0（分毫不动）');

    mustOk(
      await this.client.completePutawayLine(first.putawayOrderId, first.line.id, whA.locationId, 6),
      '本仓普通库位上架 6 件',
    );
    mustOk(
      await this.client.completePutawayLine(first.putawayOrderId, first.line.id, virtualLocationId, 4),
      '本仓虚拟库位上架 4 件（异常落点不误伤）',
    );
    const summary1 = await this.client.stockSummaryIn(CID, whA.warehouseId, productId);
    mustOk(summary1, '上架后库存汇总');
    assert.equal(summary1.body.data.total, 10, '本仓两落点合计入账 10 件');

    // 入口二 createTransfer：目标跨仓拦、源行不动。
    const stock = await this.client.locationStock(whA.warehouseId, {
      customerId: CID, productId, locationId: whA.locationId,
    });
    mustOk(stock, '源行回读');
    const source = (stock.body.data.items as any[])[0];
    assert.ok(source, '本仓普通库位应有账本行');
    assert.equal(source.qtyTotal, 6, '源行总量 6');
    const blocked2 = await this.client.createTransfer(source.id, whB.locationId, 2);
    assertCrossWarehouseBlocked(blocked2, '移库目标');
    const stockAfter = await this.client.locationStock(whA.warehouseId, {
      customerId: CID, productId, locationId: whA.locationId,
    });
    mustOk(stockAfter, '移库拦截后源行回读');
    assert.equal(
      (stockAfter.body.data.items as any[])[0].qtyTotal, 6,
      '移库跨仓拦截后源行总量分毫不动',
    );

    // 入口三 startStocktake 按库位：他仓库位明示拦截、本仓照常（后取消解冻）。
    const blocked3 = await this.client.startStocktakeIn(
      CID, whA.warehouseId, 'LOCATION', undefined, whB.locationId,
    );
    assertCrossWarehouseBlocked(blocked3, '按库位盘点');
    const ownStocktake = await this.client.startStocktakeIn(
      CID, whA.warehouseId, 'LOCATION', undefined, whA.locationId,
    );
    mustOk(ownStocktake, '本仓按库位盘点发起');
    mustOk(await this.client.cancelStocktake(ownStocktake.body.data.id), '取消本仓盘点解冻');

    // 入口四 putawayBox 按箱：跨仓拦、箱行不落；本仓放行且 OMP 箱读面可见（A19）。
    const barcode = `R62-BOX-${RUN}`;
    const boxInbound = await inboundReadyToPutaway(
      this, whA.warehouseId, productId, 8, `R62-IN2-${RUN}`,
      { mark: `R62-MARK-${RUN}`, barcode },
    );
    assert.equal(boxInbound.line.asBox, true, '上架行应为整箱形态');
    const blocked4 = await this.client.completePutawayLine(
      boxInbound.putawayOrderId, boxInbound.line.id, whB.locationId, 8,
    );
    assertCrossWarehouseBlocked(blocked4, '按箱上架');
    const boxesBefore = await this.client.empGet(
      `/api/omp/inventory/boxes?customerId=${CID}&warehouseId=${whA.warehouseId}&productId=${productId}`,
    );
    mustOk(boxesBefore, '按箱拦截后 OMP 箱读面');
    assert.equal(
      (boxesBefore.body.data as any[]).length, 0,
      '按箱跨仓拦截后箱库存行不应落账',
    );
    mustOk(
      await this.client.completePutawayLine(
        boxInbound.putawayOrderId, boxInbound.line.id, whA.locationId, 8,
      ),
      '本仓按箱上架',
    );
    const boxesAfter = await this.client.empGet(
      `/api/omp/inventory/boxes?customerId=${CID}&warehouseId=${whA.warehouseId}&productId=${productId}`,
    );
    mustOk(boxesAfter, '本仓按箱上架后 OMP 箱读面');
    const boxRow = (boxesAfter.body.data as any[]).find((r) => r.boxBarcode === barcode);
    assert.ok(boxRow, `OMP 箱读面应含箱条码 ${barcode} 行`);
    assert.equal(boxRow.qtyBoxes, 1, '箱数 1');
    assert.equal(boxRow.qtyPerBox, 8, '每箱 8 件');
    assert.equal(boxRow.locationId, whA.locationId, '箱落点为本仓库位');
  },
);

Then('箱库存与退货库存读面口径正确', async function (this: FleexWorld) {
  // 退货库存：种子次品夹具产品只回次品行、与汇总 defectiveTotal 同源。
  assert.ok(seed.PRODUCT_ID_DEFECT, '种子坐标应含 PRODUCT_ID_DEFECT');
  const defectId = seed.PRODUCT_ID_DEFECT!;
  const returns = await this.client.empGet(
    `/api/omp/inventory/returns?customerId=${CID}&warehouseId=${seed.WAREHOUSE_ID}&productId=${defectId}`,
  );
  mustOk(returns, 'OMP 退货库存读面');
  const rows = returns.body.data as any[];
  assert.ok(rows.length > 0, '次品夹具产品退货库存应有行');
  for (const r of rows) {
    assert.equal(r.quality, 'DEFECTIVE', '退货库存只回次品行');
    assert.ok(r.qtyTotal > 0, '退货库存只回尚有存量行');
  }
  const summary = await this.client.empGet(
    `/api/omp/inventory/stock?customerId=${CID}&warehouseId=${seed.WAREHOUSE_ID}&productId=${defectId}`,
  );
  mustOk(summary, 'OMP 库存汇总');
  const sum = rows.reduce((acc, r) => acc + r.qtyTotal, 0);
  assert.equal(
    sum, summary.body.data.defectiveTotal,
    '退货库存行合计应与汇总 defectiveTotal 同源一致',
  );

  // 无箱/无次品的场景新产品两读面均空集（不冒充、不串行）。
  const freshId = await makeProduct(this, `R62-EMPTY-${RUN}`);
  const emptyBoxes = await this.client.empGet(
    `/api/omp/inventory/boxes?customerId=${CID}&warehouseId=${seed.WAREHOUSE_ID}&productId=${freshId}`,
  );
  mustOk(emptyBoxes, '新产品箱读面');
  assert.deepEqual(emptyBoxes.body.data, [], '新产品箱库存应为空集');
  const emptyReturns = await this.client.empGet(
    `/api/omp/inventory/returns?customerId=${CID}&warehouseId=${seed.WAREHOUSE_ID}&productId=${freshId}`,
  );
  mustOk(emptyReturns, '新产品退货读面');
  assert.deepEqual(emptyReturns.body.data, [], '新产品退货库存应为空集');
});

Then('角色候选只回编号与名称且升序', async function (this: FleexWorld) {
  const res = await this.client.empGet('/api/omp/roles');
  mustOk(res, '角色候选读面');
  const roles = res.body.data as any[];
  assert.ok(roles.length > 0, '角色候选不应为空');
  const ids = roles.map((r) => r.id as number);
  assert.deepEqual(ids, [...ids].sort((x, y) => x - y), '角色候选 id 升序');
  for (const r of roles) {
    assert.deepEqual(
      Object.keys(r).sort(), ['id', 'name'],
      '角色候选只回 id+name，权限集不出本面',
    );
    assert.ok(String(r.name ?? '').length > 0, '角色名不应为空');
  }
});

Then(
  'OMS 通用费用明细账号定界且已作废隐藏未知账号拦截',
  { timeout: 120_000 },
  async function (this: FleexWorld) {
    // 财务身份造景（同 generic-fee 卷：qaauto 无 OMP-10.1.7）。
    const role = await this.client.request(
      'POST', '/api/omp/roles',
      { name: `R62通用费用-${RUN}`, ompPermissions: ['OMP-10.1.7', 'OMP-10.1.1'], wmsPermissions: [] },
      await employeeToken(),
    );
    mustOk(role, '建财务角色');
    const account = `r62fin${RUN}`.slice(0, 32);
    const emp = await this.client.request(
      'POST', '/api/omp/employees',
      { account, name: `R62财务-${RUN}`, password: DEMO_CREDENTIALS.omsPassword, roleId: role.body.data.id },
      await employeeToken(),
    );
    mustOk(emp, '建财务员工');
    const login = await fetch(`${this.client.base}/api/omp/auth/login`, {
      method: 'POST',
      headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
      body: JSON.stringify({ account, password: DEMO_CREDENTIALS.omsPassword }),
    });
    const loginBody = (await login.json()) as any;
    assert.equal(login.status, 200, `财务员工登录 HTTP ${login.status}`);
    const finToken = loginBody.data.token as string;

    const remarkLive = `R62通用费用明细-${RUN}`;
    const remarkVoid = `R62通用费用作废-${RUN}`;
    const mk = async (amount: number, remark: string) => {
      const r = await this.client.request(
        'POST', '/api/omp/generic-fee-records',
        { customerId: CID, amount, currency: 'USD', remark },
        finToken,
      );
      mustOk(r, `记通用费用 ${remark}`);
      return r.body.data as any;
    };
    const live = await mk(17.25, remarkLive);
    const voided = await mk(3.5, remarkVoid);
    try {
      const voidRes = await this.client.request(
        'POST', `/api/omp/generic-fee-records/${voided.id}/void`,
        { reason: 'R62 核验作废' }, finToken,
      );
      mustOk(voidRes, '作废通用费用');

      const token = await omsToken(A);
      const list = await this.client.get(
        `/api/oms/billing/generic-fee-records?account=${encodeURIComponent(A)}`, token,
      );
      mustOk(list, 'OMS 通用费用明细');
      const rows = list.body.data as any[];
      const liveRow = rows.find((r) => r.id === live.id);
      assert.ok(liveRow, 'OMS 明细应含未作废记录');
      assert.equal(Number(liveRow.amount), 17.25, 'OMS 明细金额');
      assert.equal(liveRow.currency, 'USD', 'OMS 明细币种');
      assert.equal(liveRow.remark, remarkLive, 'OMS 明细备注');
      assert.ok(
        !rows.some((r) => r.id === voided.id),
        '已作废记录不出 OMS 客户面',
      );

      const unknown = await this.client.get(
        `/api/oms/billing/generic-fee-records?account=r62-unknown-${RUN}`, token,
      );
      // 严格令牌模式下令牌账号与参数账号不一致先于账号解析被
      // 安全层 403 拦截（backend §90 的未知账号 404 为服务层
      // 口径，黑盒不可达——不冒充，登记于第 62 轮报告）。
      assert.equal(unknown.status, 403, `未知账号应被令牌账号核对拦截 403，实际 ${unknown.status}`);
    } finally {
      // 清理：未作废记录作废，不留演示客户残留（失败不掩盖断言结果）。
      await this.client
        .request('POST', `/api/omp/generic-fee-records/${live.id}/void`, { reason: 'R62 清理' }, finToken)
        .catch(() => undefined);
    }
  },
);
