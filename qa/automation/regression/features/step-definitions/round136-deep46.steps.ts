import { Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { runSql } from '../../../lib/db';
import { loadSeedEnv } from '../../../lib/seed-env';
import type { FleexWorld } from '../support/world';
import { feeDocOf, mustOk } from './wp07.steps';

/**
 * 第 136 轮 · 深挖四十六轮黑盒（backend §166）：① 退货/异常包裹
 * 产品归属校验——他客户/幽灵产品此前可挂行落库，处置上架与计费
 * 归属错位；修复后建单期明示拒绝（他客户 VALIDATION_FAILED、
 * 幽灵 NOT_FOUND）且不落库，本客户产品与无客户归属现场件放行。
 * ② 退货空行/清点全零结束清点此前永久卡 COUNTED、费用单不生成；
 * 修复后直达 PROCESSED 并生成 RETURN 费用单。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toUpperCase();
let seq = 0;

async function countRows(sql: string): Promise<number> {
  const rows = (await runSql(sql)) as string[];
  const nums = rows.map((s) => s.trim()).filter((s) => /^\d+$/.test(s));
  return Number(nums.pop() ?? -1);
}

Then('退货异常包裹产品归属语义正确', { timeout: 180_000 }, async function (this: FleexWorld) {
  seq += 1;
  const tag = `${RUN}-${seq}`;
  // 他客户（客户二）产品造景：OMS 建品 + OMP 审核
  const sku = `R136-OTHER-${tag}`;
  const created = await this.client.createOmsProduct(seed.OMS_ACCOUNT2, seed.CUSTOMER2_ID, {
    sku,
    name: `R136 他客户产品 ${sku}`,
    lengthCm: 10, widthCm: 10, heightCm: 10, weightKg: 0.5,
  });
  mustOk(created, '建客户二产品');
  const otherProductId = Number(created.body.data.id);
  assert.equal(created.body.data.status, 'APPROVED', '全尺寸建品应直接 APPROVED');
  const locationId = await this.client.seedWarehouseLocationId();

  const returnBody = (trackingNo: string, productId: number) => ({
    type: 'BUYER',
    customerId: seed.CUSTOMER_ID,
    warehouseId: seed.WAREHOUSE_ID,
    trackingNo,
    fba: false,
    lines: [{ productId, forecastQty: 1 }],
  });

  // 退件行挂他客户产品 → 400 明示且不落库
  const trkOther = `R136-RET-OTHER-${tag}`;
  const resOther = await this.client.createReturnOrder(
    seed.OMS_ACCOUNT, returnBody(trkOther, otherProductId));
  assert.equal(resOther.status, 400, `他客户产品建退件应 400：${JSON.stringify(resOther.body)}`);
  assert.equal(resOther.body.code, 'VALIDATION_FAILED', '他客户产品错误码');
  assert.match(String(resOther.body.message), /不属于该客户/, '他客户产品明示文案');
  assert.equal(
    await countRows(
      `SELECT count(*) FROM in_return_order WHERE tenant_id=${seed.TENANT_ID} AND tracking_no='${trkOther}'`),
    0, '他客户产品退件不得落库');

  // 退件行挂幽灵产品 → 404 且不落库
  const trkGhost = `R136-RET-GHOST-${tag}`;
  const resGhost = await this.client.createReturnOrder(
    seed.OMS_ACCOUNT, returnBody(trkGhost, 999_999_999));
  assert.equal(resGhost.status, 404, `幽灵产品建退件应 404：${JSON.stringify(resGhost.body)}`);
  assert.equal(resGhost.body.code, 'NOT_FOUND', '幽灵产品错误码');
  assert.equal(
    await countRows(
      `SELECT count(*) FROM in_return_order WHERE tenant_id=${seed.TENANT_ID} AND tracking_no='${trkGhost}'`),
    0, '幽灵产品退件不得落库');

  // 异常件挂他客户产品（客户一）→ 400；挂幽灵产品 → 404
  const parcelBody = (trackingNo: string, customerId: number | undefined, productId: number) => ({
    warehouseId: seed.WAREHOUSE_ID,
    type: 'DAMAGED',
    trackingNo,
    ...(customerId !== undefined ? { customerId } : {}),
    productId,
    qty: 1,
    locationId,
    remark: 'R136 归属核验',
  });
  const resParcelOther = await this.client.registerExceptionParcel(
    parcelBody(`R136-EXC-OTHER-${tag}`, seed.CUSTOMER_ID, otherProductId));
  assert.equal(resParcelOther.status, 400,
    `他客户产品登记异常件应 400：${JSON.stringify(resParcelOther.body)}`);
  assert.equal(resParcelOther.body.code, 'VALIDATION_FAILED', '异常件他客户产品错误码');
  const resParcelGhost = await this.client.registerExceptionParcel(
    parcelBody(`R136-EXC-GHOST-${tag}`, seed.CUSTOMER_ID, 999_999_999));
  assert.equal(resParcelGhost.status, 404,
    `幽灵产品登记异常件应 404：${JSON.stringify(resParcelGhost.body)}`);
  assert.equal(resParcelGhost.body.code, 'NOT_FOUND', '异常件幽灵产品错误码');

  // 对照一：无客户归属现场件挂产品只验存在 → 放行
  mustOk(await this.client.registerExceptionParcel(
    parcelBody(`R136-EXC-NOCUST-${tag}`, undefined, otherProductId)),
  '无客户现场件挂产品放行');
  // 对照二：本客户产品建退件放行
  const ok = await this.client.createReturnOrder(
    seed.OMS_ACCOUNT, returnBody(`R136-RET-OK-${tag}`, seed.PRODUCT_ID_SKU));
  mustOk(ok, '本客户产品建退件放行');
  assert.equal(ok.body.data.status, 'FORECAST', '本客户退件初始状态');
});

Then('空行零清点退货完成语义正确', { timeout: 180_000 }, async function (this: FleexWorld) {
  seq += 1;
  const tag = `${RUN}-${seq}`;
  const cases = [
    { label: '空行', lines: [] as unknown[] },
    { label: '零清点', lines: [{ productId: seed.PRODUCT_ID_SKU, forecastQty: 3 }] },
  ];
  for (const c of cases) {
    const created = await this.client.createReturnOrder(seed.OMS_ACCOUNT, {
      type: 'BUYER',
      customerId: seed.CUSTOMER_ID,
      warehouseId: seed.WAREHOUSE_ID,
      trackingNo: `R136-${c.label === '空行' ? 'EMPTY' : 'ZERO'}-${tag}`,
      fba: false,
      lines: c.lines,
    });
    mustOk(created, `建${c.label}退件`);
    const id = Number(created.body.data.id);
    const docNo = String(created.body.data.docNo);
    mustOk(await this.client.registerReturnArrival(id), `${c.label}退件登记到仓`);
    const closed = await this.client.closeReturnCounting(id, true);
    mustOk(closed, `${c.label}退件结束清点`);
    assert.equal(closed.body.data.status, 'PROCESSED',
      `${c.label}退件结束清点应直达 PROCESSED，不得卡 COUNTED`);
    // 费用单生成（RETURN 来源恰 1 张，feeDocOf 内断言）
    const doc = await feeDocOf(this, seed.CUSTOMER_ID, 'RETURN', id);
    assert.equal(doc.sourceRef ?? docNo, docNo, `${c.label}退件费用单来源单号`);
  }
});
