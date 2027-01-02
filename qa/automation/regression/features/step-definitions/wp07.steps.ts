import { When, Then, type DataTable } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import type { FleexWorld } from '../support/world';
import { loadSeedEnv } from '../../../lib/seed-env';

/**
 * WP-07 计费基础卷 step 定义（B5 批次，TC-WP07-001~025）。
 *
 * 口径（与 FEATURE-MAP B5 / feature 文件头注一致）：
 * - 计费金额（单价/调整后单价/金额/合计）在机制版黄金数据集获批前
 *   一律不断言；只断结构：费用行存在性、计费量、落档、条件痕迹、
 *   状态与来源。时点/数量/状态类断言照常钉死。
 * - 需场景方案驱动今日单据的场景一律自建隔离仓库（不在种子仓新建
 *   库区/库位）；断言用相对基线或场景内定量，不钉种子绝对量。
 * - 通用拦截断言复用 wp05 的「该尝试被拦截…」（读 world.attemptResult）。
 */
const seed = loadSeedEnv();
const A = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;
const CID2 = seed.CUSTOMER2_ID;
const CID3 = seed.CUSTOMER3_ID!;
const WH = seed.WAREHOUSE_ID;

const isoDate = (d: Date) => d.toISOString().slice(0, 10);
function daysFromNow(n: number): string {
  const d = new Date();
  d.setDate(d.getDate() + n);
  return isoDate(d);
}
const today = () => isoDate(new Date());

/**
 * 夹具相对日期解析（QA177，D-176-02 跨年教训）：feature 里写
 * 「今日-365天」/「今日+1825天」表示相对运行日的日期，须今日
 * 生效的方案/费率行一律用相对写法，禁止再写死日历日期——
 * 写死 2026-12-31 的方案跨年即过期，试算金额断言整片红。
 * 历史窗/回读断言场景仍可用字面日期（原样透传）。
 */
export function resolveFixtureDate(s: string): string {
  const m = /^今日([+-]\d+)天$/.exec(s);
  return m ? daysFromNow(Number(m[1])) : s;
}

export function mustOk(res: { status: number; body: unknown }, what: string) {
  assert.equal(res.status, 200, `${what} HTTP ${res.status}：${JSON.stringify(res.body)}`);
}

// ------------------------------------------------------------ 隔离仓库 / 充值

async function buildIsoWarehouse(world: FleexWorld, code: string) {
  const w = await world.client.createWarehouse({
    code,
    name: `WP-07 隔离计费仓库 ${code}`,
    currency: 'USD',
    timezone: 'America/Los_Angeles',
    address: '1 Auto Way',
  });
  mustOk(w, '建隔离仓库');
  const warehouseId = w.body.data.id as number;
  const z = await world.client.createZone(warehouseId, `${code}-ZP`, 'POSITIVE');
  mustOk(z, '建正品库区');
  const loc = await world.client.createLocation(z.body.data.id, `${code}-KW01`);
  mustOk(loc, '建库位');
  return { warehouseId, locationId: loc.body.data.id as number };
}

When('新建隔离计费仓库 {string}', async function (this: FleexWorld, code: string) {
  const r = await buildIsoWarehouse(this, code);
  this.wp07WarehouseId = r.warehouseId;
  this.wp07LocationId = r.locationId;
});

When('新建隔离计费仓库二 {string}', async function (this: FleexWorld, code: string) {
  const r = await buildIsoWarehouse(this, code);
  this.wp07WarehouseId2 = r.warehouseId;
});

When('运营给演示客户充值 {int} 并审核通过', async function (this: FleexWorld, amount: number) {
  const serialNo = `WP07-TOPUP-${Date.now()}`;
  const sub = await this.client.submitRecharge(A, CID, { currency: 'USD', amount, serialNo });
  mustOk(sub, '提交充值');
  let rid = (sub.body.data as any)?.id as number | undefined;
  if (!rid) {
    const pend = await this.client.pendingRecharges();
    mustOk(pend, '待审核充值列表');
    const row = (pend.body.data as any[]).find((r) => r.serialNo === serialNo);
    assert.ok(row, '待审核列表应含本笔充值');
    rid = row.id;
  }
  const ap = await this.client.approveRecharge(rid!);
  mustOk(ap, '审核充值');
});

// ------------------------------------------------------------ 方案配置面

async function createPlan(
  world: FleexWorld,
  code: string,
  customerId: number,
  warehouseId: number,
  validFrom: string,
  validTo: string,
) {
  const res = await world.client.createPricingPlan({
    code,
    name: `WP-07 自动化方案 ${code}`,
    type: 'RECEIVABLE',
    customerId,
    warehouseId,
    currency: 'USD',
    validFrom: resolveFixtureDate(validFrom),
    validTo: resolveFixtureDate(validTo),
  });
  mustOk(res, `建方案 ${code}`);
  const id = res.body.data.id as number;
  world.wp07PlanId = id;
  world.wp07Plans[code] = id;
  return res;
}

When(
  '为夹具客户三在种子仓新建方案 {string}，有效期 {string} 至 {string}',
  async function (this: FleexWorld, code: string, from: string, to: string) {
    await createPlan(this, code, CID3, WH, from, to);
  },
);

When(
  '再为夹具客户三在种子仓尝试新建方案 {string}，有效期 {string} 至 {string}',
  async function (this: FleexWorld, code: string, from: string, to: string) {
    this.attemptResult = await this.client.createPricingPlan({
      code,
      name: `WP-07 自动化方案 ${code}`,
      type: 'RECEIVABLE',
      customerId: CID3,
      warehouseId: WH,
      currency: 'USD',
      validFrom: resolveFixtureDate(from),
      validTo: resolveFixtureDate(to),
    });
  },
);

When(
  '为夹具客户三在种子仓新建方案 {string}，有效期 {string} 至 {string} 并审核通过',
  async function (this: FleexWorld, code: string, from: string, to: string) {
    await createPlan(this, code, CID3, WH, from, to);
    mustOk(await this.client.approvePricingPlan(this.wp07Plans[code]), `审核方案 ${code}`);
  },
);

When(
  '为演示客户在隔离仓新建方案 {string}，有效期 {string} 至 {string}',
  async function (this: FleexWorld, code: string, from: string, to: string) {
    assert.ok(this.wp07WarehouseId, '应先建隔离仓库');
    await createPlan(this, code, CID, this.wp07WarehouseId!, from, to);
  },
);

When(
  '为演示客户在隔离仓新建方案 {string}，有效期 {string} 至 {string} 并审核通过',
  async function (this: FleexWorld, code: string, from: string, to: string) {
    assert.ok(this.wp07WarehouseId, '应先建隔离仓库');
    await createPlan(this, code, CID, this.wp07WarehouseId!, from, to);
    mustOk(await this.client.approvePricingPlan(this.wp07Plans[code]), `审核方案 ${code}`);
  },
);

When(
  '为演示客户在隔离仓二新建方案 {string}，有效期 {string} 至 {string}',
  async function (this: FleexWorld, code: string, from: string, to: string) {
    assert.ok(this.wp07WarehouseId2, '应先建隔离仓库二');
    await createPlan(this, code, CID, this.wp07WarehouseId2!, from, to);
  },
);

When(
  '为演示客户在隔离仓新建方案 {string}，有效期为已过期时段 并审核通过',
  async function (this: FleexWorld, code: string) {
    assert.ok(this.wp07WarehouseId, '应先建隔离仓库');
    // 已过期时段：止日取两天前（跨服务端 UTC 与本地时区口径均已过期）。
    await createPlan(this, code, CID, this.wp07WarehouseId!, daysFromNow(-3), daysFromNow(-2));
    mustOk(await this.client.approvePricingPlan(this.wp07Plans[code]), `审核方案 ${code}`);
  },
);

When('运营审核通过方案 {string}', async function (this: FleexWorld, code: string) {
  mustOk(await this.client.approvePricingPlan(this.wp07Plans[code]), `审核方案 ${code}`);
});

Then('方案 {string} 状态为 {string}', async function (this: FleexWorld, code: string, status: string) {
  const res = await this.client.getPricingPlan(this.wp07Plans[code]);
  mustOk(res, `读方案 ${code}`);
  assert.equal(res.body.data.status, status, `方案 ${code} 状态实际 ${res.body.data.status}`);
});

Then('方案 {string} 有效期止日为 {string}', async function (this: FleexWorld, code: string, validTo: string) {
  const res = await this.client.getPricingPlan(this.wp07Plans[code]);
  mustOk(res, `读方案 ${code}`);
  assert.equal(res.body.data.validTo, resolveFixtureDate(validTo), `方案 ${code} 止日实际 ${res.body.data.validTo}`);
});

When('运营尝试不带二次确认废弃方案 {string}', async function (this: FleexWorld, code: string) {
  this.attemptResult = await this.client.discardPricingPlan(this.wp07Plans[code], false);
});

When('运营带二次确认废弃方案 {string}', async function (this: FleexWorld, code: string) {
  mustOk(await this.client.discardPricingPlan(this.wp07Plans[code], true), `废弃方案 ${code}`);
});

When('运营尝试删除方案 {string}', async function (this: FleexWorld, code: string) {
  this.wp07Result = await this.client.empDelete(`/api/omp/pricing-plans/${this.wp07Plans[code]}`);
});

When('运营尝试停用方案 {string}', async function (this: FleexWorld, code: string) {
  this.wp07Result = await this.client.empPost(`/api/omp/pricing-plans/${this.wp07Plans[code]}/disable`, {});
});

Then('该操作被拒，HTTP 状态码为 {int}', function (this: FleexWorld, status: number) {
  assert.ok(this.wp07Result, '应先有一次操作尝试');
  assert.equal(
    this.wp07Result!.status,
    status,
    `HTTP 实际 ${this.wp07Result!.status}：${JSON.stringify(this.wp07Result!.body)}`,
  );
});

When(
  '尝试把方案 {string} 的有效期改为 {string} 至 {string}',
  async function (this: FleexWorld, code: string, from: string, to: string) {
    this.attemptResult = await this.client.updatePlanValidity(this.wp07Plans[code], resolveFixtureDate(from), resolveFixtureDate(to), false);
  },
);

When(
  '尝试把方案 {string} 有效期缩短为 {string} 至 {string}（未确认）',
  async function (this: FleexWorld, code: string, from: string, to: string) {
    this.attemptResult = await this.client.updatePlanValidity(this.wp07Plans[code], resolveFixtureDate(from), resolveFixtureDate(to), false);
  },
);

When(
  '带确认把方案 {string} 有效期缩短为 {string} 至 {string}',
  async function (this: FleexWorld, code: string, from: string, to: string) {
    mustOk(
      await this.client.updatePlanValidity(this.wp07Plans[code], resolveFixtureDate(from), resolveFixtureDate(to), true),
      `改期方案 ${code}`,
    );
  },
);

When('查询种子仓 {string} 无生效方案客户', async function (this: FleexWorld, onDate: string) {
  const res = await this.client.customersWithoutActivePlan(WH, resolveFixtureDate(onDate));
  mustOk(res, '无生效方案客户下拉');
  this.wp07Result = res;
});

Then('无生效方案下拉含夹具客户三，不含演示客户与夹具客户二', function (this: FleexWorld) {
  const data = (this.wp07Result?.body.data ?? []) as any[];
  const ids = data.map((x) => (typeof x === 'number' ? x : (x.id ?? x.customerId)));
  assert.ok(ids.includes(CID3), `下拉应含夹具客户三（${CID3}），实际 ${JSON.stringify(ids)}`);
  assert.ok(!ids.includes(CID), `下拉不应含演示客户（${CID}），实际 ${JSON.stringify(ids)}`);
  assert.ok(!ids.includes(CID2), `下拉不应含夹具客户二（${CID2}），实际 ${JSON.stringify(ids)}`);
});

// ------------------------------------------------------------ 调整预览（005）

When(
  '预览调整：基础单价 {float}，乘 {float}，百分比口径，样本数量 {int}',
  async function (this: FleexWorld, unitPrice: number, value: number, sampleQty: number) {
    const res = await this.client.previewAdjustment({
      unitPrice,
      adjustmentType: 'MULTIPLY',
      adjustmentValue: value,
      adjustmentInput: 'PERCENT',
      sampleQty,
    });
    mustOk(res, '调整预览');
    this.wp07Result = res;
  },
);

Then('预览实际倍率为 {float}，展示文案含 {string}', function (this: FleexWorld, mult: number, fragment: string) {
  const data = this.wp07Result?.body.data as any;
  assert.ok(data, '应有预览结果');
  assert.ok(
    Math.abs(Number(data.effectiveMultiplier) - mult) < 1e-9,
    `实际倍率应为 ${mult}，实际 ${data.effectiveMultiplier}`,
  );
  assert.ok(
    String(data.displayText ?? '').includes(fragment),
    `展示文案应含「${fragment}」，实际：${data.displayText}`,
  );
});

// ------------------------------------------------------------ 费用项

function parseTiers(spec: string) {
  return spec.split(';').map((part) => {
    const m = part.trim().match(/^\(([^,]+),([^\]]+)\]=(.+)$/);
    assert.ok(m, `分档写法无法解析：${part}`);
    return { rangeFrom: Number(m[1]), rangeTo: Number(m[2]), unitPrice: Number(m[3]) };
  });
}

function parseConditions(spec: string) {
  return spec.split(';').map((part) => {
    const seg = part.trim().split(/\s+/);
    assert.equal(seg.length, 3, `条件写法应为「字段 算子 值」：${part}`);
    return { field: seg[0], operator: seg[1], value: seg[2] };
  });
}

function feeItemBody(name: string, p: Record<string, string>): Record<string, unknown> {
  const tiers = p.tiers
    ? parseTiers(p.tiers)
    : [{ rangeFrom: null, rangeTo: null, unitPrice: Number(p.tierPrice ?? 0) }];
  const condSpec = p.conditions ?? p.condition;
  const rule: Record<string, unknown> = { tiers };
  if (condSpec) rule.conditions = parseConditions(condSpec);
  const body: Record<string, unknown> = {
    name,
    category: p.category,
    calcVariable: p.calcVariable,
    pricingMode: p.pricingMode ?? 'PER_UNIT',
    rules: [rule],
  };
  if (p.weightUnit) body.weightUnit = p.weightUnit;
  if (p.weightBasis) body.weightBasis = p.weightBasis;
  if (p.dimDivisor) body.dimDivisor = Number(p.dimDivisor);
  // F14 口径：适用渠道必填非空，全渠道须显式 ALL_CHANNELS——参数表未给时默认全渠道。
  body.applicableChannels = p.applicableChannels
    ? p.applicableChannels.split(',').map((s) => s.trim())
    : ['ALL_CHANNELS'];
  return body;
}

When('新建费用项 {string}，参数如下：', async function (this: FleexWorld, name: string, table: DataTable) {
  const body = feeItemBody(name, table.rowsHash());
  const res = await this.client.createFeeItem(body);
  mustOk(res, `建费用项 ${name}`);
  this.wp07FeeItems[name] = res.body.data.id as number;
  this.wp07FeeItemBodies[name] = body;
});

When('尝试新建费用项 {string}，参数如下：', async function (this: FleexWorld, name: string, table: DataTable) {
  this.attemptResult = await this.client.createFeeItem(feeItemBody(name, table.rowsHash()));
});

When(
  '尝试新建类目为 {string} 的费用项 {string}',
  async function (this: FleexWorld, category: string, name: string) {
    this.wp07Result = await this.client.createFeeItem({
      name,
      category,
      calcVariable: 'QTY',
      pricingMode: 'PER_UNIT',
      applicableChannels: ['ALL_CHANNELS'],
      rules: [{ tiers: [{ rangeFrom: null, rangeTo: null, unitPrice: 1 }] }],
    });
  },
);

Then('费用项 {string} 保存成功', async function (this: FleexWorld, name: string) {
  const res = await this.client.getFeeItem(this.wp07FeeItems[name]);
  mustOk(res, `读费用项 ${name}`);
  assert.equal(res.body.data.name, name, `费用项名实际 ${res.body.data.name}`);
});

When(
  '运营把费用项 {string} 的绑定渠道改为 {string}',
  async function (this: FleexWorld, name: string, channel: string) {
    const body = { ...this.wp07FeeItemBodies[name], applicableChannels: [channel] };
    const res = await this.client.updateFeeItem(this.wp07FeeItems[name], body);
    mustOk(res, `改绑费用项 ${name}`);
    this.wp07FeeItemBodies[name] = body;
  },
);

// ------------------------------------------------------------ 方案挂费用项

async function attach(
  world: FleexWorld,
  itemName: string,
  planCode: string,
  extra: Record<string, unknown>,
) {
  return world.client.attachPlanFeeItem(world.wp07Plans[planCode], {
    feeItemId: world.wp07FeeItems[itemName],
    ...extra,
  });
}

When('把费用项 {string} 挂到方案 {string}', async function (this: FleexWorld, item: string, plan: string) {
  const res = await attach(this, item, plan, {});
  mustOk(res, `挂载 ${item}`);
  this.wp07Result = res;
});

When(
  '把费用项 {string} 以加 {float} 挂到方案 {string}',
  async function (this: FleexWorld, item: string, value: number, plan: string) {
    const res = await attach(this, item, plan, { adjustmentType: 'ADD', adjustmentValue: value });
    mustOk(res, `挂载 ${item}`);
    this.wp07Result = res;
  },
);

When(
  '把费用项 {string} 以减 {float} 挂到方案 {string}',
  async function (this: FleexWorld, item: string, value: number, plan: string) {
    const res = await attach(this, item, plan, { adjustmentType: 'SUBTRACT', adjustmentValue: value });
    mustOk(res, `挂载 ${item}`);
    this.wp07Result = res;
  },
);

When(
  '把费用项 {string} 以乘 {float} 挂到方案 {string}',
  async function (this: FleexWorld, item: string, value: number, plan: string) {
    const res = await attach(this, item, plan, {
      adjustmentType: 'MULTIPLY',
      adjustmentValue: value,
      adjustmentInput: 'LITERAL',
    });
    mustOk(res, `挂载 ${item}`);
    this.wp07Result = res;
  },
);

When(
  '把费用项 {string} 以百分比乘 {float} 确认挂到方案 {string}',
  async function (this: FleexWorld, item: string, value: number, plan: string) {
    const res = await attach(this, item, plan, {
      adjustmentType: 'MULTIPLY',
      adjustmentValue: value,
      adjustmentInput: 'PERCENT',
      confirmed: true,
    });
    mustOk(res, `挂载 ${item}`);
    this.wp07Result = res;
  },
);

When(
  '尝试把费用项 {string} 以百分比乘 {float} 未确认挂到方案 {string}',
  async function (this: FleexWorld, item: string, value: number, plan: string) {
    this.attemptResult = await attach(this, item, plan, {
      adjustmentType: 'MULTIPLY',
      adjustmentValue: value,
      adjustmentInput: 'PERCENT',
      confirmed: false,
    });
  },
);

When(
  '尝试把费用项 {string} 以非法调整类型 {string} 挂到方案 {string}',
  async function (this: FleexWorld, item: string, type: string, plan: string) {
    this.wp07Result = await attach(this, item, plan, { adjustmentType: type, adjustmentValue: 1 });
  },
);

Then(
  '挂载结果调整类型为 {string}，调整值为 {float}',
  function (this: FleexWorld, type: string, value: number) {
    const data = this.wp07Result?.body.data as any;
    assert.ok(data, '应有挂载结果');
    assert.equal(data.adjustmentType, type, `调整类型实际 ${data.adjustmentType}`);
    assert.ok(
      Math.abs(Number(data.adjustmentValue) - value) < 1e-9,
      `调整值应为 ${value}，实际 ${data.adjustmentValue}`,
    );
  },
);

Then('挂载结果调整已确认标记为真', function (this: FleexWorld) {
  const data = this.wp07Result?.body.data as any;
  assert.ok(data, '应有挂载结果');
  assert.equal(data.adjustmentConfirmed, true, `adjustmentConfirmed 实际 ${data.adjustmentConfirmed}`);
});

// ------------------------------------------------------------ 产品 / 入库 / 出库造数

When('演示客户新建产品 {string} 并维护，参数如下：', async function (this: FleexWorld, sku: string, table: DataTable) {
  const p = table.rowsHash();
  const dims = {
    weightKg: Number(p.weightKg),
    lengthCm: Number(p.lengthCm),
    widthCm: Number(p.widthCm),
    heightCm: Number(p.heightCm),
  };
  const res = await this.client.createOmsProduct(A, CID, { sku, name: `WP-07 自动化产品 ${sku}`, ...dims });
  mustOk(res, `建产品 ${sku}`);
  const pid = res.body.data.id as number;
  const m = await this.client.maintainProduct(pid, dims);
  mustOk(m, `维护产品 ${sku}`);
  this.wp07Products[sku] = pid;
  this.wp07Dims[sku] = dims;
});

export async function putawayAll(world: FleexWorld, inboundId: number) {
  const pos = await world.client.putawayOrders(inboundId);
  mustOk(pos, '上架单列表');
  for (const po of pos.body.data as any[]) {
    const lines = await world.client.putawayLines(po.id);
    mustOk(lines, '上架行');
    for (const line of lines.body.data as any[]) {
      const rest = line.plannedQty - line.doneQty;
      if (rest > 0) {
        mustOk(
          await world.client.completePutawayLine(po.id, line.id, world.wp07LocationId!, rest),
          '完成上架',
        );
      }
    }
  }
}

/**
 * 入库至「收货完成」为止（暂不上架）：建单（可带 loadingType）→ 提交 →
 * 审核 → 收货 → 结束收货。收货完成时点是前置计费的生成时点
 * （TC-WP07-025 行为腿在此分段断言费用单），上架由 stockIn/后续
 * step 单独完成。建单回执实体存 world.wp07LastInbound（loadingType
 * 等录入字段的回读断言面）。
 */
export async function stockInUntilReceived(
  world: FleexWorld,
  sku: string,
  qty: number,
  arrivalType: string,
  boxes?: { count: number; perBox: number },
  loadingType?: string,
) {
  const pid = world.wp07Products[sku];
  const total = boxes ? boxes.count * boxes.perBox : qty;
  const created = await world.client.createInboundOrder(A, {
    customerId: CID,
    warehouseId: world.wp07WarehouseId!,
    arrivalType,
    ...(loadingType ? { loadingType } : {}),
    trackingNo: `WP07-IN-${sku}-${Date.now()}-${world.wp07InboundIds.length}`,
    lines: [{ productId: pid, forecastQty: total }],
  });
  mustOk(created, '建入库单');
  world.wp07LastInbound = created.body.data as any;
  const inboundId = created.body.data.id as number;
  world.wp07InboundIds.push(inboundId);
  mustOk(await world.client.submitInboundOrder(A, inboundId), '提交入库单');
  mustOk(await world.client.approveInbound(inboundId), '审核入库单');
  if (boxes) {
    for (let i = 0; i < boxes.count; i++) {
      const rb = await world.client.receiveBox(
        inboundId,
        `WP07-BOX-${sku}-${Date.now()}-${i}`,
        pid,
        boxes.perBox,
      );
      mustOk(rb, '分箱收货');
    }
  } else {
    const detail = await world.client.wmsInboundDetailIn(inboundId, world.wp07WarehouseId!);
    mustOk(detail, '入库详情');
    const lineId = (detail.body.data as any).lines[0].id as number;
    mustOk(await world.client.receiveInbound(inboundId, [{ lineId, qty }]), '收货');
  }
  mustOk(await world.client.finishReceiving(inboundId), '结束收货');
  return inboundId;
}

export async function stockIn(
  world: FleexWorld,
  sku: string,
  qty: number,
  arrivalType: string,
  boxes?: { count: number; perBox: number },
  loadingType?: string,
) {
  const inboundId = await stockInUntilReceived(world, sku, qty, arrivalType, boxes, loadingType);
  await putawayAll(world, inboundId);
  return inboundId;
}

When('产品 {string} 入库上架 {int} 件至隔离仓库位', async function (this: FleexWorld, sku: string, qty: number) {
  await stockIn(this, sku, qty, 'CARTON');
});

When(
  '产品 {string} 以 {string} 到仓方式入库上架 {int} 件至隔离仓库位',
  async function (this: FleexWorld, sku: string, arrivalType: string, qty: number) {
    await stockIn(this, sku, qty, arrivalType);
  },
);

When(
  '产品 {string} 以整箱方式入库 {int} 箱每箱 {int} 件至隔离仓库位',
  async function (this: FleexWorld, sku: string, count: number, perBox: number) {
    await stockIn(this, sku, 0, 'CARTON', { count, perBox });
  },
);

async function outboundComplete(
  world: FleexWorld,
  sku: string,
  qty: number,
  channelType: 'WAREHOUSE_LABEL' | 'UPLOAD_LABEL',
) {
  const pid = world.wp07Products[sku];
  const dims = world.wp07Dims[sku];
  let created;
  if (channelType === 'WAREHOUSE_LABEL') {
    created = await world.client.createOutboundOrderIn(A, CID, world.wp07WarehouseId!, pid, qty);
  } else {
    created = await world.client.createOutboundOrderBody(A, {
      ...world.client.outboundOrderBody(CID, pid, qty),
      warehouseId: world.wp07WarehouseId!,
      channelType,
      // 自上传面单渠道建单必填面单文件（OutboundService 校验），给场景文件引用。
      labelFileRef: 'wp07-own-label.pdf',
    });
  }
  mustOk(created, '建出库单');
  const oid = created.body.data.id as number;
  world.wp07OrderIds.push(oid);
  const sub = await world.client.submitOutboundOrder(A, oid);
  assert.equal(
    (sub.body.data as any)?.outcome,
    'SUBMITTED',
    `提交出库单应成功，实际：${JSON.stringify(sub.body)}`,
  );
  const wave = await world.client.manualWave([oid]);
  mustOk(wave, '手动波次');
  mustOk(await world.client.completePicking(wave.body.data.id), '完成拣货');
  mustOk(await world.client.inspectOrder(oid), '复核');
  mustOk(
    await world.client.packOrder(oid, [
      { weightKg: dims.weightKg * qty, lengthCm: dims.lengthCm, widthCm: dims.widthCm, heightCm: dims.heightCm },
    ]),
    '打包',
  );
  mustOk(await world.client.completeOutbound(oid), '完成出库');
  return oid;
}

When(
  '演示客户在隔离仓完成产品 {string} 出库单 {int} 件',
  async function (this: FleexWorld, sku: string, qty: number) {
    await outboundComplete(this, sku, qty, 'WAREHOUSE_LABEL');
  },
);

When(
  '演示客户在隔离仓以自有面单完成产品 {string} 出库单 {int} 件',
  async function (this: FleexWorld, sku: string, qty: number) {
    await outboundComplete(this, sku, qty, 'UPLOAD_LABEL');
  },
);

When(
  '演示客户在隔离仓依次完成产品 {string} 出库单，件数依次为 {string}',
  async function (this: FleexWorld, sku: string, qtyList: string) {
    for (const q of qtyList.split(',').map((s) => Number(s.trim()))) {
      await outboundComplete(this, sku, q, 'WAREHOUSE_LABEL');
    }
  },
);

When('演示客户完成种子仓出库单 {int} 件（种子产品）', async function (this: FleexWorld, qty: number) {
  const created = await this.client.createOutboundOrder(A, CID, seed.PRODUCT_ID_SKU, qty);
  mustOk(created, '建种子仓出库单');
  const oid = created.body.data.id as number;
  this.wp07OrderIds.push(oid);
  const sub = await this.client.submitOutboundOrder(A, oid);
  assert.equal(
    (sub.body.data as any)?.outcome,
    'SUBMITTED',
    `提交出库单应成功，实际：${JSON.stringify(sub.body)}`,
  );
  const wave = await this.client.manualWave([oid]);
  mustOk(wave, '手动波次');
  mustOk(await this.client.completePicking(wave.body.data.id), '完成拣货');
  mustOk(await this.client.inspectOrder(oid), '复核');
  mustOk(
    await this.client.packOrder(oid, [{ weightKg: 0.5 * qty, lengthCm: 10, widthCm: 8, heightCm: 5 }]),
    '打包',
  );
  mustOk(await this.client.completeOutbound(oid), '完成出库');
});

When('演示客户再完成种子仓出库单 {int} 件（种子产品）', async function (this: FleexWorld, qty: number) {
  // 与上一 step 同链（文案区分「再」以便 feature 叙事）；实现复用同一步逻辑。
  const created = await this.client.createOutboundOrder(A, CID, seed.PRODUCT_ID_SKU, qty);
  mustOk(created, '建种子仓出库单');
  const oid = created.body.data.id as number;
  this.wp07OrderIds.push(oid);
  const sub = await this.client.submitOutboundOrder(A, oid);
  assert.equal((sub.body.data as any)?.outcome, 'SUBMITTED', `提交应成功：${JSON.stringify(sub.body)}`);
  const wave = await this.client.manualWave([oid]);
  mustOk(wave, '手动波次');
  mustOk(await this.client.completePicking(wave.body.data.id), '完成拣货');
  mustOk(await this.client.inspectOrder(oid), '复核');
  mustOk(
    await this.client.packOrder(oid, [{ weightKg: 0.5 * qty, lengthCm: 10, widthCm: 8, heightCm: 5 }]),
    '打包',
  );
  mustOk(await this.client.completeOutbound(oid), '完成出库');
});

// ------------------------------------------------------------ 费用单断言

export async function feeDocOf(world: FleexWorld, customerId: number, sourceType: string, sourceId: number) {
  const list = await world.client.feeDocuments(customerId);
  mustOk(list, '费用单列表');
  const mine = (list.body.data as any[]).filter(
    (d) => d.sourceType === sourceType && d.sourceId === sourceId,
  );
  assert.equal(mine.length, 1, `来源 ${sourceType}#${sourceId} 费用单应恰 1 张，实际 ${mine.length}`);
  const detail = await world.client.feeDocumentDetail(mine[0].id);
  mustOk(detail, '费用单详情');
  return detail.body.data as any;
}

function lineForItem(doc: any, feeItemId: number) {
  return (doc.lines as any[]).find((l) => l.feeItemId === feeItemId && l.side === 'RECEIVABLE');
}

function traceMeasure(line: any): number {
  const m = String(line.calcTrace ?? '').match(/计费量=([0-9.]+)/);
  assert.ok(m, `计费痕迹应含计费量：${line.calcTrace}`);
  return Number(m[1]);
}

async function lastOutboundDoc(world: FleexWorld) {
  const oid = world.wp07OrderIds[world.wp07OrderIds.length - 1];
  assert.ok(oid, '应先完成出库单');
  const doc = await feeDocOf(world, CID, 'OUTBOUND', oid);
  world.wp07FeeDoc = doc;
  return doc;
}

async function lastInboundDoc(world: FleexWorld) {
  const iid = world.wp07InboundIds[world.wp07InboundIds.length - 1];
  assert.ok(iid, '应先完成入库单');
  return feeDocOf(world, CID, 'INBOUND', iid);
}

Then('最近出库单费用单状态为 {string}，且无应收费用行', async function (this: FleexWorld, status: string) {
  const doc = await lastOutboundDoc(this);
  assert.equal(doc.status, status, `费用单状态实际 ${doc.status}`);
  const recv = (doc.lines as any[]).filter((l) => l.side === 'RECEIVABLE');
  assert.equal(recv.length, 0, `应无应收费用行，实际 ${recv.length} 行`);
});

Then(
  '最近出库单费用单含费用项 {string} 的应收行',
  async function (this: FleexWorld, item: string) {
    const doc = await lastOutboundDoc(this);
    assert.ok(
      lineForItem(doc, this.wp07FeeItems[item]),
      `费用单应含费用项「${item}」应收行，实际行：${JSON.stringify((doc.lines as any[]).map((l) => l.feeItemName))}`,
    );
  },
);

Then(
  '最近出库单费用单不含费用项 {string} 的应收行',
  async function (this: FleexWorld, item: string) {
    const doc = await lastOutboundDoc(this);
    assert.ok(
      !lineForItem(doc, this.wp07FeeItems[item]),
      `费用单不应含费用项「${item}」应收行，实际行：${JSON.stringify((doc.lines as any[]).map((l) => l.feeItemName))}`,
    );
  },
);

Then(
  '最近出库单费用单含费用项 {string} 与 {string} 两条应收行',
  async function (this: FleexWorld, a: string, b: string) {
    const doc = await lastOutboundDoc(this);
    for (const item of [a, b]) {
      assert.ok(
        lineForItem(doc, this.wp07FeeItems[item]),
        `费用单应含费用项「${item}」应收行，实际行：${JSON.stringify((doc.lines as any[]).map((l) => l.feeItemName))}`,
      );
    }
  },
);

Then(
  '最近出库单费用单中费用项 {string} 与 {string} 两行计费量均为 {int}',
  async function (this: FleexWorld, a: string, b: string, measure: number) {
    const doc = await lastOutboundDoc(this);
    for (const item of [a, b]) {
      const line = lineForItem(doc, this.wp07FeeItems[item]);
      assert.ok(line, `费用单应含费用项「${item}」行`);
      assert.equal(traceMeasure(line), measure, `费用项「${item}」计费量实际 ${traceMeasure(line)}`);
    }
  },
);

Then(
  '最近出库单费用单中费用项 {string} 行的计费痕迹含 {string}',
  async function (this: FleexWorld, item: string, fragment: string) {
    const doc = await lastOutboundDoc(this);
    const line = lineForItem(doc, this.wp07FeeItems[item]);
    assert.ok(line, `费用单应含费用项「${item}」行`);
    assert.ok(
      String(line.calcTrace).includes(fragment),
      `计费痕迹应含「${fragment}」，实际：${line.calcTrace}`,
    );
  },
);

Then(
  '六张出库单费用单中费用项 {string} 行落档依次为 {string}',
  async function (this: FleexWorld, item: string, bands: string) {
    const bandList = bands.split(';');
    const last6 = this.wp07OrderIds.slice(-6);
    assert.equal(last6.length, 6, '应有六张出库单');
    for (let i = 0; i < 6; i++) {
      const doc = await feeDocOf(this, CID, 'OUTBOUND', last6[i]);
      const line = lineForItem(doc, this.wp07FeeItems[item]);
      assert.ok(line, `第 ${i + 1} 张费用单应含费用项「${item}」行`);
      const fragment = `落档${bandList[i]}`;
      assert.ok(
        String(line.calcTrace).includes(fragment),
        `第 ${i + 1} 张落档应含「${fragment}」，实际：${line.calcTrace}`,
      );
    }
  },
);

Then('最近出库单费用单不含包材行', async function (this: FleexWorld) {
  const doc = await lastOutboundDoc(this);
  const bad = (doc.lines as any[]).filter((l) => String(l.feeItemName ?? '').includes('包材'));
  assert.equal(bad.length, 0, `费用单不应含包材行，实际：${JSON.stringify(bad)}`);
});

Then(
  '最近入库单费用单含费用项 {string} 的应收行',
  async function (this: FleexWorld, item: string) {
    const doc = await lastInboundDoc(this);
    assert.ok(
      lineForItem(doc, this.wp07FeeItems[item]),
      `入库费用单应含费用项「${item}」应收行，实际行：${JSON.stringify((doc.lines as any[]).map((l) => l.feeItemName))}`,
    );
  },
);

Then(
  '最近入库单费用单含费用项 {string} 的应收行，计费量为 {int}',
  async function (this: FleexWorld, item: string, measure: number) {
    const doc = await lastInboundDoc(this);
    const line = lineForItem(doc, this.wp07FeeItems[item]);
    assert.ok(line, `入库费用单应含费用项「${item}」应收行`);
    assert.equal(traceMeasure(line), measure, `计费量实际 ${traceMeasure(line)}`);
  },
);

Then(
  '最近入库单费用单不含费用项 {string} 的应收行',
  async function (this: FleexWorld, item: string) {
    const doc = await lastInboundDoc(this);
    assert.ok(
      !lineForItem(doc, this.wp07FeeItems[item]),
      `入库费用单不应含费用项「${item}」应收行，实际行：${JSON.stringify((doc.lines as any[]).map((l) => l.feeItemName))}`,
    );
  },
);

Then(
  '最近入库单费用单中费用项 {string} 行的计费痕迹含 {string}',
  async function (this: FleexWorld, item: string, fragment: string) {
    const doc = await lastInboundDoc(this);
    const line = lineForItem(doc, this.wp07FeeItems[item]);
    assert.ok(line, `入库费用单应含费用项「${item}」行`);
    assert.ok(
      String(line.calcTrace).includes(fragment),
      `计费痕迹应含「${fragment}」，实际：${line.calcTrace}`,
    );
  },
);

// ------------------------------------------------------------ 预警（023）

async function unhandledBalanceWarnings(world: FleexWorld) {
  const res = await world.client.listWarnings({ customerId: CID, warningType: 'BALANCE', handled: false });
  mustOk(res, '预警列表');
  return res.body.data as any[];
}

When('运营处理演示客户全部未处理余额预警', async function (this: FleexWorld) {
  for (const w of await unhandledBalanceWarnings(this)) {
    mustOk(await this.client.handleWarning(w.id), '处理预警');
    this.wp07HandledWarningIds.push(w.id);
  }
});

Then('演示客户未处理余额预警为 {int} 条', async function (this: FleexWorld, n: number) {
  const list = await unhandledBalanceWarnings(this);
  assert.equal(list.length, n, `未处理余额预警实际 ${list.length} 条`);
});

Then('演示客户未处理余额预警仍为 {int} 条', async function (this: FleexWorld, n: number) {
  const list = await unhandledBalanceWarnings(this);
  assert.equal(list.length, n, `未处理余额预警实际 ${list.length} 条（去重：未处理期间不得重复落事件）`);
});

Then(
  '演示客户未处理余额预警为 {int} 条，文案含 {string}',
  async function (this: FleexWorld, n: number, fragment: string) {
    const list = await unhandledBalanceWarnings(this);
    assert.equal(list.length, n, `未处理余额预警实际 ${list.length} 条`);
    assert.ok(
      list.some((w) => String(w.message ?? '').includes(fragment)),
      `预警文案应含「${fragment}」，实际：${JSON.stringify(list.map((w) => w.message))}`,
    );
  },
);

Then('预警列表含演示客户的 PLAN_EXPIRED 未处理事件', async function (this: FleexWorld) {
  const res = await this.client.listWarnings({ customerId: CID, warningType: 'PLAN_EXPIRED', handled: false });
  mustOk(res, '预警列表');
  assert.ok(
    (res.body.data as any[]).length >= 1,
    '方案到期应落 PLAN_EXPIRED 未处理预警事件（异常必有落点）',
  );
});

Then('夹具客户三余额预警事件为 {int} 条', async function (this: FleexWorld, n: number) {
  const res = await this.client.listWarnings({ customerId: CID3, warningType: 'BALANCE' });
  mustOk(res, '预警列表');
  assert.equal(
    (res.body.data as any[]).length,
    n,
    '未配置预警余额的客户不得落余额预警事件',
  );
});

// ------------------------------------------------------------ 退件（013）

When(
  '演示客户在隔离仓新建退件单，产品 {string} 预报 {int} 件',
  async function (this: FleexWorld, sku: string, qty: number) {
    const res = await this.client.createReturnOrder(A, {
      type: 'BUYER',
      customerId: CID,
      warehouseId: this.wp07WarehouseId!,
      trackingNo: `WP07-RT-${sku}-${Date.now()}`,
      fba: false,
      lines: [{ productId: this.wp07Products[sku], forecastQty: qty }],
    });
    mustOk(res, '建退件单');
    this.returnId = res.body.data.id as number;
    const lines = await this.client.omsReturnLines(A, this.returnId!);
    mustOk(lines, '退件行');
    this.returnLineId = (lines.body.data as any[])[0].id as number;
  },
);

When(
  '仓库登记退件到仓并清点正品 {int} 件，关闭清点并处理入隔离仓库位',
  async function (this: FleexWorld, goodQty: number) {
    mustOk(await this.client.registerReturnArrival(this.returnId!), '登记到仓');
    mustOk(await this.client.countReturn(this.returnId!, this.returnLineId!, goodQty, 0), '清点');
    mustOk(await this.client.closeReturnCounting(this.returnId!, true), '关闭清点');
    mustOk(
      await this.client.processReturnGood(this.returnId!, this.returnLineId!, this.wp07LocationId!),
      '正品处理上架',
    );
  },
);

Then(
  '本退件单费用单含费用项 {string} 行，计费量为 {int}',
  async function (this: FleexWorld, item: string, measure: number) {
    const doc = await feeDocOf(this, CID, 'RETURN', this.returnId!);
    const line = lineForItem(doc, this.wp07FeeItems[item]);
    assert.ok(line, `退件费用单应含费用项「${item}」行`);
    assert.equal(traceMeasure(line), measure, `计费量实际 ${traceMeasure(line)}`);
  },
);

Then(
  '本退件单费用单的费用项 {string} 行不存在或计费量为 0',
  async function (this: FleexWorld, item: string) {
    const doc = await feeDocOf(this, CID, 'RETURN', this.returnId!);
    const line = lineForItem(doc, this.wp07FeeItems[item]);
    if (line) {
      assert.equal(
        traceMeasure(line),
        0,
        `无换标凭证时换标费计费量应为 0，实际痕迹：${line.calcTrace}`,
      );
    }
  },
);

// ------------------------------------------------------------ 试算（022）

When('试算演示客户种子仓 USPS 出库（种子产品 {int} 件）', async function (this: FleexWorld, qty: number) {
  const res = await this.client.trialOutbound({
    customerId: CID,
    warehouseId: WH,
    channelCode: 'USPS',
    businessDate: today(),
    actualWeightKg: 0.5 * qty,
    lengthCm: 10,
    widthCm: 8,
    heightCm: 5,
    recipientZip: '90210',
    recipientCountry: 'US',
    recipientState: 'CA',
    qty,
  });
  mustOk(res, '费用试算');
  this.wp07Trial = res.body.data;
});

Then('试算行构成为操作费、物流费与燃油费，且不含包材行', function (this: FleexWorld) {
  const lines = (this.wp07Trial?.lines ?? []) as any[];
  assert.ok(lines.length > 0, '试算应有行');
  const kinds = new Set(lines.map((l) => l.kind));
  for (const k of ['OPERATION_FEE', 'FREIGHT', 'FUEL']) {
    assert.ok(kinds.has(k), `试算行应含 ${k}，实际 kinds：${JSON.stringify([...kinds])}`);
  }
  for (const l of lines) {
    assert.ok(
      ['OPERATION_FEE', 'FREIGHT', 'FUEL'].includes(l.kind),
      `试算行 kind 应限于操作费/物流费/燃油费，实际 ${l.kind}（${l.name}）`,
    );
    assert.ok(!String(l.name ?? '').includes('包材'), `试算行不应含包材行：${l.name}`);
  }
});
