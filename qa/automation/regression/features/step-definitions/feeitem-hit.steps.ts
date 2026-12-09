import { When, Then, Before, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import type { FleexWorld } from '../support/world';
import { loadSeedEnv } from '../../../lib/seed-env';
import { customerBalanceAmount, setCustomerBalanceAmount } from '../../../lib/db';
import { feeDocOf, mustOk } from './wp07.steps';

/**
 * 费用项计费命中卷 step 定义（第 32 轮，feeitem-billing-hit.feature）。
 *
 * 与 wp07.steps 的分工：费用项构造（rules 载荷）、方案、挂载、产品、
 * 入库造数与费用单存在性断言全部复用 wp07 既有 step；本文件只补三件
 * wp07 没有的能力——
 * ① 指定渠道代码的出库完成链（wp07 的完成链渠道恒 USPS/自有面单，
 *    CHANNEL_CODE 条件需要任意渠道代码的真实单据事实）；
 * ② 费用项条件整体替换（PUT 全量体 + v1.0.18 回读面逐字段断言，
 *    替换后计费按新条件求值由场景后续单据断言）；
 * ③ 费用单行金额断言（金额 = 场景自设分档单价 × 计费量，推导见
 *    feature 文件头注；wp07 卷按其文件头注只断结构，本卷专验金额）。
 * 另带 @r32balance 余额中性化钩子（Before 快照 / After 还原，夹具
 * 登记见 lib/db.ts 第 32 轮组与 feature 文件头注）。
 */
const seed = loadSeedEnv();
const A = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;

// ------------------------------------------------------------ 余额中性化钩子
// 本卷场景真实计费会压低演示客户可下单金额、挤压后续卷的试算覆盖
// 前提（实证与处置见 feature 文件头注与 lib/db.ts 第 32 轮夹具注记）：
// 每场景 Before 快照 USD 余额、After 逐分还原，本卷对下游余额零净
// 影响。仅对带 @r32balance 标签的本卷场景生效，其他卷场景不触发。

// 超时口径（第 34 轮基础设施修正）：两钩子均经 DbTool 子进程（JVM
// 冷启动 + 单文件源码编译）访问数据库，runSql 本身允许 60 秒；钩子
// 若停留在 Cucumber 默认 5 秒，高负载下 JVM 冷启动即超时（第 34 轮
// 两次 run-all 收尾门均红于 Before 钩子同一位置，本卷场景本体未跑）。
// 与 warning.steps.ts 对 DbTool 类 step 给 30~60 秒显式超时的既有
// 惯例对齐，两钩子显式 30 秒；快照/还原语义与断言一字未动。
Before({ tags: '@r32balance', timeout: 30_000 }, async function (this: FleexWorld) {
  const bal = await customerBalanceAmount(CID, 'USD');
  this.r32BalanceSnapshot = bal ?? undefined;
});

After({ tags: '@r32balance', timeout: 30_000 }, async function (this: FleexWorld) {
  if (this.r32BalanceSnapshot !== undefined) {
    await setCustomerBalanceAmount(CID, 'USD', this.r32BalanceSnapshot);
  }
});

// ------------------------------------------------------------ ① 渠道出库链

async function outboundCompleteWithChannel(
  world: FleexWorld,
  sku: string,
  qty: number,
  channelCode: string,
) {
  const pid = world.wp07Products[sku];
  const dims = world.wp07Dims[sku];
  const created = await world.client.createOutboundOrderBody(A, {
    ...world.client.outboundOrderBody(CID, pid, qty),
    warehouseId: world.wp07WarehouseId!,
    channelCode,
    channelType: 'WAREHOUSE_LABEL',
  });
  mustOk(created, `建出库单（渠道 ${channelCode}）`);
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
      {
        weightKg: dims.weightKg * qty,
        lengthCm: dims.lengthCm,
        widthCm: dims.widthCm,
        heightCm: dims.heightCm,
      },
    ]),
    '打包',
  );
  mustOk(await world.client.completeOutbound(oid), '完成出库');
  return oid;
}

When(
  '演示客户在隔离仓以渠道代码 {string} 完成产品 {string} 出库单 {int} 件',
  async function (this: FleexWorld, channelCode: string, sku: string, qty: number) {
    await outboundCompleteWithChannel(this, sku, qty, channelCode);
  },
);

// ------------------------------------------------------------ ② 条件整体替换

function parseConditionSpec(spec: string) {
  const seg = spec.trim().split(/\s+/);
  assert.equal(seg.length, 3, `条件写法应为「字段 算子 值」：${spec}`);
  return { field: seg[0], operator: seg[1], value: seg[2] };
}

When(
  '运营把费用项 {string} 的条件替换为 {string}',
  async function (this: FleexWorld, name: string, spec: string) {
    const id = this.wp07FeeItems[name];
    assert.ok(id, `费用项「${name}」应先创建`);
    const stored = this.wp07FeeItemBodies[name];
    assert.ok(stored, `费用项「${name}」应有保存载荷留存`);
    const expected = parseConditionSpec(spec);
    const rules = (stored.rules as any[]).map((r, i) =>
      i === 0 ? { ...r, conditions: [expected] } : r,
    );
    const body = { ...stored, rules };
    const res = await this.client.updateFeeItem(id, body);
    mustOk(res, `整体替换费用项「${name}」条件`);
    this.wp07FeeItemBodies[name] = body;
    // v1.0.18 回读面断言：读回的条件逐字段与替换目标一致（编辑无损）。
    const got = await this.client.getFeeItem(id);
    mustOk(got, `回读费用项「${name}」`);
    const readRules = (got.body.data as any).rules as any[];
    assert.ok(Array.isArray(readRules) && readRules.length >= 1, '回读 rules 应非空');
    const readConds = (readRules[0].conditions ?? []).map((c: any) => ({
      field: c.field,
      operator: c.operator,
      value: c.value,
    }));
    assert.deepEqual(
      readConds,
      [expected],
      `回读条件应与替换目标逐字段一致，实际：${JSON.stringify(readConds)}`,
    );
  },
);

// ------------------------------------------------------------ ③ 行金额断言

function assertLineAmount(doc: any, feeItemId: number, itemName: string, expected: number) {
  const lines = (doc.lines as any[]).filter(
    (l) => l.feeItemId === feeItemId && l.side === 'RECEIVABLE',
  );
  assert.equal(
    lines.length,
    1,
    `费用项「${itemName}」应收行应恰 1 行，实际 ${lines.length} 行：${JSON.stringify((doc.lines as any[]).map((l) => l.feeItemName))}`,
  );
  const actual = Number(lines[0].amount);
  assert.ok(
    Math.abs(actual - expected) < 1e-9,
    `费用项「${itemName}」行金额应为 ${expected}（场景自设单价×计费量），实际 ${lines[0].amount}`,
  );
}

Then(
  '最近出库单费用单中费用项 {string} 行金额为 {float}',
  async function (this: FleexWorld, item: string, expected: number) {
    const oid = this.wp07OrderIds[this.wp07OrderIds.length - 1];
    assert.ok(oid, '应先完成出库单');
    const doc = await feeDocOf(this, CID, 'OUTBOUND', oid);
    assertLineAmount(doc, this.wp07FeeItems[item], item, expected);
  },
);

Then(
  '最近入库单费用单中费用项 {string} 行金额为 {float}',
  async function (this: FleexWorld, item: string, expected: number) {
    const iid = this.wp07InboundIds[this.wp07InboundIds.length - 1];
    assert.ok(iid, '应先完成入库单');
    const doc = await feeDocOf(this, CID, 'INBOUND', iid);
    assertLineAmount(doc, this.wp07FeeItems[item], item, expected);
  },
);
