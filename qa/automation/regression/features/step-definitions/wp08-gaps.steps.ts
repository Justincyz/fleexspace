import { When, Then, DataTable } from '@cucumber/cucumber';
import { expect } from '@playwright/test';
import assert from 'node:assert/strict';
import { FleexWorld } from '../support/world';
import { loadSeedEnv } from '../../../lib/seed-env';
import { mustOk, feeDocOf } from './wp07.steps';

// WP-08 物流费引擎卷 · 第 27 轮补转 step（TC-WP08 未转 21 条 + 部分转 12 条行为腿）。
//
// 背景：B6 时点缺口①②③（方案↔物流费关联 / 分区参数 / OMS 试算无 REST
// 端点）已随物流费端点补齐包落地（backend/README §40，契约 OMP
// v1.0.11 / OMS v1.0.11）。本批造景口径（§40.5）：
// - 场景自建隔离仓库 + 场景方案（演示客户，已审核、宽有效期），配置面
//   对象（分区方案/模板/物流费/附加费/费率表）全部场景内自建；
// - 物流费经 POST /api/omp/pricing-plans/{id}/freights 挂载场景方案后，
//   走 OMP 试算 / OMS 试算 / 隔离仓实扣链断言；029~033 先经 zone-params
//   端点配参（物流费侧为主，033 兼走模板侧快照带参）。
// - 计费金额仍受机制版黄金数据集批准门：只断构成、落档（落段/命中
//   分区）、calcTrace 痕迹、状态与相对关系，不断言试算/实扣金额。
//   例外（配置输入回读，非引擎锚点）：段价/参数/费率等场景自设输入在
//   痕迹与回读中的回显照常钉死；固定金额附加费的行金额即其配置输入
//   本身（TC-WP08-023 的 0.5），按配置回读口径断言并在 feature 注明。

const seed = loadSeedEnv();
const A = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;

const isoDate = (d: Date) => d.toISOString().slice(0, 10);
function daysFromNow(n: number): string {
  const d = new Date();
  d.setDate(d.getDate() + n);
  return isoDate(d);
}
const today = () => isoDate(new Date());

// ------------------------------------------------------------ 隔离仓库 / 方案

async function buildIsoWarehouse(world: FleexWorld, code: string) {
  const w = await world.client.createWarehouse({
    code,
    name: `WP-08 R27 隔离计费仓库 ${code}`,
    currency: 'USD',
    timezone: 'America/Los_Angeles',
    address: '1 Auto Way',
  });
  mustOk(w, '建隔离仓库');
  const warehouseId = (w.body.data as any).id as number;
  const z = await world.client.createZone(warehouseId, `${code}-ZP`, 'POSITIVE');
  mustOk(z, '建正品库区');
  const loc = await world.client.createLocation((z.body.data as any).id, `${code}-KW01`);
  mustOk(loc, '建库位');
  return { warehouseId, locationId: (loc.body.data as any).id as number };
}

When('新建 WP-08 隔离计费仓库 {string}', async function (this: FleexWorld, code: string) {
  const r = await buildIsoWarehouse(this, code);
  this.wp08WarehouseId = r.warehouseId;
  this.wp08LocationId = r.locationId;
});

When('新建 WP-08 隔离计费仓库二 {string}', async function (this: FleexWorld, code: string) {
  const r = await buildIsoWarehouse(this, code);
  this.wp08WarehouseId2 = r.warehouseId;
});

async function createIsoPlan(world: FleexWorld, code: string, warehouseId: number) {
  const res = await world.client.createPricingPlan({
    code,
    name: `WP-08 R27 自动化方案 ${code}`,
    type: 'RECEIVABLE',
    customerId: CID,
    warehouseId,
    currency: 'USD',
    // 宽有效期：覆盖今日与 TC-WP08-039 的未来业务日期（2027-01-15）试算。
    validFrom: daysFromNow(-30),
    validTo: daysFromNow(400),
  });
  mustOk(res, `建方案 ${code}`);
  const id = (res.body.data as any).id as number;
  world.wp08Plans[code] = id;
  // 同步登记 wp07Plans：复用 wp07 的「把费用项挂到方案」step（TC-WP08-026 处理费）。
  world.wp07Plans[code] = id;
  mustOk(await world.client.approvePricingPlan(id), `审核方案 ${code}`);
}

When(
  '为演示客户在 WP-08 隔离仓新建方案 {string} 并审核通过',
  async function (this: FleexWorld, code: string) {
    assert.ok(this.wp08WarehouseId, '应先建 WP-08 隔离仓库');
    await createIsoPlan(this, code, this.wp08WarehouseId!);
  },
);

When(
  '为演示客户在 WP-08 隔离仓二新建方案 {string} 并审核通过',
  async function (this: FleexWorld, code: string) {
    assert.ok(this.wp08WarehouseId2, '应先建 WP-08 隔离仓库二');
    await createIsoPlan(this, code, this.wp08WarehouseId2!);
  },
);

// ------------------------------------------------------------ 方案↔物流费关联（缺口①）

When(
  '运营将物流费 {string} 挂载到方案 {string}',
  async function (this: FleexWorld, freightAlias: string, planCode: string) {
    const res = await this.client.attachPlanFreight(
      this.wp08Plans[planCode],
      this.wp08Freights[freightAlias],
    );
    mustOk(res, `挂载物流费 ${freightAlias} 到方案 ${planCode}`);
    this.wp08Result = res;
  },
);

When(
  '运营尝试将物流费 {string} 再次挂载到方案 {string}',
  async function (this: FleexWorld, freightAlias: string, planCode: string) {
    this.wp08Result = await this.client.attachPlanFreight(
      this.wp08Plans[planCode],
      this.wp08Freights[freightAlias],
    );
  },
);

Then('挂载尝试被拒，原因含 {string}', function (this: FleexWorld, text: string) {
  expect(this.wp08Result!.status, `应 400，原文：${JSON.stringify(this.wp08Result!.body)}`).toBe(400);
  expect(String(this.wp08Result!.body.message ?? '')).toContain(text);
});

When(
  '运营将物流费 {string} 从方案 {string} 解绑',
  async function (this: FleexWorld, freightAlias: string, planCode: string) {
    const res = await this.client.detachPlanFreight(
      this.wp08Plans[planCode],
      this.wp08Freights[freightAlias],
    );
    mustOk(res, `解绑物流费 ${freightAlias}`);
  },
);

Then(
  '方案 {string} 挂载清单为 {int} 条',
  async function (this: FleexWorld, planCode: string, count: number) {
    const res = await this.client.listPlanFreights(this.wp08Plans[planCode]);
    mustOk(res, '挂载清单');
    expect((res.body.data as any[]).length).toBe(count);
  },
);

Then(
  '方案 {string} 挂载清单含物流费 {string}',
  async function (this: FleexWorld, planCode: string, freightAlias: string) {
    const res = await this.client.listPlanFreights(this.wp08Plans[planCode]);
    mustOk(res, '挂载清单');
    const ids = (res.body.data as any[]).map((r) => r.freightId);
    expect(ids, `挂载清单应含物流费 ${freightAlias}`).toContain(this.wp08Freights[freightAlias]);
  },
);

// ------------------------------------------------------------ 物流费建置补充（方式/分区行/进位）

When(
  '运营直建物流费 {string}，渠道 {string}（方式 {word}，单位 {word}，除数 {int}）',
  async function (
    this: FleexWorld,
    alias: string,
    channel: string,
    method: string,
    unit: string,
    divisor: number,
  ) {
    const res = await this.client.createFreightDirect({
      name: `B8-${alias}`,
      channelCode: channel,
      method,
      unitSystem: unit,
      divisor,
      weightCarry: false,
    });
    mustOk(res, `直建物流费 ${alias}`);
    this.wp08Freights[alias] = (res.body.data as any).id as number;
  },
);

When(
  '运营直建物流费 {string}，渠道 {string}（方式 {word}，单位 {word}，除数 {int}，进位步长 {float}）',
  async function (
    this: FleexWorld,
    alias: string,
    channel: string,
    method: string,
    unit: string,
    divisor: number,
    carryStep: number,
  ) {
    const res = await this.client.createFreightDirect({
      name: `B8-${alias}`,
      channelCode: channel,
      method,
      unitSystem: unit,
      divisor,
      weightCarry: true,
      carryStep,
    });
    mustOk(res, `直建物流费 ${alias}`);
    this.wp08Freights[alias] = (res.body.data as any).id as number;
  },
);

When(
  '运营为物流费 {string} 设置分区行，行如下：',
  async function (this: FleexWorld, alias: string, table: DataTable) {
    const rows = table.hashes().map((r) => ({
      zoneCode: r.zoneCode,
      matchType: 'RANGE',
      zipFrom: r.zipFrom === '' ? null : r.zipFrom,
      zipTo: r.zipTo === '' ? null : r.zipTo,
    }));
    const res = await this.client.replaceFreightZoneRows(this.wp08Freights[alias], rows);
    mustOk(res, `设置物流费 ${alias} 分区行`);
  },
);

When(
  '运营为物流费 {string} 分区 {string} 设置单段（上限 {float}，价 {float}）',
  async function (this: FleexWorld, alias: string, zone: string, endWeight: number, price: number) {
    // 直建物流费（createFreightDirect）无段表时引擎不出物流费行、附加费
    // 亦不计算（R27 首跑实测 lines 为空）——场景直建物流费（均为 KG）
    // 一律经段表导入端点配单段。
    const res = await this.client.importFreightBands(this.wp08Freights[alias], {
      targetUnit: 'KG',
      rows: [{ rowNo: 1, endWeight, unit: 'KG', priceByZone: { [zone]: price } }],
    });
    mustOk(res, `为物流费 ${alias} 分区 ${zone} 设置单段`);
  },
);

// ------------------------------------------------------------ 分区参数（缺口②）

When(
  '运营为物流费 {string} 保存分区 {string} 公式参数（基础费 {float}，单价 {float}，最低收费 {float}）',
  async function (
    this: FleexWorld,
    alias: string,
    zone: string,
    baseFee: number,
    unitPrice: number,
    minCharge: number,
  ) {
    const res = await this.client.saveFreightZoneParam(this.wp08Freights[alias], {
      zoneCode: zone,
      baseFee,
      unitPrice,
      minCharge,
    });
    mustOk(res, `保存物流费 ${alias} 公式参数`);
    this.wp08Result = res;
  },
);

When(
  '运营为物流费 {string} 保存分区 {string} 公式参数（基础费 {float}，单价 {float}，无最低收费）',
  async function (this: FleexWorld, alias: string, zone: string, baseFee: number, unitPrice: number) {
    const res = await this.client.saveFreightZoneParam(this.wp08Freights[alias], {
      zoneCode: zone,
      baseFee,
      unitPrice,
    });
    mustOk(res, `保存物流费 ${alias} 公式参数`);
    this.wp08Result = res;
  },
);

When(
  '运营为物流费 {string} 保存分区 {string} 首续重参数（首重 {float}，首重价 {float}，续重单价 {float}）',
  async function (
    this: FleexWorld,
    alias: string,
    zone: string,
    firstWeight: number,
    firstPrice: number,
    continuedUnitPrice: number,
  ) {
    const res = await this.client.saveFreightZoneParam(this.wp08Freights[alias], {
      zoneCode: zone,
      firstWeight,
      firstPrice,
      continuedUnitPrice,
    });
    mustOk(res, `保存物流费 ${alias} 首续重参数`);
    this.wp08Result = res;
  },
);

When(
  '运营为模板 {string} 保存分区 {string} 公式参数（基础费 {float}，单价 {float}，最低收费 {float}）',
  async function (
    this: FleexWorld,
    alias: string,
    zone: string,
    baseFee: number,
    unitPrice: number,
    minCharge: number,
  ) {
    const res = await this.client.saveTemplateZoneParam(this.wp08Templates[alias], {
      zoneCode: zone,
      baseFee,
      unitPrice,
      minCharge,
    });
    mustOk(res, `保存模板 ${alias} 公式参数`);
    this.wp08Result = res;
  },
);

Then(
  '物流费 {string} 分区 {string} 参数回读含基础费 {float} 与单价 {float}',
  async function (this: FleexWorld, alias: string, zone: string, baseFee: number, unitPrice: number) {
    const res = await this.client.listFreightZoneParams(this.wp08Freights[alias]);
    mustOk(res, '物流费分区参数回读');
    const row = (res.body.data as any[]).find((p) => p.zoneCode === zone);
    expect(row, `应有分区 ${zone} 参数行，实际：${JSON.stringify(res.body.data)}`).toBeTruthy();
    expect(Number(row!.baseFee)).toBe(baseFee);
    expect(Number(row!.unitPrice)).toBe(unitPrice);
  },
);

// ------------------------------------------------------------ 附加费补充形态

When(
  '运营为物流费 {string} 保存固定附加费 {string}（金额 {float}）',
  async function (this: FleexWorld, alias: string, name: string, amount: number) {
    const res = await this.client.saveSurcharge({
      freightId: this.wp08Freights[alias],
      name: `B8-${name}`,
      category: 'GENERAL',
      calcType: 'FIXED',
      amount,
    });
    mustOk(res, `保存固定附加费 ${name}`);
    this.wp08Result = res;
  },
);

When(
  '运营为物流费 {string} 保存互斥附加费 {string}（固定 {float}，组 {word}，序号 {int}，裁决 {word}）',
  async function (
    this: FleexWorld,
    alias: string,
    name: string,
    amount: number,
    group: string,
    seq: number,
    mode: string,
  ) {
    const res = await this.client.saveSurcharge({
      freightId: this.wp08Freights[alias],
      name: `B8-${name}`,
      category: 'GENERAL',
      calcType: 'FIXED',
      amount,
      mutexGroup: group,
      mutexSeq: seq,
      mutexMode: mode,
    });
    mustOk(res, `保存互斥附加费 ${name}`);
    this.wp08Result = res;
  },
);

When(
  '运营为物流费 {string} 保存燃油附加费 {string}（比例 {float}，基数 {word}）',
  async function (this: FleexWorld, alias: string, name: string, ratePct: number, pctBase: string) {
    const res = await this.client.saveSurcharge({
      freightId: this.wp08Freights[alias],
      name: `B8-${name}`,
      category: 'FUEL',
      calcType: 'PERCENT',
      ratePct,
      pctBase,
    });
    mustOk(res, `保存燃油附加费 ${name}`);
    this.wp08Result = res;
  },
);

When(
  '运营为物流费 {string} 保存外挂燃油附加费 {string}（费率表 {string}，折扣 {float}，基数 {word}）',
  async function (
    this: FleexWorld,
    alias: string,
    name: string,
    tableAlias: string,
    discount: number,
    pctBase: string,
  ) {
    const res = await this.client.saveSurcharge({
      freightId: this.wp08Freights[alias],
      name: `B8-${name}`,
      category: 'FUEL',
      calcType: 'PERCENT',
      rateSource: 'EXTERNAL',
      rateTableId: this.wp08FuelTables[tableAlias],
      discountFactor: discount,
      pctBase,
    });
    mustOk(res, `保存外挂燃油附加费 ${name}`);
    this.wp08Result = res;
  },
);

When(
  '运营为物流费 {string} 保存地址区分附加费 {string}（住宅 {float}，商业 {float}）',
  async function (
    this: FleexWorld,
    alias: string,
    name: string,
    residential: number,
    commercial: number,
  ) {
    const res = await this.client.saveSurcharge({
      freightId: this.wp08Freights[alias],
      name: `B8-${name}`,
      category: 'GENERAL',
      calcType: 'FIXED',
      conditionType: 'ADDRESS_TYPE',
      residentialAmount: residential,
      commercialAmount: commercial,
    });
    mustOk(res, `保存地址区分附加费 ${name}`);
    this.wp08Result = res;
  },
);

When(
  '运营为物流费 {string} 保存税费 {string}（比例 {float}，基数 {word}）',
  async function (this: FleexWorld, alias: string, name: string, ratePct: number, pctBase: string) {
    const res = await this.client.saveSurcharge({
      freightId: this.wp08Freights[alias],
      name: `B8-${name}`,
      category: 'TAX',
      calcType: 'PERCENT',
      ratePct,
      pctBase,
      // 深挖二十三轮 §147 保险基数死规则：INSURED_AMOUNT 启用保存
      // 明示拒绝（无录入字段实扣恒 0），存量口径停用保存放行；
      // 启用拒绝本身由第 120 轮 R120-03 钉，本卷试算断言随之适配。
      ...(pctBase === 'INSURED_AMOUNT' ? { enabled: false } : {}),
    });
    mustOk(res, `保存税费 ${name}`);
    this.wp08Result = res;
  },
);

When(
  '运营为物流费 {string} 保存省州税费 {string}（默认比例 {float}，基数 {word}），省州费率如下：',
  async function (
    this: FleexWorld,
    alias: string,
    name: string,
    ratePct: number,
    pctBase: string,
    table: DataTable,
  ) {
    const provinceRates = table.hashes().map((r) => ({
      province: r.province,
      ratePct: Number(r.ratePct),
    }));
    const res = await this.client.saveSurcharge({
      freightId: this.wp08Freights[alias],
      name: `B8-${name}`,
      category: 'TAX',
      calcType: 'PERCENT',
      ratePct,
      pctBase,
      provinceRates,
    });
    mustOk(res, `保存省州税费 ${name}`);
    this.wp08Result = res;
  },
);

When(
  '运营为物流费 {string} 保存附加费 {string}（固定 {float}），生效窗为相对今日 {int} 至 {int} 天',
  async function (
    this: FleexWorld,
    alias: string,
    name: string,
    amount: number,
    fromOff: number,
    toOff: number,
  ) {
    const res = await this.client.saveSurcharge({
      freightId: this.wp08Freights[alias],
      name: `B8-${name}`,
      category: 'GENERAL',
      calcType: 'FIXED',
      amount,
      windows: [{ fromDate: daysFromNow(fromOff), toDate: daysFromNow(toOff) }],
    });
    mustOk(res, `保存带窗附加费 ${name}`);
    this.wp08Result = res;
  },
);

When(
  '运营为物流费 {string} 保存附加费 {string}（固定 {float}），双生效窗为相对今日 {int} 至 {int} 天与 {int} 至 {int} 天',
  async function (
    this: FleexWorld,
    alias: string,
    name: string,
    amount: number,
    f1: number,
    t1: number,
    f2: number,
    t2: number,
  ) {
    const res = await this.client.saveSurcharge({
      freightId: this.wp08Freights[alias],
      name: `B8-${name}`,
      category: 'GENERAL',
      calcType: 'FIXED',
      amount,
      windows: [
        { fromDate: daysFromNow(f1), toDate: daysFromNow(t1) },
        { fromDate: daysFromNow(f2), toDate: daysFromNow(t2) },
      ],
    });
    mustOk(res, `保存双窗附加费 ${name}`);
    this.wp08Result = res;
  },
);

// ------------------------------------------------------------ 外挂费率表（别名登记）

When('运营新建外挂燃油费率表并记为 {string}', async function (this: FleexWorld, alias: string) {
  const res = await this.client.createFuelRateTable({
    sourceCode: `B8-${alias}-${Date.now()}`,
    name: `B8-${alias}`,
  });
  mustOk(res, '建燃油费率表');
  const id = (res.body.data as any).id as number;
  this.wp08FuelTables[alias] = id;
  this.wp08FuelTableId = id;
});

// ------------------------------------------------------------ 隔离仓试算（OMP / OMS）

async function isoTrial(world: FleexWorld, body: Record<string, unknown>) {
  const res = await world.client.trialOutbound({
    customerId: CID,
    warehouseId: world.wp08WarehouseId!,
    businessDate: today(),
    recipientCountry: 'US',
    qty: 1,
    ...body,
  });
  mustOk(res, '隔离仓试算');
  world.wp08Trial = res.body.data as any;
}

When(
  /^试算演示客户隔离仓渠道 "([^"]+)" 出库（实重 ([\d.]+) kg，邮编 "([^"]+)"）$/,
  async function (this: FleexWorld, channel: string, weight: string, zip: string) {
    await isoTrial(this, { channelCode: channel, actualWeightKg: Number(weight), recipientZip: zip });
  },
);

When(
  /^试算演示客户隔离仓渠道 "([^"]+)" 出库（实重 ([\d.]+) kg，尺寸 (\d+)×(\d+)×(\d+) cm，邮编 "([^"]+)"）$/,
  async function (
    this: FleexWorld,
    channel: string,
    weight: string,
    l: string,
    w: string,
    h: string,
    zip: string,
  ) {
    await isoTrial(this, {
      channelCode: channel,
      actualWeightKg: Number(weight),
      lengthCm: Number(l),
      widthCm: Number(w),
      heightCm: Number(h),
      recipientZip: zip,
    });
  },
);

When(
  /^试算演示客户隔离仓渠道 "([^"]+)" 出库（实重 ([\d.]+) kg，邮编 "([^"]+)"，业务日期为相对今日 (-?\d+) 天）$/,
  async function (this: FleexWorld, channel: string, weight: string, zip: string, off: string) {
    await isoTrial(this, {
      channelCode: channel,
      actualWeightKg: Number(weight),
      recipientZip: zip,
      businessDate: daysFromNow(Number(off)),
    });
  },
);

When(
  /^试算演示客户隔离仓渠道 "([^"]+)" 出库（实重 ([\d.]+) kg，邮编 "([^"]+)"，业务日期 "([^"]+)"）$/,
  async function (this: FleexWorld, channel: string, weight: string, zip: string, date: string) {
    await isoTrial(this, {
      channelCode: channel,
      actualWeightKg: Number(weight),
      recipientZip: zip,
      businessDate: date,
    });
  },
);

When(
  /^试算演示客户隔离仓渠道 "([^"]+)" 出库（实重 ([\d.]+) kg，邮编 "([^"]+)"，州 "([^"]+)"）$/,
  async function (this: FleexWorld, channel: string, weight: string, zip: string, state: string) {
    await isoTrial(this, {
      channelCode: channel,
      actualWeightKg: Number(weight),
      recipientZip: zip,
      recipientState: state,
    });
  },
);

When(
  /^试算演示客户隔离仓渠道 "([^"]+)" 出库（实重 ([\d.]+) kg，邮编 "([^"]+)"，地址类型 "([^"]+)"）$/,
  async function (this: FleexWorld, channel: string, weight: string, zip: string, addrType: string) {
    await isoTrial(this, {
      channelCode: channel,
      actualWeightKg: Number(weight),
      recipientZip: zip,
      addressType: addrType,
    });
  },
);

When(
  /^试算演示客户隔离仓渠道 "([^"]+)" 出库（实重 ([\d.]+) kg，邮编 "([^"]+)"，保险金额 ([\d.]+)）$/,
  async function (this: FleexWorld, channel: string, weight: string, zip: string, insured: string) {
    await isoTrial(this, {
      channelCode: channel,
      actualWeightKg: Number(weight),
      recipientZip: zip,
      insuredAmount: Number(insured),
    });
  },
);

When(
  /^OMS 试算演示客户隔离仓渠道 "([^"]+)" 出库（实重 ([\d.]+) kg，邮编 "([^"]+)"）$/,
  async function (this: FleexWorld, channel: string, weight: string, zip: string) {
    const res = await this.client.omsTrialOutbound(A, {
      customerId: CID,
      warehouseId: this.wp08WarehouseId!,
      channelCode: channel,
      businessDate: today(),
      actualWeightKg: Number(weight),
      recipientZip: zip,
      recipientCountry: 'US',
      qty: 1,
    });
    mustOk(res, 'OMS 隔离仓试算');
    this.wp08Trial = res.body.data as any;
  },
);

When(
  /^OMS 试算演示客户种子仓 USPS 出库（实重 ([\d.]+) kg，邮编 "([^"]+)"）$/,
  async function (this: FleexWorld, weight: string, zip: string) {
    const res = await this.client.omsTrialOutbound(A, {
      customerId: CID,
      warehouseId: seed.WAREHOUSE_ID,
      channelCode: 'USPS',
      businessDate: today(),
      actualWeightKg: Number(weight),
      recipientZip: zip,
      recipientCountry: 'US',
      qty: 1,
    });
    mustOk(res, 'OMS 种子仓试算');
    this.wp08Trial = res.body.data as any;
  },
);

When('OMS 账号尝试为他人客户在种子仓试算', async function (this: FleexWorld) {
  this.wp08OmsTrialAttempt = await this.client.omsTrialOutbound(A, {
    customerId: seed.CUSTOMER2_ID,
    warehouseId: seed.WAREHOUSE_ID,
    channelCode: 'USPS',
    businessDate: today(),
    actualWeightKg: 0.5,
    recipientZip: '90210',
    recipientCountry: 'US',
    qty: 1,
  });
});

Then('OMS 他人客户试算被拒，状态 403 且代码为 FORBIDDEN', function (this: FleexWorld) {
  const r = this.wp08OmsTrialAttempt!;
  expect(r.status, `应 403，原文：${JSON.stringify(r.body)}`).toBe(403);
  expect((r.body as any).code).toBe('FORBIDDEN');
});

// ------------------------------------------------------------ 试算断言（行构成 / 全程痕迹 / 相对关系）

function trialLine(world: FleexWorld, kind: string, namePart?: string): any {
  return (world.wp08Trial.lines as any[]).find(
    (l) => l.kind === kind && (namePart === undefined || String(l.name).includes(namePart)),
  );
}

Then('试算全程痕迹含 {string}', function (this: FleexWorld, text: string) {
  expect(String(this.wp08Trial.trace ?? ''), `试算全程痕迹应含「${text}」`).toContain(text);
});

Then('试算全程痕迹不含 {string}', function (this: FleexWorld, text: string) {
  expect(String(this.wp08Trial.trace ?? ''), `试算全程痕迹不应含「${text}」`).not.toContain(text);
});

Then('试算物流费行痕迹含 {string}', function (this: FleexWorld, text: string) {
  const line = trialLine(this, 'FREIGHT');
  expect(line, `试算应含物流费行：${JSON.stringify(this.wp08Trial.lines)}`).toBeTruthy();
  expect(
    String(line!.calcTrace ?? ''),
    `物流费行痕迹应含「${text}」，实际痕迹：${line!.calcTrace}`,
  ).toContain(text);
});

Then('试算含附加费行 {string}', function (this: FleexWorld, name: string) {
  expect(
    trialLine(this, 'SURCHARGE', name),
    `试算应含附加费行「${name}」，实际：${JSON.stringify(this.wp08Trial.lines)}`,
  ).toBeTruthy();
});

Then('试算不含附加费行 {string}', function (this: FleexWorld, name: string) {
  expect(
    trialLine(this, 'SURCHARGE', name),
    `试算不应含附加费行「${name}」，实际：${JSON.stringify(this.wp08Trial.lines)}`,
  ).toBeFalsy();
});

Then('试算含燃油行', function (this: FleexWorld) {
  expect(trialLine(this, 'FUEL'), `试算应含燃油行：${JSON.stringify(this.wp08Trial.lines)}`).toBeTruthy();
});

Then('试算不含燃油行', function (this: FleexWorld) {
  expect(trialLine(this, 'FUEL'), `试算不应含燃油行：${JSON.stringify(this.wp08Trial.lines)}`).toBeFalsy();
});

Then('试算含税费行 {string}', function (this: FleexWorld, name: string) {
  expect(
    trialLine(this, 'TAX', name),
    `试算应含税费行「${name}」，实际：${JSON.stringify(this.wp08Trial.lines)}`,
  ).toBeTruthy();
});

Then('试算不含税费行 {string}', function (this: FleexWorld, name: string) {
  expect(
    trialLine(this, 'TAX', name),
    `试算不应含税费行「${name}」，实际：${JSON.stringify(this.wp08Trial.lines)}`,
  ).toBeFalsy();
});

Then('试算含操作费行 {string}', function (this: FleexWorld, name: string) {
  expect(
    trialLine(this, 'OPERATION_FEE', name),
    `试算应含操作费行「${name}」，实际：${JSON.stringify(this.wp08Trial.lines)}`,
  ).toBeTruthy();
});

Then('试算名为 {string} 的行痕迹含 {string}', function (this: FleexWorld, name: string, text: string) {
  const line = (this.wp08Trial.lines as any[]).find((l) => String(l.name).includes(name));
  expect(line, `试算应含名为「${name}」的行`).toBeTruthy();
  expect(String(line!.calcTrace ?? ''), `行「${name}」痕迹应含「${text}」`).toContain(text);
});

Then('试算名为 {string} 的行金额为 {float}', function (this: FleexWorld, name: string, amount: number) {
  const line = (this.wp08Trial.lines as any[]).find((l) => String(l.name).includes(name));
  expect(line, `试算应含名为「${name}」的行`).toBeTruthy();
  expect(
    Number(line!.amount),
    `行「${name}」金额应为 ${amount}（场景自设固定金额的配置回读口径，非引擎锚点）`,
  ).toBe(amount);
});

Then('试算物流费行金额为 0', function (this: FleexWorld) {
  const line = trialLine(this, 'FREIGHT');
  expect(line, '试算应含物流费行').toBeTruthy();
  expect(Number(line!.amount), '物流费行金额应为 0').toBe(0);
});

Then('试算无物流费行', function (this: FleexWorld) {
  expect(
    trialLine(this, 'FREIGHT'),
    `试算不应含物流费行：${JSON.stringify(this.wp08Trial.lines)}`,
  ).toBeFalsy();
});

Then('试算预警含 {string}', function (this: FleexWorld, text: string) {
  const warnings = (this.wp08Trial.warnings ?? []) as string[];
  expect(
    warnings.some((w) => w.includes(text)),
    `试算预警应含「${text}」，实际：${JSON.stringify(warnings)}`,
  ).toBeTruthy();
});

Then('记录当前试算物流费行金额', function (this: FleexWorld) {
  const line = trialLine(this, 'FREIGHT');
  expect(line, '试算应含物流费行').toBeTruthy();
  this.wp08PrevFreightAmount = Number(line!.amount);
});

Then('试算物流费行金额大于先前记录', function (this: FleexWorld) {
  const line = trialLine(this, 'FREIGHT');
  expect(line, '试算应含物流费行').toBeTruthy();
  expect(
    Number(line!.amount),
    `本次物流费行金额 ${line!.amount} 应大于先前 ${this.wp08PrevFreightAmount}（只比相对关系、不钉值）`,
  ).toBeGreaterThan(this.wp08PrevFreightAmount!);
});

// ------------------------------------------------------------ 隔离仓实扣链（入库上架 + 出库全链）

When(
  '演示客户先为种子产品入库上架 {int} 件至 WP-08 隔离仓',
  async function (this: FleexWorld, qty: number) {
    const created = await this.client.createInboundOrder(A, {
      customerId: CID,
      warehouseId: this.wp08WarehouseId!,
      arrivalType: 'CARTON',
      trackingNo: `WP08R27-IN-${Date.now()}`,
      lines: [{ productId: seed.PRODUCT_ID_SKU, forecastQty: qty }],
    });
    mustOk(created, '建隔离仓入库单');
    const inboundId = (created.body.data as any).id as number;
    mustOk(await this.client.submitInboundOrder(A, inboundId), '提交入库单');
    mustOk(await this.client.approveInbound(inboundId), '审核入库单');
    const detail = await this.client.wmsInboundDetailIn(inboundId, this.wp08WarehouseId!);
    mustOk(detail, '入库详情');
    const lineId = ((detail.body.data as any).lines[0] as any).id as number;
    mustOk(await this.client.receiveInbound(inboundId, [{ lineId, qty }]), '收货');
    mustOk(await this.client.finishReceiving(inboundId), '结束收货');
    const pos = await this.client.putawayOrders(inboundId);
    mustOk(pos, '上架单列表');
    for (const po of pos.body.data as any[]) {
      const lines = await this.client.putawayLines(po.id);
      mustOk(lines, '上架行');
      for (const line of lines.body.data as any[]) {
        const rest = line.plannedQty - line.doneQty;
        if (rest > 0) {
          mustOk(
            await this.client.completePutawayLine(po.id, line.id, this.wp08LocationId!, rest),
            '完成上架',
          );
        }
      }
    }
  },
);

When(
  /^演示客户在 WP-08 隔离仓完成出库单（种子产品 (\d+) 件，渠道 "([^"]+)"，邮编 "([^"]+)"，地址类型 "([^"]+)"，打包 1 箱每箱 ([\d.]+) kg）$/,
  async function (
    this: FleexWorld,
    qty: string,
    channel: string,
    zip: string,
    addrType: string,
    weightKg: string,
  ) {
    const created = await this.client.createOutboundOrderBody(A, {
      customerId: CID,
      warehouseId: this.wp08WarehouseId!,
      channelCode: channel,
      channelType: 'WAREHOUSE_LABEL',
      recipientName: 'Tom',
      recipientCountry: 'US',
      recipientState: 'CA',
      recipientCity: 'Los Angeles',
      recipientAddress: '1 Main St',
      recipientZip: zip,
      addressType: addrType,
      currency: 'USD',
      lines: [{ productId: seed.PRODUCT_ID_SKU, qty: Number(qty) }],
    });
    mustOk(created, '建隔离仓出库单');
    const orderId = (created.body.data as any).id as number;
    mustOk(await this.client.submitOutboundOrder(A, orderId), '提交出库单');
    const waves = await this.client.manualWave([orderId]);
    mustOk(waves, '手动波次');
    const pickingId = (waves.body.data as any).id as number;
    mustOk(await this.client.completePicking(pickingId), '拣货完成');
    mustOk(await this.client.inspectOrder(orderId), '验货');
    mustOk(
      await this.client.packOrder(orderId, [
        { weightKg: Number(weightKg), lengthCm: 10, widthCm: 8, heightCm: 5 },
      ]),
      '打包称重',
    );
    mustOk(await this.client.completeOutbound(orderId), '出库完成');
    this.wp08OrderIds.push(orderId);
    this.wp08FeeDoc = await feeDocOf(this, CID, 'OUTBOUND', orderId);
  },
);

// ------------------------------------------------------------ 隔离仓费用单断言

function feeDocAllTraces(world: FleexWorld): string {
  return ((world.wp08FeeDoc.lines as any[]) ?? []).map((l) => String(l.calcTrace ?? '')).join('\n');
}

Then('隔离仓出库费用单含行 {string}', function (this: FleexWorld, name: string) {
  const lines = (this.wp08FeeDoc.lines as any[]) ?? [];
  expect(
    lines.some((l) => String(l.feeItemName ?? l.name ?? '').includes(name)),
    `费用单应含行「${name}」，实际：${JSON.stringify(lines.map((l) => l.feeItemName ?? l.name))}`,
  ).toBeTruthy();
});

Then('隔离仓出库费用单含痕迹 {string}', function (this: FleexWorld, text: string) {
  expect(
    feeDocAllTraces(this),
    `费用单全行痕迹应含「${text}」，实际：${feeDocAllTraces(this).slice(0, 800)}`,
  ).toContain(text);
});

Then('隔离仓出库费用单不含痕迹 {string}', function (this: FleexWorld, text: string) {
  expect(feeDocAllTraces(this), `费用单全行痕迹不应含「${text}」`).not.toContain(text);
});
