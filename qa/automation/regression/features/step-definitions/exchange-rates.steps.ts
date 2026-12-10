import { When, Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import type { FleexWorld } from '../support/world';

/**
 * 第 38 轮 · TC-WP01-014 汇率腿转化 step 定义。
 * 依据：契约 OMP v1.0.20 + backend/README §62（汇率管理 REST 面：
 * 列表搜索 / POST 维护 upsert / DELETE 删除 / 操作日志）+
 * frontend/README §38（页面抽验 12 项）。品牌腿随 D0011 关闭、公告腿
 * 随 P0010 待批，均不在本卷。
 * 断言口径：种子不建汇率、本卷为唯一触碰汇率面的卷，列表断言可钉
 * 本场景币对全集；操作日志以 targetId 圈定本场景汇率逐条计数。
 * 清理：@exchange-rates After 钩子逐条 DELETE 本场景所建汇率
 * （物理删除，幂等容错），回租户汇率表基线。无 DbTool 夹具。
 */
const LONG_MS = 90_000;

/** 维护一条汇率并断言 200，登记 id 供清理与后续断言。 */
async function saveRate(world: FleexWorld, from: string, to: string, rate: number) {
  const res = await world.client.saveExchangeRate({ fromCurrency: from, toCurrency: to, rate });
  assert.equal(res.status, 200, `维护汇率 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.code, '0');
  const view = res.body.data as any;
  if (!world.r38FxIds.includes(view.id)) world.r38FxIds.push(view.id);
  world.r38FxSaved = view;
  return view;
}

/** 全量列表（断言 200 后回 data 数组）。 */
async function listAll(world: FleexWorld) {
  const res = await world.client.listExchangeRates();
  assert.equal(res.status, 200, `汇率列表 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  return res.body.data as any[];
}

/** 操作日志中某汇率某动作的留痕条目（以 targetId 圈定本场景汇率）。 */
async function logsFor(world: FleexWorld, rateId: number, action: string) {
  const res = await world.client.exchangeRateOperationLogs({ size: 200 });
  assert.equal(res.status, 200, `汇率操作日志 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  const items = (res.body.data.items as any[]) ?? [];
  return items.filter((i) => String(i.targetId) === String(rateId) && i.action === action);
}

When(
  '维护汇率 {string} -> {string} = {float}',
  { timeout: LONG_MS },
  async function (this: FleexWorld, from: string, to: string, rate: number) {
    const view = await saveRate(this, from, to, rate);
    this.r38FxId = view.id;
  },
);

When(
  '同币对再维护汇率 {string} -> {string} = {float}',
  async function (this: FleexWorld, from: string, to: string, rate: number) {
    await saveRate(this, from, to, rate);
  },
);

Then(
  '汇率保存回读：币对 {string} -> {string}、汇率 {float}、创建与更新时间留痕齐备',
  function (this: FleexWorld, from: string, to: string, rate: number) {
    const v = this.r38FxSaved;
    assert.ok(v, '应先维护汇率');
    assert.equal(v.fromCurrency, from);
    assert.equal(v.toCurrency, to);
    assert.equal(Number(v.rate), rate, `汇率应为 ${rate}，实际 ${v.rate}`);
    assert.ok(v.createdAt, 'createdAt 留痕应存在');
    assert.ok(v.updatedAt, 'updatedAt（上次更新时间）留痕应存在');
  },
);

Then('汇率列表全量恰含本场景两币对', async function (this: FleexWorld) {
  const all = await listAll(this);
  const mine = all.filter((r) => this.r38FxIds.includes(r.id));
  assert.equal(mine.length, 2, `本场景两币对应齐备，实际列表 ${JSON.stringify(all)}`);
  const pairs = mine.map((r) => `${r.fromCurrency}->${r.toCurrency}`).sort();
  assert.deepEqual(pairs, ['PLN->CZK', 'SEK->NOK']);
});

Then(
  '以 keyword {string} 搜索汇率恰命中 {string} -> {string} 一条',
  async function (this: FleexWorld, keyword: string, from: string, to: string) {
    const res = await this.client.listExchangeRates(keyword);
    assert.equal(res.status, 200, `汇率搜索 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    const hits = res.body.data as any[];
    assert.equal(hits.length, 1, `keyword=${keyword} 应恰命中一条，实际 ${JSON.stringify(hits)}`);
    assert.equal(hits[0].fromCurrency, from);
    assert.equal(hits[0].toCurrency, to);
  },
);

Then('以 keyword {string} 搜索汇率为空', async function (this: FleexWorld, keyword: string) {
  const res = await this.client.listExchangeRates(keyword);
  assert.equal(res.status, 200, `汇率搜索 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal((res.body.data as any[]).length, 0);
});

Then(
  '再维护回读 id 与首次一致、汇率 {float}、列表中该币对恒 1 条',
  async function (this: FleexWorld, rate: number) {
    const v = this.r38FxSaved;
    assert.ok(v && this.r38FxId, '应先两次维护同一币对');
    assert.equal(v.id, this.r38FxId, '同币对再维护应原地更新（id 不变）');
    assert.equal(Number(v.rate), rate);
    const all = await listAll(this);
    const pair = all.filter((r) => r.fromCurrency === 'SEK' && r.toCurrency === 'NOK');
    assert.equal(pair.length, 1, `同币对列表恒 1 条，实际 ${pair.length}`);
    assert.equal(pair[0].id, this.r38FxId);
  },
);

Then(
  '汇率操作日志中该汇率的 {string} 留痕恰 {int} 条且操作人 {string}',
  async function (this: FleexWorld, action: string, count: number, actor: string) {
    assert.ok(this.r38FxId, '应先维护汇率');
    const logs = await logsFor(this, this.r38FxId!, action);
    assert.equal(logs.length, count, `${action} 留痕应恰 ${count} 条，实际 ${logs.length}`);
    for (const log of logs) assert.equal(log.actorAccount, actor);
  },
);

Then(
  '汇率操作日志中该汇率的 {string} 留痕恰 {int} 条',
  async function (this: FleexWorld, action: string, count: number) {
    assert.ok(this.r38FxId, '应先维护汇率');
    const logs = await logsFor(this, this.r38FxId!, action);
    assert.equal(logs.length, count, `${action} 留痕应恰 ${count} 条，实际 ${logs.length}`);
  },
);

// ---------------------------------------------------------- 校验尝试腿
When('尝试维护汇率：源币种为空', async function (this: FleexWorld) {
  this.r38FxAttempt = await this.client.saveExchangeRate({ fromCurrency: '', toCurrency: 'NOK', rate: 1.5 });
});

When('尝试维护汇率：目标币种为空', async function (this: FleexWorld) {
  this.r38FxAttempt = await this.client.saveExchangeRate({ fromCurrency: 'SEK', toCurrency: '', rate: 1.5 });
});

When('尝试维护汇率：汇率为空', async function (this: FleexWorld) {
  this.r38FxAttempt = await this.client.saveExchangeRate({ fromCurrency: 'SEK', toCurrency: 'NOK', rate: null });
});

When('尝试维护汇率：汇率为 {float}', async function (this: FleexWorld, rate: number) {
  this.r38FxAttempt = await this.client.saveExchangeRate({ fromCurrency: 'SEK', toCurrency: 'NOK', rate });
});

When('尝试维护汇率：源币种与目标币种相同', async function (this: FleexWorld) {
  this.r38FxAttempt = await this.client.saveExchangeRate({ fromCurrency: 'SEK', toCurrency: 'SEK', rate: 1.5 });
});

Then(
  '汇率尝试被以 {int} 与错误码 {string} 拒绝且文案含 {string}',
  function (this: FleexWorld, status: number, code: string, text: string) {
    const r = this.r38FxAttempt;
    assert.ok(r, '应先执行汇率尝试动作');
    assert.equal(r.status, status, `HTTP 应为 ${status}，实际 ${r.status}：${JSON.stringify(r.body)}`);
    assert.equal(r.body.code, code);
    assert.ok(
      String(r.body.message).includes(text),
      `文案应含「${text}」，实际「${r.body.message}」`,
    );
  },
);

Then(
  '汇率尝试被以 {int} 拒绝且文案含 {string}',
  function (this: FleexWorld, status: number, text: string) {
    const r = this.r38FxAttempt;
    assert.ok(r, '应先执行汇率尝试动作');
    assert.equal(r.status, status, `HTTP 应为 ${status}，实际 ${r.status}：${JSON.stringify(r.body)}`);
    assert.ok(
      String(r.body.message).includes(text),
      `文案应含「${text}」，实际「${r.body.message}」`,
    );
  },
);

// ---------------------------------------------------------- 删除腿
When('删除本场景汇率', async function (this: FleexWorld) {
  assert.ok(this.r38FxId, '应先维护汇率');
  const res = await this.client.deleteExchangeRate(this.r38FxId!);
  assert.equal(res.status, 200, `删除汇率 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

Then('汇率列表不再含该币对', async function (this: FleexWorld) {
  const all = await listAll(this);
  assert.ok(
    !all.some((r) => r.id === this.r38FxId),
    `删除后列表不应再含 id=${this.r38FxId}，实际 ${JSON.stringify(all)}`,
  );
  // 已删除的 id 从清理清单移除（After 钩子不再重复删）
  this.r38FxIds = this.r38FxIds.filter((id) => id !== this.r38FxId);
});

When('尝试再次删除同一汇率', async function (this: FleexWorld) {
  assert.ok(this.r38FxId, '应先维护并删除汇率');
  this.r38FxAttempt = await this.client.deleteExchangeRate(this.r38FxId!);
});

When('尝试删除不存在的汇率 {int}', async function (this: FleexWorld, id: number) {
  this.r38FxAttempt = await this.client.deleteExchangeRate(id);
});

// ---------------------------------------------------------- 清理钩子
After({ tags: '@exchange-rates', timeout: LONG_MS }, async function (this: FleexWorld) {
  for (const id of this.r38FxIds) {
    await this.client.deleteExchangeRate(id).catch(() => undefined);
  }
  this.r38FxIds = [];
});
