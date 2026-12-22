import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 105 轮 · 契约缺口三面黑盒（backend/README §135，契约
 * OMP v1.0.53 / OMS v1.0.38；frontend §104 接线）。
 * ① 角色改权：建唯一角色（OMP-1 父节点）→ 详情回读级联展开
 *    （>1 项含 OMP-1）→ 更新 omp=[OMP-2]/wms=[WMS-1]（name
 *    不传不改）→ 回读含新集、不含旧 OMP-1 精确项 → 改名撞
 *    另一角色 409 DUPLICATE_CODE、改回本名 200、空名 400、
 *    不存在 id 详情/更新双 404 → 审计 PLATFORM_ROLE_UPDATED
 *    恰有记录且 detail 不落权限集原文（只记计数）。
 * ② 运费三列表：新建两分区方案+一模板（挂首方案）+一燃油表
 *    （追加费率行）→ 三列表均含新建 id 且全表 id 严格升序、
 *    字段对位（name/country、zoneSchemeId、sourceCode）。
 * ③ 逐产品库存行：种子账号全量行非空、每行
 *    total=available+locked 且次品/在途字段齐备；种子产品行
 *    在种子仓出面；预报 7 件提交后该产品行 inTransit 相对
 *    基线恰 +7、total 不变，收尾取消预报；warehouseId=种子仓
 *    行集为全量子集且全属该仓，warehouseId=不存在仓回空集。
 * 造景唯一名带 RUN 后缀，不污染下游卷（角色/方案/模板/燃油表
 * 为只增主数据，同既有卷口径；预报单收尾取消）。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
const A = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;
const WID = seed.WAREHOUSE_ID;

Then('角色改权语义正确', { timeout: 120000 }, async function (this: FleexWorld) {
  const name1 = `R105运营-${RUN}`;
  const name2 = `R105仓管-${RUN}`;
  const created = await this.client.createPlatformRole({
    name: name1,
    ompPermissions: ['OMP-1'],
    wmsPermissions: [],
  });
  mustOk(created, '建 R105 角色');
  const roleId = (created.body.data as any).id as number;
  const other = await this.client.createPlatformRole({
    name: name2,
    ompPermissions: [],
    wmsPermissions: [],
  });
  mustOk(other, '建 R105 对照角色');

  // 详情回读：父节点级联展开
  const detail = await this.client.getPlatformRole(roleId);
  mustOk(detail, '角色详情回读');
  const d0 = detail.body.data as any;
  assert.equal(d0.id, roleId);
  assert.equal(d0.name, name1);
  assert.ok(Array.isArray(d0.ompPermissions) && d0.ompPermissions.length > 1,
    `OMP-1 应级联展开回读，实际 ${JSON.stringify(d0.ompPermissions)}`);
  assert.ok(d0.ompPermissions.includes('OMP-1'));
  assert.deepEqual(d0.wmsPermissions, []);

  // 更新：权限全量替换、name 不传不改
  const updated = await this.client.updatePlatformRole(roleId, {
    ompPermissions: ['OMP-2'],
    wmsPermissions: ['WMS-1'],
  });
  mustOk(updated, '角色改权');
  assert.equal((updated.body.data as any).name, name1, 'name 未传不得改名');
  const after = await this.client.getPlatformRole(roleId);
  mustOk(after, '改权后回读');
  const d1 = after.body.data as any;
  assert.ok(d1.ompPermissions.includes('OMP-2'), JSON.stringify(d1.ompPermissions));
  assert.ok(!d1.ompPermissions.includes('OMP-1'),
    `全量替换后旧 OMP-1 精确项应消失，实际 ${JSON.stringify(d1.ompPermissions)}`);
  assert.ok(d1.wmsPermissions.includes('WMS-1'), JSON.stringify(d1.wmsPermissions));

  // null 维不改：只传 name 改回本名放行，权限集保持
  const renameSelf = await this.client.updatePlatformRole(roleId, { name: name1 });
  mustOk(renameSelf, '改回本名应放行（排除自身）');
  const after2 = await this.client.getPlatformRole(roleId);
  mustOk(after2, '改名后回读');
  assert.ok((after2.body.data as any).ompPermissions.includes('OMP-2'),
    '未传权限维不得清空权限集');

  // 改名重名 409 / 空名 400 / 不存在 id 双 404
  const dup = await this.client.updatePlatformRole(roleId, { name: name2 });
  assert.equal(dup.status, 409, `改名重名应 409，原文 ${JSON.stringify(dup.body)}`);
  assert.equal((dup.body as any).code, 'DUPLICATE_CODE');
  const blank = await this.client.updatePlatformRole(roleId, { name: '  ' });
  assert.equal(blank.status, 400, `空名应 400，原文 ${JSON.stringify(blank.body)}`);
  const missingId = 999999999;
  const missGet = await this.client.getPlatformRole(missingId);
  assert.equal(missGet.status, 404, `不存在角色详情应 404，原文 ${JSON.stringify(missGet.body)}`);
  const missPost = await this.client.updatePlatformRole(missingId, { ompPermissions: [] });
  assert.equal(missPost.status, 404, `不存在角色更新应 404，原文 ${JSON.stringify(missPost.body)}`);

  // 审计：PLATFORM_ROLE_UPDATED 有记录、detail 只记计数不落权限集原文
  const audit = await this.client.listAuditLogs({
    action: 'PLATFORM_ROLE_UPDATED',
    targetId: roleId,
    size: 50,
  });
  mustOk(audit, '角色更新审计查询');
  const items = ((audit.body.data as any).items ?? []) as any[];
  assert.ok(items.length >= 1, `应有 PLATFORM_ROLE_UPDATED 审计，实际 ${JSON.stringify(items)}`);
  for (const it of items) {
    const detailText = JSON.stringify(it.detail ?? it);
    assert.ok(!detailText.includes('OMP-2') && !detailText.includes('WMS-1'),
      `审计 detail 不得落权限集原文，实际 ${detailText}`);
  }
});

Then('运费三列表语义正确', { timeout: 120000 }, async function (this: FleexWorld) {
  const schemeName1 = `R105美西分区-${RUN}`;
  const schemeName2 = `R105美东分区-${RUN}`;
  const s1 = await this.client.saveZoneScheme({
    name: schemeName1,
    country: 'US',
    rows: [{ zoneCode: 'Z2', matchType: 'RANGE', zipFrom: '90000', zipTo: '96199' }],
  });
  mustOk(s1, '建 R105 分区方案一');
  const schemeId1 = (s1.body.data as any).scheme.id as number;
  const s2 = await this.client.saveZoneScheme({
    name: schemeName2,
    country: 'US',
    rows: [{ zoneCode: 'Z8', matchType: 'RANGE', zipFrom: '10000', zipTo: '14999' }],
  });
  mustOk(s2, '建 R105 分区方案二');
  const schemeId2 = (s2.body.data as any).scheme.id as number;

  const templateName = `R105模板-${RUN}`;
  const tpl = await this.client.saveFreightTemplate({
    name: templateName,
    zoneSchemeId: schemeId1,
    method: 'BAND_TOTAL',
    unitSystem: 'KG',
    divisor: 5000,
    weightCarry: false,
  });
  mustOk(tpl, '建 R105 运费模板');
  const templateId = (tpl.body.data as any).id as number;

  const fuelName = `R105燃油表-${RUN}`;
  const fuel = await this.client.createFuelRateTable({
    sourceCode: `R105-${RUN}`,
    name: fuelName,
  });
  mustOk(fuel, '建 R105 燃油表');
  const fuelId = (fuel.body.data as any).id as number;
  mustOk(
    await this.client.appendFuelRateRow(fuelId, { periodFrom: '2026-12-01', ratePct: 12.5 }),
    '追加 R105 费率行',
  );

  const assertAsc = (rows: any[], what: string) => {
    const ids = rows.map((r) => r.id as number);
    const sorted = [...ids].sort((a, b) => a - b);
    assert.deepEqual(ids, sorted, `${what} 应 id 升序，实际 ${JSON.stringify(ids)}`);
    assert.equal(new Set(ids).size, ids.length, `${what} id 不得重复`);
  };

  const schemes = await this.client.listZoneSchemes();
  mustOk(schemes, '分区方案列表');
  const schemeRows = schemes.body.data as any[];
  assertAsc(schemeRows, '分区方案列表');
  const found1 = schemeRows.find((r) => r.id === schemeId1);
  const found2 = schemeRows.find((r) => r.id === schemeId2);
  assert.ok(found1 && found2, '三列表应含新建两方案');
  assert.equal(found1.name, schemeName1);
  assert.equal(found1.country, 'US');
  assert.equal(found2.name, schemeName2);
  assert.ok(schemeRows.indexOf(found1) < schemeRows.indexOf(found2), '新建方案序位应按 id 先后');

  const templates = await this.client.listFreightTemplates();
  mustOk(templates, '运费模板列表');
  const templateRows = templates.body.data as any[];
  assertAsc(templateRows, '运费模板列表');
  const foundTpl = templateRows.find((r) => r.id === templateId);
  assert.ok(foundTpl, '模板列表应含新建模板');
  assert.equal(foundTpl.name, templateName);
  assert.equal(foundTpl.zoneSchemeId, schemeId1);

  const fuels = await this.client.listFuelRateTables();
  mustOk(fuels, '燃油表列表');
  const fuelRows = fuels.body.data as any[];
  assertAsc(fuelRows, '燃油表列表');
  const foundFuel = fuelRows.find((r) => r.id === fuelId);
  assert.ok(foundFuel, '燃油表列表应含新建燃油表');
  assert.equal(foundFuel.name, fuelName);
  assert.equal(foundFuel.sourceCode, `R105-${RUN}`);
});

Then('逐产品库存行语义正确', { timeout: 120000 }, async function (this: FleexWorld) {
  const rowsOf = async (warehouseId?: number) => {
    const res = await this.client.omsProductStockRows(A, warehouseId);
    mustOk(res, '逐产品库存行');
    return res.body.data as any[];
  };
  const base = await rowsOf();
  assert.ok(base.length > 0, '种子账号逐产品行不得为空');
  for (const r of base) {
    assert.equal(r.totalQty, r.availableQty + r.lockedQty,
      `total=available+locked 不成立：${JSON.stringify(r)}`);
    for (const k of ['defectiveQty', 'defectiveAvailableQty', 'defectiveLockedQty', 'inTransitQty']) {
      assert.equal(typeof r[k], 'number', `行字段 ${k} 应为数字：${JSON.stringify(r)}`);
    }
    assert.ok('locationCode' in r, `行应含主库位字段：${JSON.stringify(r)}`);
  }
  const seedRow = base.find(
    (r) => r.productId === seed.PRODUCT_ID_SKU && r.warehouseId === WID,
  );
  assert.ok(seedRow, `种子产品应在种子仓出面，实际 ${JSON.stringify(base.map((r) => [r.productId, r.warehouseId, r.sku]))}`);
  assert.ok(seedRow.sku, '种子产品行应带 SKU');

  // 预报 7 件提交：在途相对基线恰 +7、total 不变；收尾取消
  const heavyBase = base.find(
    (r) => r.productId === seed.PRODUCT_ID_HEAVY && r.warehouseId === WID,
  );
  const baseTransit = heavyBase ? (heavyBase.inTransitQty as number) : 0;
  const baseTotal = heavyBase ? (heavyBase.totalQty as number) : 0;
  const created = await this.client.createInboundOrder(A, {
    customerId: CID,
    warehouseId: WID,
    arrivalType: 'CARTON',
    trackingNo: `R105-TRK-${RUN}`,
    lines: [{ productId: seed.PRODUCT_ID_HEAVY, forecastQty: 7 }],
  });
  mustOk(created, '建 R105 入库预报');
  const inboundId = (created.body.data as any).id as number;
  try {
    mustOk(await this.client.submitInboundOrder(A, inboundId), '提交 R105 入库预报');
    // 在途口径自 SUBMITTED 起计（backend §135 IN_TRANSIT_STATUSES），
    // OMS 提交落 PENDING_REVIEW，须运营审核推进后在途才出面。
    mustOk(await this.client.approveInbound(inboundId), '审核 R105 入库预报');
    const after = await rowsOf();
    const heavyAfter = after.find(
      (r) => r.productId === seed.PRODUCT_ID_HEAVY && r.warehouseId === WID,
    );
    assert.ok(heavyAfter, '预报产品行应出面（在途-only 亦出面）');
    assert.equal(heavyAfter.inTransitQty, baseTransit + 7,
      `在途应相对基线恰 +7：基线 ${baseTransit}，实际 ${heavyAfter.inTransitQty}`);
    assert.equal(heavyAfter.totalQty, baseTotal, '预报不得改变在库 total（不含在途口径）');
  } finally {
    const cancelled = await this.client.cancelInboundOrderOms(A, inboundId);
    mustOk(cancelled, '收尾取消 R105 入库预报');
  }

  // warehouseId 收窄：全属该仓且为全量子集；不存在仓回空集
  const narrowed = await rowsOf(WID);
  assert.ok(narrowed.length > 0, '种子仓收窄行不得为空');
  assert.ok(narrowed.every((r) => r.warehouseId === WID), '收窄行应全属种子仓');
  const baseKeys = new Set(base.map((r) => `${r.warehouseId}:${r.productId}`));
  assert.ok(
    narrowed.every((r) => baseKeys.has(`${r.warehouseId}:${r.productId}`)),
    '收窄行集应为全量行子集',
  );
  const empty = await rowsOf(999999999);
  assert.deepEqual(empty, [], '范围外/不存在仓应回空集不泄露');
});
