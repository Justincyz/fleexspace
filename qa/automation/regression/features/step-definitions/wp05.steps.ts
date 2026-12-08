import { When, Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import type { FleexWorld } from '../support/world';

/**
 * WP-05 一件代发出库全链 step 定义（B2 批次，TC-WP05-001/003/004/005/
 * 006/007/008/009/010/011/015；第 22 轮收官补转 TC-WP05-002 于本文件、
 * TC-WP05-012/013/014 于 wp05-transshipment.steps.ts）。调用一律走
 * lib/api-client.ts 共享层；库存/费用断言一律相对场景基线（与
 * wp06.steps.ts 同口径，不钉种子绝对量）。基线记录、建单提交、截单、
 * 异常处置等既有 step 直接复用 d0007.steps.ts / wp06.steps.ts 的定义，
 * 本文件只补 WP-05 专有动作。
 */
const seed = loadSeedEnv();

async function stockOf(world: FleexWorld, productId: number) {
  const res = await world.client.stockSummary(seed.CUSTOMER_ID, productId);
  assert.equal(res.status, 200, `库存查询 HTTP ${res.status}`);
  return res.body.data as {
    total: number;
    available: number;
    locked: number;
    inTransit: number;
    positiveTotal: number;
    positiveAvailable: number;
    positiveLocked: number;
    defectiveTotal: number;
    defectiveAvailable: number;
    defectiveLocked: number;
  };
}

async function feeCount(world: FleexWorld): Promise<number> {
  const res = await world.client.feeDocuments(seed.CUSTOMER_ID);
  assert.equal(res.status, 200, `费用单查询 HTTP ${res.status}`);
  return (res.body.data as unknown[]).length;
}

async function omsView(world: FleexWorld, orderId: number) {
  const res = await world.client.omsOrderView(seed.OMS_ACCOUNT, orderId);
  assert.equal(res.status, 200, `OMS 视图 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  return res.body.data as any;
}

async function wmsView(world: FleexWorld, orderId: number) {
  const res = await world.client.wmsOrderView(orderId);
  assert.equal(res.status, 200, `WMS 视图 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  return res.body.data as any;
}

// ---------------------------------------------------------- TC-WP05-001 截断确认

When(
  '演示客户以产品 {string} 数量为基线可用加 {int} 建单并提交',
  async function (this: FleexWorld, sku: string, extra: number) {
    assert.ok(this.stockBase, '须先记录基线再按可用量推导申请量');
    assert.equal(sku, 'DEV-SKU-001', '本 step 仅对基线产品（演示客户 SKU）推导');
    const available = this.stockBase!.available;
    assert.ok(available >= 1, `基线可用量应 ≥1，实际 ${available}`);
    this.requestedQty = available + extra;
    const created = await this.client.createOutboundOrder(
      seed.OMS_ACCOUNT,
      seed.CUSTOMER_ID,
      this.baseProductId!,
      this.requestedQty,
    );
    assert.equal(created.status, 200, `建单 HTTP ${created.status}：${JSON.stringify(created.body)}`);
    this.createdOrderId = created.body.data.id;
    this.submitResult = await this.client.submitOutboundOrder(seed.OMS_ACCOUNT, this.createdOrderId!);
  },
);

Then('提交结果为截断确认要求，申请量与可用量均明示', function (this: FleexWorld) {
  assert.equal(this.submitResult?.status, 200, `提交 HTTP ${this.submitResult?.status}`);
  const data = this.submitResult?.body.data as any;
  assert.equal(data?.outcome, 'TRUNCATION_CONFIRMATION_REQUIRED', JSON.stringify(data));
  assert.equal((data?.truncations as unknown[]).length, 1, '应恰有一行截断明细');
  const t = data.truncations[0];
  assert.equal(t.requestedQty, this.requestedQty, '截断明细应明示申请量');
  assert.equal(t.availableQty, this.stockBase!.available, '截断明细应明示可用量');
});

When('确认该订单截断并重新提交', async function (this: FleexWorld) {
  const confirmed = await this.client.confirmTruncation(seed.OMS_ACCOUNT, this.createdOrderId!);
  assert.equal(confirmed.status, 200, `确认截断 HTTP ${confirmed.status}：${JSON.stringify(confirmed.body)}`);
  this.submitResult = await this.client.submitOutboundOrder(seed.OMS_ACCOUNT, this.createdOrderId!);
});

Then('订单行成单量等于基线可用量', async function (this: FleexWorld) {
  const view = await omsView(this, this.createdOrderId!);
  assert.equal((view.lines as unknown[]).length, 1);
  assert.equal(view.lines[0].confirmedQty, this.stockBase!.available, '成单量应按可用量截断');
  assert.equal(view.lines[0].requestedQty, this.requestedQty, '申请量应留痕不被静默改写');
});

Then('该产品锁定库存较基线增加基线可用量且可用清零', async function (this: FleexWorld) {
  const now = await stockOf(this, this.baseProductId!);
  assert.equal(now.locked, this.stockBase!.locked + this.stockBase!.available, `锁定实际 ${now.locked}`);
  assert.equal(now.available, 0, `可用实际 ${now.available}`);
});

// ---------------------------------------------------------- TC-WP05-003/004 波次

Then('该批订单均提交成功', function (this: FleexWorld) {
  assert.ok(this.batchSubmitResults.length > 0, '应有批量提交结果');
  for (const r of this.batchSubmitResults) {
    assert.equal(r.body.data?.outcome, 'SUBMITTED', JSON.stringify(r.body));
  }
});

When('尝试按不足量规则生成波次', async function (this: FleexWorld) {
  const rule = await this.client.createWaveRule(`QA-B2不足量规则-${Date.now()}`, {
    maxOrdersPerWave: 100,
    allowPartialWave: false,
  });
  assert.equal(rule.status, 200, `建波次规则 HTTP ${rule.status}：${JSON.stringify(rule.body)}`);
  this.attemptResult = await this.client.generateRuleWave(rule.body.data.id);
});

Then('该批订单均未进入波次', async function (this: FleexWorld) {
  for (const id of this.batchOrderIds) {
    const view = await wmsView(this, id);
    assert.equal(view.order.waveId, null, `订单 ${id} 不应进入波次`);
  }
});

When('对该批订单逐一发起截单并确认', async function (this: FleexWorld) {
  for (const id of this.batchOrderIds) {
    const req = await this.client.requestInterception(id, '自动化回归清理');
    assert.equal(req.status, 200, `发起截单 HTTP ${req.status}：${JSON.stringify(req.body)}`);
    const done = await this.client.confirmInterception(req.body.data.id);
    assert.equal(done.status, 200, `确认截单 HTTP ${done.status}：${JSON.stringify(done.body)}`);
    assert.equal(done.body.data?.completionMode, 'DIRECT_CANCEL', JSON.stringify(done.body.data));
  }
});

When(
  '演示客户以产品 {string} 数量 {int} 与数量 {int} 各建一单并提交',
  async function (this: FleexWorld, sku: string, qtyA: number, qtyB: number) {
    assert.equal(sku, 'DEV-SKU-001', '本 step 仅支持演示客户 SKU 产品');
    this.batchOrderIds = [];
    this.batchSubmitResults = [];
    for (const qty of [qtyA, qtyB]) {
      const created = await this.client.createOutboundOrder(
        seed.OMS_ACCOUNT,
        seed.CUSTOMER_ID,
        seed.PRODUCT_ID_SKU,
        qty,
      );
      assert.equal(created.status, 200, `建单 HTTP ${created.status}：${JSON.stringify(created.body)}`);
      this.batchOrderIds.push(created.body.data.id);
      const submitted = await this.client.submitOutboundOrder(seed.OMS_ACCOUNT, created.body.data.id);
      assert.equal(submitted.body.data?.outcome, 'SUBMITTED', `提交：${JSON.stringify(submitted.body)}`);
      this.batchSubmitResults.push(submitted);
    }
  },
);

When('按新建波次规则生成波次并记录波次与规则名', async function (this: FleexWorld) {
  this.ruleName = `QA-B2规则波次-${Date.now()}`;
  const rule = await this.client.createWaveRule(this.ruleName, {
    maxOrdersPerWave: 100,
    allowPartialWave: true,
  });
  assert.equal(rule.status, 200, `建波次规则 HTTP ${rule.status}：${JSON.stringify(rule.body)}`);
  const gen = await this.client.generateRuleWave(rule.body.data.id);
  assert.equal(gen.status, 200, `规则生成波次 HTTP ${gen.status}：${JSON.stringify(gen.body)}`);
  this.waveId = gen.body.data.id;
});

Then('两张订单均已进入该波次', async function (this: FleexWorld) {
  assert.equal(this.batchOrderIds.length, 2);
  for (const id of this.batchOrderIds) {
    const view = await wmsView(this, id);
    assert.equal(view.order.waveId, this.waveId, `订单 ${id} 应进入本波次`);
  }
});

Then('该波次为规则波次且规则名已记录', async function (this: FleexWorld) {
  const res = await this.client.getWave(this.waveId!);
  assert.equal(res.status, 200);
  assert.equal(res.body.data?.type, 'RULE');
  assert.equal(res.body.data?.ruleName, this.ruleName);
});

Then('该波次为手动波次且规则名为空', async function (this: FleexWorld) {
  const res = await this.client.getWave(this.waveId!);
  assert.equal(res.status, 200);
  assert.equal(res.body.data?.type, 'MANUAL');
  assert.ok(
    res.body.data?.ruleName === null || res.body.data?.ruleName === undefined || res.body.data?.ruleName === '',
    `手动波次规则名应为空，实际 ${res.body.data?.ruleName}`,
  );
});

Then(
  '汇总拣货行中该产品在种子正品库位恰合并为一行且数量等于分拣行之和',
  async function (this: FleexWorld) {
    const locationId = await this.client.seedPositiveLocationId();
    const summary = await this.client.pickList(this.waveId!, 'SUMMARY');
    assert.equal(summary.status, 200, `汇总拣货行 HTTP ${summary.status}`);
    const perOrder = await this.client.pickList(this.waveId!, 'PER_ORDER');
    assert.equal(perOrder.status, 200, `分拣拣货行 HTTP ${perOrder.status}`);
    const mine = (arr: any[]) =>
      arr.filter((l) => l.productId === seed.PRODUCT_ID_SKU && l.locationId === locationId);
    const sLines = mine(summary.body.data as any[]);
    const pLines = mine(perOrder.body.data as any[]);
    assert.equal(sLines.length, 1, `同 SKU 同库位应恰合并为一行汇总，实际 ${sLines.length} 行`);
    const pSum = pLines.reduce((acc, l) => acc + l.qty, 0);
    assert.equal(sLines[0].qty, pSum, '汇总行数量应等于分拣行之和');
    for (const id of this.batchOrderIds) {
      assert.ok(
        pLines.some((l) => l.outboundOrderId === id),
        `分拣行应含本场景订单 ${id}`,
      );
    }
  },
);

Then('该波次汇总与分拣拣货行均含该订单明细', async function (this: FleexWorld) {
  const summary = await this.client.pickList(this.waveId!, 'SUMMARY');
  assert.equal(summary.status, 200);
  assert.ok(
    (summary.body.data as any[]).some((l) => l.productId === seed.PRODUCT_ID_SKU && l.qty >= 1),
    '汇总拣货行应含该产品行',
  );
  const perOrder = await this.client.pickList(this.waveId!, 'PER_ORDER');
  assert.equal(perOrder.status, 200);
  assert.ok(
    (perOrder.body.data as any[]).some((l) => l.outboundOrderId === this.createdOrderId),
    '分拣拣货行应含该订单行',
  );
});

// ---------------------------------------------------------- TC-WP05-005 波次异常

When('将该订单在波次内标记异常', async function (this: FleexWorld) {
  const res = await this.client.markAbnormalInWave(this.createdOrderId!);
  assert.equal(res.status, 200, `标记异常 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

Then('该订单已脱离波次', async function (this: FleexWorld) {
  const view = await wmsView(this, this.createdOrderId!);
  assert.equal(view.order.waveId, null, '标记异常后单据应移出波次');
});

When('解除该订单异常标记', async function (this: FleexWorld) {
  const res = await this.client.removeAbnormal(this.createdOrderId!);
  assert.equal(res.status, 200, `解除异常标记 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

When('尝试以空原因确认该订单异常', async function (this: FleexWorld) {
  this.attemptResult = await this.client.confirmAbnormal(this.createdOrderId!, '');
});

When('以原因 {string} 确认该订单异常', async function (this: FleexWorld, reason: string) {
  const res = await this.client.confirmAbnormal(this.createdOrderId!, reason);
  assert.equal(res.status, 200, `确认异常 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.attemptResult = res;
});

Then(
  '确认异常结果类型为 {string} 原因与状态正确',
  function (this: FleexWorld, type: string) {
    const data = this.attemptResult?.body.data as any;
    assert.equal(data?.type, type);
    assert.equal(data?.status, 'OPEN');
    assert.equal(data?.reason, '自动化回归确认异常');
    assert.equal(data?.omsVisible, true, '确认异常应落 OMS 可见异常单');
  },
);

// ---------------------------------------------------------- 复核 / 出库（006/007/008）

When('对该订单整单复核', async function (this: FleexWorld) {
  const res = await this.client.inspectOrder(this.createdOrderId!);
  assert.equal(res.status, 200, `整单复核 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

When(
  '对该订单以 {string} 通道复核扫码 {string}',
  async function (this: FleexWorld, channel: string, code: string) {
    const res = await this.client.reviewScan(
      this.createdOrderId!,
      code,
      channel as 'SCAN' | 'MANUAL',
    );
    assert.equal(res.status, 200, `复核扫码 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  },
);

When('尝试以未知编码 {string} 复核扫码', async function (this: FleexWorld, code: string) {
  this.attemptResult = await this.client.reviewScan(this.createdOrderId!, code);
});

Then('订单明细行已复核量为 {int}', async function (this: FleexWorld, qty: number) {
  const view = await wmsView(this, this.createdOrderId!);
  assert.equal((view.lines as unknown[]).length, 1);
  assert.equal(view.lines[0].reviewedQty, qty, `已复核量实际 ${view.lines[0].reviewedQty}`);
});

Then(
  '订单已复核且复核渠道为 {string}',
  async function (this: FleexWorld, channel: string) {
    const view = await wmsView(this, this.createdOrderId!);
    assert.equal(view.order.reviewed, true, '订单 reviewed 标记应为真');
    assert.equal(view.order.reviewChannel, channel, `复核渠道实际 ${view.order.reviewChannel}`);
    assert.equal(
      view.lines[0].reviewedQty,
      view.lines[0].confirmedQty,
      '已复核量应等于成单量（与包裹复核同一字段口径）',
    );
  },
);

/**
 * 状态自适应的收尾出库：completeOutbound 只认 PENDING_OUTBOUND 状态，
 * 本 step 按当前视图补齐缺失环节（未入波 → 手工建波 + 完成拣货；
 * 未复核满 → 补扫；无在用包裹 → 打包一箱）后完成出库。
 */
When('完成该订单复核并出库', async function (this: FleexWorld) {
  let view = await wmsView(this, this.createdOrderId!);
  if (view.order.waveId === null || view.order.waveId === undefined) {
    const wave = await this.client.manualWave([this.createdOrderId!]);
    assert.equal(wave.status, 200, `收尾建波次 HTTP ${wave.status}：${JSON.stringify(wave.body)}`);
    const picked = await this.client.completePicking(wave.body.data.id);
    assert.equal(picked.status, 200, `收尾拣货 HTTP ${picked.status}：${JSON.stringify(picked.body)}`);
  } else if (view.order.wmsStatus === 'PICKING') {
    const picked = await this.client.completePicking(view.order.waveId);
    assert.equal(picked.status, 200, `收尾拣货 HTTP ${picked.status}：${JSON.stringify(picked.body)}`);
  }
  view = await wmsView(this, this.createdOrderId!);
  const line = (view.lines as any[])[0];
  for (let i = line.reviewedQty; i < line.confirmedQty; i++) {
    const scan = await this.client.reviewScan(this.createdOrderId!, line.sku);
    assert.equal(scan.status, 200, `补复核扫码 HTTP ${scan.status}：${JSON.stringify(scan.body)}`);
  }
  view = await wmsView(this, this.createdOrderId!);
  const hasPackedParcel = (view.parcels as any[]).some((p) => p.status === 'PACKED');
  if (!hasPackedParcel) {
    const packed = await this.client.packOrder(this.createdOrderId!, [
      { weightKg: 0.5, lengthCm: 10, widthCm: 8, heightCm: 5 },
    ]);
    assert.equal(packed.status, 200, `收尾打包 HTTP ${packed.status}：${JSON.stringify(packed.body)}`);
  }
  const done = await this.client.completeOutbound(this.createdOrderId!);
  assert.equal(done.status, 200, `完成出库 HTTP ${done.status}：${JSON.stringify(done.body)}`);
});

When('对该批订单逐一发起截单并确认回库上架', async function (this: FleexWorld) {
  for (const id of this.batchOrderIds) {
    const req = await this.client.requestInterception(id, '自动化回归清理');
    assert.equal(req.status, 200, `发起截单 HTTP ${req.status}：${JSON.stringify(req.body)}`);
    const done = await this.client.confirmInterception(req.body.data.id);
    assert.equal(done.status, 200, `确认截单 HTTP ${done.status}：${JSON.stringify(done.body)}`);
    assert.equal(done.body.data?.completionMode, 'RETURN_TO_STOCK', JSON.stringify(done.body.data));
  }
});

When('尝试对该订单完成出库', async function (this: FleexWorld) {
  this.attemptResult = await this.client.completeOutbound(this.createdOrderId!);
});

When('对该订单完成出库', async function (this: FleexWorld) {
  const res = await this.client.completeOutbound(this.createdOrderId!);
  assert.equal(res.status, 200, `完成出库 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

Then(
  '该产品库存总量较基线减少 {int} 且锁定回基线',
  async function (this: FleexWorld, n: number) {
    const now = await stockOf(this, this.baseProductId!);
    assert.equal(now.total, this.stockBase!.total - n, `总量实际 ${now.total}`);
    assert.equal(now.available, this.stockBase!.available - n, `可用实际 ${now.available}`);
    assert.equal(now.locked, this.stockBase!.locked, `锁定实际 ${now.locked}（出库扣减后应回基线）`);
  },
);

// ---------------------------------------------------------- TC-WP05-009 称重

When('尝试对该订单称重 {int}', async function (this: FleexWorld, kg: number) {
  this.attemptResult = await this.client.weighOrder(this.createdOrderId!, kg);
});

When('对该订单称重 {int}', async function (this: FleexWorld, kg: number) {
  const res = await this.client.weighOrder(this.createdOrderId!, kg);
  assert.equal(res.status, 200, `称重 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

Then('订单实重与计费重均为 {int} kg', async function (this: FleexWorld, kg: number) {
  const view = await wmsView(this, this.createdOrderId!);
  assert.equal(Number(view.order.actualWeightKg), kg, `实重实际 ${view.order.actualWeightKg}`);
  assert.equal(
    Number(view.order.billingWeightKg),
    kg,
    `计费重实际 ${view.order.billingWeightKg}（称重值大于体积重时计费重 = 称重值）`,
  );
});

Then('客户费用单数量较基线增加 {int}', async function (this: FleexWorld, n: number) {
  const now = await feeCount(this);
  assert.equal(now, this.feeCountBase! + n, `费用单数实际 ${now}，基线 ${this.feeCountBase}`);
});

// ---------------------------------------------------------- TC-WP05-010 拆包

When('尝试对该订单打包一箱', async function (this: FleexWorld) {
  this.attemptResult = await this.client.packOrder(this.createdOrderId!, [
    { weightKg: 0.5, lengthCm: 10, widthCm: 8, heightCm: 5 },
  ]);
});

When('对该订单打包一箱', async function (this: FleexWorld) {
  const res = await this.client.packOrder(this.createdOrderId!, [
    { weightKg: 0.5, lengthCm: 10, widthCm: 8, heightCm: 5 },
  ]);
  assert.equal(res.status, 200, `打包 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

When('尝试打包一箱缺长宽高', async function (this: FleexWorld) {
  this.attemptResult = await this.client.packOrder(this.createdOrderId!, [{ weightKg: 0.5 }]);
});

When('对该订单打包两箱', async function (this: FleexWorld) {
  const res = await this.client.packOrder(this.createdOrderId!, [
    { weightKg: 0.5, lengthCm: 10, widthCm: 8, heightCm: 5 },
    { weightKg: 0.5, lengthCm: 10, widthCm: 8, heightCm: 5 },
  ]);
  assert.equal(res.status, 200, `打包 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  const nos = (res.body.data as any[]).map((p) => p.parcelNo).sort((a, b) => a - b);
  assert.deepEqual(nos, [1, 2], `包裹序号应为 1、2，实际 ${JSON.stringify(nos)}`);
});

Then('OMS 视图中该订单包裹为 {int} 个且序号连续', async function (this: FleexWorld, n: number) {
  const view = await omsView(this, this.createdOrderId!);
  const parcels = (view.parcels as any[]).slice().sort((a, b) => a.parcelNo - b.parcelNo);
  assert.equal(parcels.length, n, `OMS 包裹数实际 ${parcels.length}（OMS 侧须有包裹维度可见）`);
  assert.deepEqual(
    parcels.map((p) => p.parcelNo),
    Array.from({ length: n }, (_, i) => i + 1),
    '包裹序号应连续',
  );
});

When('移除该订单第 {int} 号包裹', async function (this: FleexWorld, parcelNo: number) {
  const res = await this.client.removeParcel(this.createdOrderId!, parcelNo);
  assert.equal(res.status, 200, `移除包裹 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.data?.status, 'REMOVED');
});

Then(
  'OMS 视图中第 {int} 号包裹状态为 {string} 且在用包裹为 {int} 个',
  async function (this: FleexWorld, parcelNo: number, status: string, active: number) {
    const view = await omsView(this, this.createdOrderId!);
    const parcels = view.parcels as any[];
    const target = parcels.find((p) => p.parcelNo === parcelNo);
    assert.ok(target, `OMS 视图应含第 ${parcelNo} 号包裹`);
    assert.equal(target.status, status, '子包裹应可单独管理（移除状态在 OMS 可见）');
    assert.equal(
      parcels.filter((p) => p.status !== 'REMOVED').length,
      active,
      '在用包裹数应随移除变化',
    );
  },
);

// ---------------------------------------------------------- TC-WP05-011 改渠道

When('尝试将该异常单改上传面单渠道且不传面单文件', async function (this: FleexWorld) {
  this.attemptResult = await this.client.changeChannel(
    seed.OMS_ACCOUNT,
    this.createdOrderId!,
    'QA-UPLOAD-LABEL',
    'UPLOAD_LABEL',
  );
});

When(
  '将该异常单改上传面单渠道并传面单文件 {string}',
  async function (this: FleexWorld, fileRef: string) {
    this.labelFileRef = fileRef;
    const res = await this.client.changeChannel(
      seed.OMS_ACCOUNT,
      this.createdOrderId!,
      'QA-UPLOAD-LABEL',
      'UPLOAD_LABEL',
      fileRef,
    );
    assert.equal(res.status, 200, `改渠道 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  },
);

Then('订单渠道类型为 {string} 且面单文件引用已保存', async function (this: FleexWorld, type: string) {
  const view = await omsView(this, this.createdOrderId!);
  assert.equal(view.order.channelType, type);
  assert.equal(view.order.labelFileRef, this.labelFileRef, '面单文件引用应随单保存');
});

// ---------------------------------------------------------- TC-WP05-015 服务商退件

When('查询 OMS 可建退件类型', async function (this: FleexWorld) {
  const res = await this.client.omsReturnCreatableTypes(seed.OMS_ACCOUNT);
  assert.equal(res.status, 200, `可建退件类型 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.returnTypes = res.body.data as string[];
});

Then('可建退件类型恰为买家退件与平台退件', function (this: FleexWorld) {
  assert.deepEqual(
    (this.returnTypes ?? []).slice().sort(),
    ['BUYER', 'PLATFORM'],
    `可建类型实际 ${JSON.stringify(this.returnTypes)}（服务商退件不得出现在新建目录内）`,
  );
});

When('尝试以服务商退件类型建退件单', async function (this: FleexWorld) {
  this.attemptResult = await this.client.createReturnOrder(seed.OMS_ACCOUNT, {
    type: 'PROVIDER',
    customerId: seed.CUSTOMER_ID,
    warehouseId: seed.WAREHOUSE_ID,
    trackingNo: 'QA-B2-PROVIDER-ATTEMPT',
    lines: [{ productId: seed.PRODUCT_ID_SKU, forecastQty: 1 }],
  });
});

When('以买家退件类型建退件单', async function (this: FleexWorld) {
  this.returnResult = await this.client.createReturnOrder(seed.OMS_ACCOUNT, {
    type: 'BUYER',
    customerId: seed.CUSTOMER_ID,
    warehouseId: seed.WAREHOUSE_ID,
    trackingNo: 'QA-B2-BUYER-RETURN',
    lines: [{ productId: seed.PRODUCT_ID_SKU, forecastQty: 1 }],
  });
});

Then('退件单创建成功且类型为 {string}', function (this: FleexWorld, type: string) {
  assert.equal(this.returnResult?.status, 200, `建退件单 HTTP ${this.returnResult?.status}：${JSON.stringify(this.returnResult?.body)}`);
  assert.equal(this.returnResult?.body.data?.type, type);
  assert.equal(this.returnResult?.body.data?.status, 'FORECAST');
});

// ---------------------------------------------------------- TC-WP05-002 仅次品产品
// 夹具口径见 backend/README §28：种子 env PRODUCT_ID_DEFECT（DEV-SKU-DEFECT，
// 次品 ×5 于 DEVWH01-KW02、正品可用 0）。断言口径按 wp05 feature 头部
// 已定三段：可选品目录不含 → 提交截断确认且可用 0 → 确认后 INSUFFICIENT_STOCK。

function defectProductId(): number {
  assert.ok(
    seed.PRODUCT_ID_DEFECT,
    '种子 env 缺 PRODUCT_ID_DEFECT：种子须为 backend/README §28 夹具版（DevSeedRunner 仅次品产品）',
  );
  return seed.PRODUCT_ID_DEFECT!;
}

When('记录次品基线：仅次品产品的库存与费用单数量', async function (this: FleexWorld) {
  this.baseProductId = defectProductId();
  this.baseCustomerId = seed.CUSTOMER_ID;
  this.stockBase = await stockOf(this, this.baseProductId);
  this.feeCountBase = await feeCount(this);
});

Then('可选品目录不含仅次品产品且含正品演示产品', async function (this: FleexWorld) {
  const res = await this.client.selectableProducts(seed.OMS_ACCOUNT, seed.CUSTOMER_ID);
  assert.equal(res.status, 200, `可选品目录 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  const items = res.body.data as { productId: number; sku: string; availableQty: number }[];
  assert.ok(
    items.some((i) => i.productId === seed.PRODUCT_ID_SKU),
    '可选品目录应含正品演示产品 DEV-SKU-001',
  );
  assert.ok(
    !items.some((i) => i.productId === defectProductId()),
    `可选品目录不得含仅次品产品 DEV-SKU-DEFECT（选择器仅正品行），实际 ${JSON.stringify(items)}`,
  );
  assert.ok(
    items.every((i) => i.availableQty > 0),
    '可选品目录每行可用量应 > 0（无可用量产品不进选择器）',
  );
});

When('演示客户以仅次品产品数量 {int} 建单并提交', async function (this: FleexWorld, qty: number) {
  const created = await this.client.createOutboundOrder(
    seed.OMS_ACCOUNT,
    seed.CUSTOMER_ID,
    defectProductId(),
    qty,
  );
  assert.equal(created.status, 200, `建单 HTTP ${created.status}：${JSON.stringify(created.body)}`);
  this.defectOrderId = created.body.data.id;
  this.defectSubmitResult = await this.client.submitOutboundOrder(seed.OMS_ACCOUNT, this.defectOrderId!);
});

Then('次品提交结果为截断确认要求且可用量明示为 0', function (this: FleexWorld) {
  assert.equal(
    this.defectSubmitResult?.status,
    200,
    `提交 HTTP ${this.defectSubmitResult?.status}：${JSON.stringify(this.defectSubmitResult?.body)}`,
  );
  const data = this.defectSubmitResult?.body.data as any;
  assert.equal(data?.outcome, 'TRUNCATION_CONFIRMATION_REQUIRED', JSON.stringify(data));
  assert.equal((data?.truncations as unknown[]).length, 1, '应恰有一行截断明细');
  const t = data.truncations[0];
  assert.equal(t.productId, defectProductId(), '截断明细应指向仅次品产品');
  assert.equal(t.requestedQty, 1, '截断明细应明示申请量');
  assert.equal(t.availableQty, 0, '截断明细应明示可用量为 0（次品不计正品可用）');
});

When('确认该次品订单截断并重新提交', async function (this: FleexWorld) {
  const confirmed = await this.client.confirmTruncation(seed.OMS_ACCOUNT, this.defectOrderId!);
  assert.equal(confirmed.status, 200, `确认截断 HTTP ${confirmed.status}：${JSON.stringify(confirmed.body)}`);
  this.defectSubmitResult = await this.client.submitOutboundOrder(seed.OMS_ACCOUNT, this.defectOrderId!);
});

Then(
  '次品重提被 {string} 明示拦截，文案含 {string}',
  function (this: FleexWorld, code: string, fragment: string) {
    assert.equal(
      this.defectSubmitResult?.body.code,
      code,
      `重提错误码实际 ${this.defectSubmitResult?.body.code}：${JSON.stringify(this.defectSubmitResult?.body)}`,
    );
    const message = this.defectSubmitResult?.body.message ?? '';
    assert.ok(message.includes(fragment), `重提文案应含「${fragment}」，实际：${message}`);
  },
);

When('取消该次品草稿单', async function (this: FleexWorld) {
  const res = await this.client.cancelOutboundOrder(seed.OMS_ACCOUNT, this.defectOrderId!);
  assert.equal(res.status, 200, `取消草稿 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

// ---------------------------------------------------------- 通用尝试断言

Then(
  '该尝试被拦截，HTTP 状态码为 {int}，错误码为 {string}，文案含 {string}',
  function (this: FleexWorld, status: number, code: string, fragment: string) {
    assert.equal(
      this.attemptResult?.status,
      status,
      `应以 HTTP ${status} 拦截，实际 ${this.attemptResult?.status}：${JSON.stringify(this.attemptResult?.body)}`,
    );
    assert.equal(this.attemptResult?.body.code, code, `错误码实际 ${this.attemptResult?.body.code}`);
    const message = this.attemptResult?.body.message ?? '';
    assert.ok(message.includes(fragment), `拦截文案应含「${fragment}」，实际：${message}`);
  },
);
