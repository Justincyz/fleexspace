import { When, Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import type { FleexWorld } from '../support/world';
import type { ApiResult } from '../../../lib/api-client';
import { backdateClaimExpiry } from '../../../lib/db';

/**
 * WP-04 入库 → 上架链 step 定义（B3 批次，TC-WP04-001~018）。
 * 调用一律走 lib/api-client.ts 共享层；库存/费用断言相对基线（基线
 * step 复用 wp06 的「记录基线：产品 … 的库存与费用单数量」与 wp05 的
 * 「客户费用单数量较基线增加 …」，同口径不另写一套）。
 * 计费金额不断言（机制版黄金数据集批准门，AGENTS.md §7.3）：入库类
 * 场景只断费用单生成时点/数量/来源；TC-WP04-018 的 0 元为用例自身
 * 定案口径（方案无退件接收费项 → 不得补记），断总额为 0 的结构事实。
 * 第 24 轮收官补转：原缺口腿（002 超收开启路径 / 004 取消终态 / 015
 * 到期流转 / 016 箱库存查询与转换 / 017 选箱引导）的 REST 端点已由
 * Backend 补齐（backend/README §34），本文件已全部接入，WP-04 卷
 * 18/18 全转；010 另补 D-23-01 质量↔库区守卫断言与 O-23-01 分质量
 * 字段复核（backend/README §33.4 接法）。
 */
const seed = loadSeedEnv();
const A = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;
const WH = seed.WAREHOUSE_ID;

const PRODUCTS: Record<string, number> = {
  'DEV-SKU-001': seed.PRODUCT_ID_SKU,
  'DEV-SKU-HEAVY': seed.PRODUCT_ID_HEAVY,
};

function productIdOf(sku: string): number {
  const id = PRODUCTS[sku];
  assert.ok(id, `未知产品 ${sku}（仅种子演示产品）`);
  return id;
}

/** 仓时区（America/Los_Angeles，种子仓口径）今日 +N 天，YYYY-MM-DD。 */
function warehouseDatePlus(days: number): string {
  const now = new Date();
  const parts = new Intl.DateTimeFormat('en-CA', {
    timeZone: 'America/Los_Angeles',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  }).formatToParts(now);
  const get = (t: string) => Number(parts.find((p) => p.type === t)!.value);
  const d = new Date(Date.UTC(get('year'), get('month') - 1, get('day') + days));
  return d.toISOString().slice(0, 10);
}

async function wmsDetail(world: FleexWorld) {
  const res = await world.client.wmsInboundDetail(world.inboundId!);
  assert.equal(res.status, 200, `WMS 入库详情 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  return res.body.data as any;
}

/** 建预报单并把单据坐标落 world（行 id 经 WMS 详情回读）。 */
async function createInbound(
  world: FleexWorld,
  sku: string,
  qty: number,
  tracking: string,
  productIdOverride?: number,
) {
  const created = await world.client.createInboundOrder(A, {
    customerId: CID,
    warehouseId: WH,
    arrivalType: 'CARTON',
    trackingNo: tracking,
    lines: [{ productId: productIdOverride ?? productIdOf(sku), forecastQty: qty }],
  });
  assert.equal(created.status, 200, `建入库单 HTTP ${created.status}：${JSON.stringify(created.body)}`);
  assert.equal(created.body.code, '0');
  world.inboundId = created.body.data.id;
  world.inboundTrackingNo = tracking;
  const detail = await wmsDetail(world);
  world.inboundDocNo = detail.order.docNo;
  world.inboundLineId = detail.lines[0].id;
  return created.body.data;
}

async function submitAndApprove(world: FleexWorld) {
  const sub = await world.client.submitInboundOrder(A, world.inboundId!);
  assert.equal(sub.status, 200, `提交入库单 HTTP ${sub.status}：${JSON.stringify(sub.body)}`);
  const ap = await world.client.approveInbound(world.inboundId!);
  assert.equal(ap.status, 200, `审核入库单 HTTP ${ap.status}：${JSON.stringify(ap.body)}`);
  assert.equal(ap.body.data.status, 'SUBMITTED');
}

/** 完成本单全部上架单的未上架余量（正品区种子库位）。 */
async function completeAllPutaway(world: FleexWorld) {
  const loc = await world.client.seedPositiveLocationId();
  const pos = await world.client.putawayOrders(world.inboundId!);
  assert.equal(pos.status, 200, `上架单列表 HTTP ${pos.status}`);
  for (const po of pos.body.data as any[]) {
    const lines = await world.client.putawayLines(po.id);
    for (const line of lines.body.data as any[]) {
      const rest = line.plannedQty - line.doneQty;
      if (rest > 0) {
        const comp = await world.client.completePutawayLine(po.id, line.id, loc, rest);
        assert.equal(comp.status, 200, `完成上架 HTTP ${comp.status}：${JSON.stringify(comp.body)}`);
      }
    }
  }
}

async function feeDocs(world: FleexWorld) {
  const res = await world.client.feeDocuments(world.baseCustomerId ?? CID);
  assert.equal(res.status, 200, `费用单列表 HTTP ${res.status}`);
  return res.body.data as any[];
}

// ---------------------------------------------------------- 通用拦截断言

Then(
  '尝试被拦截，HTTP {int}，错误码 {string}，文案含 {string}',
  function (this: FleexWorld, status: number, code: string, fragment: string) {
    const r = this.inboundAttempt;
    assert.ok(r, '应先有一次尝试动作');
    assert.equal(r.status, status, `HTTP 实际 ${r.status}：${JSON.stringify(r.body)}`);
    assert.equal(r.body.code, code, `错误码实际 ${r.body.code}`);
    assert.ok(
      (r.body.message ?? '').includes(fragment),
      `文案应含「${fragment}」，实际：${r.body.message}`,
    );
  },
);

Then('产品库存相对基线增加 {int} 件', async function (this: FleexWorld, delta: number) {
  const now = await this.client.stockSummary(this.baseCustomerId!, this.baseProductId!);
  assert.equal(now.status, 200);
  assert.equal(
    now.body.data.total,
    this.stockBase!.total + delta,
    `库存总量实际 ${now.body.data.total}，基线 ${this.stockBase!.total}，期望增量 ${delta}`,
  );
});

// ---------------------------------------------------------- 入库单建单 / 状态

When(
  '演示客户预报入库 {int} 件产品 {string}，跟踪号 {string}',
  async function (this: FleexWorld, qty: number, sku: string, tracking: string) {
    await createInbound(this, sku, qty, tracking);
  },
);

When(
  '演示客户预报入库 {int} 件产品 {string}，跟踪号 {string}，并提交待审核',
  async function (this: FleexWorld, qty: number, sku: string, tracking: string) {
    await createInbound(this, sku, qty, tracking);
    const sub = await this.client.submitInboundOrder(A, this.inboundId!);
    assert.equal(sub.status, 200, `提交 HTTP ${sub.status}`);
    assert.equal(sub.body.data.status, 'PENDING_REVIEW');
  },
);

When(
  '演示客户预报入库 {int} 件产品 {string}，跟踪号 {string}，并经审核通过',
  async function (this: FleexWorld, qty: number, sku: string, tracking: string) {
    await createInbound(this, sku, qty, tracking);
    await submitAndApprove(this);
  },
);

Then('入库单状态为 {string}', async function (this: FleexWorld, status: string) {
  const detail = await wmsDetail(this);
  assert.equal(detail.order.status, status, `入库单状态实际 ${detail.order.status}`);
});

Then('入库单状态为 {string} 且异常标记为真', async function (this: FleexWorld, status: string) {
  const detail = await wmsDetail(this);
  assert.equal(detail.order.status, status);
  assert.equal(detail.order.hasAbnormal, true, '少收/超收单据应带异常标记');
});

// ---------------------------------------------------------- 收货 / 上架

When('仓库实收 {int} 件并结束收货', async function (this: FleexWorld, qty: number) {
  const recv = await this.client.receiveInbound(this.inboundId!, [
    { lineId: this.inboundLineId!, qty },
  ]);
  assert.equal(recv.status, 200, `收货 HTTP ${recv.status}：${JSON.stringify(recv.body)}`);
  const fin = await this.client.finishReceiving(this.inboundId!);
  assert.equal(fin.status, 200, `结束收货 HTTP ${fin.status}：${JSON.stringify(fin.body)}`);
});

When('仓库实收 {int} 件', async function (this: FleexWorld, qty: number) {
  const recv = await this.client.receiveInbound(this.inboundId!, [
    { lineId: this.inboundLineId!, qty },
  ]);
  assert.equal(recv.status, 200, `收货 HTTP ${recv.status}：${JSON.stringify(recv.body)}`);
});

When('仓库尝试收货 {int} 件', async function (this: FleexWorld, qty: number) {
  this.inboundAttempt = await this.client.receiveInbound(this.inboundId!, [
    { lineId: this.inboundLineId!, qty },
  ]);
});

When(
  '仓库尝试超收 {int} 件，不带二次确认',
  async function (this: FleexWorld, qty: number) {
    this.inboundAttempt = await this.client.receiveInbound(
      this.inboundId!,
      [{ lineId: this.inboundLineId!, qty }],
      false,
    );
  },
);

When('仓库尝试超收 {int} 件，带二次确认', async function (this: FleexWorld, qty: number) {
  this.inboundAttempt = await this.client.receiveInbound(
    this.inboundId!,
    [{ lineId: this.inboundLineId!, qty }],
    true,
  );
});

When('仓库结束收货', async function (this: FleexWorld) {
  const fin = await this.client.finishReceiving(this.inboundId!);
  assert.equal(fin.status, 200, `结束收货 HTTP ${fin.status}：${JSON.stringify(fin.body)}`);
});

When('仓库完成本单全部上架', async function (this: FleexWorld) {
  await completeAllPutaway(this);
});

When('仓库先上架 {int} 件', async function (this: FleexWorld, qty: number) {
  const loc = await this.client.seedPositiveLocationId();
  const pos = await this.client.putawayOrders(this.inboundId!);
  const po = (pos.body.data as any[])[0];
  assert.ok(po, '应存在上架单');
  const lines = await this.client.putawayLines(po.id);
  const line = (lines.body.data as any[])[0];
  const comp = await this.client.completePutawayLine(po.id, line.id, loc, qty);
  assert.equal(comp.status, 200, `部分上架 HTTP ${comp.status}：${JSON.stringify(comp.body)}`);
});

Then(
  '本单上架行已上架 {int} 件、计划 {int} 件',
  async function (this: FleexWorld, done: number, planned: number) {
    const pos = await this.client.putawayOrders(this.inboundId!);
    const po = (pos.body.data as any[])[0];
    const lines = await this.client.putawayLines(po.id);
    const line = (lines.body.data as any[])[0];
    assert.equal(line.doneQty, done, '已上架量（未上架余量留上架行待办即物理落点）');
    assert.equal(line.plannedQty, planned, '计划量');
  },
);

When('仓库补收 {int} 件并完成补收上架', async function (this: FleexWorld, qty: number) {
  const top = await this.client.receiveTopup(this.inboundId!, this.inboundLineId!, qty);
  assert.equal(top.status, 200, `补收 HTTP ${top.status}：${JSON.stringify(top.body)}`);
  const loc = await this.client.seedPositiveLocationId();
  const lines = await this.client.putawayLines(top.body.data.id);
  for (const line of lines.body.data as any[]) {
    const comp = await this.client.completePutawayLine(top.body.data.id, line.id, loc, line.plannedQty);
    assert.equal(comp.status, 200, `补收上架 HTTP ${comp.status}：${JSON.stringify(comp.body)}`);
  }
});

// ---------------------------------------------------------- 差异 / 补收队列 / 费用来源

function myDiscrepancies(list: any[], world: FleexWorld) {
  return list.filter((d) => d.inboundOrderId === world.inboundId);
}

Then(
  'OMP 差异清单含少收差异：预报 {int} 实收 {int} 差 {int}，状态 {string}',
  async function (this: FleexWorld, forecast: number, received: number, diff: number, status: string) {
    const res = await this.client.ompInboundDiscrepancies(this.inboundId!);
    assert.equal(res.status, 200);
    const mine = myDiscrepancies(res.body.data as any[], this);
    assert.equal(mine.length, 1, `本单差异应恰 1 条，实际 ${JSON.stringify(mine)}`);
    const d = mine[0];
    assert.equal(d.type, 'SHORTAGE');
    assert.equal(d.forecastQty, forecast);
    assert.equal(d.receivedQty, received);
    assert.equal(d.diffQty, diff);
    assert.equal(d.status, status);
  },
);

Then('OMS 客户差异清单含本单少收差异', async function (this: FleexWorld) {
  const res = await this.client.omsCustomerDiscrepancies(A, CID);
  assert.equal(res.status, 200);
  const mine = myDiscrepancies(res.body.data as any[], this);
  assert.equal(mine.length, 1, '客户侧应可见本单差异（差异确认入口数据源）');
  assert.equal(mine[0].type, 'SHORTAGE');
});

Then('OMP 待补收队列含本单少收差异', async function (this: FleexWorld) {
  const res = await this.client.ompTopupQueue(CID);
  assert.equal(res.status, 200);
  const mine = myDiscrepancies(res.body.data as any[], this);
  assert.equal(mine.length, 1, '少收差异应进待补收队列（异常必有落点）');
});

Then('本单差异状态为 {string}', async function (this: FleexWorld, status: string) {
  const res = await this.client.ompInboundDiscrepancies(this.inboundId!);
  const mine = myDiscrepancies(res.body.data as any[], this);
  assert.equal(mine.length, 1);
  assert.equal(mine[0].status, status, `差异状态实际 ${mine[0].status}`);
});

Then('新增费用单来源为入库单本单', async function (this: FleexWorld) {
  const docs = await feeDocs(this);
  const mine = docs.filter((d) => d.sourceType === 'INBOUND' && d.sourceId === this.inboundId);
  assert.equal(mine.length, 1, `本单应恰有 1 条主费用单，实际 ${JSON.stringify(mine)}`);
});

// ---------------------------------------------------------- 取消矩阵

When('客户取消该入库单', async function (this: FleexWorld) {
  const res = await this.client.cancelInboundOrderOms(A, this.inboundId!);
  assert.equal(res.status, 200, `OMS 取消 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

When('运营驳回该入库单', async function (this: FleexWorld) {
  const res = await this.client.rejectInbound(this.inboundId!);
  assert.equal(res.status, 200, `驳回 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.data.status, 'REJECTED');
});

When('运营取消该入库单', async function (this: FleexWorld) {
  const res = await this.client.cancelInboundOmp(this.inboundId!);
  assert.equal(res.status, 200, `OMP 取消 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

When('运营尝试取消该入库单', async function (this: FleexWorld) {
  this.inboundAttempt = await this.client.cancelInboundOmp(this.inboundId!);
});

// ---------------------------------------------------------- 分箱收货 / 到仓扫描

When(
  '仓库分箱收货 {string} {int} 件与 {string} {int} 件',
  async function (this: FleexWorld, mark1: string, qty1: number, mark2: string, qty2: number) {
    for (const [mark, qty] of [
      [mark1, qty1],
      [mark2, qty2],
    ] as [string, number][]) {
      const res = await this.client.receiveBox(this.inboundId!, mark, productIdOf('DEV-SKU-001'), qty);
      assert.equal(res.status, 200, `分箱收货 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    }
  },
);

When('仓库分箱收货 {string} {int} 件', async function (this: FleexWorld, mark: string, qty: number) {
  const res = await this.client.receiveBox(this.inboundId!, mark, productIdOf('DEV-SKU-001'), qty);
  assert.equal(res.status, 200, `分箱收货 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

Then('本单上架单恰为 {int} 张', async function (this: FleexWorld, n: number) {
  const pos = await this.client.putawayOrders(this.inboundId!);
  assert.equal((pos.body.data as any[]).length, n, '分箱收货应每箱一张上架单');
});

When('仓库完成第 1 张上架单', async function (this: FleexWorld) {
  const loc = await this.client.seedPositiveLocationId();
  const pos = await this.client.putawayOrders(this.inboundId!);
  const po = (pos.body.data as any[])[0];
  const lines = await this.client.putawayLines(po.id);
  for (const line of lines.body.data as any[]) {
    const comp = await this.client.completePutawayLine(po.id, line.id, loc, line.plannedQty - line.doneQty);
    assert.equal(comp.status, 200, `完成上架 HTTP ${comp.status}`);
  }
});

Then(
  'OMS 入库单状态与 WMS 状态一致，均为 {string}',
  async function (this: FleexWorld, status: string) {
    const oms = await this.client.omsInboundStatus(A, this.inboundId!);
    assert.equal(oms.status, 200);
    const detail = await wmsDetail(this);
    assert.equal(detail.order.status, status, `WMS 状态实际 ${detail.order.status}`);
    assert.equal(oms.body.data, detail.order.status, 'OMS 状态须与 WMS 真实状态同源一致（不得滞后）');
  },
);

async function assertScanHits(world: FleexWorld, barcode: string, matchType: string) {
  const scan = await world.client.arrivalScan(barcode);
  assert.equal(scan.status, 200, `到仓扫描 HTTP ${scan.status}`);
  assert.equal(scan.body.data.found, true, `扫描 ${barcode} 应命中`);
  assert.equal(scan.body.data.matchType, matchType, `匹配类型实际 ${scan.body.data.matchType}`);
  assert.equal(scan.body.data.inboundOrderId, world.inboundId, '三码应命中同一入库单');
}

Then('扫描跟踪号命中本单，匹配类型 {string}', async function (this: FleexWorld, type: string) {
  await assertScanHits(this, this.inboundTrackingNo!, type);
});

Then('扫描入库单号命中本单，匹配类型 {string}', async function (this: FleexWorld, type: string) {
  await assertScanHits(this, this.inboundDocNo!, type);
});

Then(
  '扫描箱唛号 {string} 命中本单，匹配类型 {string}',
  async function (this: FleexWorld, mark: string, type: string) {
    await assertScanHits(this, mark, type);
  },
);

// ---------------------------------------------------------- 新品维护门（TC-WP04-007）

When(
  '演示客户新建产品 {string}，带申报尺寸重量',
  async function (this: FleexWorld, sku: string) {
    const res = await this.client.createOmsProduct(A, CID, {
      sku,
      name: `自动化新品 ${sku}`,
      lengthCm: 10,
      widthCm: 8,
      heightCm: 5,
      weightKg: 0.5,
    });
    assert.equal(res.status, 200, `建产品 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    assert.equal(res.body.data.newPending, true, '新建产品应处于待新品维护状态');
    this.newProductId = res.body.data.id;
  },
);

When(
  '演示客户以新产品预报入库 {int} 件，跟踪号 {string}，并经审核通过',
  async function (this: FleexWorld, qty: number, tracking: string) {
    await createInbound(this, '', qty, tracking, this.newProductId!);
    await submitAndApprove(this);
  },
);

Then('WMS 新品维护队列含该产品', async function (this: FleexWorld) {
  const res = await this.client.pendingNewProducts();
  assert.equal(res.status, 200);
  assert.ok(
    (res.body.data as any[]).some((p) => p.id === this.newProductId),
    '未维护新品应进 WMS 新品维护队列（待办落点，不得无声停滞）',
  );
});

Then('WMS 新品维护队列不含该产品', async function (this: FleexWorld) {
  const res = await this.client.pendingNewProducts();
  assert.ok(!(res.body.data as any[]).some((p) => p.id === this.newProductId));
});

Then(
  '入库单状态为 {string} 且阻塞原因含 {string}',
  async function (this: FleexWorld, status: string, fragment: string) {
    const detail = await wmsDetail(this);
    assert.equal(detail.order.status, status);
    assert.ok(
      (detail.order.blockedReason ?? '').includes(fragment),
      `阻塞原因应含「${fragment}」，实际：${detail.order.blockedReason}`,
    );
  },
);

Then('入库单状态为 {string} 且阻塞原因已清除', async function (this: FleexWorld, status: string) {
  const detail = await wmsDetail(this);
  assert.equal(detail.order.status, status);
  assert.ok(!detail.order.blockedReason, `阻塞原因应清除，实际：${detail.order.blockedReason}`);
});

When('仓库维护该产品实测尺寸重量', async function (this: FleexWorld) {
  const res = await this.client.maintainProduct(this.newProductId!, {
    lengthCm: 11,
    widthCm: 9,
    heightCm: 6,
    weightKg: 0.6,
  });
  assert.equal(res.status, 200, `新品维护 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.data.newPending, false);
});

// ---------------------------------------------------------- 退件链

async function createReturn(
  world: FleexWorld,
  type: string,
  qty: number,
  sku: string,
  tracking: string,
  fba: boolean,
) {
  const res = await world.client.createReturnOrder(A, {
    type,
    customerId: CID,
    warehouseId: WH,
    trackingNo: tracking,
    fba,
    lines: [{ productId: productIdOf(sku), forecastQty: qty }],
  });
  assert.equal(res.status, 200, `建退件单 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.code, '0');
  world.returnId = res.body.data.id;
  const lines = await world.client.omsReturnLines(A, world.returnId!);
  world.returnLineId = (lines.body.data as any[])[0].id;
  return res;
}

When(
  '演示客户建买家退件单，预报 {int} 件产品 {string}，跟踪号 {string}',
  async function (this: FleexWorld, qty: number, sku: string, tracking: string) {
    await createReturn(this, 'BUYER', qty, sku, tracking, false);
  },
);

When(
  '演示客户建平台退件单（不带移除单号），预报 {int} 件产品 {string}，跟踪号 {string}，FBA 标记为真',
  async function (this: FleexWorld, qty: number, sku: string, tracking: string) {
    await createReturn(this, 'PLATFORM', qty, sku, tracking, true);
  },
);

Then('退件单创建成功', function (this: FleexWorld) {
  assert.ok(this.returnId, '退件单应已创建');
});

Then('退件单状态为 {string}', async function (this: FleexWorld, status: string) {
  const res = await this.client.omsReturnOrder(A, this.returnId!);
  assert.equal(res.body.data.status, status, `退件单状态实际 ${res.body.data.status}`);
});

When('仓库登记退件到仓', async function (this: FleexWorld) {
  const res = await this.client.registerReturnArrival(this.returnId!);
  assert.equal(res.status, 200, `登记到仓 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

When(
  '仓库清点该退件行：正品 {int}、次品 {int}',
  async function (this: FleexWorld, good: number, defective: number) {
    const res = await this.client.countReturn(this.returnId!, this.returnLineId!, good, defective);
    assert.equal(res.status, 200, `清点 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  },
);

When(
  '仓库尝试再清点该退件行：正品 {int}、次品 {int}',
  async function (this: FleexWorld, good: number, defective: number) {
    this.inboundAttempt = await this.client.countReturn(this.returnId!, this.returnLineId!, good, defective);
  },
);

Then(
  '退件行清点数为正品 {int}、次品 {int}',
  async function (this: FleexWorld, good: number, defective: number) {
    const lines = await this.client.omsReturnLines(A, this.returnId!);
    const line = (lines.body.data as any[])[0];
    assert.equal(line.countedGoodQty, good);
    assert.equal(line.countedDefectiveQty, defective);
  },
);

When('仓库尝试不带确认结束清点', async function (this: FleexWorld) {
  this.inboundAttempt = await this.client.closeReturnCounting(this.returnId!, false);
});

When('仓库确认结束清点', async function (this: FleexWorld) {
  const res = await this.client.closeReturnCounting(this.returnId!, true);
  assert.equal(res.status, 200, `结束清点 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

When('仓库处置正品部分入正品区', async function (this: FleexWorld) {
  const loc = await this.client.seedPositiveLocationId();
  const res = await this.client.processReturnGood(this.returnId!, this.returnLineId!, loc);
  assert.equal(res.status, 200, `处置正品 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

/**
 * 次品上架处置状态代码（D0010 数据化承接）：内置三态无 PUTAWAY_DEFECTIVE
 * 动作状态，次品上架须经一个动作 = PUTAWAY_DEFECTIVE 的状态执行——与
 * Backend 存量测试同口径以自定义状态 DEFECTIVE_STOCK 承接。本 helper
 * 幂等保证该状态存在且启用（列表回查 → 缺失才建、停用则重新启用），
 * 多场景/多卷共用同一租户级配置，不重复建、不冒充内置态。
 */
export const DEFECTIVE_STOCK_CODE = 'DEFECTIVE_STOCK';

export async function ensureDefectiveStockState(world: FleexWorld): Promise<string> {
  const list = await world.client.listDispositionStates();
  assert.equal(list.status, 200, `处置状态列表 HTTP ${list.status}：${JSON.stringify(list.body)}`);
  const found = (list.body.data as any[]).find((s) => s.code === DEFECTIVE_STOCK_CODE);
  if (!found) {
    const created = await world.client.createDispositionState({
      code: DEFECTIVE_STOCK_CODE,
      name: '次品入库',
      actionType: 'PUTAWAY_DEFECTIVE',
      targetPart: 'DEFECTIVE',
      destinationRequired: false,
      sortOrder: 20,
    });
    assert.equal(created.status, 200, `建次品入库状态 HTTP ${created.status}：${JSON.stringify(created.body)}`);
  } else if (!found.enabled) {
    const upd = await world.client.updateDispositionState(found.id, { enabled: true });
    assert.equal(upd.status, 200, `启用次品入库状态 HTTP ${upd.status}：${JSON.stringify(upd.body)}`);
  }
  return DEFECTIVE_STOCK_CODE;
}

When('仓库处置次品部分入次品区', async function (this: FleexWorld) {
  const code = await ensureDefectiveStockState(this);
  const loc = await this.client.seedDefectiveLocationId();
  const res = await this.client.processReturnDefective(this.returnId!, this.returnLineId!, code, {
    locationId: loc,
  });
  assert.equal(res.status, 200, `处置次品 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

Then(
  '退件行正品与次品均已处置，次品处置方式为 {string}',
  async function (this: FleexWorld, disposition: string) {
    const lines = await this.client.omsReturnLines(A, this.returnId!);
    const line = (lines.body.data as any[])[0];
    assert.equal(line.goodProcessed, true);
    assert.equal(line.defectiveProcessed, true);
    assert.equal(line.defectiveDispositionCode, disposition);
  },
);

// ---------------------------------------------------------- 销毁（TC-WP04-011）

When('仓库尝试直接处置次品为销毁', async function (this: FleexWorld) {
  // D0010：弃置为内置状态 DISPOSE（去向必填，先带去向才达动作分支）；
  // 直执应回 400 指向 request-destruction 二次确认 + 审批三段链。
  this.inboundAttempt = await this.client.processReturnDefective(
    this.returnId!,
    this.returnLineId!,
    'DISPOSE',
    { destination: '废弃物处理' },
  );
});

When('仓库尝试不带二次确认申请销毁', async function (this: FleexWorld) {
  const loc = await this.client.seedDefectiveLocationId();
  this.inboundAttempt = await this.client.requestDestruction(
    this.returnId!,
    this.returnLineId!,
    loc,
    false,
  );
});

When('仓库带二次确认申请销毁', async function (this: FleexWorld) {
  const loc = await this.client.seedDefectiveLocationId();
  const res = await this.client.requestDestruction(this.returnId!, this.returnLineId!, loc, true);
  assert.equal(res.status, 200, `申请销毁 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.destructionAuditId = res.body.data.id;
  this.inboundAttempt = res;
});

Then(
  '销毁申请状态为 {string}，数量 {int}，操作人与库位齐备',
  function (this: FleexWorld, status: string, qty: number) {
    const audit = this.inboundAttempt!.body.data as any;
    assert.equal(audit.status, status);
    assert.equal(audit.qty, qty);
    assert.ok(audit.operator, '销毁申请须留操作人');
    assert.ok(audit.locationId, '销毁申请须留落点库位');
    assert.ok(audit.requestedAt, '销毁申请须留申请时间');
  },
);

When('运营审批通过该销毁申请', async function (this: FleexWorld) {
  const res = await this.client.approveDestruction(this.destructionAuditId!);
  assert.equal(res.status, 200, `审批销毁 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.inboundAttempt = res;
});

Then(
  '销毁申请状态为 {string}，审批人与执行时间齐备',
  function (this: FleexWorld, status: string) {
    const audit = this.inboundAttempt!.body.data as any;
    assert.equal(audit.status, status);
    assert.ok(audit.approver, '销毁留痕须含审批人');
    assert.ok(audit.executedAt, '销毁留痕须含执行时间');
  },
);

// ---------------------------------------------------------- 退件类型 / 退货出库（TC-WP04-012）

Then('OMS 可建退件类型恰为 {string}', async function (this: FleexWorld, csv: string) {
  const res = await this.client.omsReturnCreatableTypes(A);
  assert.equal(res.status, 200);
  assert.deepEqual(
    [...(res.body.data as string[])].sort(),
    csv.split(',').sort(),
    '服务商退件为系统自动归类，不得出现在人工可建类型中',
  );
});

When('客户对该退件单申请退货出库', async function (this: FleexWorld) {
  const res = await this.client.requestReturnOutbound(A, this.returnId!);
  assert.equal(res.status, 200, `退货出库 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.inboundAttempt = res;
});

Then('退货出库申请成功，标记为真', function (this: FleexWorld) {
  assert.equal(this.inboundAttempt!.body.data.returnOutboundRequested, true);
});

When('客户尝试对该退件单申请退货出库', async function (this: FleexWorld) {
  this.inboundAttempt = await this.client.requestReturnOutbound(A, this.returnId!);
});

// ---------------------------------------------------------- 到仓状态 F3（TC-WP04-013）

Then('OMS 退件详情到仓状态为 {string}', async function (this: FleexWorld, arrival: string) {
  const res = await this.client.omsReturnOrder(A, this.returnId!);
  assert.equal(res.body.data.arrivalStatus, arrival, `到仓状态实际 ${res.body.data.arrivalStatus}`);
});

When('仓库扫描退件跟踪号 {string}', async function (this: FleexWorld, tracking: string) {
  this.inboundAttempt = await this.client.arrivalScan(tracking);
  assert.equal(this.inboundAttempt.status, 200);
});

Then('扫描命中退件单，匹配类型 {string}', function (this: FleexWorld, type: string) {
  const data = this.inboundAttempt!.body.data as any;
  assert.equal(data.found, true);
  assert.equal(data.matchType, type);
  assert.equal(data.returnOrderId, this.returnId);
});

Then(
  '退件单状态为 {string}，且 OMS 退件详情到仓状态为 {string}',
  async function (this: FleexWorld, status: string, arrival: string) {
    const res = await this.client.omsReturnOrder(A, this.returnId!);
    assert.equal(res.body.data.status, status);
    assert.equal(res.body.data.arrivalStatus, arrival, '处理完成后到仓状态仍须同源为已到仓（F3）');
  },
);

// ---------------------------------------------------------- 认领（TC-WP04-014 / 015）

When('仓库扫描未知条码 {string}', async function (this: FleexWorld, barcode: string) {
  this.inboundAttempt = await this.client.arrivalScan(barcode);
  assert.equal(this.inboundAttempt.status, 200);
});

Then('扫描未命中且可建认领单', function (this: FleexWorld) {
  const data = this.inboundAttempt!.body.data as any;
  assert.equal(data.found, false);
  assert.equal(data.canCreateClaim, true);
});

When('仓库以最小字段建认领单，跟踪号 {string}', async function (this: FleexWorld, tracking: string) {
  const res = await this.client.createClaim({ warehouseId: WH, trackingNo: tracking });
  assert.equal(res.status, 200, `建认领单 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.claimId = res.body.data.id;
  this.inboundAttempt = res;
});

Then(
  '认领单操作类型默认为 {string}，暂存库位非空，失效日期为仓时区今日加 30 天',
  function (this: FleexWorld, opType: string) {
    const claim = this.inboundAttempt!.body.data as any;
    assert.equal(claim.operationType, opType, 'operationType 省略应落默认 DIRECT_CREATE');
    assert.ok(claim.stagingLocationId, '认领单暂存库位不得为空（异常必有落点）');
    assert.equal(claim.expiryDate, warehouseDatePlus(30), '失效日期应为仓时区今日 +30 天');
    assert.equal(claim.status, 'PENDING_CLAIM');
  },
);

When(
  '仓库尝试建认领单，跟踪号 {string}，图片 {int} 张',
  async function (this: FleexWorld, tracking: string, images: number) {
    this.inboundAttempt = await this.client.createClaim({
      warehouseId: WH,
      trackingNo: tracking,
      imageUrls: Array.from({ length: images }, (_, i) => `img-${i}`),
    });
  },
);

When('演示客户认领该认领单', async function (this: FleexWorld) {
  const res = await this.client.omsClaimParcel(A, this.claimId!, CID);
  assert.equal(res.status, 200, `认领 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

Then('认领单状态为 {string}', async function (this: FleexWorld, status: string) {
  const res = await this.client.getClaim(this.claimId!);
  assert.equal(res.body.data.status, status, `认领单状态实际 ${res.body.data.status}`);
});

When('仓库将认领单转退件单', async function (this: FleexWorld) {
  const res = await this.client.convertClaimToReturn(this.claimId!);
  assert.equal(res.status, 200, `转退件单 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.inboundAttempt = res;
});

Then('认领单状态为 {string}，且转单号指向生成的退件单', async function (this: FleexWorld, status: string) {
  const claim = await this.client.getClaim(this.claimId!);
  assert.equal(claim.body.data.status, status);
  assert.equal(
    claim.body.data.convertedDocNo,
    this.inboundAttempt!.body.data.docNo,
    '认领单转单号应指向生成的退件单单号',
  );
  assert.equal(this.inboundAttempt!.body.data.trackingNo, claim.body.data.trackingNo);
});

When('仓库建认领单，跟踪号 {string}，失效日期为明日', async function (this: FleexWorld, tracking: string) {
  const res = await this.client.createClaim({
    warehouseId: WH,
    trackingNo: tracking,
    expiryDate: warehouseDatePlus(1),
  });
  assert.equal(res.status, 200, `建认领单 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.claimId = res.body.data.id;
  this.inboundAttempt = res;
});

Then(
  '认领单失效日期为明日且状态为 {string}，暂存库位非空',
  function (this: FleexWorld, status: string) {
    const claim = this.inboundAttempt!.body.data as any;
    assert.equal(claim.expiryDate, warehouseDatePlus(1), '缩比失效期应按建单入参落库');
    assert.equal(claim.status, status);
    assert.ok(claim.stagingLocationId, '暂存库位不得为空');
  },
);

// ---------------------------------------------------------- 按箱上架（TC-WP04-016）

When(
  '仓库按箱收货：箱唛 {string}，箱条码 {string}，每箱 {int} 件，整箱形态',
  async function (this: FleexWorld, mark: string, barcode: string, qty: number) {
    const res = await this.client.receiveBox(this.inboundId!, mark, productIdOf('DEV-SKU-001'), qty, {
      boxBarcode: barcode,
      asBox: true,
    });
    assert.equal(res.status, 200, `按箱收货 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    assert.equal(res.body.data.asBox, true);
  },
);

Then(
  '本单上架行整箱形态为真，每箱件数 {int}，箱条码为 {string}',
  async function (this: FleexWorld, perBox: number, barcode: string) {
    const pos = await this.client.putawayOrders(this.inboundId!);
    const po = (pos.body.data as any[])[0];
    const lines = await this.client.putawayLines(po.id);
    const line = (lines.body.data as any[])[0];
    assert.equal(line.asBox, true, '上架行应为整箱形态');
    assert.equal(line.qtyPerBox, perBox);
    assert.equal(line.boxBarcode, barcode);
  },
);

// ---------------------------------------------------------- 转运 FBA 前置（TC-WP04-017）

When(
  '演示客户尝试建转运单：目的地 {string}，附件数 {int}，一行产品 {string} 一箱',
  async function (this: FleexWorld, dest: string, attachments: number, sku: string) {
    this.inboundAttempt = await this.client.createTransshipmentOrder(A, {
      customerId: CID,
      warehouseId: WH,
      destinationType: dest,
      attachmentCount: attachments,
      lines: [{ productId: productIdOf(sku), boxWeightsKg: [1] }],
    });
  },
);

// ---------------------------------------------------------- 超收开关开启腿（TC-WP04-002，第 24 轮补转）

When('仓库开启超收开关', async function (this: FleexWorld) {
  const res = await this.client.setOverReceipt(true);
  assert.equal(res.status, 200, `开启超收开关 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.data.allowOverReceipt, true, '设置回读应为开启');
  const read = await this.client.inboundSettings();
  assert.equal(read.status, 200);
  assert.equal(read.body.data.allowOverReceipt, true, '设置查询应回开启（开关落库可回读）');
});

When('仓库关闭超收开关', async function (this: FleexWorld) {
  const res = await this.client.setOverReceipt(false);
  assert.equal(res.status, 200, `关闭超收开关 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.data.allowOverReceipt, false, '设置回读应为关闭（场景收尾复位种子默认口径）');
});

When('仓库超收 {int} 件并结束收货', async function (this: FleexWorld, qty: number) {
  const recv = await this.client.receiveInbound(
    this.inboundId!,
    [{ lineId: this.inboundLineId!, qty }],
    true,
  );
  assert.equal(recv.status, 200, `确认超收 HTTP ${recv.status}：${JSON.stringify(recv.body)}`);
  const fin = await this.client.finishReceiving(this.inboundId!);
  assert.equal(fin.status, 200, `结束收货 HTTP ${fin.status}：${JSON.stringify(fin.body)}`);
});

Then(
  'OMP 差异清单含超收差异：预报 {int} 实收 {int} 差 {int}，状态 {string}',
  async function (this: FleexWorld, forecast: number, received: number, diff: number, status: string) {
    const res = await this.client.ompInboundDiscrepancies(this.inboundId!);
    assert.equal(res.status, 200);
    const mine = myDiscrepancies(res.body.data as any[], this);
    assert.equal(mine.length, 1, `本单差异应恰 1 条，实际 ${JSON.stringify(mine)}`);
    const d = mine[0];
    assert.equal(d.type, 'OVERAGE', '超收差异类型应为 OVERAGE（差异必有落点，不得仅 ⚠ 标记）');
    assert.equal(d.forecastQty, forecast);
    assert.equal(d.receivedQty, received);
    assert.equal(d.diffQty, diff);
    assert.equal(d.status, status);
  },
);

// ---------------------------------------------------------- 完成取消终态腿（TC-WP04-004，第 24 轮补转）

When('运营完成取消该入库单', async function (this: FleexWorld) {
  const res = await this.client.completeCancelInbound(this.inboundId!);
  assert.equal(res.status, 200, `完成取消 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.data.status, 'CANCELLED', '完成取消后应落终态 CANCELLED');
});

// ---------------------------------------------------------- 处置守卫与分质量（TC-WP04-010，第 24 轮补 D-23-01 / O-23-01）

When('仓库尝试处置正品部分入次品区', async function (this: FleexWorld) {
  const loc = await this.client.seedDefectiveLocationId();
  this.inboundAttempt = await this.client.processReturnGood(this.returnId!, this.returnLineId!, loc);
});

When('仓库尝试处置次品部分入正品区', async function (this: FleexWorld) {
  const code = await ensureDefectiveStockState(this);
  const loc = await this.client.seedPositiveLocationId();
  this.inboundAttempt = await this.client.processReturnDefective(
    this.returnId!,
    this.returnLineId!,
    code,
    { locationId: loc },
  );
});

Then('退件行正品与次品均未处置', async function (this: FleexWorld) {
  const lines = await this.client.omsReturnLines(A, this.returnId!);
  const line = (lines.body.data as any[])[0];
  assert.equal(line.goodProcessed, false, '被守卫拦截后正品部分不得推进处置');
  assert.equal(line.defectiveProcessed, false, '被守卫拦截后次品部分不得推进处置');
});

Then(
  '产品分质量可用相对基线：正品增加 {int} 件、次品增加 {int} 件，分项之和与全质量汇总勾稽一致',
  async function (this: FleexWorld, posDelta: number, defDelta: number) {
    const res = await this.client.stockSummary(this.baseCustomerId!, this.baseProductId!);
    assert.equal(res.status, 200);
    const d = res.body.data as any;
    assert.equal(
      d.positiveTotal + d.defectiveTotal,
      d.total,
      '分质量总量之和应恒等于全质量总量（O-23-01 勾稽口径）',
    );
    assert.equal(
      d.positiveAvailable + d.defectiveAvailable,
      d.available,
      '分质量可用之和应恒等于全质量可用',
    );
    assert.equal(
      d.positiveLocked + d.defectiveLocked,
      d.locked,
      '分质量锁定之和应恒等于全质量锁定',
    );
    assert.equal(
      d.positiveAvailable,
      this.stockBase!.positiveAvailable + posDelta,
      `正品可用实际 ${d.positiveAvailable}，基线 ${this.stockBase!.positiveAvailable}，期望增量 ${posDelta}`,
    );
    assert.equal(
      d.defectiveAvailable,
      this.stockBase!.defectiveAvailable + defDelta,
      `次品可用实际 ${d.defectiveAvailable}，基线 ${this.stockBase!.defectiveAvailable}，期望增量 ${defDelta}`,
    );
  },
);

Then(
  '仅次品夹具产品分质量字段：正品三项为 0、次品总量与可用为 {int}、汇总与分项勾稽一致',
  async function (this: FleexWorld, defQty: number) {
    assert.ok(seed.PRODUCT_ID_DEFECT, '种子 env 应输出 PRODUCT_ID_DEFECT（backend/README §28）');
    const res = await this.client.stockSummary(CID, seed.PRODUCT_ID_DEFECT!);
    assert.equal(res.status, 200, `分质量查询 HTTP ${res.status}`);
    const d = res.body.data as any;
    assert.equal(d.positiveTotal, 0, '仅次品产品正品总量应为 0');
    assert.equal(d.positiveAvailable, 0, '仅次品产品正品可用应为 0（出库口径不得把次品算作可用）');
    assert.equal(d.positiveLocked, 0);
    assert.equal(d.defectiveTotal, defQty, '次品总量应为种子夹具口径');
    assert.equal(d.defectiveAvailable, defQty, '次品可用应为种子夹具口径');
    assert.equal(d.defectiveLocked, 0);
    assert.equal(d.total, defQty, '全质量总量应等于次品分项（本产品无正品行）');
    assert.equal(d.available, defQty);
  },
);

// ---------------------------------------------------------- 认领到期流转腿（TC-WP04-015，第 24 轮补转）

/** 系统虚拟库位 id：经 OMP 仓库→库区→库位目录按 systemVirtual 解析（不硬编码数字 id）。 */
async function seedVirtualLocationId(world: FleexWorld): Promise<number> {
  const zones = await world.client.empGet(`/api/omp/warehouses/${WH}/zones`);
  assert.equal(zones.status, 200);
  for (const z of zones.body.data as any[]) {
    const locs = await world.client.empGet(`/api/omp/zones/${z.id}/locations`);
    const v = (locs.body.data as any[]).find((l) => l.systemVirtual);
    if (v) return v.id as number;
  }
  throw new Error('种子仓未找到系统虚拟库位');
}

When(
  '仓库建认领单甲，跟踪号 {string}，失效日期为昨日',
  // QA124 复跑：backdateClaimExpiry 经 DbTool JVM 子进程，5s 默认步超时高负载必红（同第37轮钩子口径，断言不变）
  { timeout: 90_000 },
  async function (this: FleexWorld, tracking: string) {
    // §142 失效日入参校验后 REST 不得直造昨日失效单：REST 建单后
    // 回拨自建单失效日模拟时间流逝，到期断言口径不变。
    const res = await this.client.createClaim({ warehouseId: WH, trackingNo: tracking });
    assert.equal(res.status, 200, `建认领单甲 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    this.claimIdFirst = res.body.data.id;
    await backdateClaimExpiry(this.claimIdFirst!, warehouseDatePlus(-1));
  },
);

When(
  '仓库建认领单乙，跟踪号 {string}，失效日期为明日',
  async function (this: FleexWorld, tracking: string) {
    // §142 已过失效日不可认领：乙先以明日失效建单并认领，
    // 再回拨失效日验「已认领单不被到期」（断言口径不变）。
    const res = await this.client.createClaim({
      warehouseId: WH,
      trackingNo: tracking,
      expiryDate: warehouseDatePlus(1),
    });
    assert.equal(res.status, 200, `建认领单乙 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    this.claimId = res.body.data.id;
  },
);

When('回拨认领单乙失效日期为昨日', { timeout: 90_000 }, async function (this: FleexWorld) {
  await backdateClaimExpiry(this.claimId!, warehouseDatePlus(-1));
});

When('运营手动触发认领到期处理', async function (this: FleexWorld) {
  const res = await this.client.runClaimExpiry();
  assert.equal(res.status, 200, `触发到期处理 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.claimExpiryCount = res.body.data.expiredCount;
});

Then('本次到期触发处理数至少为 {int}', function (this: FleexWorld, n: number) {
  assert.ok(
    this.claimExpiryCount !== undefined && this.claimExpiryCount >= n,
    `expiredCount 应 ≥ ${n}，实际 ${this.claimExpiryCount}`,
  );
});

Then('认领单甲状态为 {string} 且已落异常区虚拟库位', async function (this: FleexWorld, status: string) {
  const res = await this.client.getClaim(this.claimIdFirst!);
  assert.equal(res.body.data.status, status, `认领单甲状态实际 ${res.body.data.status}`);
  const virtualLoc = await seedVirtualLocationId(this);
  assert.equal(
    res.body.data.abnormalLocationId,
    virtualLoc,
    '到期单的异常落点应为系统虚拟库位（异常必有落点）',
  );
});

// ---------------------------------------------------------- 箱库存查询/转换腿（TC-WP04-016，第 24 轮补转）

Then(
  '箱库存含本产品箱行 {int} 箱、每箱 {int} 件、箱条码为 {string}',
  async function (this: FleexWorld, boxes: number, perBox: number, barcode: string) {
    const res = await this.client.boxInventory(CID, productIdOf('DEV-SKU-001'));
    assert.equal(res.status, 200, `箱库存查询 HTTP ${res.status}`);
    const rows = (res.body.data as any[]).filter((r) => r.qtyBoxes > 0);
    assert.equal(rows.length, 1, `本产品在箱行应恰 1 行，实际 ${JSON.stringify(rows)}`);
    assert.equal(rows[0].qtyBoxes, boxes);
    assert.equal(rows[0].qtyPerBox, perBox);
    assert.equal(rows[0].boxBarcode, barcode);
    this.boxInventoryId = rows[0].id;
  },
);

When('仓库将本产品箱库存转换 {int} 箱为产品库存', async function (this: FleexWorld, boxes: number) {
  assert.ok(this.boxInventoryId, '应先经箱库存查询落本产品箱行 id');
  const res = await this.client.convertBox(this.boxInventoryId!, boxes);
  assert.equal(res.status, 200, `拆箱转换 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

Then('箱库存本产品无在箱行', async function (this: FleexWorld) {
  const res = await this.client.boxInventory(CID, productIdOf('DEV-SKU-001'));
  assert.equal(res.status, 200);
  const rows = (res.body.data as any[]).filter((r) => r.qtyBoxes > 0);
  assert.equal(rows.length, 0, '转换耗尽后箱行应不再回（端点只回尚有箱数的行）');
});

// ---------------------------------------------------------- 选箱引导腿（TC-WP04-017，第 24 轮补转）

When('查询产品 {string} 的转运选箱引导', async function (this: FleexWorld, sku: string) {
  const res = await this.client.transshipmentBoxFrame(CID, productIdOf(sku));
  assert.equal(res.status, 200, `选箱引导 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.boxFrame = res.body.data;
});

When('查询新产品的转运选箱引导', async function (this: FleexWorld) {
  const res = await this.client.transshipmentBoxFrame(CID, this.newProductId!);
  assert.equal(res.status, 200, `选箱引导 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.boxFrame = res.body.data;
});

Then('选箱引导为 {string} 且箱库存行非空', function (this: FleexWorld, kind: string) {
  assert.ok(this.boxFrame, '应先查询选箱引导');
  assert.equal(this.boxFrame!.kind, kind, `引导类型实际 ${this.boxFrame!.kind}`);
  assert.ok(this.boxFrame!.boxInventoryIds.length > 0, '按箱引导须给出现存箱行落点');
});

Then('选箱引导为 {string} 且产品库位非空', function (this: FleexWorld, kind: string) {
  assert.ok(this.boxFrame, '应先查询选箱引导');
  assert.equal(this.boxFrame!.kind, kind, `引导类型实际 ${this.boxFrame!.kind}`);
  assert.ok(this.boxFrame!.productLocationIds.length > 0, '散件引导须给出现存产品库位落点');
});

Then('选箱引导为 {string} 且两类落点均为空', function (this: FleexWorld, kind: string) {
  assert.ok(this.boxFrame, '应先查询选箱引导');
  assert.equal(this.boxFrame!.kind, kind, `引导类型实际 ${this.boxFrame!.kind}`);
  assert.equal(this.boxFrame!.boxInventoryIds.length, 0);
  assert.equal(this.boxFrame!.productLocationIds.length, 0);
});

// ---------------------------------------------------------- 退件费用不补记（TC-WP04-018）

Then('本退件单的退件费用单总额为 0', async function (this: FleexWorld) {
  const docs = await feeDocs(this);
  const mine = docs.filter((d) => d.sourceType === 'RETURN' && d.sourceId === this.returnId);
  assert.ok(mine.length <= 1, `本退件单费用单应至多 1 条（0 元空单），实际 ${mine.length}`);
  for (const d of mine) {
    assert.equal(
      Number(d.totalAmount),
      0,
      '方案无退件接收费项时不得补记方案外费用（用例自身定案口径）',
    );
  }
});
