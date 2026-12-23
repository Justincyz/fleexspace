import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 106 轮 · 剩余契约面黑盒（backend/README §136，契约
 * OMP v1.0.54；frontend §105 接线）。
 * ① 模板段表：新建唯一模板无段回空聚合 → 乱序行导入
 *    （2kg 行先于 1kg 行、分区键 Z3 先于 Z2）→ 回读分区键
 *    升序、组内段末重量升序、段价/ownerType/ownerId 对位；
 *    不存在模板与不存在物流费段表双双 400 明示。
 * ② 燃油段：新建唯一费率表无段回空列 → 乱序追加两段 →
 *    回读 periodFrom 升序且费率/期间对位；不存在表 400 明示。
 * ③ 附加费：直建两物流费 + 保存附加费（窗口/省州子行）→
 *    按 id 回读与按物流费回读一致 → 按 id 编辑改名/改额/改
 *    sortOrder/子行全量替换（同 id、清单仍一条、旧子行消失）
 *    → freightId 迁挂异物流费 400 且原行不动 → calcFuel
 *    勾选无燃油规则 400 含 TC-WP08-025 且原行不动 → 不存在
 *    id 回读/编辑双 400 明示。
 * 他租户隔离腿黑盒单租户不可达（backend 单测已钉 400），
 * 本轮以不存在 id 同口径覆盖。造景唯一名带 RUN 后缀，
 * 为只增主数据，同既有卷口径。
 */
const RUN = Date.now().toString(36).toUpperCase();
const MISSING_ID = 999999999;

function assertBadRequest(res: any, what: string, messagePart: string) {
  assert.equal(res.status, 400, `${what} 应 400，原文 ${JSON.stringify(res.body)}`);
  assert.ok(
    String(res.body?.message ?? '').includes(messagePart),
    `${what} 原因应含「${messagePart}」，原文 ${JSON.stringify(res.body)}`,
  );
}

Then('模板段表回读语义正确', { timeout: 120000 }, async function (this: FleexWorld) {
  const tpl = await this.client.saveFreightTemplate({
    name: `R106模板-${RUN}`,
    method: 'BAND_TOTAL',
    unitSystem: 'KG',
    divisor: 5000,
    weightCarry: false,
  });
  mustOk(tpl, '建 R106 运费模板');
  const templateId = (tpl.body.data as any).id as number;

  // 模板存在无段：空聚合（与不存在严格区分）
  const empty = await this.client.getTemplateBands(templateId);
  mustOk(empty, '无段模板段表回读');
  assert.deepEqual(empty.body.data, {}, '无段模板应回空聚合');

  // 乱序导入：2kg 行在前、分区键 Z3 在前，回读须确定性升序
  const imported = await this.client.importTemplateBands(templateId, {
    targetUnit: 'KG',
    overwriteConfirmed: false,
    rows: [
      { rowNo: 1, endWeight: 2, unit: 'KG', priceByZone: { Z3: 8.5, Z2: 7.25 } },
      { rowNo: 2, endWeight: 1, unit: 'KG', priceByZone: { Z3: 6.5, Z2: 5.25 } },
    ],
  });
  mustOk(imported, '导入 R106 模板段表');

  const res = await this.client.getTemplateBands(templateId);
  mustOk(res, '模板段表回读');
  const bands = res.body.data as Record<string, any[]>;
  assert.deepEqual(Object.keys(bands), ['Z2', 'Z3'], '分区键应升序确定性输出');
  assert.deepEqual(
    bands.Z2.map((b) => Number(b.endWeight)),
    [1, 2],
    'Z2 组内应按段末重量升序',
  );
  assert.deepEqual(
    bands.Z2.map((b) => Number(b.price)),
    [5.25, 7.25],
    'Z2 段价应对位',
  );
  assert.deepEqual(
    bands.Z3.map((b) => Number(b.price)),
    [6.5, 8.5],
    'Z3 段价应对位',
  );
  for (const zone of ['Z2', 'Z3']) {
    for (const band of bands[zone]) {
      assert.equal(band.ownerType, 'TEMPLATE');
      assert.equal(band.ownerId, templateId);
      assert.equal(band.zoneCode, zone);
    }
  }

  // 不存在模板 / 不存在物流费：400 明示，不以空聚合冒充无段
  assertBadRequest(
    await this.client.getTemplateBands(MISSING_ID),
    '不存在模板段表回读',
    '运费模板不存在',
  );
  assertBadRequest(
    await this.client.getFreightBands(MISSING_ID),
    '不存在物流费段表回读',
    '物流费不存在',
  );
});

Then('燃油费率段回读语义正确', { timeout: 120000 }, async function (this: FleexWorld) {
  const table = await this.client.createFuelRateTable({
    sourceCode: `R106-${RUN}`,
    name: `R106燃油表-${RUN}`,
  });
  mustOk(table, '建 R106 燃油表');
  const tableId = (table.body.data as any).id as number;

  // 表存在无段：空列（与不存在严格区分）
  const empty = await this.client.listFuelRateRows(tableId);
  mustOk(empty, '无段燃油表回读');
  assert.deepEqual(empty.body.data, [], '无段费率表应回空列');

  // 乱序追加：2 月段先于 1 月段，回读须 periodFrom 升序
  mustOk(
    await this.client.appendFuelRateRow(tableId, {
      periodFrom: '2026-02-01',
      periodTo: '2026-02-28',
      ratePct: 31.5,
    }),
    '追加 R106 二月费率段',
  );
  mustOk(
    await this.client.appendFuelRateRow(tableId, {
      periodFrom: '2026-01-01',
      periodTo: '2026-01-31',
      ratePct: 29.25,
    }),
    '追加 R106 一月费率段',
  );

  const res = await this.client.listFuelRateRows(tableId);
  mustOk(res, '燃油费率段回读');
  const rows = res.body.data as any[];
  assert.equal(rows.length, 2);
  assert.deepEqual(
    rows.map((r) => r.periodFrom),
    ['2026-01-01', '2026-02-01'],
    '费率段应按 periodFrom 升序',
  );
  assert.deepEqual(
    rows.map((r) => Number(r.ratePct)),
    [29.25, 31.5],
    '费率应对位',
  );
  assert.deepEqual(
    rows.map((r) => r.periodTo),
    ['2026-01-31', '2026-02-28'],
    '期间止应对位',
  );
  assert.ok(rows.every((r) => r.tableId === tableId), '费率行应归属本表');

  // 不存在费率表：400 明示，不以空列冒充无段
  assertBadRequest(
    await this.client.listFuelRateRows(MISSING_ID),
    '不存在燃油表段回读',
    '燃油费率表不存在',
  );
});

Then('附加费按 id 编辑语义正确', { timeout: 120000 }, async function (this: FleexWorld) {
  const freight = await this.client.createFreightDirect({
    name: `R106物流费-${RUN}`,
    channelCode: `R106-${RUN}`,
    method: 'BAND_TOTAL',
    unitSystem: 'KG',
    divisor: 5000,
    weightCarry: false,
  });
  mustOk(freight, '直建 R106 物流费');
  const freightId = (freight.body.data as any).id as number;
  const other = await this.client.createFreightDirect({
    name: `R106异物流费-${RUN}`,
    channelCode: `R106X-${RUN}`,
    method: 'BAND_TOTAL',
    unitSystem: 'KG',
    divisor: 5000,
    weightCarry: false,
  });
  mustOk(other, '直建 R106 异物流费');
  const otherFreightId = (other.body.data as any).id as number;

  const name = `R106偏远附加费-${RUN}`;
  mustOk(
    await this.client.saveSurcharge({
      freightId,
      name,
      category: 'GENERAL',
      calcType: 'FIXED',
      amount: 3.25,
      sortOrder: 1,
      windows: [{ fromDate: '2026-01-01', toDate: '2026-12-31' }],
      provinceRates: [{ province: 'AK', ratePct: 10 }],
    }),
    '保存 R106 附加费',
  );
  const listed = await this.client.listFreightSurcharges(freightId);
  mustOk(listed, '按物流费回读附加费');
  const views = listed.body.data as any[];
  assert.equal(views.length, 1, '新建物流费下应恰一条附加费');
  const surchargeId = views[0].surcharge.id as number;

  // 按 id 回读装配与按物流费回读一致
  const viewRes = await this.client.getSurcharge(surchargeId);
  mustOk(viewRes, '附加费按 id 回读');
  const view = viewRes.body.data as any;
  assert.equal(view.surcharge.id, surchargeId);
  assert.equal(view.surcharge.freightId, freightId);
  assert.equal(view.surcharge.name, name);
  assert.equal(Number(view.surcharge.amount), 3.25);
  assert.deepEqual(
    view.windows.map((w: any) => [w.fromDate, w.toDate]),
    [['2026-01-01', '2026-12-31']],
  );
  assert.deepEqual(
    view.provinceRates.map((r: any) => [r.province, Number(r.ratePct)]),
    [['AK', 10]],
  );

  // 按 id 编辑：原地更新同 id 不新建、子行全量替换（旧子行消失）
  const editedName = `R106偏远附加费改-${RUN}`;
  mustOk(
    await this.client.updateSurcharge(surchargeId, {
      freightId,
      name: editedName,
      category: 'GENERAL',
      calcType: 'FIXED',
      amount: 4.5,
      sortOrder: 2,
      windows: [{ fromDate: '2026-06-01', toDate: '2026-06-30' }],
      provinceRates: [
        { province: 'HI', ratePct: 12 },
        { province: 'AK', ratePct: 11 },
      ],
    }),
    '附加费按 id 编辑',
  );
  const afterList = await this.client.listFreightSurcharges(freightId);
  mustOk(afterList, '编辑后按物流费回读');
  const afterViews = afterList.body.data as any[];
  assert.equal(afterViews.length, 1, '编辑不得新建附加费行');
  assert.equal(afterViews[0].surcharge.id, surchargeId, '编辑应原地同 id');
  const afterRes = await this.client.getSurcharge(surchargeId);
  mustOk(afterRes, '编辑后按 id 回读');
  const after = afterRes.body.data as any;
  assert.equal(after.surcharge.name, editedName);
  assert.equal(Number(after.surcharge.amount), 4.5);
  assert.equal(after.surcharge.sortOrder, 2);
  assert.deepEqual(
    after.windows.map((w: any) => [w.fromDate, w.toDate]),
    [['2026-06-01', '2026-06-30']],
    '窗口应全量替换、旧窗口消失',
  );
  assert.deepEqual(
    after.provinceRates
      .map((r: any) => [r.province, Number(r.ratePct)])
      .sort((a: any[], b: any[]) => String(a[0]).localeCompare(String(b[0]))),
    [
      ['AK', 11],
      ['HI', 12],
    ],
    '省州费率应全量替换',
  );

  // freightId 迁挂异物流费：400 明示拒绝且原行不动
  const moved = await this.client.updateSurcharge(surchargeId, {
    freightId: otherFreightId,
    name: `R106迁挂尝试-${RUN}`,
    category: 'GENERAL',
    calcType: 'FIXED',
    amount: 9,
    windows: [],
    provinceRates: [],
  });
  assert.equal(moved.status, 400, `迁挂应 400，原文 ${JSON.stringify(moved.body)}`);
  const stillRes = await this.client.getSurcharge(surchargeId);
  mustOk(stillRes, '迁挂拒绝后回读');
  const still = stillRes.body.data as any;
  assert.equal(still.surcharge.freightId, freightId, '迁挂拒绝后挂载不得变');
  assert.equal(still.surcharge.name, editedName, '迁挂拒绝后原行不得变');
  const otherList = await this.client.listFreightSurcharges(otherFreightId);
  mustOk(otherList, '异物流费附加费回读');
  assert.deepEqual(otherList.body.data, [], '迁挂拒绝后异物流费下不得落行');

  // calcFuel 前置校验编辑面同样生效（TC-WP08-025）：无燃油规则勾选拦截、原行不动
  const calcFuel = await this.client.updateSurcharge(surchargeId, {
    freightId,
    name: editedName,
    category: 'GENERAL',
    calcType: 'FIXED',
    amount: 4.5,
    calcFuel: true,
    windows: [],
    provinceRates: [],
  });
  assertBadRequest(calcFuel, 'calcFuel 编辑拦截', 'TC-WP08-025');
  const afterCalcRes = await this.client.getSurcharge(surchargeId);
  mustOk(afterCalcRes, 'calcFuel 拦截后回读');
  const afterCalc = afterCalcRes.body.data as any;
  assert.equal(afterCalc.windows.length, 1, '拦截后窗口子行不得被清空');
  assert.equal(afterCalc.provinceRates.length, 2, '拦截后省州子行不得被清空');

  // 不存在 id：回读/编辑双面 400 明示
  assertBadRequest(
    await this.client.getSurcharge(MISSING_ID),
    '不存在附加费回读',
    '附加费不存在',
  );
  assertBadRequest(
    await this.client.updateSurcharge(MISSING_ID, {
      freightId,
      name: `R106不存在编辑-${RUN}`,
      category: 'GENERAL',
      calcType: 'FIXED',
      amount: 1,
      windows: [],
      provinceRates: [],
    }),
    '不存在附加费编辑',
    '附加费不存在',
  );
});
