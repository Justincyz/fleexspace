import { When, Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import type { FleexWorld } from '../support/world';
import { loadSeedEnv } from '../../../lib/seed-env';
import { omsToken } from '../../../lib/auth';
import type { ApiResult } from '../../../lib/api-client';

/**
 * WP-02 主数据卷收官补转 step 定义（TC-WP02-001~010 未达腿 + TC-WP01-016
 * 来源平台面腿）。主数据 REST 面补齐包（契约 OMP v1.0.13 / OMS v1.0.13 /
 * WMS v1.0.15）落地后按 backend/README §44.5 接法逐条转正：
 * - 001 业务下拉双面（OMP/OMS business）+ 停用仓服务端守卫
 *   （WAREHOUSE_DISABLED 原文断言，B9 观察项①销项）；
 * - 002 API Key 查询面转正（DbTool 只读回读降为对照，secret 只断长度）；
 * - 003 改码/删除/停用（库存行造数走真实入库上架链）；
 * - 004 审核动作面（OMP approve/reject）+ 入库可选面；
 * - 005 组合建/展开；008 箱型全动作 + 被引用删除拦截末腿（SPI 落地
 *   后补转：整箱收货造引用、拦截原文与跨客户 404 优先序）；009 删区/位 + 业务可选双面；
 * - 010 店铺全动作 + 来源分面；TC-WP01-016 来源平台面腿同面补转。
 *
 * 纪律沿 B9：造数带 RUN 后缀防撞、隔离客户经 OMP REST 创建（复用
 * wp02.steps.ts 的建客户/激活登录 step）、断言用原文文案/业务码钉死
 * 与相对关系，不钉种子绝对量；本卷无计费金额断言。凭证引用原文只在
 * step 内作否定断言（响应不含原文），绝不打印/落盘。
 */

const seed = loadSeedEnv();
const WH = seed.WAREHOUSE_ID;

const RUN = Date.now().toString(36);
let counter = 0;
const uniq = (prefix: string) => `${prefix}${RUN}${++counter}`;

const FULL_DIMS = { lengthCm: 10, widthCm: 10, heightCm: 10, weightKg: 0.5 };

function mustOk(res: ApiResult, what: string) {
  assert.equal(res.status, 200, `${what} HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.code, '0', `${what} 业务码 ${res.body.code}`);
}

function followProductId(world: FleexWorld, alias: string, prefix: string): number {
  const id = world.wp02Products[`${alias}:${prefix}`];
  assert.ok(id, `客户 ${alias} 前缀 ${prefix} 的补转产品应已建`);
  return id;
}

function followSku(world: FleexWorld, alias: string, prefix: string): string {
  const sku = world.wp02FollowSkus[`${alias}:${prefix}`];
  assert.ok(sku, `客户 ${alias} 前缀 ${prefix} 的补转产品 SKU 应已记`);
  return sku;
}

async function followProductList(world: FleexWorld, alias: string) {
  const res = await world.client.omsProducts(
    world.wp02AdminAccounts[alias],
    world.wp02Customers[alias],
  );
  mustOk(res, `客户 ${alias} 产品列表`);
  return res.body.data as any[];
}

// ------------------------------------------------------------ 补转产品建面

When(
  '补转以客户 {string} 新建产品（SKU 前缀 {string}，全尺寸）',
  async function (this: FleexWorld, alias: string, prefix: string) {
    const sku = `${prefix}${RUN}`;
    const res = await this.client.createOmsProduct(
      this.wp02AdminAccounts[alias],
      this.wp02Customers[alias],
      { sku, name: `WP02 补转产品 ${sku}`, ...FULL_DIMS },
    );
    this.wp02Result = res;
    if (res.status === 200) {
      this.wp02Products[`${alias}:${prefix}`] = (res.body.data as any).id;
      this.wp02FollowSkus[`${alias}:${prefix}`] = sku;
    }
    this.wp02ProductView = res.body.data;
  },
);

// ------------------------------------------------------------ TC-WP02-001 业务下拉 + 服务端守卫

When('查询 OMP 仓库业务下拉', async function (this: FleexWorld) {
  const res = await this.client.ompBusinessWarehouses();
  mustOk(res, 'OMP 仓库业务下拉');
  this.wp02Result = res;
});

When('查询 OMS 仓库业务下拉', async function (this: FleexWorld) {
  const res = await this.client.omsBusinessWarehouses(seed.OMS_ACCOUNT);
  mustOk(res, 'OMS 仓库业务下拉');
  this.wp02Result = res;
});

Then('业务下拉不含本场景仓库、含种子仓且全部为启用仓', function (this: FleexWorld) {
  const rows = this.wp02Result!.body.data as any[];
  assert.ok(
    rows.every((w) => w.enabled === true),
    '业务下拉应只含启用仓',
  );
  assert.ok(
    !rows.some((w) => w.id === this.wp02WarehouseId),
    '业务下拉不应含已停用仓（本场景仓）',
  );
  assert.ok(
    rows.some((w) => w.id === WH),
    '业务下拉应含启用中的种子仓（相对断言基线）',
  );
});

When('以种子客户一向停用仓新建入库预报单', async function (this: FleexWorld) {
  this.wp02Result = await this.client.createInboundOrder(seed.OMS_ACCOUNT, {
    customerId: seed.CUSTOMER_ID,
    warehouseId: this.wp02WarehouseId,
    arrivalType: 'CARTON',
    trackingNo: uniq('WP02GD-'),
    lines: [{ productId: seed.PRODUCT_ID_SKU, forecastQty: 1 }],
  });
});

When('以种子客户一向停用仓新建小包出库单', async function (this: FleexWorld) {
  const body = this.client.outboundOrderBody(seed.CUSTOMER_ID, seed.PRODUCT_ID_SKU, 1) as any;
  body.warehouseId = this.wp02WarehouseId;
  const token = await omsToken(seed.OMS_ACCOUNT);
  this.wp02Result = await this.client.post(
    `/api/oms/outbound-orders?account=${encodeURIComponent(seed.OMS_ACCOUNT)}`,
    body,
    token,
  );
});

When('以种子客户一向停用仓新建转运单', async function (this: FleexWorld) {
  this.wp02Result = await this.client.createTransshipmentOrder(seed.OMS_ACCOUNT, {
    customerId: seed.CUSTOMER_ID,
    warehouseId: this.wp02WarehouseId,
    destinationType: 'OTHER',
    attachmentCount: 0,
    lines: [{ productId: seed.PRODUCT_ID_SKU, boxWeightsKg: [1] }],
  });
});

When('以种子客户一向停用仓新建退件单', async function (this: FleexWorld) {
  this.wp02Result = await this.client.createReturnOrder(seed.OMS_ACCOUNT, {
    type: 'BUYER',
    customerId: seed.CUSTOMER_ID,
    warehouseId: this.wp02WarehouseId,
    trackingNo: uniq('WP02GD-R'),
    fba: false,
    lines: [{ productId: seed.PRODUCT_ID_SKU, forecastQty: 1 }],
  });
});

Then(
  '动作被拦截 {int} 且业务码为 {string} 且文案包含本场景仓库编码',
  function (this: FleexWorld, status: number, code: string) {
    const res = this.wp02Result!;
    assert.equal(res.status, status, `HTTP 状态：${JSON.stringify(res.body)}`);
    assert.equal(res.body.code, code, `业务码：${JSON.stringify(res.body)}`);
    assert.ok(
      (res.body.message ?? '').includes(this.wp02WarehouseCode!),
      `文案应包含仓库编码 ${this.wp02WarehouseCode}，实际「${res.body.message}」`,
    );
  },
);

// ------------------------------------------------------------ TC-WP02-002 API Key 查询面转正

When(
  '经 API Key 查询面回读客户 {string} 的 API Key',
  { timeout: 90_000 },
  async function (this: FleexWorld, alias: string) {
    const res = await this.client.omsApiKeys(
      this.wp02AdminAccounts[alias],
      this.wp02Customers[alias],
    );
    mustOk(res, `客户 ${alias} API Key 查询面`);
    this.wp02ApiKeyRows = res.body.data as any[];
  },
);

Then(
  '查询面恰 1 行：App Key 与产物回读一致、Secret 只回长度与固定掩码且无原文字段',
  function (this: FleexWorld) {
    const rows = this.wp02ApiKeyRows!;
    const dbRows = this.wp02ProductView as any[];
    assert.equal(rows.length, 1, `查询面应恰 1 行，实际 ${rows.length} 行`);
    assert.equal(dbRows.length, 1, 'DbTool 对照应恰 1 行');
    const row = rows[0];
    assert.equal(row.appKey, dbRows[0].appKey, '查询面 App Key 应与产物一致（公开标识全文）');
    assert.equal(
      row.appSecretLength,
      dbRows[0].secretLength,
      '查询面 Secret 长度应与 DbTool 对照一致（只断长度）',
    );
    assert.equal(row.appSecretMasked, '********', 'Secret 应只回固定掩码');
    assert.ok(!('appSecret' in row), '查询面不得含 appSecret 原文字段');
    assert.ok(row.remark && row.remark.length > 0, '备注应回读');
    assert.ok(row.createdBy && row.createdBy.length > 0, '创建人应回读');
    assert.ok(row.createdAt, '创建时间应回读');
  },
);

// ------------------------------------------------------------ TC-WP02-003 改码 / 删除 / 停用

When(
  '补转以客户 {string} 把产品（SKU 前缀 {string}）改码为产品（SKU 前缀 {string}）的 SKU',
  async function (this: FleexWorld, alias: string, prefix: string, targetPrefix: string) {
    const id = followProductId(this, alias, prefix);
    this.wp02Result = await this.client.updateOmsProduct(
      this.wp02AdminAccounts[alias],
      this.wp02Customers[alias],
      id,
      { sku: followSku(this, alias, targetPrefix), name: `WP02 补转产品 ${prefix}`, ...FULL_DIMS },
    );
  },
);

When(
  '补转以客户 {string} 把产品（SKU 前缀 {string}）改码为新前缀 {string}',
  async function (this: FleexWorld, alias: string, prefix: string, newPrefix: string) {
    const id = followProductId(this, alias, prefix);
    const newSku = `${newPrefix}${RUN}`;
    const res = await this.client.updateOmsProduct(
      this.wp02AdminAccounts[alias],
      this.wp02Customers[alias],
      id,
      { sku: newSku, name: `WP02 补转产品 ${newPrefix}`, ...FULL_DIMS },
    );
    this.wp02Result = res;
    if (res.status === 200) {
      this.wp02Products[`${alias}:${newPrefix}`] = id;
      this.wp02FollowSkus[`${alias}:${newPrefix}`] = newSku;
    }
  },
);

Then(
  '客户 {string} 产品（新前缀 {string}）回读 SKU 与改码目标一致',
  async function (this: FleexWorld, alias: string, newPrefix: string) {
    const id = followProductId(this, alias, newPrefix);
    const list = await followProductList(this, alias);
    const hit = list.find((p) => p.id === id);
    assert.ok(hit, '改码后产品应在列表中');
    assert.equal(hit.sku, followSku(this, alias, newPrefix), '回读 SKU 应为改码目标原文');
  },
);

When(
  '补转以客户 {string} 删除产品（SKU 前缀 {string}）',
  async function (this: FleexWorld, alias: string, prefix: string) {
    this.wp02Result = await this.client.deleteOmsProduct(
      this.wp02AdminAccounts[alias],
      this.wp02Customers[alias],
      followProductId(this, alias, prefix),
    );
  },
);

Then('补转动作成功', function (this: FleexWorld) {
  mustOk(this.wp02Result!, '补转动作');
});

Then(
  '客户 {string} 的产品列表不含前缀 {string} 的产品',
  async function (this: FleexWorld, alias: string, prefix: string) {
    const id = followProductId(this, alias, prefix);
    const list = await followProductList(this, alias);
    assert.ok(!list.some((p) => p.id === id), '产品列表不应含已删除产品');
  },
);

When(
  '补转客户 {string} 的产品（SKU 前缀 {string}）在种子仓完成入库上架 {int} 件',
  { timeout: 90_000 },
  async function (this: FleexWorld, alias: string, prefix: string, qty: number) {
    const account = this.wp02AdminAccounts[alias];
    const customerId = this.wp02Customers[alias];
    const productId = followProductId(this, alias, prefix);
    const created = await this.client.createInboundOrder(account, {
      customerId,
      warehouseId: WH,
      arrivalType: 'CARTON',
      trackingNo: uniq('WP02STK-'),
      lines: [{ productId, forecastQty: qty }],
    });
    mustOk(created, '建入库单（库存行造数）');
    const inboundId = (created.body.data as any).id as number;
    this.wp02StockInboundId = inboundId;
    // 新品维护门：首入仓产品未维护实测尺寸前收货被拦（NEW_PRODUCT_
    // MAINTENANCE_REQUIRED），与 wp03 卷同口径先维护再走链。
    mustOk(await this.client.maintainProduct(productId, { ...FULL_DIMS }), '新品维护');
    mustOk(await this.client.submitInboundOrder(account, inboundId), '提交入库单');
    mustOk(await this.client.approveInbound(inboundId), '审核入库单');
    const detail = await this.client.wmsInboundDetail(inboundId);
    mustOk(detail, 'WMS 入库详情');
    const lineId = (detail.body.data as any).lines[0].id as number;
    mustOk(await this.client.receiveInbound(inboundId, [{ lineId, qty }]), '收货');
    // 上架单在结束收货时切单（wp04 卷同口径）：不结束收货则无上架单，
    // 后续循环会空转——故此处对实际上架量做造数自检，防静默无库存行。
    mustOk(await this.client.finishReceiving(inboundId), '结束收货');
    const loc = await this.client.seedPositiveLocationId();
    const pos = await this.client.putawayOrders(inboundId);
    mustOk(pos, '上架单列表');
    let putawayDone = 0;
    for (const po of pos.body.data as any[]) {
      const lines = await this.client.putawayLines(po.id);
      mustOk(lines, '上架单行');
      for (const line of lines.body.data as any[]) {
        const rest = line.plannedQty - line.doneQty;
        if (rest > 0) {
          mustOk(
            await this.client.completePutawayLine(po.id, line.id, loc, rest),
            '完成上架（库存行落账）',
          );
          putawayDone += rest;
        }
      }
    }
    assert.equal(putawayDone, qty, `造数自检：实际上架量应为 ${qty}，实际 ${putawayDone}`);
  },
);

When(
  '补转以客户 {string} 废弃产品（SKU 前缀 {string}）',
  async function (this: FleexWorld, alias: string, prefix: string) {
    this.wp02Result = await this.client.retireOmsProduct(
      this.wp02AdminAccounts[alias],
      this.wp02Customers[alias],
      followProductId(this, alias, prefix),
      true,
    );
  },
);

Then('废弃成功且回读废弃标记为 true', function (this: FleexWorld) {
  mustOk(this.wp02Result!, '废弃产品');
  assert.equal((this.wp02Result!.body.data as any).retired, true, '废弃后 retired 应为 true');
});

Then(
  '客户 {string} 的产品列表含前缀 {string} 的产品且废弃标记为 true',
  async function (this: FleexWorld, alias: string, prefix: string) {
    const id = followProductId(this, alias, prefix);
    const list = await followProductList(this, alias);
    const hit = list.find((p) => p.id === id);
    assert.ok(hit, '废弃产品应仍在产品列表（历史可查）');
    assert.equal(hit.retired, true, '列表中废弃标记应为 true');
  },
);

Then(
  '本场景入库单的 WMS 详情仍含前缀 {string} 产品的行（历史单据仍显示）',
  async function (this: FleexWorld, prefix: string) {
    // 003 场景内只有一位隔离客户建过补转产品，前缀键按客户别名存——
    // 此处按 wp02StockInboundId 对应单据回读，产品 id 取该单建单产品。
    const detail = await this.client.wmsInboundDetail(this.wp02StockInboundId!);
    mustOk(detail, 'WMS 入库详情（历史单据）');
    const lines = (detail.body.data as any).lines as any[];
    const productIds = Object.entries(this.wp02Products)
      .filter(([k]) => k.endsWith(`:${prefix}`))
      .map(([, v]) => v);
    assert.ok(
      lines.some((l) => productIds.includes(l.productId)),
      '历史入库单行应仍引用该产品（停用后历史单据仍显示该 SKU 的落点）',
    );
  },
);

// ------------------------------------------------------------ TC-WP02-004 审核动作面 + 入库可选面

When(
  'OMP 以空原因驳回产品（客户 {string}，SKU 前缀 {string}）',
  async function (this: FleexWorld, alias: string, prefix: string) {
    this.wp02Result = await this.client.rejectProduct(followProductId(this, alias, prefix), '');
  },
);

Then(
  '动作被拦截 {int} 且业务码为 {string}',
  function (this: FleexWorld, status: number, code: string) {
    const res = this.wp02Result!;
    assert.equal(res.status, status, `HTTP 状态：${JSON.stringify(res.body)}`);
    assert.equal(res.body.code, code, `业务码：${JSON.stringify(res.body)}`);
  },
);

When(
  'OMP 以原因 {string} 驳回产品（客户 {string}，SKU 前缀 {string}）',
  async function (this: FleexWorld, reason: string, alias: string, prefix: string) {
    this.wp02Result = await this.client.rejectProduct(
      followProductId(this, alias, prefix),
      reason,
    );
  },
);

When(
  'OMP 审核通过产品（客户 {string}，SKU 前缀 {string}）',
  async function (this: FleexWorld, alias: string, prefix: string) {
    this.wp02Result = await this.client.approveProduct(followProductId(this, alias, prefix));
  },
);

Then(
  '客户 {string} 产品（SKU 前缀 {string}）的审核状态为 {string}',
  async function (this: FleexWorld, alias: string, prefix: string, status: string) {
    const id = followProductId(this, alias, prefix);
    const list = await followProductList(this, alias);
    const hit = list.find((p) => p.id === id);
    assert.ok(hit, '产品应在列表中');
    assert.equal(hit.status, status, '审核状态回读');
  },
);

Then(
  '客户 {string} 产品（SKU 前缀 {string}）的驳回原因为 {string}',
  async function (this: FleexWorld, alias: string, prefix: string, reason: string) {
    const id = followProductId(this, alias, prefix);
    const list = await followProductList(this, alias);
    const hit = list.find((p) => p.id === id);
    assert.ok(hit, '产品应在列表中');
    assert.equal(hit.reviewReason, reason, '驳回原因应原文对 OMS 可见');
  },
);

Then(
  '客户 {string} 的入库可选面含前缀 {string} 的产品',
  async function (this: FleexWorld, alias: string, prefix: string) {
    const res = await this.client.approvableProducts(
      this.wp02AdminAccounts[alias],
      this.wp02Customers[alias],
    );
    mustOk(res, '入库可选面');
    const id = followProductId(this, alias, prefix);
    assert.ok(
      (res.body.data as any[]).some((p) => p.id === id),
      '入库可选面应含已通过且未废弃产品',
    );
  },
);

Then(
  '客户 {string} 的入库可选面不含前缀 {string} 的产品',
  async function (this: FleexWorld, alias: string, prefix: string) {
    const res = await this.client.approvableProducts(
      this.wp02AdminAccounts[alias],
      this.wp02Customers[alias],
    );
    mustOk(res, '入库可选面');
    const id = followProductId(this, alias, prefix);
    assert.ok(
      !(res.body.data as any[]).some((p) => p.id === id),
      '入库可选面不应含待审/驳回/废弃产品',
    );
  },
);

// ------------------------------------------------------------ TC-WP02-005 组合产品

When(
  '补转以客户 {string} 新建组合产品（SKU 前缀 {string}）：子件一前缀 {string} 每套 {int}、子件二前缀 {string} 每套 {int}',
  async function (
    this: FleexWorld,
    alias: string,
    prefix: string,
    sub1: string,
    qty1: number,
    sub2: string,
    qty2: number,
  ) {
    const sku = `${prefix}${RUN}`;
    const res = await this.client.createComboProduct(
      this.wp02AdminAccounts[alias],
      this.wp02Customers[alias],
      {
        sku,
        name: `WP02 补转组合 ${sku}`,
        ...FULL_DIMS,
        components: [
          { componentProductId: followProductId(this, alias, sub1), qtyPerCombo: qty1 },
          { componentProductId: followProductId(this, alias, sub2), qtyPerCombo: qty2 },
        ],
      },
    );
    this.wp02Result = res;
    if (res.status === 200) {
      this.wp02ComboId = (res.body.data as any).id as number;
      this.wp02Products[`${alias}:${prefix}`] = this.wp02ComboId;
      this.wp02FollowSkus[`${alias}:${prefix}`] = sku;
    }
  },
);

Then('组合产品新建成功且类型为 {string}', function (this: FleexWorld, kind: string) {
  mustOk(this.wp02Result!, '新建组合产品');
  assert.equal((this.wp02Result!.body.data as any).kind, kind, '组合产品 kind 应为 COMBO');
});

When(
  '补转展开客户 {string} 的产品（SKU 前缀 {string}）{int} 件',
  async function (this: FleexWorld, alias: string, prefix: string, qty: number) {
    const res = await this.client.expandProduct(
      this.wp02AdminAccounts[alias],
      this.wp02Customers[alias],
      followProductId(this, alias, prefix),
      qty,
    );
    mustOk(res, '组合展开');
    this.wp02Expand = res.body.data as Record<string, number>;
  },
);

Then(
  '展开结果：子件（前缀 {string}）总量为 {int}、子件（前缀 {string}）总量为 {int}，且只含两子件',
  function (this: FleexWorld, sub1: string, n1: number, sub2: string, n2: number) {
    const expand = this.wp02Expand!;
    const id1 = String(
      Object.entries(this.wp02Products).find(([k]) => k.endsWith(`:${sub1}`))![1],
    );
    const id2 = String(
      Object.entries(this.wp02Products).find(([k]) => k.endsWith(`:${sub2}`))![1],
    );
    assert.equal(expand[id1], n1, `子件 ${sub1} 展开总量应为 qtyPerCombo × qty`);
    assert.equal(expand[id2], n2, `子件 ${sub2} 展开总量应为 qtyPerCombo × qty`);
    assert.equal(Object.keys(expand).length, 2, '组合展开应只含两子件、不含组合本体');
  },
);

Then('展开结果为恒等：该产品总量为 {int} 且只含该产品', function (this: FleexWorld, qty: number) {
  const expand = this.wp02Expand!;
  const keys = Object.keys(expand);
  assert.equal(keys.length, 1, '普通产品展开应恒等（只含自身）');
  assert.equal(expand[keys[0]], qty, '普通产品展开总量应等于件数本身');
});

Then(
  '组合产品在种子仓库存汇总总量为 0（本体不产生独立库存行）',
  async function (this: FleexWorld) {
    // 组合本体 id 按 wp02ComboId 落点；客户取本场景唯一建组合的隔离客户
    // （wp02Customers 中由组合场景登记的别名经 wp02Products 键反查）。
    const comboKey = Object.entries(this.wp02Products).find(
      ([, v]) => v === this.wp02ComboId,
    )![0];
    const alias = comboKey.split(':')[0];
    const res = await this.client.stockSummaryIn(
      this.wp02Customers[alias],
      WH,
      this.wp02ComboId!,
    );
    assert.equal(res.status, 200, `库存汇总 HTTP ${res.status}`);
    assert.equal(
      (res.body.data as any).total,
      0,
      '组合 SKU 本体不应产生独立库存行（规格口径：库存只落子件）',
    );
  },
);

// ------------------------------------------------------------ TC-WP02-008 箱型

When(
  '补转以客户 {string} 新建箱型（条码前缀 {string}）',
  async function (this: FleexWorld, alias: string, prefix: string) {
    const barcode = `${prefix}${RUN}`;
    const res = await this.client.createBoxType(
      this.wp02AdminAccounts[alias],
      this.wp02Customers[alias],
      { barcode, name: `WP02 箱型 ${barcode}`, lengthCm: 40, widthCm: 30, heightCm: 20, weightKg: 1 },
    );
    this.wp02Result = res;
    if (res.status === 200) {
      this.wp02BoxTypes[barcode] = (res.body.data as any).id;
    }
    this.wp02BoxTypeView = res.body.data;
  },
);

When('补转以客户 {string} 再次新建同条码箱型', async function (this: FleexWorld, alias: string) {
  const barcode = (this.wp02BoxTypeView as any).barcode as string;
  this.wp02Result = await this.client.createBoxType(
    this.wp02AdminAccounts[alias],
    this.wp02Customers[alias],
    { barcode, name: 'WP02 同码箱型', lengthCm: 40, widthCm: 30, heightCm: 20, weightKg: 1 },
  );
});

When(
  '补转以客户 {string} 更新最近箱型名称为 {string}',
  async function (this: FleexWorld, alias: string, name: string) {
    const barcode = (this.wp02BoxTypeView as any).barcode as string;
    const res = await this.client.updateBoxType(
      this.wp02AdminAccounts[alias],
      this.wp02Customers[alias],
      this.wp02BoxTypes[barcode],
      { name },
    );
    this.wp02Result = res;
    if (res.status === 200) this.wp02BoxTypeView = res.body.data;
  },
);

Then('箱型回读名称为 {string}', function (this: FleexWorld, name: string) {
  mustOk(this.wp02Result!, '箱型动作');
  assert.equal((this.wp02BoxTypeView as any).name, name, '箱型名称回读');
});

When(
  '补转以客户 {string} 更新他客户箱型（最近所建）',
  async function (this: FleexWorld, alias: string) {
    const barcode = (this.wp02BoxTypeView as any).barcode as string;
    this.wp02Result = await this.client.updateBoxType(
      this.wp02AdminAccounts[alias],
      this.wp02Customers[alias],
      this.wp02BoxTypes[barcode],
      { name: 'WP02 越界改名' },
    );
  },
);

When(
  '补转以客户 {string} 删除他客户箱型（最近所建）',
  async function (this: FleexWorld, alias: string) {
    const barcode = (this.wp02BoxTypeView as any).barcode as string;
    this.wp02Result = await this.client.deleteBoxType(
      this.wp02AdminAccounts[alias],
      this.wp02Customers[alias],
      this.wp02BoxTypes[barcode],
    );
  },
);

When(
  '补转以客户 {string} 删除最近箱型',
  async function (this: FleexWorld, alias: string) {
    const barcode = (this.wp02BoxTypeView as any).barcode as string;
    this.wp02Result = await this.client.deleteBoxType(
      this.wp02AdminAccounts[alias],
      this.wp02Customers[alias],
      this.wp02BoxTypes[barcode],
    );
  },
);

Then(
  '客户 {string} 的箱型列表不含最近所建箱型',
  async function (this: FleexWorld, alias: string) {
    const res = await this.client.listBoxTypes(
      this.wp02AdminAccounts[alias],
      this.wp02Customers[alias],
    );
    mustOk(res, '箱型列表');
    const barcode = (this.wp02BoxTypeView as any).barcode as string;
    assert.ok(
      !(res.body.data as any[]).some((b) => b.id === this.wp02BoxTypes[barcode]),
      '箱型列表不应含已删除箱型',
    );
  },
);

// TC-WP02-008 末腿（被引用删除拦截）：引用造数走真实链——客户自有
// 入库单以箱型条码整箱收货，InboundBox 留痕即构成引用（后端 SPI
// 落地包口径，backend/README §46：引用以箱条码字符串为据）。
When(
  '补转客户 {string} 的产品（SKU 前缀 {string}）以最近箱型条码整箱收货 {int} 件',
  { timeout: 90_000 },
  async function (this: FleexWorld, alias: string, prefix: string, qty: number) {
    const account = this.wp02AdminAccounts[alias];
    const customerId = this.wp02Customers[alias];
    const productId = followProductId(this, alias, prefix);
    const barcode = (this.wp02BoxTypeView as any).barcode as string;
    assert.ok(barcode, '最近所建箱型的条码应已记');
    const created = await this.client.createInboundOrder(account, {
      customerId,
      warehouseId: WH,
      arrivalType: 'CARTON',
      trackingNo: uniq('WP02BXR-'),
      lines: [{ productId, forecastQty: qty }],
    });
    mustOk(created, '建入库单（箱型引用造数）');
    const inboundId = (created.body.data as any).id as number;
    // 新品维护门与 003 库存行造数同口径：先维护再走链。
    mustOk(await this.client.maintainProduct(productId, { ...FULL_DIMS }), '新品维护');
    mustOk(await this.client.submitInboundOrder(account, inboundId), '提交入库单');
    mustOk(await this.client.approveInbound(inboundId), '审核入库单');
    mustOk(
      await this.client.receiveBox(inboundId, uniq('WP02BXR-BOX'), productId, qty, {
        boxBarcode: barcode,
        asBox: true,
      }),
      '以箱型条码整箱收货',
    );
    this.wp02Result = await this.client.finishReceiving(inboundId);
  },
);

Then(
  '客户 {string} 的箱型列表含最近所建箱型',
  async function (this: FleexWorld, alias: string) {
    const res = await this.client.listBoxTypes(
      this.wp02AdminAccounts[alias],
      this.wp02Customers[alias],
    );
    mustOk(res, '箱型列表');
    const barcode = (this.wp02BoxTypeView as any).barcode as string;
    assert.ok(
      (res.body.data as any[]).some((b) => b.id === this.wp02BoxTypes[barcode]),
      '箱型列表应仍含被引用拦截后未被删除的箱型',
    );
  },
);

// ------------------------------------------------------------ TC-WP02-009 删除 / 业务可选

When('解析种子仓的系统虚拟库位与正品库区', { timeout: 90_000 }, async function (this: FleexWorld) {
  // 解析走 WMS 库位目录：Virtual_Location 行带 systemVirtual 标记与
  // zoneId。注记：种子未建 Virtual_Zone——虚拟库位落在正品区内（种子
  // 口径），且全仓无任何生产代码生成 systemVirtual 库区（Zone 的
  // systemVirtual 只有删除守卫、无生成路径），虚拟区删除保护腿因此
  // 不可达，卡点登记见 feature 文件头；本场景只钉虚拟库位一侧。
  const locs = await this.client.wmsLocations(WH);
  mustOk(locs, '种子仓 WMS 库位目录');
  const rows = locs.body.data as any[];
  const virtualLoc = rows.find((l) => l.systemVirtual);
  assert.ok(virtualLoc, '种子仓应有系统虚拟库位');
  this.wp02VirtualLocationId = virtualLoc.id;
  this.wp02ZoneId = virtualLoc.zoneId;
  const normalLoc = rows.find((l) => l.zoneId === virtualLoc.zoneId && !l.systemVirtual);
  assert.ok(normalLoc, '虚拟库位所在库区应另有普通库位');
  this.wp02LocationId = normalLoc.id;
});

When('删除系统虚拟库位', async function (this: FleexWorld) {
  this.wp02Result = await this.client.deleteLocation(this.wp02VirtualLocationId!);
});

Then('正品区的业务可选库位双面含普通库位且不含虚拟库位', { timeout: 90_000 }, async function (this: FleexWorld) {
  const omp = await this.client.zoneBusinessLocations(this.wp02ZoneId!);
  mustOk(omp, 'OMP 业务可选库位（正品区）');
  assert.ok(
    (omp.body.data as any[]).some((l) => l.id === this.wp02LocationId),
    'OMP 业务可选面应含同区普通库位',
  );
  assert.ok(
    !(omp.body.data as any[]).some((l) => l.id === this.wp02VirtualLocationId),
    'OMP 业务可选面不应含系统虚拟库位',
  );
  const wms = await this.client.wmsBusinessLocations(this.wp02ZoneId!);
  mustOk(wms, 'WMS 业务可选库位（正品区）');
  assert.ok(
    (wms.body.data as any[]).some((l) => l.id === this.wp02LocationId),
    'WMS 业务可选面应含同区普通库位',
  );
  assert.ok(
    !(wms.body.data as any[]).some((l) => l.id === this.wp02VirtualLocationId),
    'WMS 业务可选面不应含系统虚拟库位',
  );
});

When('在自建仓新建正品库区与库位（补转）', async function (this: FleexWorld) {
  const code = uniq('WP02DWH');
  const wh = await this.client.createWarehouse({
    code,
    name: `WP02 删除场景仓 ${code}`,
    currency: 'USD',
    timezone: 'America/Los_Angeles',
  });
  mustOk(wh, '建自建仓');
  this.wp02WarehouseId = (wh.body.data as any).id;
  const zone = await this.client.createZone(this.wp02WarehouseId!, uniq('WP02DZ'), 'POSITIVE');
  mustOk(zone, '建正品库区');
  this.wp02ZoneId = (zone.body.data as any).id;
  const loc = await this.client.createLocation(this.wp02ZoneId!, uniq('WP02DL'));
  mustOk(loc, '建普通库位');
  this.wp02LocationId = (loc.body.data as any).id;
});

Then('OMP 与 WMS 业务可选库位均含自建库位', { timeout: 90_000 }, async function (this: FleexWorld) {
  const omp = await this.client.zoneBusinessLocations(this.wp02ZoneId!);
  mustOk(omp, 'OMP 业务可选库位');
  assert.ok(
    (omp.body.data as any[]).some((l) => l.id === this.wp02LocationId),
    'OMP 业务可选面应含普通库位',
  );
  const wms = await this.client.wmsBusinessLocations(this.wp02ZoneId!);
  mustOk(wms, 'WMS 业务可选库位');
  assert.ok(
    (wms.body.data as any[]).some((l) => l.id === this.wp02LocationId),
    'WMS 业务可选面应含普通库位',
  );
});

When('删除自建库位', async function (this: FleexWorld) {
  this.wp02Result = await this.client.deleteLocation(this.wp02LocationId!);
});

Then('业务可选库位双面均不含自建库位', { timeout: 90_000 }, async function (this: FleexWorld) {
  const omp = await this.client.zoneBusinessLocations(this.wp02ZoneId!);
  mustOk(omp, 'OMP 业务可选库位');
  assert.ok(
    !(omp.body.data as any[]).some((l) => l.id === this.wp02LocationId),
    '删除后 OMP 业务可选面不应含该库位',
  );
  const wms = await this.client.wmsBusinessLocations(this.wp02ZoneId!);
  mustOk(wms, 'WMS 业务可选库位');
  assert.ok(
    !(wms.body.data as any[]).some((l) => l.id === this.wp02LocationId),
    '删除后 WMS 业务可选面不应含该库位',
  );
});

When('删除自建库区', async function (this: FleexWorld) {
  this.wp02Result = await this.client.deleteZone(this.wp02ZoneId!);
});

// ------------------------------------------------------------ TC-WP02-010 / TC-WP01-016 来源与店铺

When(
  '新建来源（类型 {string}，代码前缀 {string}）',
  async function (this: FleexWorld, sourceType: string, prefix: string) {
    const code = `${prefix}${RUN}`;
    const res = await this.client.createSourcePlatform({
      code,
      name: `WP02 来源 ${prefix}`,
      sourceType,
      adapterId: 'qa-adapter',
      authorizable: true,
    });
    this.wp02Result = res;
    if (res.status === 200) this.wp02SourceCodes[prefix] = code;
  },
);

When(
  '以相同代码再次新建来源（代码前缀 {string}）',
  async function (this: FleexWorld, prefix: string) {
    this.wp02Result = await this.client.createSourcePlatform({
      code: this.wp02SourceCodes[prefix],
      name: 'WP02 同码来源',
      sourceType: 'PLATFORM',
      adapterId: 'qa-adapter',
      authorizable: true,
    });
  },
);

Then('来源新建成功且类型为 {string}', function (this: FleexWorld, sourceType: string) {
  mustOk(this.wp02Result!, '新建来源');
  assert.equal((this.wp02Result!.body.data as any).sourceType, sourceType, '来源类型标记');
});

Then(
  '来源（类型 {string}）列表含代码前缀 {string} 且不含代码前缀 {string}',
  async function (this: FleexWorld, sourceType: string, hasPrefix: string, notPrefix: string) {
    const res = await this.client.listSourcePlatforms(sourceType as 'PLATFORM' | 'ERP');
    mustOk(res, '来源列表');
    const codes = (res.body.data as any[]).map((s) => s.code);
    assert.ok(
      codes.includes(this.wp02SourceCodes[hasPrefix]),
      `类型 ${sourceType} 列表应含本场景 ${hasPrefix} 来源（统一维度分面）`,
    );
    assert.ok(
      !codes.includes(this.wp02SourceCodes[notPrefix]),
      `类型 ${sourceType} 列表不应含 ${notPrefix} 来源（source_type 分面）`,
    );
  },
);

When(
  '补转以客户 {string} 新建店铺（来源前缀 {string}，店码前缀 {string}）',
  async function (this: FleexWorld, alias: string, sourcePrefix: string, shopPrefix: string) {
    const shopCode = `${shopPrefix}${RUN}`;
    const credentialRef = `vault://qa/${uniq('store')}-WXYZ`;
    this.wp02CredentialRef = credentialRef;
    const res = await this.client.createStore(this.wp02AdminAccounts[alias], {
      customerId: this.wp02Customers[alias],
      sourceCode: this.wp02SourceCodes[sourcePrefix],
      shopCode,
      name: `WP02 店铺 ${shopCode}`,
      siteRegion: 'NA',
      connectionId: uniq('conn'),
      credentialRef,
      extAttrs: { region: 'NA', platformSite: 'US' },
      inventorySyncEnabled: false,
    });
    this.wp02Result = res;
    if (res.status === 200) {
      this.wp02StoreIds[alias] = (res.body.data as any).id;
      this.wp02FollowSkus[`${alias}:店铺`] = shopCode;
    }
  },
);

Then(
  '店铺回读：凭证掩码为 {string}、引用存在标记为 true、响应不含凭证原文、扩展属性 region 为 {string}',
  function (this: FleexWorld, masked: string, region: string) {
    mustOk(this.wp02Result!, '店铺回读');
    const view = this.wp02Result!.body.data as any;
    assert.equal(view.credentialRefMasked, masked, '凭证引用应只回掩码（****+末4位）');
    assert.equal(view.credentialRefPresent, true, '凭证引用存在标记应为 true');
    assert.ok(!('credentialRef' in view), '回读不得含 credentialRef 原文字段');
    assert.ok(
      !JSON.stringify(view).includes(this.wp02CredentialRef!),
      '回读整体不得含凭证引用原文（规格 §4.5 铁律）',
    );
    assert.equal(view.extAttrs?.region, region, '平台特有字段应进 extAttrs 并回读');
  },
);

When(
  '补转以客户 {string} 把店铺店码改为异值',
  async function (this: FleexWorld, alias: string) {
    this.wp02Result = await this.client.updateStore(
      this.wp02AdminAccounts[alias],
      this.wp02Customers[alias],
      this.wp02StoreIds[alias],
      { shopCode: uniq('WP02CHG') },
    );
  },
);

When(
  '补转以客户 {string} 以原店码更新店铺名称为 {string}',
  async function (this: FleexWorld, alias: string, name: string) {
    const res = await this.client.updateStore(
      this.wp02AdminAccounts[alias],
      this.wp02Customers[alias],
      this.wp02StoreIds[alias],
      { shopCode: this.wp02FollowSkus[`${alias}:店铺`], name },
    );
    this.wp02Result = res;
  },
);

Then('店铺回读名称为 {string}', function (this: FleexWorld, name: string) {
  mustOk(this.wp02Result!, '更新店铺');
  assert.equal((this.wp02Result!.body.data as any).name, name, '店铺名称回读');
});

When(
  '补转以客户 {string} 读取客户 {string} 的店铺详情',
  async function (this: FleexWorld, alias: string, ownerAlias: string) {
    this.wp02Result = await this.client.getStore(
      this.wp02AdminAccounts[alias],
      this.wp02Customers[alias],
      this.wp02StoreIds[ownerAlias],
    );
  },
);
