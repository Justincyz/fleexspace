import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { employeeToken, omsToken } from '../../../lib/auth';
import { loadSeedEnv } from '../../../lib/seed-env';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 126 轮 · 深挖三十四轮黑盒 step 定义。口径：backend/README
 * §154（物流商/渠道实体、OMS 渠道目录、方案更新/挂载回读摘除、
 * 物流费管线更新、WMS 退件读面，契约 OMP v1.0.59 / OMS
 * v1.0.41 / WMS v1.0.31，迁移 48）+ frontend/README §126
 * 五面 real 接线。前端腿见 qa/e2e round126 卷。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const A = seed.OMS_ACCOUNT;
const A2 = seed.OMS_ACCOUNT2;
const CID = seed.CUSTOMER_ID;
const WH = seed.WAREHOUSE_ID;
const WH_CODE = 'DEVWH01';
let seq = 0;

async function emp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await employeeToken());
}

async function oms(world: FleexWorld, method: string, path: string, account = A) {
  const sep = path.includes('?') ? '&' : '?';
  return world.client.request(
    method,
    `${path}${sep}account=${encodeURIComponent(account)}`,
    undefined,
    await omsToken(account),
  );
}

function assertRejected(res: any, what: string) {
  assert.ok(
    res.status >= 400 && res.status < 500,
    `${what} 应 4xx 明示拒绝，实际 ${res.status}：${JSON.stringify(res.body)}`,
  );
}

function daysFromNow(n: number): string {
  const d = new Date(Date.now() + n * 86400000);
  return d.toISOString().slice(0, 10);
}

async function makeCarrierChannel(world: FleexWorld, tag: string) {
  seq += 1;
  const carrierCode = `R126CAR-${tag}-${RUN}-${seq}`;
  const channelCode = `R126CH-${tag}-${RUN}-${seq}`;
  const carrier = await emp(world, 'POST', '/api/omp/logistics/carriers', {
    code: carrierCode,
    name: `R126 物流商 ${tag}`,
    kind: 'CUSTOM',
  });
  mustOk(carrier, '建 R126 物流商');
  const channel = await emp(world, 'POST', '/api/omp/logistics/channels', {
    code: channelCode,
    name: `R126 渠道 ${tag}`,
    carrierCode,
    kind: 'CARRIER',
    warehouseCodes: [WH_CODE],
  });
  mustOk(channel, '建 R126 渠道');
  return {
    carrierCode,
    channelCode,
    carrierId: (carrier.body.data as any).id as number,
    channelId: (channel.body.data as any).id as number,
  };
}

// ---------------------------------------------------------- R126-01
Then('物流商渠道目录语义正确', { timeout: 120000 }, async function (this: FleexWorld) {
  seq += 1;
  const carrierCode = `R126CAR-A-${RUN}-${seq}`;
  const channelCode = `R126CH-A-${RUN}-${seq}`;
  const freight = await this.client.createFreightDirect({
    name: `R126 物流费-${RUN}-${seq}`,
    channelCode,
    method: 'BAND_TOTAL',
    unitSystem: 'KG',
    divisor: 5000,
    weightCarry: false,
  });
  mustOk(freight, '直建 R126 物流费');
  const freightId = (freight.body.data as any).id as number;

  const carrier = await emp(this, 'POST', '/api/omp/logistics/carriers', {
    code: carrierCode,
    name: 'R126 物流商',
    kind: 'CUSTOM',
  });
  mustOk(carrier, '建 R126 物流商');
  const carrierId = (carrier.body.data as any).id as number;
  assert.equal((carrier.body.data as any).enabled, true, '新建物流商默认启用');

  const dup = await emp(this, 'POST', '/api/omp/logistics/carriers', {
    code: carrierCode,
    name: '重复物流商',
    kind: 'CUSTOM',
  });
  assert.equal(dup.status, 409, `撞码应 409，实际 ${dup.status}：${JSON.stringify(dup.body)}`);
  assert.equal(dup.body.code, 'DUPLICATE_CODE', '撞码错误码应 DUPLICATE_CODE');

  // 绑仓/绑物流商/绑物流费三校验：坏引用明示拒绝不落行
  assertRejected(
    await emp(this, 'POST', '/api/omp/logistics/channels', {
      code: `${channelCode}-BADWH`,
      name: '坏仓渠道',
      carrierCode,
      kind: 'CARRIER',
      warehouseCodes: ['R126-NOPE-WH'],
    }),
    '渠道绑未知仓库',
  );
  assertRejected(
    await emp(this, 'POST', '/api/omp/logistics/channels', {
      code: `${channelCode}-BADCAR`,
      name: '坏物流商渠道',
      carrierCode: 'R126-NOPE-CAR',
      kind: 'CARRIER',
      warehouseCodes: [WH_CODE],
    }),
    '渠道绑未知物流商',
  );
  assertRejected(
    await emp(this, 'POST', '/api/omp/logistics/channels', {
      code: `${channelCode}-BADFRT`,
      name: '坏物流费渠道',
      carrierCode,
      kind: 'CARRIER',
      warehouseCodes: [WH_CODE],
      freightId: 999999999,
    }),
    '渠道绑未知物流费',
  );
  assertRejected(
    await emp(this, 'POST', '/api/omp/logistics/channels', {
      code: `${channelCode}-NOWH`,
      name: '无仓渠道',
      carrierCode,
      kind: 'CARRIER',
      warehouseCodes: [],
    }),
    '渠道未绑仓',
  );

  const channel = await emp(this, 'POST', '/api/omp/logistics/channels', {
    code: channelCode,
    name: 'R126 渠道',
    carrierCode,
    kind: 'CARRIER',
    warehouseCodes: [WH_CODE],
    freightId,
  });
  mustOk(channel, '建 R126 渠道');
  const channelId = (channel.body.data as any).id as number;
  assert.deepEqual((channel.body.data as any).warehouseCodes, [WH_CODE], '绑仓应回读');
  assert.equal(Number((channel.body.data as any).freightId), freightId, '绑物流费应回读');

  // OMS 目录：启用且绑本仓才下发
  const catalog = await oms(this, 'GET', `/api/oms/logistics/channels?warehouseCode=${WH_CODE}`);
  mustOk(catalog, 'OMS 渠道目录');
  assert.ok(
    (catalog.body.data as any[]).some((c) => c.code === channelCode),
    `OMS 目录应含启用渠道 ${channelCode}`,
  );
  const otherWh = await oms(this, 'GET', '/api/oms/logistics/channels?warehouseCode=R126-NOPE-WH');
  mustOk(otherWh, 'OMS 渠道目录他仓');
  assert.ok(
    !(otherWh.body.data as any[]).some((c) => c.code === channelCode),
    '他仓目录不得下发本渠道',
  );

  // 停用渠道：OMS 目录收回，OMP 列表仍可见且 enabled=false
  mustOk(
    await emp(this, 'POST', `/api/omp/logistics/channels/${channelId}`, { enabled: false }),
    '停用 R126 渠道',
  );
  const catalogAfter = await oms(this, 'GET', `/api/oms/logistics/channels?warehouseCode=${WH_CODE}`);
  mustOk(catalogAfter, 'OMS 渠道目录停用后');
  assert.ok(
    !(catalogAfter.body.data as any[]).some((c) => c.code === channelCode),
    '停用渠道不得再下发 OMS 目录',
  );
  const ompList = await emp(this, 'GET', '/api/omp/logistics/channels');
  mustOk(ompList, 'OMP 渠道列表');
  const row = (ompList.body.data as any[]).find((c) => c.id === channelId);
  assert.ok(row, '停用渠道 OMP 列表仍应可见');
  assert.equal(row.enabled, false, 'OMP 列表应呈现停用');

  // 改名 + clearFreight 解绑 + 重新启用（null 维不变）
  const updated = await emp(this, 'POST', `/api/omp/logistics/channels/${channelId}`, {
    name: 'R126 渠道改',
    clearFreight: true,
    enabled: true,
  });
  mustOk(updated, '渠道改名解绑启用');
  assert.equal((updated.body.data as any).name, 'R126 渠道改');
  assert.ok(!(updated.body.data as any).freightId, 'clearFreight 应解绑物流费');
  assert.equal((updated.body.data as any).enabled, true);
  assert.deepEqual(
    (updated.body.data as any).warehouseCodes,
    [WH_CODE],
    'null 维不得改绑仓',
  );

  // 物流商改名 + 停用回读
  const carrierUpd = await emp(this, 'POST', `/api/omp/logistics/carriers/${carrierId}`, {
    name: 'R126 物流商改',
    enabled: false,
  });
  mustOk(carrierUpd, '物流商改名停用');
  assert.equal((carrierUpd.body.data as any).name, 'R126 物流商改');
  assert.equal((carrierUpd.body.data as any).enabled, false);

  // 未知 id 更新 404
  const missing = await emp(this, 'POST', '/api/omp/logistics/channels/999999999', {
    enabled: false,
  });
  assert.equal(missing.status, 404, `未知渠道更新应 404，实际 ${missing.status}`);
});

// ---------------------------------------------------------- R126-02
Then('方案挂载差量语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  seq += 1;
  const whCode = `R126WH${RUN}${seq}`;
  const wh = await this.client.createWarehouse({
    code: whCode,
    name: `R126 隔离仓 ${whCode}`,
    currency: 'USD',
    timezone: 'America/Los_Angeles',
    address: '1 Auto Way',
  });
  mustOk(wh, '建 R126 隔离仓');
  const warehouseId = (wh.body.data as any).id as number;

  const plan = await this.client.createPricingPlan({
    code: `QS-R126-${RUN}-${seq}`,
    name: 'R126 方案',
    type: 'RECEIVABLE',
    customerId: CID,
    warehouseId,
    currency: 'USD',
    validFrom: daysFromNow(-1),
    validTo: daysFromNow(60),
  });
  mustOk(plan, '建 R126 方案');
  const planId = (plan.body.data as any).id as number;

  const mkItem = async (tag: string) => {
    const item = await this.client.createFeeItem({
      name: `R126费用项${tag}-${RUN}-${seq}`,
      category: 'INBOUND_OPERATION',
      calcVariable: 'QTY',
      pricingMode: 'PER_UNIT',
      applicableChannels: ['ALL_CHANNELS'],
      rules: [{ conditions: [], tiers: [{ rangeFrom: null, rangeTo: null, unitPrice: 0.5 }] }],
    });
    mustOk(item, `建 R126 费用项${tag}`);
    return (item.body.data as any).id as number;
  };
  const item1 = await mkItem('一');
  const item2 = await mkItem('二');

  mustOk(
    await this.client.attachPlanFeeItem(planId, {
      feeItemId: item1,
      adjustmentType: 'MULTIPLY',
      adjustmentValue: 90,
      confirmed: true,
    }),
    '挂载费用项一',
  );
  mustOk(
    await this.client.attachPlanFeeItem(planId, { feeItemId: item2, confirmed: true }),
    '挂载费用项二',
  );

  const mounted = await emp(this, 'GET', `/api/omp/pricing-plans/${planId}/fee-items`);
  mustOk(mounted, '挂载回读');
  const rows = mounted.body.data as any[];
  assert.equal(rows.length, 2, `挂载回读应 2 行，实际 ${JSON.stringify(rows)}`);
  const row1 = rows.find((r) => Number(r.feeItemId) === item1);
  assert.ok(row1, '挂载回读应含费用项一');
  assert.equal(row1.adjustmentType, 'MULTIPLY', '调整类型应回读');
  assert.equal(Number(row1.adjustmentValue), 90, '调整值应回读');

  // 本体更新：name/fuelPct；负燃油拒绝；clearFuelPct 清除
  const upd = await emp(this, 'POST', `/api/omp/pricing-plans/${planId}`, {
    name: 'R126 方案改',
    fuelPct: 12.5,
  });
  mustOk(upd, '方案本体更新');
  assert.equal((upd.body.data as any).name, 'R126 方案改');
  assert.equal(Number((upd.body.data as any).fuelPct), 12.5);
  assertRejected(
    await emp(this, 'POST', `/api/omp/pricing-plans/${planId}`, { fuelPct: -1 }),
    '燃油负值',
  );
  const cleared = await emp(this, 'POST', `/api/omp/pricing-plans/${planId}`, {
    clearFuelPct: true,
  });
  mustOk(cleared, 'clearFuelPct');
  assert.ok(!(cleared.body.data as any).fuelPct, 'clearFuelPct 应清除燃油');
  assert.equal((cleared.body.data as any).name, 'R126 方案改', 'null 维不得改名');

  // 审核后更新保持已审核（TC-WP07-002）
  mustOk(await this.client.approvePricingPlan(planId), '审核 R126 方案');
  const updApproved = await emp(this, 'POST', `/api/omp/pricing-plans/${planId}`, {
    name: 'R126 方案改二',
  });
  mustOk(updApproved, '已审核方案更新');
  assert.equal((updApproved.body.data as any).status, 'APPROVED', '更新后应保持已审核');

  // 摘除差量：摘一留一，未挂载再摘明示拒绝
  mustOk(
    await emp(this, 'DELETE', `/api/omp/pricing-plans/${planId}/fee-items/${item1}`),
    '摘除费用项一',
  );
  const afterDetach = await emp(this, 'GET', `/api/omp/pricing-plans/${planId}/fee-items`);
  mustOk(afterDetach, '摘除后回读');
  assert.deepEqual(
    (afterDetach.body.data as any[]).map((r) => Number(r.feeItemId)),
    [item2],
    '摘除后应只剩费用项二',
  );
  assertRejected(
    await emp(this, 'DELETE', `/api/omp/pricing-plans/${planId}/fee-items/${item1}`),
    '未挂载摘除',
  );

  // 废弃（二次确认）后更新拒绝
  assertRejected(await this.client.discardPricingPlan(planId, false), '未确认废弃');
  mustOk(await this.client.discardPricingPlan(planId, true), '确认废弃 R126 方案');
  const discarded = await this.client.getPricingPlan(planId);
  mustOk(discarded, '废弃后回读');
  assert.equal((discarded.body.data as any).status, 'DISCARDED');
  assertRejected(
    await emp(this, 'POST', `/api/omp/pricing-plans/${planId}`, { name: '废弃后改名' }),
    '已废弃方案更新',
  );
});

// ---------------------------------------------------------- R126-03
Then('管线更新同步语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  seq += 1;
  const tpl = await this.client.saveFreightTemplate({
    name: `R126模板-${RUN}-${seq}`,
    method: 'BAND_TOTAL',
    unitSystem: 'KG',
    divisor: 5000,
    weightCarry: false,
  });
  mustOk(tpl, '建 R126 模板');
  const templateId = (tpl.body.data as any).id as number;
  mustOk(
    await this.client.importTemplateBands(templateId, {
      targetUnit: 'KG',
      overwriteConfirmed: false,
      rows: [{ rowNo: 1, endWeight: 1, unit: 'KG', priceByZone: { Z2: 5.25 } }],
    }),
    '导入 R126 模板段表',
  );

  const freight = await this.client.createFreightFromTemplate({
    templateId,
    name: `R126 物流费-${RUN}-${seq}`,
    channelCode: `R126CH-P-${RUN}-${seq}`,
  });
  mustOk(freight, '由模板生成物流费');
  const freightId = (freight.body.data as any).id as number;

  const synced = await this.client.freightSyncStatus(freightId);
  mustOk(synced, '同步状态初查');
  assert.equal((synced.body.data as any).status, 'SYNCED', '生成后应与模板同步');

  // 管线更新：carryStep/minBillingWeight/volumetricMultipleThreshold 回读
  const upd = await emp(this, 'POST', `/api/omp/freight/freights/${freightId}`, {
    name: `R126 物流费改-${RUN}-${seq}`,
    carryStep: 0.5,
    minBillingWeight: 1.0,
    volumetricMultipleThreshold: 2,
  });
  mustOk(upd, '物流费管线更新');
  assert.equal(Number((upd.body.data as any).carryStep), 0.5, 'carryStep 应回读');
  assert.equal(Number((upd.body.data as any).minBillingWeight), 1, 'minBillingWeight 应回读');
  assert.equal(
    Number((upd.body.data as any).volumetricMultipleThreshold),
    2,
    '体积倍数阈值应回读',
  );

  // clearThresholds 清阈值组
  const cleared = await emp(this, 'POST', `/api/omp/freight/freights/${freightId}`, {
    clearThresholds: true,
  });
  mustOk(cleared, 'clearThresholds');
  assert.ok(
    !(cleared.body.data as any).volumetricMultipleThreshold,
    'clearThresholds 应清体积倍数阈值',
  );

  // 模板改 divisor 后同步状态 OUT_OF_SYNC，一键同步回 SYNCED
  const tplUpd = await this.client.saveFreightTemplate({
    templateId,
    name: `R126模板-${RUN}-${seq}`,
    method: 'BAND_TOTAL',
    unitSystem: 'KG',
    divisor: 6000,
    weightCarry: false,
  });
  mustOk(tplUpd, '模板管线保存更新');
  assert.equal(Number((tplUpd.body.data as any).divisor), 6000, '模板 divisor 应更新');
  const outOfSync = await this.client.freightSyncStatus(freightId);
  mustOk(outOfSync, '同步状态模板变更后');
  assert.equal(
    (outOfSync.body.data as any).status,
    'OUT_OF_SYNC',
    `模板变更后应 OUT_OF_SYNC，实际 ${JSON.stringify(outOfSync.body.data)}`,
  );
  mustOk(await this.client.syncFreightFromTemplate(freightId), '一键同步');
  const resynced = await this.client.freightSyncStatus(freightId);
  mustOk(resynced, '同步状态一键同步后');
  assert.equal((resynced.body.data as any).status, 'SYNCED', '一键同步后应回 SYNCED');
  const freightAfter = await this.client.getFreight(freightId);
  mustOk(freightAfter, '同步后物流费回读');
  assert.equal(Number((freightAfter.body.data as any).divisor), 6000, '同步应带入模板 divisor');
});

// ---------------------------------------------------------- R126-04
Then('分区段表燃油语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  seq += 1;
  const schemeName = `R126分区-${RUN}-${seq}`;
  const saved = await this.client.saveZoneScheme({
    name: schemeName,
    country: 'US',
    rows: [
      { zoneCode: 'Z2', matchType: 'RANGE', zipFrom: '90000', zipTo: '96199' },
      { zoneCode: 'Z8', matchType: 'RANGE', zipFrom: '10000', zipTo: '14999' },
    ],
  });
  mustOk(saved, '保存 R126 分区方案');
  const schemeId = (saved.body.data as any).scheme.id as number;
  const rows = await this.client.listZoneSchemeRows(schemeId);
  mustOk(rows, '分区行回读');
  assert.deepEqual(
    (rows.body.data as any[]).map((r) => r.zoneCode).sort(),
    ['Z2', 'Z8'],
    '分区行应回读两行',
  );

  // 整表保存更新（带 schemeId）：行集替换为单行
  const resaved = await this.client.saveZoneScheme({
    schemeId,
    name: schemeName,
    country: 'US',
    rows: [{ zoneCode: 'Z3', matchType: 'RANGE', zipFrom: '70000', zipTo: '79999' }],
  });
  mustOk(resaved, '分区整表保存更新');
  const rowsAfter = await this.client.listZoneSchemeRows(schemeId);
  mustOk(rowsAfter, '分区行更新后回读');
  assert.deepEqual(
    (rowsAfter.body.data as any[]).map((r) => r.zoneCode),
    ['Z3'],
    '整表保存应替换行集',
  );

  // 段表导入：导入后回读对位，非法导入拒绝不覆盖
  const tpl = await this.client.saveFreightTemplate({
    name: `R126段表模板-${RUN}-${seq}`,
    zoneSchemeId: schemeId,
    method: 'BAND_TOTAL',
    unitSystem: 'KG',
    divisor: 5000,
    weightCarry: false,
  });
  mustOk(tpl, '建 R126 段表模板');
  const templateId = (tpl.body.data as any).id as number;
  mustOk(
    await this.client.importTemplateBands(templateId, {
      targetUnit: 'KG',
      overwriteConfirmed: false,
      rows: [
        { rowNo: 1, endWeight: 1, unit: 'KG', priceByZone: { Z3: 6.5 } },
        { rowNo: 2, endWeight: 2, unit: 'KG', priceByZone: { Z3: 8.5 } },
      ],
    }),
    '段表导入',
  );
  const bands = await this.client.getTemplateBands(templateId);
  mustOk(bands, '段表回读');
  assert.deepEqual(
    ((bands.body.data as any).Z3 as any[]).map((b) => Number(b.price)),
    [6.5, 8.5],
    '段价应回读对位',
  );
  assertRejected(
    await this.client.importTemplateBands(templateId, {
      targetUnit: 'KG',
      overwriteConfirmed: true,
      rows: [{ rowNo: 1, endWeight: 1, unit: 'KG', priceByZone: { Z3: -1 } }],
    }),
    '负段价导入',
  );
  const bandsAfter = await this.client.getTemplateBands(templateId);
  mustOk(bandsAfter, '非法导入后段表回读');
  assert.deepEqual(
    ((bandsAfter.body.data as any).Z3 as any[]).map((b) => Number(b.price)),
    [6.5, 8.5],
    '非法导入不得覆盖既有段表',
  );

  // 燃油：建表、追加两段、重叠段拒绝、回读升序
  const fuel = await this.client.createFuelRateTable({
    sourceCode: `R126-${RUN}-${seq}`,
    name: `R126燃油表-${RUN}-${seq}`,
  });
  mustOk(fuel, '建 R126 燃油表');
  const fuelId = (fuel.body.data as any).id as number;
  mustOk(
    await this.client.appendFuelRateRow(fuelId, {
      periodFrom: '2026-02-01',
      periodTo: '2026-02-28',
      ratePct: 31.5,
    }),
    '追加二月燃油段',
  );
  mustOk(
    await this.client.appendFuelRateRow(fuelId, {
      periodFrom: '2026-01-01',
      periodTo: '2026-01-31',
      ratePct: 29.25,
    }),
    '追加一月燃油段',
  );
  assertRejected(
    await this.client.appendFuelRateRow(fuelId, {
      periodFrom: '2026-01-15',
      periodTo: '2026-02-15',
      ratePct: 30,
    }),
    '燃油期间重叠追加',
  );
  const fuelRows = await this.client.listFuelRateRows(fuelId);
  mustOk(fuelRows, '燃油段回读');
  assert.deepEqual(
    (fuelRows.body.data as any[]).map((r) => r.periodFrom),
    ['2026-01-01', '2026-02-01'],
    '燃油段应按 periodFrom 升序且重叠段未落',
  );
});

// ---------------------------------------------------------- R126-05
Then('OMS改渠道语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  const { channelCode } = await makeCarrierChannel(this, 'OMS');

  const catalog = await oms(this, 'GET', `/api/oms/logistics/channels?warehouseCode=${WH_CODE}`);
  mustOk(catalog, 'OMS 改渠道目录');
  assert.ok(
    (catalog.body.data as any[]).some((c) => c.code === channelCode),
    '改渠道目录应含新建启用渠道',
  );

  // 造异常单：提交 → 手工波次 → 标记异常 → 确认异常（OMS ABNORMAL）
  const created = await this.client.createOutboundOrder(A, CID, seed.PRODUCT_ID_SKU, 1);
  mustOk(created, '建 R126 出库单');
  const orderId = (created.body.data as any).id as number;
  const submitted = await this.client.submitOutboundOrder(A, orderId);
  mustOk(submitted, '提交 R126 出库单');
  assert.equal(submitted.body.data?.outcome, 'SUBMITTED', '造景单应提交成功');
  mustOk(await this.client.manualWave([orderId]), '手工建波次');
  mustOk(await this.client.markAbnormalInWave(orderId), '波次内标记异常');
  mustOk(await this.client.confirmAbnormal(orderId, 'R126 库位无货'), '确认异常');

  // 他客户改本单 404 不泄露
  const foreign = await oms(
    this,
    'POST',
    `/api/oms/outbound-orders/${orderId}/change-channel?channelCode=${encodeURIComponent(channelCode)}&channelType=WAREHOUSE_LABEL`,
    A2,
  );
  assert.equal(foreign.status, 404, `他客户改渠道应 404，实际 ${foreign.status}`);

  // 本客户改渠道成功，订单渠道回读
  const changed = await oms(
    this,
    'POST',
    `/api/oms/outbound-orders/${orderId}/change-channel?channelCode=${encodeURIComponent(channelCode)}&channelType=WAREHOUSE_LABEL`,
  );
  mustOk(changed, 'OMS 改渠道');
  assert.equal((changed.body.data as any).channelCode, channelCode, '改渠道应回读新渠道');

  // 收尾：处置异常回待处理 → 截单取消释放锁定
  const queue = await this.client.omsOpenExceptions(A, CID);
  mustOk(queue, 'OMS 异常队列');
  const open = (queue.body.data as any[]).filter(
    (e) => e.outboundOrderId === orderId && e.status === 'OPEN',
  );
  assert.equal(open.length, 1, `OPEN 异常应恰一张，实际 ${open.length}`);
  mustOk(await this.client.disposeException(open[0].id, 'RETURN_TO_PENDING'), '处置异常出清');
  const intercept = await this.client.requestInterception(orderId, 'R126 收尾取消');
  mustOk(intercept, '发起截单收尾');
  mustOk(
    await this.client.confirmInterception((intercept.body.data as any).id),
    '确认截单收尾',
  );
});

// ---------------------------------------------------------- R126-06
Then('WMS退件读面语义正确', { timeout: 180000 }, async function (this: FleexWorld) {
  seq += 1;
  const trackingNo = `R126-RT-${RUN}-${seq}`;
  const created = await this.client.createReturnOrder(A, {
    type: 'BUYER',
    customerId: CID,
    warehouseId: WH,
    trackingNo,
    fba: false,
    lines: [{ productId: seed.PRODUCT_ID_SKU, forecastQty: 3 }],
  });
  mustOk(created, '建 R126 退件单');
  const returnId = (created.body.data as any).id as number;

  // WMS 列表 keyword 收窄 + 详情 {order, lines}
  const list = await emp(
    this,
    'GET',
    `/api/wms/return-orders?warehouseId=${WH}&keyword=${encodeURIComponent(trackingNo)}&page=0&size=20`,
  );
  mustOk(list, 'WMS 退件列表');
  assert.equal(Number((list.body.data as any).total), 1, 'keyword 应收窄到本单');
  assert.equal((list.body.data as any).items[0].id, returnId);
  const detail = await emp(this, 'GET', `/api/wms/return-orders/${returnId}`);
  mustOk(detail, 'WMS 退件详情');
  assert.equal((detail.body.data as any).order.id, returnId);
  assert.equal((detail.body.data as any).lines.length, 1, '详情应含明细行');
  assert.equal(Number((detail.body.data as any).lines[0].forecastQty), 3);
  const lineId = (detail.body.data as any).lines[0].id as number;

  const missing = await emp(this, 'GET', '/api/wms/return-orders/999999999');
  assert.equal(missing.status, 404, `未知退件详情应 404，实际 ${missing.status}`);

  // 登记到仓 → 清点（正品 2 / 次品 1）→ 关清点 → 正品上架
  mustOk(await this.client.registerReturnArrival(returnId), '退件登记到仓');
  mustOk(await this.client.countReturn(returnId, lineId, 2, 1), '退件清点');
  mustOk(await this.client.closeReturnCounting(returnId, true), '结束清点');
  const counted = await emp(this, 'GET', `/api/wms/return-orders/${returnId}`);
  mustOk(counted, '清点后详情');
  assert.equal(
    (counted.body.data as any).order.status,
    'COUNTED',
    `关清点后状态应 COUNTED，实际 ${(counted.body.data as any).order.status}`,
  );
  assert.equal(Number((counted.body.data as any).lines[0].countedGoodQty), 2, '正品清点数应回读');
  assert.equal(Number((counted.body.data as any).lines[0].countedDefectiveQty), 1, '次品清点数应回读');

  const locs = await this.client.wmsLocations(WH);
  mustOk(locs, 'WMS 库位目录');
  const positive = (locs.body.data as any[]).find(
    (l) => !l.systemVirtual && l.enabled !== false && l.zoneType === 'POSITIVE',
  );
  assert.ok(positive, '种子仓应有正品区可用库位');
  mustOk(await this.client.processReturnGood(returnId, lineId, positive.id), '正品上架');

  // status 筛选：COUNTED 列表含本单（次品未处置不冒充 PROCESSED）
  const byStatus = await emp(
    this,
    'GET',
    `/api/wms/return-orders?warehouseId=${WH}&status=COUNTED&keyword=${encodeURIComponent(trackingNo)}&page=0&size=20`,
  );
  mustOk(byStatus, 'WMS 退件状态筛选');
  assert.equal(Number((byStatus.body.data as any).total), 1, 'COUNTED 筛选应含本单');
});
