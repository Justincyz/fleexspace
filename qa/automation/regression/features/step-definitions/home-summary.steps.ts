import { Given, When, Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import type { FleexWorld } from '../support/world';
import type { ApiResult } from '../../../lib/api-client';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken, loginOms, omsToken } from '../../../lib/auth';
import { DEMO_CREDENTIALS } from '../../../fixtures/scenarios';
import { trustDeviceForAdminAccount, deleteTrustedDeviceFixture } from '../../../lib/db';

/**
 * 第 58 轮 · 三端首页真实数据 step 定义（WP-10 盘点 #1–#5）。
 * 相对基线增量断言：隔离客户产品审核 + 入库收货上架真实链驱动
 * OMS approvedProductCount、OMP 全租户汇总、WMS 当前仓五队列/两值。
 */
const seed = loadSeedEnv();
const TENANT = seed.TENANT_ID;
const WH = seed.WAREHOUSE_ID;
const DEVICE = seed.OMS_DEVICE_ID ?? 'dev-automation-device';
const RUN = `${Date.now().toString(36)}h`;
let counter = 0;
const uniq = (p: string) => `${p}${RUN}${++counter}`;

function mustOk(res: ApiResult, what: string) {
  assert.equal(res.status, 200, `${what} HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.code, '0', `${what} 业务码 ${res.body.code}`);
}

async function ompSummary(world: FleexWorld) {
  const res = await world.client.get('/api/omp/home/summary', await employeeToken());
  mustOk(res, '读 OMP 首页汇总');
  return res.body.data as any;
}

async function wmsSummary(world: FleexWorld) {
  const res = await world.client.get(
    `/api/wms/home/summary?warehouseId=${WH}`,
    await employeeToken(),
  );
  mustOk(res, '读 WMS 首页汇总');
  return res.body.data as any;
}

async function omsStock(world: FleexWorld) {
  const admin = world.r58Admin!;
  const res = await world.client.get(
    `/api/oms/report/stock?account=${encodeURIComponent(admin)}`,
    await omsToken(admin),
  );
  mustOk(res, '读 OMS 首页库存汇总');
  return res.body.data as any;
}

After({ timeout: 60_000 }, async function (this: FleexWorld) {
  for (const id of this.r58TrustedAccountIds) {
    await deleteTrustedDeviceFixture(id).catch(() => undefined);
  }
  this.r58TrustedAccountIds = [];
});

Given('已记录 OMP 与 WMS 首页汇总基线', async function (this: FleexWorld) {
  this.r58OmpBase = await ompSummary(this);
  this.r58WmsBase = await wmsSummary(this);
});

When('新建隔离客户并激活', { timeout: 90_000 }, async function (this: FleexWorld) {
  const admin = uniq('r58adm');
  const res = await this.client.createCustomer({
    name: `R58隔离客户-${RUN}`,
    adminAccount: admin,
    adminPassword: DEMO_CREDENTIALS.omsPassword,
    email: `${admin}@example.com`,
    phone: '13900000000',
    overseasWarehouseCustomer: true,
    usableWarehouseIds: [WH],
  });
  mustOk(res, '建隔离客户');
  this.r58CustomerId = (res.body.data as any).id as number;
  this.r58Admin = admin;
  mustOk(await this.client.setCustomerStatus(this.r58CustomerId, 'ACTIVE'), '激活隔离客户');
  const accountId = await trustDeviceForAdminAccount({
    tenantId: TENANT,
    customerId: this.r58CustomerId,
    deviceId: DEVICE,
  });
  this.r58TrustedAccountIds.push(accountId);
  const login = await loginOms(admin);
  assert.equal(login.stage, 'SUCCESS', '隔离客户管理员登录应直达 SUCCESS');
  this.r58OmsBase = await omsStock(this);
});

Then('OMP 客户总数与可用客户各增加 1 且仓库员工计数不变', async function (this: FleexWorld) {
  const now = await ompSummary(this);
  const base = this.r58OmpBase;
  assert.equal(now.customerTotal, base.customerTotal + 1, '客户总数 +1');
  assert.equal(now.customerActive, base.customerActive + 1, '可用客户 +1');
  assert.equal(now.customerPending, base.customerPending, '待激活不变');
  assert.equal(now.customerDisabled, base.customerDisabled, '停用不变');
  assert.equal(now.warehouseTotal, base.warehouseTotal, '仓库总数不变');
  assert.equal(now.warehouseEnabled, base.warehouseEnabled, '启用仓库不变');
  assert.equal(now.zoneTotal, base.zoneTotal, '库区总数不变');
  assert.equal(now.locationTotal, base.locationTotal, '库位总数不变');
  assert.equal(now.employeeTotal, base.employeeTotal, '员工总数不变');
  assert.equal(now.employeeEnabled, base.employeeEnabled, '启用员工不变');
});

When('隔离客户新建待审核产品', async function (this: FleexWorld) {
  const sku = uniq('R58-SKU-');
  const res = await this.client.createOmsProduct(this.r58Admin!, this.r58CustomerId!, {
    sku,
    name: `R58 产品 ${sku}`,
    lengthCm: 10,
    widthCm: 8,
    heightCm: 5,
    weightKg: 0.5,
  });
  mustOk(res, '建待审核产品');
  assert.equal((res.body.data as any).status, 'PENDING_REVIEW', '新产品应待审核');
  this.r58ProductId = (res.body.data as any).id as number;
});

Then('OMP 待审核产品增加 1 且 OMS 已审核在册产品数不变', async function (this: FleexWorld) {
  const omp = await ompSummary(this);
  assert.equal(
    omp.pendingReviewProductCount,
    this.r58OmpBase.pendingReviewProductCount + 1,
    '待审核产品 +1',
  );
  const oms = await omsStock(this);
  assert.equal(
    oms.approvedProductCount,
    this.r58OmsBase.approvedProductCount,
    '待审核产品不计入 OMS 可用 SKU',
  );
});

When('审核通过该产品并完成新品维护', async function (this: FleexWorld) {
  mustOk(await this.client.approveProduct(this.r58ProductId!), '审核产品');
  mustOk(
    await this.client.maintainProduct(this.r58ProductId!, {
      lengthCm: 10,
      widthCm: 8,
      heightCm: 5,
      weightKg: 0.5,
    }),
    '新品维护',
  );
});

Then('OMP 待审核产品回到基线且 OMS 已审核在册产品数增加 1', async function (this: FleexWorld) {
  const omp = await ompSummary(this);
  assert.equal(
    omp.pendingReviewProductCount,
    this.r58OmpBase.pendingReviewProductCount,
    '待审核产品回基线',
  );
  const oms = await omsStock(this);
  assert.equal(
    oms.approvedProductCount,
    this.r58OmsBase.approvedProductCount + 1,
    'OMS 可用 SKU（已审核在册）+1',
  );
});

When(
  '隔离客户提交并审核通过 {int} 件入库预报',
  { timeout: 90_000 },
  async function (this: FleexWorld, qty: number) {
    const created = await this.client.createInboundOrder(this.r58Admin!, {
      customerId: this.r58CustomerId,
      warehouseId: WH,
      arrivalType: 'CARTON',
      trackingNo: uniq('R58-IN-'),
      lines: [{ productId: this.r58ProductId, forecastQty: qty }],
    });
    mustOk(created, '建入库预报');
    this.r58InboundId = (created.body.data as any).id as number;
    mustOk(await this.client.submitInboundOrder(this.r58Admin!, this.r58InboundId), '提交入库单');
    mustOk(await this.client.approveInbound(this.r58InboundId), '审核入库单');
  },
);

Then(
  'WMS 待收货增加 1 且 OMS 在途增加 {int} 且三端在库总数不变',
  async function (this: FleexWorld, qty: number) {
    const wms = await wmsSummary(this);
    assert.equal(
      wms.pendingReceivingCount,
      this.r58WmsBase.pendingReceivingCount + 1,
      '待收货 +1（SUBMITTED）',
    );
    assert.equal(wms.stockInWarehouseTotal, this.r58WmsBase.stockInWarehouseTotal, 'WMS 在库不变');
    const omp = await ompSummary(this);
    assert.equal(omp.stockInWarehouseTotal, this.r58OmpBase.stockInWarehouseTotal, 'OMP 在库不变');
    const oms = await omsStock(this);
    assert.equal(oms.stockInTransit, this.r58OmsBase.stockInTransit + qty, 'OMS 在途 +预报量');
    assert.equal(oms.stockInWarehouse, this.r58OmsBase.stockInWarehouse, 'OMS 在库不变');
  },
);

When('仓库完成收货并结束收货', { timeout: 90_000 }, async function (this: FleexWorld) {
  const detail = await this.client.wmsInboundDetailIn(this.r58InboundId!, WH);
  mustOk(detail, '入库详情');
  const line = (detail.body.data as any).lines[0];
  mustOk(
    await this.client.receiveInbound(this.r58InboundId!, [{ lineId: line.id, qty: 6 }]),
    '收货 6 件',
  );
  mustOk(await this.client.finishReceiving(this.r58InboundId!), '结束收货');
});

Then('WMS 待收货回到基线且待上架增加 1', async function (this: FleexWorld) {
  const wms = await wmsSummary(this);
  assert.equal(wms.pendingReceivingCount, this.r58WmsBase.pendingReceivingCount, '待收货回基线');
  assert.equal(wms.pendingPutawayCount, this.r58WmsBase.pendingPutawayCount + 1, '待上架 +1');
});

When('仓库完成上架', { timeout: 90_000 }, async function (this: FleexWorld) {
  const pos = await this.client.putawayOrders(this.r58InboundId!);
  mustOk(pos, '上架单列表');
  const loc = await this.client.seedPositiveLocationId();
  for (const po of pos.body.data as any[]) {
    const lines = await this.client.putawayLines(po.id);
    mustOk(lines, '上架行');
    for (const line of lines.body.data as any[]) {
      const rest = line.plannedQty - line.doneQty;
      if (rest > 0) {
        mustOk(await this.client.completePutawayLine(po.id, line.id, loc, rest), '完成上架');
      }
    }
  }
});

Then(
  'WMS 待上架回到基线且 OMP 与 WMS 有可用库存 SKU 数各增加 1 且在库总数各增加 {int}',
  async function (this: FleexWorld, qty: number) {
    const wms = await wmsSummary(this);
    assert.equal(wms.pendingPutawayCount, this.r58WmsBase.pendingPutawayCount, '待上架回基线');
    assert.equal(wms.availableSkuCount, this.r58WmsBase.availableSkuCount + 1, 'WMS 可用 SKU +1');
    assert.equal(
      wms.stockInWarehouseTotal,
      this.r58WmsBase.stockInWarehouseTotal + qty,
      'WMS 在库总数 +上架量',
    );
    const omp = await ompSummary(this);
    assert.equal(omp.availableSkuCount, this.r58OmpBase.availableSkuCount + 1, 'OMP 可用 SKU +1');
    assert.equal(
      omp.stockInWarehouseTotal,
      this.r58OmpBase.stockInWarehouseTotal + qty,
      'OMP 在库总数 +上架量',
    );
  },
);

Then('OMS 在库增加 {int} 且在途回到基线', async function (this: FleexWorld, qty: number) {
  const oms = await omsStock(this);
  assert.equal(oms.stockInWarehouse, this.r58OmsBase.stockInWarehouse + qty, 'OMS 在库 +上架量');
  assert.equal(oms.stockInTransit, this.r58OmsBase.stockInTransit, 'OMS 在途回基线');
  assert.equal(
    oms.stockTotalOmsCaliber,
    oms.stockInWarehouse + oms.stockInTransit,
    'OMS 口径合计 = 在库 + 在途',
  );
});

Then('三端首页汇总范围与口径名分别为全租户当前仓库与分开命名', async function (this: FleexWorld) {
  const omp = await ompSummary(this);
  assert.equal(omp.scope, 'ALL_TENANT', 'OMP 范围全租户');
  assert.equal(omp.availableSkuCaliber, '有可用库存的SKU数（全租户）');
  assert.equal(omp.stockInWarehouseCaliber, '在库总数（不含在途，全租户）');
  const wms = await wmsSummary(this);
  assert.equal(wms.scope, 'WAREHOUSE', 'WMS 范围当前仓库');
  assert.equal(wms.warehouseId, WH, 'WMS 汇总仓库为种子仓');
  assert.equal(wms.availableSkuCaliber, '有可用库存的SKU数（当前仓库）');
  assert.equal(wms.stockInWarehouseCaliber, '在库总数（不含在途，当前仓库）');
});
