import { When, Then, Before, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { customerBalanceAmount, setCustomerBalanceAmount } from '../../../lib/db';
import type { FleexWorld } from '../support/world';
import { mustOk, feeDocOf } from './wp07.steps';

/**
 * 第 40 轮 · 换标工作记录链转化 step 定义（TC-WP07-013）。
 * 依据：backend/README §66 + 契约 WMS v1.0.20 / OMS v1.0.21。
 * 造景分工：种子仓场景的建品/建退件单复用 wp03 / wp03-disposition
 * 既有 step（world.returnId / returnLineId 落点）；计费场景的隔离仓 /
 * 方案 / 费用项 / 充值 / 产品 / 退件单复用 wp07 既有 step，换标与
 * 上架的拆分步骤在本文件走 api-client（wp07 既有组合 step 把清点与
 * 上架合并，无法在上架前插入换标作业）。断言口径：状态机与守卫
 * 逐字钉后端原文（§66 守卫表）；计费金额逐项钉 §66 后端单测同口径
 * 数值（处理费 6 / 二次换标费 3·计费量 6 / 贴换标费 2·计费量 4 /
 * 合计 11；0 件核销两换标费行缺席、合计 3），容忍度 0。
 * 清理：After 钩子把本场景未完成的换标记录推进至 COMPLETED（实际
 * 0 件）出清，避免未完成记录挡住任何后续上架路径。
 */
const seed = loadSeedEnv();
const A = seed.OMS_ACCOUNT;
const A2 = seed.OMS_ACCOUNT2;
const CID = seed.CUSTOMER_ID;
const WH = seed.WAREHOUSE_ID;

function lastRelabelId(world: FleexWorld): number {
  const id = world.r40RelabelIds[world.r40RelabelIds.length - 1];
  assert.ok(id, '应先建立换标作业');
  return id;
}

/** 到仓登记 → 清点正品 → 关闭清点（不上架；换标作业的前置态 COUNTED）。 */
async function countCurrentReturn(world: FleexWorld, goodQty: number) {
  assert.ok(world.returnId && world.returnLineId, '应先建退件单');
  mustOk(await world.client.registerReturnArrival(world.returnId), '登记到仓');
  mustOk(
    await world.client.countReturn(world.returnId, world.returnLineId, goodQty, 0),
    '清点',
  );
  mustOk(await world.client.closeReturnCounting(world.returnId, true), '关闭清点');
}

/** 建立一张换标作业并登记 id（成功路径）。 */
async function createRelabel(world: FleexWorld, plannedQty: number) {
  const res = await world.client.createRelabelWork({
    returnOrderId: world.returnId,
    returnLineId: world.returnLineId,
    plannedQty,
    newFnsku: 'R40-NEW-FNSKU',
    newFnskuBarcode: 'R40-NEW-BC',
  });
  mustOk(res, '建立换标作业');
  const data = res.body.data as any;
  world.r40RelabelIds.push(data.id as number);
  world.r40RelabelDetail = data;
  return data;
}

// ------------------------------------------------------------ 清点（拆分版）

When(
  '仓库登记本退件到仓并清点正品 {int} 件，关闭清点',
  async function (this: FleexWorld, qty: number) {
    await countCurrentReturn(this, qty);
  },
);

When(
  '仓库登记本退件到仓并清点正品 {int} 件，关闭清点（暂不上架）',
  async function (this: FleexWorld, qty: number) {
    await countCurrentReturn(this, qty);
  },
);

// ------------------------------------------------------------ 建单与状态机

When(
  '仓库为本退件行建立换标作业，计划 {int} 件',
  async function (this: FleexWorld, plannedQty: number) {
    await createRelabel(this, plannedQty);
  },
);

When(
  '尝试为本退件行建立换标作业，计划 {int} 件',
  async function (this: FleexWorld, plannedQty: number) {
    this.r40RelabelAttempt = await this.client.createRelabelWork({
      returnOrderId: this.returnId,
      returnLineId: this.returnLineId,
      plannedQty,
      newFnsku: 'R40-NEW-FNSKU',
      newFnskuBarcode: 'R40-NEW-BC',
    });
  },
);

Then('换标作业单号以 FRST 开头且状态为 PENDING', async function (this: FleexWorld) {
  const res = await this.client.relabelDetail(lastRelabelId(this));
  mustOk(res, '换标作业详情');
  const d = res.body.data as any;
  assert.ok(String(d.docNo).startsWith('FRST'), `单号应以 FRST 开头，实际 ${d.docNo}`);
  assert.equal(d.status, 'PENDING', `状态实际 ${d.status}`);
});

When('仓库开始处理本换标作业', async function (this: FleexWorld) {
  mustOk(await this.client.startRelabel(lastRelabelId(this)), '开始处理换标作业');
});

When('仓库确认本换标作业拣货', async function (this: FleexWorld) {
  mustOk(await this.client.pickRelabel(lastRelabelId(this)), '换标作业拣货确认');
});

When(
  '仓库完成本换标作业，实际 {int} 件',
  async function (this: FleexWorld, completedQty: number) {
    mustOk(await this.client.completeRelabel(lastRelabelId(this), completedQty), '完成换标作业');
  },
);

When(
  '尝试直接完成本换标作业，实际 {int} 件',
  async function (this: FleexWorld, completedQty: number) {
    this.r40RelabelAttempt = await this.client.completeRelabel(lastRelabelId(this), completedQty);
  },
);

When(
  '仓库为本退件行完成换标作业全程：计划 {int} 件、实际 {int} 件',
  async function (this: FleexWorld, plannedQty: number, completedQty: number) {
    const rec = await createRelabel(this, plannedQty);
    mustOk(await this.client.startRelabel(rec.id), '开始处理换标作业');
    mustOk(await this.client.pickRelabel(rec.id), '换标作业拣货确认');
    mustOk(await this.client.completeRelabel(rec.id, completedQty), '完成换标作业');
  },
);

Then('换标作业状态为 {string}', async function (this: FleexWorld, status: string) {
  const res = await this.client.relabelDetail(lastRelabelId(this));
  mustOk(res, '换标作业详情');
  assert.equal((res.body.data as any).status, status);
});

Then(
  '换标作业状态为 COMPLETED 且实际件数为 {int}',
  async function (this: FleexWorld, completedQty: number) {
    const res = await this.client.relabelDetail(lastRelabelId(this));
    mustOk(res, '换标作业详情');
    const d = res.body.data as any;
    assert.equal(d.status, 'COMPLETED');
    assert.equal(d.completedQty, completedQty, `实际件数实际 ${d.completedQty}`);
  },
);

Then(
  '种子仓换标队列页签 {string} 含本作业、页签 {string} 不含本作业',
  async function (this: FleexWorld, withStatus: string, withoutStatus: string) {
    const id = lastRelabelId(this);
    const withRes = await this.client.relabelQueue(WH, withStatus);
    mustOk(withRes, '换标队列（含）');
    assert.ok(
      (withRes.body.data as any[]).some((r) => r.id === id),
      `页签 ${withStatus} 应含本作业 ${id}`,
    );
    const withoutRes = await this.client.relabelQueue(WH, withoutStatus);
    mustOk(withoutRes, '换标队列（不含）');
    assert.ok(
      !(withoutRes.body.data as any[]).some((r) => r.id === id),
      `页签 ${withoutStatus} 不应含本作业 ${id}`,
    );
  },
);

Then(
  '按退件单回查换标作业恰 {int} 条且含本作业',
  async function (this: FleexWorld, count: number) {
    const res = await this.client.relabelByReturnOrder(this.returnId!);
    mustOk(res, '按退件单回查换标作业');
    const rows = res.body.data as any[];
    assert.equal(rows.length, count, `回查条数实际 ${rows.length}`);
    assert.ok(rows.some((r) => r.id === lastRelabelId(this)), '回查应含本作业');
  },
);

// ------------------------------------------------------------ 守卫断言

Then(
  '换标尝试被以 {int} 与错误码 {string} 拒绝，文案为 {string}',
  function (this: FleexWorld, status: number, code: string, message: string) {
    const att = this.r40RelabelAttempt;
    assert.ok(att, '应先有一次换标尝试');
    assert.equal(att.status, status, `HTTP 实际 ${att.status}：${JSON.stringify(att.body)}`);
    assert.equal((att.body as any).code, code, `错误码实际 ${(att.body as any).code}`);
    assert.equal((att.body as any).message, message, '文案应逐字一致');
  },
);

Then(
  '换标尝试被以 {int} 与错误码 {string} 拒绝',
  function (this: FleexWorld, status: number, code: string) {
    const att = this.r40RelabelAttempt;
    assert.ok(att, '应先有一次换标尝试');
    assert.equal(att.status, status, `HTTP 实际 ${att.status}：${JSON.stringify(att.body)}`);
    assert.equal((att.body as any).code, code, `错误码实际 ${(att.body as any).code}`);
  },
);

// ------------------------------------------------------------ 上架挡板

When('尝试处理本退件行正品上架至种子正品库位', async function (this: FleexWorld) {
  const loc = await this.client.seedPositiveLocationId();
  this.r40RelabelAttempt = await this.client.processReturnGood(
    this.returnId!,
    this.returnLineId!,
    loc,
  );
});

When('处理本退件行正品上架至种子正品库位', async function (this: FleexWorld) {
  const loc = await this.client.seedPositiveLocationId();
  this.r40RelabelAttempt = await this.client.processReturnGood(
    this.returnId!,
    this.returnLineId!,
    loc,
  );
});

Then('本退件行正品上架已放行', function (this: FleexWorld) {
  assert.equal(
    this.r40RelabelAttempt?.status,
    200,
    `上架应放行，实际 ${this.r40RelabelAttempt?.status}：${JSON.stringify(this.r40RelabelAttempt?.body)}`,
  );
});

When('处理本退件行正品上架至隔离仓库位', async function (this: FleexWorld) {
  mustOk(
    await this.client.processReturnGood(this.returnId!, this.returnLineId!, this.wp07LocationId!),
    '正品处理上架（隔离仓）',
  );
});

// ------------------------------------------------------------ OMS 只读面

Then('OMS 本人换标列表含本作业且 OMS 他人换标列表不含本作业', async function (this: FleexWorld) {
  const id = lastRelabelId(this);
  const mine = await this.client.omsRelabelRecords(A);
  mustOk(mine, 'OMS 本人换标列表');
  assert.ok(
    (mine.body.data as any[]).some((r) => r.id === id),
    `本人列表应含本作业 ${id}`,
  );
  const other = await this.client.omsRelabelRecords(A2);
  mustOk(other, 'OMS 他人换标列表');
  assert.ok(
    !(other.body.data as any[]).some((r) => r.id === id),
    `他人列表不应含本作业 ${id}`,
  );
});

Then('OMS 本人换标详情状态为 PENDING', async function (this: FleexWorld) {
  const res = await this.client.omsRelabelDetail(A, lastRelabelId(this));
  mustOk(res, 'OMS 本人换标详情');
  const d = res.body.data as any;
  assert.equal(d.status, 'PENDING');
  assert.equal(d.docNo, this.r40RelabelDetail?.docNo, 'OMS 详情单号应与 WMS 建单一致');
});

When('OMS 他人读取本换标作业详情', async function (this: FleexWorld) {
  this.r40RelabelAttempt = await this.client.omsRelabelDetail(A2, lastRelabelId(this));
});

Then('OMS 换标只读面写方法全数回 405', async function (this: FleexWorld) {
  const id = lastRelabelId(this);
  for (const [method, target] of [
    ['POST', undefined],
    ['PUT', id],
    ['DELETE', id],
  ] as const) {
    const res = await this.client.omsRelabelWrite(A, method, target);
    assert.equal(res.status, 405, `${method} ${target ?? '集合'} 应回 405，实际 ${res.status}`);
  }
});

// ------------------------------------------------------------ 计费事实断言

function lineForItem(doc: any, feeItemId: number) {
  return (doc.lines as any[]).find((l) => l.feeItemId === feeItemId && l.side === 'RECEIVABLE');
}

function traceMeasure(line: any): number {
  const m = String(line.calcTrace ?? '').match(/计费量=([0-9.]+)/);
  assert.ok(m, `计费痕迹应含计费量：${line.calcTrace}`);
  return Number(m[1]);
}

Then(
  '本退件单费用单含费用项 {string} 行，金额为 {string}，计费量为 {int}',
  async function (this: FleexWorld, item: string, amount: string, measure: number) {
    const doc = await feeDocOf(this, CID, 'RETURN', this.returnId!);
    const line = lineForItem(doc, this.wp07FeeItems[item]);
    assert.ok(line, `退件费用单应含费用项「${item}」应收行`);
    assert.equal(Number(line.amount), Number(amount), `「${item}」金额实际 ${line.amount}`);
    assert.equal(traceMeasure(line), measure, `「${item}」计费量实际 ${traceMeasure(line)}`);
  },
);

Then(
  '本退件单费用单无费用项 {string} 的应收行',
  async function (this: FleexWorld, item: string) {
    const doc = await feeDocOf(this, CID, 'RETURN', this.returnId!);
    assert.ok(
      !lineForItem(doc, this.wp07FeeItems[item]),
      `退件费用单不应含费用项「${item}」应收行（0 件核销不产生换标计费事实）`,
    );
  },
);

Then('本退件单费用单合计为 {string}', async function (this: FleexWorld, total: string) {
  const doc = await feeDocOf(this, CID, 'RETURN', this.returnId!);
  assert.equal(Number(doc.totalAmount), Number(total), `费用单合计实际 ${doc.totalAmount}`);
});

// ------------------------------------------------------------ 余额中性化夹具
// 本卷带 @r40balance 的场景（上架放行 / 计费两景）会真实变动演示客户
// USD 余额（充值 +1000、退件费用实扣），净变动会抬高余额基线、使下游
// TC-WP07-023 的余额预警穿越触发失真（第 40 轮首跑实证：023 断言
// 「未处理余额预警 1 条」实际 0 条）。与第 32 轮 @r32balance 同口径：
// Before 经 DbTool 快照余额原文、After 逐分还原，本卷对下游余额状态
// 零净影响。钩子经 DbTool 子进程（JVM 冷启动），显式 30 秒超时（与
// 第 34 轮钩子超时口径一致）。

Before({ tags: '@r40balance', timeout: 30_000 }, async function (this: FleexWorld) {
  const bal = await customerBalanceAmount(CID, 'USD');
  this.r40BalanceSnapshot = bal ?? undefined;
});

After({ tags: '@r40balance', timeout: 30_000 }, async function (this: FleexWorld) {
  if (this.r40BalanceSnapshot !== undefined) {
    await setCustomerBalanceAmount(CID, 'USD', this.r40BalanceSnapshot);
  }
});

// ------------------------------------------------------------ 清理

After({ tags: '@relabel-work', timeout: 60_000 }, async function (this: FleexWorld) {
  // 未完成的换标记录会挡住其退件行上架：一律推进至 COMPLETED（实际 0 件）出清。
  for (const id of this.r40RelabelIds) {
    try {
      const detail = await this.client.relabelDetail(id);
      let status = (detail.body.data as any)?.status as string;
      if (status === 'PENDING') {
        await this.client.startRelabel(id);
        status = 'TO_PICK';
      }
      if (status === 'TO_PICK') {
        await this.client.pickRelabel(id);
        status = 'PROCESSING';
      }
      if (status === 'PROCESSING') {
        await this.client.completeRelabel(id, 0);
      }
    } catch {
      // 清理尽力而为：单条失败不掩盖场景断言结果
    }
  }
});
