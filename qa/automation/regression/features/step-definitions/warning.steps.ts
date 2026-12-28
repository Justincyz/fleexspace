import { Given, When, Then, After, AfterAll } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { FleexWorld } from '../support/world';
import { loadSeedEnv } from '../../../lib/seed-env';
import {
  startWebhookStub,
  stopWebhookStub,
  stubRequestsTo,
  clearStubRequests,
  webhookStubUrl,
} from '../../../lib/webhook-stub';
import {
  backdateDocUpdatedAt,
  backdateWarningRuleLastPush,
  insertWaveFixtures,
  deleteWaveFixtures,
} from '../../../lib/db';

/**
 * 预警模块卷 step 定义（第 30 轮转化；第 31 轮补转追加于文件末节）。
 * 依据与夹具登记见 features/warning-module.feature 头部。全部断言走
 * REST 回读；DbTool 仅用于 feature 头部登记的三支夹具（回拨
 * updated_at / last_push_at、直落波次行）。消息断言一律按本场景
 * 规则/单据过滤 + 相对计数，不钉全局队列长度。
 */

const seed = loadSeedEnv();
const A = seed.OMS_ACCOUNT;
const CID = seed.CUSTOMER_ID;
const WH = seed.WAREHOUSE_ID;
const EMPLOYEE_ACCOUNT = 'qaauto';
const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms));

/** 条件串解析："CODE" 或 "CODE:小时"，逗号分隔多条件。 */
function parseConditions(text: string) {
  return text.split(',').map((part) => {
    const [code, hours] = part.trim().split(':');
    return hours ? { code, thresholdHours: Number(hours) } : { code };
  });
}

async function createRule(
  world: FleexWorld,
  name: string,
  body: Record<string, unknown>,
): Promise<any> {
  const res = await world.client.createWarningRule(body);
  assert.equal(res.status, 200, `建预警规则 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  const rule = res.body.data as any;
  world.warnRuleIds.push(rule.id);
  world.warnRules[name] = rule.id;
  world.warnLastRule = rule;
  return rule;
}

async function messagesWhere(world: FleexWorld, params: Record<string, string | number>) {
  const res = await world.client.listWarningMessages(params);
  assert.equal(res.status, 200, `预警消息查询 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  return res.body.data as any[];
}

/** 轮询等待满足谓词的消息出现（扫描周期/异步推送均走此口径）。 */
async function waitMessages(
  world: FleexWorld,
  params: Record<string, string | number>,
  predicate: (msgs: any[]) => boolean,
  timeoutMs: number,
  label: string,
): Promise<any[]> {
  const deadline = Date.now() + timeoutMs;
  let last: any[] = [];
  while (Date.now() < deadline) {
    last = await messagesWhere(world, params);
    if (predicate(last)) return last;
    await sleep(1000);
  }
  assert.fail(`等待超时（${label}）：最近一次查询结果 ${JSON.stringify(last).slice(0, 400)}`);
}

/** 等待一个扫描周期（调度 cron 在 run-all 口径下 ≤10s，留足余量）。 */
async function waitScanCycle() {
  await sleep(13_000);
}

// ---------------------------------------------------------- 清理钩子

/** 假端点 HTTPS 服务会持有事件循环：全卷结束必须停，否则 cucumber 进程不退出。 */
AfterAll(async function () {
  await stopWebhookStub();
});

// 超时放宽（第 37 轮基础设施修正，与第 34 轮 @r32balance 钩子同口径）：
// deleteWaveFixtures 经 DbTool 子进程（JVM 冷启动 + 单文件源码编译，
// runSql 本身允许 60 秒），钩子停留在 Cucumber 默认 5 秒时高负载下必
// 超时（第 37 轮收尾门实证：场景本体全过、After 钩子 5 秒超时判红）。
// 清理语义与全部断言一字未动，不构成降标。
After({ timeout: 60_000 }, async function (this: FleexWorld) {
  await deleteWaveFixtures(this.warnWaveFixtures).catch(() => undefined);
  for (const id of this.warnRuleIds) {
    await this.client.deleteWarningRule(id).catch(() => undefined);
  }
});

Given('假端点记录已清空', async function (this: FleexWorld) {
  await startWebhookStub();
  clearStubRequests();
});

// ---------------------------------------------------------- 规则创建

When(
  '创建系统提示预警规则 {string}，条件 {string}',
  async function (this: FleexWorld, name: string, conditions: string) {
    await createRule(this, name, {
      name,
      remindType: 'SYSTEM_NOTICE',
      conditions: parseConditions(conditions),
    });
  },
);

When(
  '创建系统提示预警规则 {string}，条件 {string}，创建后停用',
  async function (this: FleexWorld, name: string, conditions: string) {
    const rule = await createRule(this, name, {
      name,
      remindType: 'SYSTEM_NOTICE',
      conditions: parseConditions(conditions),
    });
    const off = await this.client.setWarningRuleEnabled(rule.id, false);
    assert.equal(off.status, 200, `停用规则 HTTP ${off.status}`);
  },
);

When(
  '创建 webhook 预警规则 {string}，路径 {string}，条件 {string}',
  async function (this: FleexWorld, name: string, hookPath: string, conditions: string) {
    await startWebhookStub();
    await createRule(this, name, {
      name,
      remindType: 'WECOM_WEBHOOK',
      remindTarget: webhookStubUrl(hookPath),
      conditions: parseConditions(conditions),
    });
  },
);

When(
  '创建 webhook 预警规则（长名），路径 {string}，条件 {string}',
  async function (this: FleexWorld, hookPath: string, conditions: string) {
    await startWebhookStub();
    // 规则名取满 128 字符（契约 maxLength）：聚合摘要逐行含规则名，
    // 十余条消息即可越过 4096 字节上限，专供截断场景。
    const name = `截断${'规'.repeat(125)}`;
    await createRule(this, name, {
      name,
      remindType: 'WECOM_WEBHOOK',
      remindTarget: webhookStubUrl(hookPath),
      conditions: parseConditions(conditions),
    });
  },
);

// ---------------------------------------------------------- 校验原文

const VALIDATION_CASES: Record<string, Record<string, unknown>> = {
  名称为空: { name: ' ', remindType: 'SYSTEM_NOTICE', conditions: [{ code: 'INBOUND_DISCREPANCY' }] },
  // 第 31 轮 O-30-02 复核腿：请求体整体缺 name 字段（与空白同口径回中文文案）。
  名称缺失: { remindType: 'SYSTEM_NOTICE', conditions: [{ code: 'INBOUND_DISCREPANCY' }] },
  提醒方式为空: { name: '校验规则', conditions: [{ code: 'INBOUND_DISCREPANCY' }] },
  条件为空: { name: '校验规则', remindType: 'SYSTEM_NOTICE', conditions: [] },
  条件重复: {
    name: '校验规则',
    remindType: 'SYSTEM_NOTICE',
    conditions: [{ code: 'INBOUND_DISCREPANCY' }, { code: 'INBOUND_DISCREPANCY' }],
  },
  阈值型无阈值: {
    name: '校验规则',
    remindType: 'SYSTEM_NOTICE',
    conditions: [{ code: 'INBOUND_PUTAWAY_TIMEOUT' }],
  },
  阈值型零阈值: {
    name: '校验规则',
    remindType: 'SYSTEM_NOTICE',
    conditions: [{ code: 'INBOUND_PUTAWAY_TIMEOUT', thresholdHours: 0 }],
  },
  事件型带阈值: {
    name: '校验规则',
    remindType: 'SYSTEM_NOTICE',
    conditions: [{ code: 'INBOUND_DISCREPANCY', thresholdHours: 3 }],
  },
  群推送无地址: {
    name: '校验规则',
    remindType: 'WECOM_WEBHOOK',
    conditions: [{ code: 'INBOUND_DAMAGE' }],
  },
  '群推送 http 地址': {
    name: '校验规则',
    remindType: 'WECOM_WEBHOOK',
    remindTarget: 'http://localhost:18443/ok?key=x',
    conditions: [{ code: 'INBOUND_DAMAGE' }],
  },
};

When('尝试创建预警规则（情形 {string}）', async function (this: FleexWorld, key: string) {
  const body = VALIDATION_CASES[key];
  assert.ok(body, `未知校验情形 ${key}`);
  this.warnAttempt = await this.client.createWarningRule(body);
});

Then('规则创建被拒，原文含 {string}', async function (this: FleexWorld, text: string) {
  const res = this.warnAttempt!;
  assert.equal(res.status, 400, `期望 400，实际 ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.code, 'VALIDATION_FAILED');
  assert.ok(
    (res.body.message ?? '').includes(text),
    `期望原文含「${text}」，实际「${res.body.message}」`,
  );
});

Then(
  '规则创建被拒，原文含 {string} 且不含 {string}',
  async function (this: FleexWorld, text: string, absent: string) {
    const res = this.warnAttempt!;
    assert.equal(res.status, 400, `期望 400，实际 ${res.status}：${JSON.stringify(res.body)}`);
    assert.equal(res.body.code, 'VALIDATION_FAILED');
    assert.ok(
      (res.body.message ?? '').includes(text),
      `期望原文含「${text}」，实际「${res.body.message}」`,
    );
    assert.ok(
      !(res.body.message ?? '').includes(absent),
      `期望原文不含「${absent}」，实际「${res.body.message}」`,
    );
  },
);

Then('规则更新被拒，原文含 {string}', async function (this: FleexWorld, text: string) {
  const res = this.warnAttempt!;
  assert.equal(res.status, 400, `期望 400，实际 ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.code, 'VALIDATION_FAILED');
  assert.ok(
    (res.body.message ?? '').includes(text),
    `期望原文含「${text}」，实际「${res.body.message}」`,
  );
});

// ---------------------------------------------------------- 掩码与更新语义

Then(
  '规则视图掩码为固定值且长度与原文一致，响应不含明文 key',
  async function (this: FleexWorld) {
    const rule = this.warnLastRule;
    assert.equal(rule.remindTargetPresent, true);
    assert.equal(rule.remindTargetMasked, '********');
    assert.equal(rule.remindTargetLength, webhookStubUrl('/ok').length);
    assert.ok(
      !JSON.stringify(rule).includes('qa30-stub-key'),
      '规则视图不得含 webhook 明文 key',
    );
    const list = await this.client.listWarningRules();
    assert.ok(!JSON.stringify(list.body).includes('qa30-stub-key'), '规则列表不得含明文 key');
  },
);

When('更新该规则但不提供 webhook 地址', async function (this: FleexWorld) {
  const rule = this.warnLastRule;
  const res = await this.client.updateWarningRule(rule.id, {
    name: rule.name,
    remindType: 'WECOM_WEBHOOK',
    conditions: rule.conditions,
  });
  assert.equal(res.status, 200, `更新规则 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.warnLastRule = res.body.data;
});

Then('规则地址长度保持不变', async function (this: FleexWorld) {
  assert.equal(this.warnLastRule.remindTargetLength, webhookStubUrl('/ok').length);
});

When('尝试更新该规则并把 webhook 地址置空', async function (this: FleexWorld) {
  const rule = this.warnLastRule;
  this.warnAttempt = await this.client.updateWarningRule(rule.id, {
    name: rule.name,
    remindType: 'WECOM_WEBHOOK',
    remindTarget: '',
    conditions: rule.conditions,
  });
});

When('更新该规则并换新 webhook 地址 {string}', async function (this: FleexWorld, hookPath: string) {
  const rule = this.warnLastRule;
  const res = await this.client.updateWarningRule(rule.id, {
    name: rule.name,
    remindType: 'WECOM_WEBHOOK',
    remindTarget: webhookStubUrl(hookPath),
    conditions: rule.conditions,
  });
  assert.equal(res.status, 200, `更新规则 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.warnLastRule = res.body.data;
  this.warnDocNo = hookPath;
});

Then('规则地址长度随新地址变化', async function (this: FleexWorld) {
  assert.equal(
    this.warnLastRule.remindTargetLength,
    webhookStubUrl(this.warnDocNo!).length,
  );
});

When('更新该规则并切换为系统提示', async function (this: FleexWorld) {
  const rule = this.warnLastRule;
  const res = await this.client.updateWarningRule(rule.id, {
    name: rule.name,
    remindType: 'SYSTEM_NOTICE',
    conditions: rule.conditions,
  });
  assert.equal(res.status, 200, `更新规则 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.warnLastRule = res.body.data;
});

Then('规则地址被清空', async function (this: FleexWorld) {
  assert.equal(this.warnLastRule.remindTargetPresent, false);
  assert.equal(this.warnLastRule.remindTargetLength, null);
});

When('尝试更新该规则切回群推送但不提供地址', async function (this: FleexWorld) {
  const rule = this.warnLastRule;
  this.warnAttempt = await this.client.updateWarningRule(rule.id, {
    name: rule.name,
    remindType: 'WECOM_WEBHOOK',
    conditions: rule.conditions,
  });
});

// ---------------------------------------------------------- 启停 / 删除 / 测试推送

When('停用该规则', async function (this: FleexWorld) {
  const res = await this.client.setWarningRuleEnabled(this.warnLastRule.id, false);
  assert.equal(res.status, 200, `停用 HTTP ${res.status}`);
});

When('启用该规则', async function (this: FleexWorld) {
  const res = await this.client.setWarningRuleEnabled(this.warnLastRule.id, true);
  assert.equal(res.status, 200, `启用 HTTP ${res.status}`);
});

Then('规则详情显示已停用', async function (this: FleexWorld) {
  const res = await this.client.getWarningRule(this.warnLastRule.id);
  assert.equal(res.body.data.enabled, false);
});

Then('规则详情显示已启用', async function (this: FleexWorld) {
  const res = await this.client.getWarningRule(this.warnLastRule.id);
  assert.equal(res.body.data.enabled, true);
});

When('删除该规则', async function (this: FleexWorld) {
  const res = await this.client.deleteWarningRule(this.warnLastRule.id);
  assert.equal(res.status, 200, `删除规则 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

Then('规则详情返回不存在', async function (this: FleexWorld) {
  const res = await this.client.getWarningRule(this.warnLastRule.id);
  assert.equal(res.status, 404);
  assert.equal(res.body.code, 'NOT_FOUND');
});

Then('该规则的历史消息仍可按规则筛出', async function (this: FleexWorld) {
  const msgs = await messagesWhere(this, { ruleId: this.warnLastRule.id });
  assert.ok(msgs.some((m) => m.id === this.warnLastMessage.id), '删规则后历史消息应保留可筛');
});

When('对该规则执行测试推送', async function (this: FleexWorld) {
  this.warnAttempt = await this.client.testPushWarningRule(this.warnLastRule.id);
});

Then('测试消息入队成功', async function (this: FleexWorld) {
  const res = this.warnAttempt!;
  assert.equal(res.status, 200, `测试推送 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.data.success, true);
  assert.equal(typeof res.body.data.warningMessageId, 'number');
  const detail = await this.client.getWarningMessage(res.body.data.warningMessageId);
  assert.equal(detail.status, 200);
  this.warnLastMessage = detail.body.data;
});

Then('测试推送成功且 errcode 为 0', async function (this: FleexWorld) {
  const res = this.warnAttempt!;
  assert.equal(res.status, 200, `测试推送 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.data.success, true);
  assert.equal(res.body.data.errcode, 0);
});

Then(
  '测试推送失败且 errcode 为 {int} 且原文含 {string}',
  async function (this: FleexWorld, errcode: number, text: string) {
    const res = this.warnAttempt!;
    assert.equal(res.status, 200, `测试推送 HTTP ${res.status}：${JSON.stringify(res.body)}`);
    assert.equal(res.body.data.success, false);
    assert.equal(res.body.data.errcode, errcode);
    assert.ok(
      (res.body.data.message ?? '').includes(text),
      `期望原文含「${text}」，实际「${res.body.data.message}」`,
    );
  },
);

Then(
  '测试推送失败且 errcode 为 {int}',
  async function (this: FleexWorld, errcode: number) {
    const res = this.warnAttempt!;
    assert.equal(res.body.data.success, false);
    assert.equal(res.body.data.errcode, errcode);
  },
);

Then('假端点收到 markdown 试发消息', async function (this: FleexWorld) {
  const reqs = stubRequestsTo('/ok');
  assert.ok(reqs.length >= 1, '假端点应收到试发请求');
  const body = JSON.parse(reqs[reqs.length - 1].body);
  assert.equal(body.msgtype, 'markdown');
  assert.equal(typeof body.markdown.content, 'string');
});

// ---------------------------------------------------------- 消息闭环

Then(
  '消息详情：类型 {string}，单据类型 {string}，推送状态 {string}，状态 {string}',
  async function (this: FleexWorld, type: string, docType: string, pushStatus: string, status: string) {
    const m = this.warnLastMessage;
    assert.equal(m.warningType, type);
    assert.equal(m.docType, docType);
    assert.equal(m.pushStatus, pushStatus);
    assert.equal(m.status, status);
  },
);

Then('按单据号与规则可筛出该测试消息', async function (this: FleexWorld) {
  const msgs = await messagesWhere(this, { docNo: 'TEST', ruleId: this.warnLastRule.id });
  assert.ok(msgs.some((m) => m.id === this.warnLastMessage.id));
});

When('标记该消息已处理', async function (this: FleexWorld) {
  const res = await this.client.handleWarningMessage(this.warnLastMessage.id);
  assert.equal(res.status, 200, `标记已处理 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.warnLastMessage = res.body.data;
});

Then(
  '消息状态为 {string} 且处理人为当前员工账号且处理时间已落',
  async function (this: FleexWorld, status: string) {
    const m = this.warnLastMessage;
    assert.equal(m.status, status);
    assert.equal(m.handlerName, EMPLOYEE_ACCOUNT);
    assert.equal(typeof m.handlerId, 'number');
    assert.ok(m.handledAt, '处理时间应已落');
  },
);

When('再次标记该消息已处理', async function (this: FleexWorld) {
  this.warnDocNo = this.warnLastMessage.handledAt;
  const res = await this.client.handleWarningMessage(this.warnLastMessage.id);
  assert.equal(res.status, 200);
  this.warnLastMessage = res.body.data;
});

Then('处理时间不被改写（幂等）', async function (this: FleexWorld) {
  assert.ok(
    Math.abs(new Date(this.warnLastMessage.handledAt).getTime() - new Date(this.warnDocNo!).getTime()) < 1,
    `重复标记不得改写处理时间：${this.warnLastMessage.handledAt} vs ${this.warnDocNo}`,
  );
});

When('回退该消息为待处理', async function (this: FleexWorld) {
  const res = await this.client.unhandleWarningMessage(this.warnLastMessage.id);
  assert.equal(res.status, 200, `回退 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.warnLastMessage = res.body.data;
});

Then(
  '消息状态为 {string} 且处理人痕迹清空',
  async function (this: FleexWorld, status: string) {
    const m = this.warnLastMessage;
    assert.equal(m.status, status);
    assert.equal(m.handlerId, null);
    assert.equal(m.handlerName, null);
    assert.equal(m.handledAt, null);
  },
);

When('按处理人筛选可命中已处理消息（重新标记后）', async function (this: FleexWorld) {
  const again = await this.client.handleWarningMessage(this.warnLastMessage.id);
  assert.equal(again.status, 200);
  this.warnLastMessage = again.body.data;
});

Then('筛选结果含该消息', async function (this: FleexWorld) {
  const msgs = await messagesWhere(this, {
    handlerId: this.warnLastMessage.handlerId,
    status: 'HANDLED',
  });
  assert.ok(msgs.some((m) => m.id === this.warnLastMessage.id));
});

When('尝试标记不存在的消息已处理', async function (this: FleexWorld) {
  this.warnAttempt = await this.client.handleWarningMessage(99999999);
});

Then('返回不存在错误', async function (this: FleexWorld) {
  assert.equal(this.warnAttempt!.status, 404);
  assert.equal(this.warnAttempt!.body.code, 'NOT_FOUND');
});

// ---------------------------------------------------------- 入库链（钩子 / 上架超时 / 聚合）

/** 预报 → 提交 → 审核 → 实收 → 结束收货（与 WP-04 卷同链，本地收敛实现）。 */
async function receivedInbound(
  world: FleexWorld,
  forecastQty: number,
  receivedQty: number,
  tracking: string,
) {
  const created = await world.client.createInboundOrder(A, {
    customerId: CID,
    warehouseId: WH,
    arrivalType: 'CARTON',
    trackingNo: tracking,
    lines: [{ productId: seed.PRODUCT_ID_SKU, forecastQty }],
  });
  assert.equal(created.status, 200, `建入库单 HTTP ${created.status}：${JSON.stringify(created.body)}`);
  const orderId = created.body.data.id;
  const sub = await world.client.submitInboundOrder(A, orderId);
  assert.equal(sub.status, 200, `提交入库单 HTTP ${sub.status}`);
  const ap = await world.client.approveInbound(orderId);
  assert.equal(ap.status, 200, `审核入库单 HTTP ${ap.status}：${JSON.stringify(ap.body)}`);
  const detail = await world.client.wmsInboundDetail(orderId);
  const lineId = detail.body.data.lines[0].id;
  const recv = await world.client.receiveInbound(orderId, [{ lineId, qty: receivedQty }]);
  assert.equal(recv.status, 200, `收货 HTTP ${recv.status}：${JSON.stringify(recv.body)}`);
  const fin = await world.client.finishReceiving(orderId);
  assert.equal(fin.status, 200, `结束收货 HTTP ${fin.status}：${JSON.stringify(fin.body)}`);
  world.inboundId = orderId;
  world.warnDocNo = detail.body.data.order.docNo;
  return orderId;
}

When(
  '预报入库 {int} 件并实收 {int} 件结束收货（预警）',
  async function (this: FleexWorld, forecast: number, received: number) {
    await receivedInbound(this, forecast, received, `QA30-WARN-${Date.now()}`);
  },
);

When(
  '预报入库 {int} 件并实收 {int} 件结束收货（预警甲单）',
  async function (this: FleexWorld, forecast: number, received: number) {
    const id = await receivedInbound(this, forecast, received, `QA30-WARN-A-${Date.now()}`);
    this.warnDocNos[0] = this.warnDocNo!;
    (this as any).warnInboundA = id;
  },
);

When(
  '预报入库 {int} 件并实收 {int} 件结束收货（预警乙单）',
  async function (this: FleexWorld, forecast: number, received: number) {
    const id = await receivedInbound(this, forecast, received, `QA30-WARN-B-${Date.now()}`);
    this.warnDocNos[1] = this.warnDocNo!;
    (this as any).warnInboundB = id;
  },
);

When('登记破损异常件（带客户）', async function (this: FleexWorld) {
  const locationId = await this.client.seedWarehouseLocationId();
  const res = await this.client.registerExceptionParcel({
    warehouseId: WH,
    type: 'DAMAGED',
    trackingNo: `QA30-DMG-${Date.now()}`,
    customerId: CID,
    productId: seed.PRODUCT_ID_SKU,
    qty: 1,
    locationId,
  });
  assert.equal(res.status, 200, `登记异常件 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.warnDocNo = res.body.data.docNo;
});

When('登记破损异常件（不带客户）', async function (this: FleexWorld) {
  const locationId = await this.client.seedWarehouseLocationId();
  const res = await this.client.registerExceptionParcel({
    warehouseId: WH,
    type: 'DAMAGED',
    trackingNo: `QA30-DMG-NC-${Date.now()}`,
    productId: seed.PRODUCT_ID_SKU,
    qty: 1,
    locationId,
  });
  assert.equal(res.status, 200, `登记异常件 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  this.warnDocNo = res.body.data.docNo;
});

Then(
  '静默期内该异常件单据不产生预警消息',
  { timeout: 30_000 },
  async function (this: FleexWorld) {
    await sleep(4_000);
    const msgs = await messagesWhere(this, { docNo: this.warnDocNo! });
    assert.equal(msgs.length, 0, `无客户异常件不应产生预警消息，实际 ${JSON.stringify(msgs)}`);
  },
);

// ---------------------------------------------------------- 消息等待与落点断言

Then(
  '等待本单据的预警消息出现：类型 {string}',
  { timeout: 60_000 },
  async function (this: FleexWorld, type: string) {
    const msgs = await waitMessages(
      this,
      { docNo: this.warnDocNo!, warningType: type },
      (m) => m.length >= 1,
      45_000,
      `${type} @ ${this.warnDocNo}`,
    );
    this.warnLastMessage = msgs[0];
  },
);

Then(
  '该类型下本单据消息恰为 {int} 条且出自启用规则',
  async function (this: FleexWorld, count: number) {
    const type = this.warnLastMessage.warningType;
    const msgs = await messagesWhere(this, { docNo: this.warnDocNo!, warningType: type });
    assert.equal(msgs.length, count, `期望 ${count} 条，实际 ${JSON.stringify(msgs.map((m) => m.ruleId))}`);
    assert.equal(msgs[0].ruleId, this.warnRules['差异启用规则']);
  },
);

Then(
  '消息落点齐备：单据类型 {string}，仓库与客户均为种子坐标，推送状态 {string}',
  async function (this: FleexWorld, docType: string, pushStatus: string) {
    const m = this.warnLastMessage;
    assert.equal(m.docType, docType);
    assert.equal(m.warehouseId, WH);
    assert.equal(m.customerId, CID);
    assert.equal(m.pushStatus, pushStatus);
    assert.equal(m.status, 'PENDING');
  },
);

When('把本入库单回拨 {int} 小时', { timeout: 60_000 }, async function (this: FleexWorld, hours: number) {
  await backdateDocUpdatedAt('in_inbound_order', this.inboundId!, hours);
});

When('把两张入库单回拨 {int} 小时', { timeout: 60_000 }, async function (this: FleexWorld, hours: number) {
  await backdateDocUpdatedAt('in_inbound_order', (this as any).warnInboundA, hours);
  await backdateDocUpdatedAt('in_inbound_order', (this as any).warnInboundB, hours);
});

When('把乙单回拨 {int} 小时', { timeout: 60_000 }, async function (this: FleexWorld, hours: number) {
  await backdateDocUpdatedAt('in_inbound_order', (this as any).warnInboundB, hours);
});

Then(
  '该单据超时消息恰为 {int} 条（一小时双规则各一、百小时规则不命中）',
  async function (this: FleexWorld, count: number) {
    const msgs = await messagesWhere(this, {
      docNo: this.warnDocNo!,
      warningType: 'INBOUND_PUTAWAY_TIMEOUT',
    });
    assert.equal(msgs.length, count, `实际规则分布 ${JSON.stringify(msgs.map((m) => m.ruleId))}`);
    const ruleIds = msgs.map((m) => m.ruleId).sort();
    const expected = [this.warnRules['上架一小时规则'], this.warnRules['上架一小时规则二']].sort();
    assert.deepEqual(ruleIds, expected);
    this.warnDocNos = msgs.map((m) => m.id);
  },
);

When('等待一个扫描周期后复查', { timeout: 30_000 }, async function (this: FleexWorld) {
  await waitScanCycle();
});

Then(
  '该单据超时消息仍恰为 {int} 条（未处理去重）',
  async function (this: FleexWorld, count: number) {
    const msgs = await messagesWhere(this, {
      docNo: this.warnDocNo!,
      warningType: 'INBOUND_PUTAWAY_TIMEOUT',
    });
    assert.equal(msgs.length, count);
  },
);

When('标记其中一条超时消息已处理', async function (this: FleexWorld) {
  const targetRule = this.warnRules['上架一小时规则'];
  const msgs = await messagesWhere(this, {
    docNo: this.warnDocNo!,
    warningType: 'INBOUND_PUTAWAY_TIMEOUT',
    ruleId: targetRule,
  });
  assert.equal(msgs.length, 1);
  const res = await this.client.handleWarningMessage(msgs[0].id);
  assert.equal(res.status, 200);
});

Then(
  '等待同规则同单据的预警消息复发再生成',
  { timeout: 60_000 },
  async function (this: FleexWorld) {
    const targetRule = this.warnRules['上架一小时规则'];
    await waitMessages(
      this,
      { docNo: this.warnDocNo!, warningType: 'INBOUND_PUTAWAY_TIMEOUT', ruleId: targetRule, status: 'PENDING' },
      (m) => m.length >= 1,
      45_000,
      '已处理后复发再生成',
    );
  },
);

// ---------------------------------------------------------- 出库链（波次 / 三态 / 截单）

async function submittedOutbound(world: FleexWorld): Promise<{ id: number; docNo: string }> {
  const created = await world.client.createOutboundOrder(A, CID, seed.PRODUCT_ID_SKU, 1);
  assert.equal(created.status, 200, `建出库单 HTTP ${created.status}：${JSON.stringify(created.body)}`);
  const id = created.body.data.id;
  const sub = await world.client.submitOutboundOrder(A, id);
  assert.equal(sub.status, 200, `提交出库单 HTTP ${sub.status}：${JSON.stringify(sub.body)}`);
  const view = await world.client.wmsOrderView(id);
  return { id, docNo: view.body.data.order.docNo };
}

/** 状态自适应收尾出库（与 WP-05 卷同口径的本地收敛实现）：补波/补拣/补扫/补包后完成。 */
async function finishOutbound(world: FleexWorld, orderId: number) {
  let view = (await world.client.wmsOrderView(orderId)).body.data;
  if (view.order.waveId === null || view.order.waveId === undefined) {
    const wave = await world.client.manualWave([orderId]);
    assert.equal(wave.status, 200, `收尾建波次 HTTP ${wave.status}`);
    const picked = await world.client.completePicking(wave.body.data.id);
    assert.equal(picked.status, 200, `收尾拣货 HTTP ${picked.status}`);
  } else if (view.order.wmsStatus === 'PICKING') {
    const picked = await world.client.completePicking(view.order.waveId);
    assert.equal(picked.status, 200, `收尾拣货 HTTP ${picked.status}`);
  }
  view = (await world.client.wmsOrderView(orderId)).body.data;
  const line = (view.lines as any[])[0];
  for (let i = line.reviewedQty; i < line.confirmedQty; i++) {
    const scan = await world.client.reviewScan(orderId, line.sku);
    assert.equal(scan.status, 200, `补复核扫码 HTTP ${scan.status}：${JSON.stringify(scan.body)}`);
  }
  view = (await world.client.wmsOrderView(orderId)).body.data;
  const hasPacked = (view.parcels as any[]).some((p) => p.status === 'PACKED');
  if (!hasPacked) {
    const packed = await world.client.packOrder(orderId, [
      { weightKg: 0.5, lengthCm: 10, widthCm: 8, heightCm: 5 },
    ]);
    assert.equal(packed.status, 200, `收尾打包 HTTP ${packed.status}：${JSON.stringify(packed.body)}`);
  }
  const done = await world.client.completeOutbound(orderId);
  assert.equal(done.status, 200, `完成出库 HTTP ${done.status}：${JSON.stringify(done.body)}`);
}

When('提交一件代发出库单并手工成波次（预警）', async function (this: FleexWorld) {
  const order = await submittedOutbound(this);
  (this as any).warnOrderId = order.id;
  const wave = await this.client.manualWave([order.id]);
  assert.equal(wave.status, 200, `手工建波次 HTTP ${wave.status}：${JSON.stringify(wave.body)}`);
  this.waveId = wave.body.data.id;
  this.warnDocNo = wave.body.data.docNo;
});

Then('新鲜波次不产生波次超时消息', async function (this: FleexWorld) {
  const msgs = await messagesWhere(this, { docNo: this.warnDocNo!, warningType: 'WAVE_PICKING_TIMEOUT' });
  assert.equal(msgs.length, 0);
});

When('把本波次回拨 {int} 小时', { timeout: 60_000 }, async function (this: FleexWorld, hours: number) {
  await backdateDocUpdatedAt('out_wave_order', this.waveId!, hours);
});

Then(
  '等待波次的预警消息出现：类型 {string}',
  { timeout: 60_000 },
  async function (this: FleexWorld, type: string) {
    const msgs = await waitMessages(
      this,
      { docNo: this.warnDocNo!, warningType: type },
      (m) => m.length >= 1,
      45_000,
      `${type} @ ${this.warnDocNo}`,
    );
    this.warnLastMessage = msgs[0];
  },
);

Then(
  '波次消息落点：单据类型 {string}，仓库为种子仓，客户为空',
  async function (this: FleexWorld, docType: string) {
    const m = this.warnLastMessage;
    assert.equal(m.docType, docType);
    assert.equal(m.warehouseId, WH);
    assert.equal(m.customerId, null, '波次跨客户，客户落点应为空（总控裁定 2026-12-08）');
    assert.equal(m.pushStatus, 'NOT_REQUIRED');
  },
);

When('完成本波次拣货', async function (this: FleexWorld) {
  const res = await this.client.completePicking(this.waveId!);
  assert.equal(res.status, 200, `完成拣货 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});

Then('波次超时消息仍恰为 {int} 条（离开候选状态且去重）', async function (this: FleexWorld, count: number) {
  const msgs = await messagesWhere(this, { docNo: this.warnDocNo!, warningType: 'WAVE_PICKING_TIMEOUT' });
  assert.equal(msgs.length, count);
});

When('收尾完成本单出库（预警）', { timeout: 60_000 }, async function (this: FleexWorld) {
  await finishOutbound(this, (this as any).warnOrderId);
});

When(
  '提交三件代发出库单（预警）：甲单停留在已同步、乙单成波次、丙单完成拣货复核打包',
  { timeout: 60_000 },
  async function (this: FleexWorld) {
    const a = await submittedOutbound(this);
    const b = await submittedOutbound(this);
    const c = await submittedOutbound(this);
    const waveB = await this.client.manualWave([b.id]);
    assert.equal(waveB.status, 200, `乙单建波次 HTTP ${waveB.status}`);
    const waveC = await this.client.manualWave([c.id]);
    assert.equal(waveC.status, 200, `丙单建波次 HTTP ${waveC.status}`);
    const picked = await this.client.completePicking(waveC.body.data.id);
    assert.equal(picked.status, 200, `丙单拣货 HTTP ${picked.status}`);
    // 丙单须走到 PENDING_OUTBOUND：拣货完成只到 PENDING_REVIEW（待复核），
    // 复核扫满 + 打包后才置 PENDING_OUTBOUND（OutboundService.packOrder 口径，
    // 也是扫描「出库超时」的候选状态）。
    const cView = (await this.client.wmsOrderView(c.id)).body.data;
    const cLine = (cView.lines as any[])[0];
    for (let i = cLine.reviewedQty; i < cLine.confirmedQty; i++) {
      const scan = await this.client.reviewScan(c.id, cLine.sku);
      assert.equal(scan.status, 200, `丙单复核扫码 HTTP ${scan.status}：${JSON.stringify(scan.body)}`);
    }
    const packed = await this.client.packOrder(c.id, [
      { weightKg: 0.5, lengthCm: 10, widthCm: 8, heightCm: 5 },
    ]);
    assert.equal(packed.status, 200, `丙单打包 HTTP ${packed.status}：${JSON.stringify(packed.body)}`);
    const cAfter = (await this.client.wmsOrderView(c.id)).body.data;
    assert.equal(cAfter.order.wmsStatus, 'PENDING_OUTBOUND', `丙单状态实际 ${cAfter.order.wmsStatus}`);
    (this as any).warnOrders = { a, b, c };
  },
);

When('把三单逐一回拨 {int} 小时', { timeout: 60_000 }, async function (this: FleexWorld, hours: number) {
  const { a, b, c } = (this as any).warnOrders;
  await backdateDocUpdatedAt('out_outbound_order', a.id, hours);
  await backdateDocUpdatedAt('out_outbound_order', b.id, hours);
  await backdateDocUpdatedAt('out_outbound_order', c.id, hours);
});

for (const [alias, key] of [['甲单', 'a'], ['乙单', 'b'], ['丙单', 'c']] as const) {
  Then(
    `${alias}出现预警消息：类型 {string}`,
    { timeout: 60_000 },
    async function (this: FleexWorld, type: string) {
      const order = (this as any).warnOrders[key];
      const msgs = await waitMessages(
        this,
        { docNo: order.docNo, warningType: type },
        (m) => m.length >= 1,
        45_000,
        `${type} @ ${order.docNo}`,
      );
      (this as any)[`warnMsg-${key}`] = msgs[0];
    },
  );
}

Then('三条消息落点均为出库单且客户为种子客户', async function (this: FleexWorld) {
  for (const key of ['a', 'b', 'c']) {
    const m = (this as any)[`warnMsg-${key}`];
    assert.equal(m.docType, 'OUTBOUND_ORDER');
    assert.equal(m.warehouseId, WH);
    assert.equal(m.customerId, CID);
  }
});

When('收尾完成三单出库（预警）', { timeout: 90_000 }, async function (this: FleexWorld) {
  const { a, b, c } = (this as any).warnOrders;
  await finishOutbound(this, a.id);
  await finishOutbound(this, b.id);
  await finishOutbound(this, c.id);
});

When('提交一件代发出库单并发起截单（预警）', async function (this: FleexWorld) {
  const order = await submittedOutbound(this);
  (this as any).warnOrderId = order.id;
  this.warnDocNo = order.docNo;
  const req = await this.client.requestInterception(order.id, 'QA30 预警截单超时场景');
  assert.equal(req.status, 200, `发起截单 HTTP ${req.status}：${JSON.stringify(req.body)}`);
  (this as any).warnInterceptionId = req.body.data.id;
});

When('把本出库单回拨 {int} 小时', { timeout: 60_000 }, async function (this: FleexWorld, hours: number) {
  await backdateDocUpdatedAt('out_outbound_order', (this as any).warnOrderId, hours);
});

When('确认截单收尾（预警）', { timeout: 60_000 }, async function (this: FleexWorld) {
  const done = await this.client.confirmInterception((this as any).warnInterceptionId);
  assert.equal(done.status, 200, `确认截单 HTTP ${done.status}：${JSON.stringify(done.body)}`);
});

// ---------------------------------------------------------- 中转链

When('建中转单并收齐箱（预警）', async function (this: FleexWorld) {
  const created = await this.client.createTransshipmentOrder(A, {
    customerId: CID,
    warehouseId: WH,
    destinationType: 'OTHER',
    attachmentCount: 0,
    lines: [{ productId: seed.PRODUCT_ID_SKU, boxWeightsKg: [2] }],
  });
  assert.equal(created.status, 200, `建中转单 HTTP ${created.status}：${JSON.stringify(created.body)}`);
  const orderId = created.body.data.id;
  const view = await this.client.wmsTransshipmentView(orderId);
  const lineId = view.body.data.lines[0].line.id;
  const recv = await this.client.receiveTransshipmentBoxes(orderId, lineId, 1);
  assert.equal(recv.status, 200, `中转收箱 HTTP ${recv.status}：${JSON.stringify(recv.body)}`);
  const after = await this.client.wmsTransshipmentView(orderId);
  assert.equal(after.body.data.order.status, 'RECEIVED', `中转单状态实际 ${after.body.data.order.status}`);
  (this as any).warnTransId = orderId;
  this.warnDocNo = after.body.data.order.docNo;
});

When('把本中转单回拨 {int} 小时', { timeout: 60_000 }, async function (this: FleexWorld, hours: number) {
  await backdateDocUpdatedAt('out_transshipment_order', (this as any).warnTransId, hours);
});

// ---------------------------------------------------------- webhook 推送面

Then(
  '等待两单的预警消息出现并推送成功',
  { timeout: 90_000 },
  async function (this: FleexWorld) {
    for (const docNo of this.warnDocNos) {
      const msgs = await waitMessages(
        this,
        { docNo, warningType: 'INBOUND_PUTAWAY_TIMEOUT' },
        (m) => m.length >= 1 && m[0].pushStatus === 'SENT',
        60_000,
        `SENT @ ${docNo}`,
      );
      assert.equal(msgs[0].pushStatus, 'SENT');
    }
  },
);

Then(
  '假端点 {string} 恰收到 {int} 次聚合推送且内容含两单单号',
  async function (this: FleexWorld, hookPath: string, count: number) {
    const reqs = stubRequestsTo(hookPath);
    assert.equal(reqs.length, count, `实际收到 ${reqs.length} 次`);
    const content = JSON.parse(reqs[0].body).markdown.content as string;
    for (const docNo of this.warnDocNos) {
      assert.ok(content.includes(docNo), `聚合内容应含单号 ${docNo}：${content.slice(0, 200)}`);
    }
  },
);

Then('两条消息推送状态均为 {string} 且推送时间已落', async function (this: FleexWorld, pushStatus: string) {
  for (const docNo of this.warnDocNos) {
    const msgs = await messagesWhere(this, { docNo, warningType: 'INBOUND_PUTAWAY_TIMEOUT' });
    assert.equal(msgs.length, 1);
    assert.equal(msgs[0].pushStatus, pushStatus);
    assert.ok(msgs[0].pushedAt, '推送时间应已落');
  }
});

Then('规则最近推送时间已落', async function (this: FleexWorld) {
  const res = await this.client.getWarningRule(this.warnLastRule.id);
  assert.ok(res.body.data.lastPushAt, 'lastPushAt 应已回写');
});

Then(
  '等待本单据的预警消息出现并推送成功',
  { timeout: 90_000 },
  async function (this: FleexWorld) {
    const msgs = await waitMessages(
      this,
      { docNo: this.warnDocNo!, warningType: 'INBOUND_PUTAWAY_TIMEOUT' },
      (m) => m.length >= 1 && m[0].pushStatus === 'SENT',
      60_000,
      `SENT @ ${this.warnDocNo}`,
    );
    this.warnLastMessage = msgs[0];
  },
);

Then('假端点 {string} 收到 {int} 次推送', async function (this: FleexWorld, hookPath: string, count: number) {
  assert.equal(stubRequestsTo(hookPath).length, count);
});

Then('等待乙单预警消息出现', { timeout: 60_000 }, async function (this: FleexWorld) {
  const msgs = await waitMessages(
    this,
    { docNo: this.warnDocNos[1], warningType: 'INBOUND_PUTAWAY_TIMEOUT' },
    (m) => m.length >= 1,
    45_000,
    `乙单消息 @ ${this.warnDocNos[1]}`,
  );
  (this as any).warnMsgB = msgs[0];
});

Then(
  '乙单消息在间隔窗口内保持待推送且假端点推送次数不变',
  { timeout: 30_000 },
  async function (this: FleexWorld) {
    await sleep(6_000);
    const detail = await this.client.getWarningMessage((this as any).warnMsgB.id);
    assert.equal(detail.body.data.pushStatus, 'PENDING', '60 秒间隔窗口内不得推送');
    assert.equal(stubRequestsTo('/ok').length, 1);
  },
);

When('把该规则最近推送时间回拨 {int} 秒', { timeout: 60_000 }, async function (this: FleexWorld, seconds: number) {
  await backdateWarningRuleLastPush(this.warnLastRule.id, seconds);
});

Then(
  '等待乙单消息推送成功且假端点推送次数加一',
  { timeout: 60_000 },
  async function (this: FleexWorld) {
    const id = (this as any).warnMsgB.id;
    const deadline = Date.now() + 45_000;
    let detail: any;
    while (Date.now() < deadline) {
      detail = await this.client.getWarningMessage(id);
      if (detail.body.data.pushStatus === 'SENT') break;
      await sleep(1000);
    }
    assert.equal(detail!.body.data.pushStatus, 'SENT', `实际 ${detail!.body.data.pushStatus}`);
    assert.equal(stubRequestsTo('/ok').length, 2);
  },
);

Then(
  '等待本单据的预警消息出现并推送失败',
  { timeout: 90_000 },
  async function (this: FleexWorld) {
    const msgs = await waitMessages(
      this,
      { docNo: this.warnDocNo!, warningType: 'INBOUND_PUTAWAY_TIMEOUT' },
      (m) => m.length >= 1 && m[0].pushStatus === 'FAILED',
      60_000,
      `FAILED @ ${this.warnDocNo}`,
    );
    this.warnLastMessage = msgs[0];
  },
);

Then(
  '消息推送状态为 {string} 且失败原文为 {string}',
  async function (this: FleexWorld, pushStatus: string, errorText: string) {
    const m = this.warnLastMessage;
    assert.equal(m.pushStatus, pushStatus);
    assert.equal(m.pushError, errorText);
    assert.ok(m.pushedAt, '失败推送时间应已落');
  },
);

Then(
  '等待两个扫描周期后复查',
  { timeout: 40_000 },
  async function (this: FleexWorld) {
    await sleep(26_000);
  },
);

Then(
  '假端点 {string} 推送次数仍为 {int}（不重试）且消息仍为 {string}',
  async function (this: FleexWorld, hookPath: string, count: number, pushStatus: string) {
    assert.equal(stubRequestsTo(hookPath).length, count);
    const detail = await this.client.getWarningMessage(this.warnLastMessage.id);
    assert.equal(detail.body.data.pushStatus, pushStatus);
  },
);

// ---------------------------------------------------------- 聚合截断

When(
  '直落 {int} 张回拨波次夹具（预警）',
  { timeout: 60_000 },
  async function (this: FleexWorld, count: number) {
    clearStubRequests();
    const rows = [];
    for (let i = 1; i <= count; i++) {
      const docNo = `QA30WAV${String(i).padStart(3, '0')}`;
      rows.push({ tenantId: seed.TENANT_ID, warehouseId: WH, docNo, hoursAgo: 2 });
      this.warnWaveFixtures.push(docNo);
      this.warnDocNos.push(docNo);
    }
    await insertWaveFixtures(rows);
  },
);

Then(
  '等待夹具波次的预警消息首轮部分推送成功部分留待推送',
  { timeout: 90_000 },
  async function (this: FleexWorld) {
    // 深挖四十七轮口径：聚合超 4096 只带装得下的前缀，溢出留
    // PENDING 待下轮冲刷——此前全文截断后全部标 SENT（假成功），
    // 本腿按新口径断言（R137-02 另验冲刷后全量真实送达）。
    const msgs = await waitMessages(
      this,
      { warningType: 'WAVE_PICKING_TIMEOUT', ruleId: this.warnLastRule.id },
      (m) => m.length >= 12 && m.some((x) => x.pushStatus === 'SENT')
        && m.some((x) => x.pushStatus === 'PENDING'),
      60_000,
      '夹具波次消息首轮部分 SENT 部分 PENDING',
    );
    (this as any).warnFixtureMsgs = msgs;
  },
);

Then('假端点 {string} 恰收到 {int} 次聚合推送', async function (this: FleexWorld, hookPath: string, count: number) {
  assert.equal(stubRequestsTo(hookPath).length, count);
});

Then('聚合内容 UTF-8 字节数不超过 4096 且溢出单号不在内容中', async function (this: FleexWorld) {
  const reqs = stubRequestsTo('/ok');
  const content = JSON.parse(reqs[0].body).markdown.content as string;
  const bytes = Buffer.byteLength(content, 'utf8');
  assert.ok(bytes <= 4096, `聚合内容 ${bytes} 字节，超过 4096 上限`);
  const msgs = (this as any).warnFixtureMsgs as any[];
  for (const m of msgs.filter((x) => x.pushStatus === 'SENT')) {
    assert.ok(content.includes(m.docNo), `已 SENT 的 ${m.docNo} 应在聚合内容中`);
  }
  for (const m of msgs.filter((x) => x.pushStatus === 'PENDING')) {
    assert.ok(!content.includes(m.docNo), `溢出 ${m.docNo} 未送达不得标 SENT`);
  }
});

// ---------------------------------------------------------- 第 31 轮补转

// ---- O-30-01：PENDING_REVIEW 并入拣货超时扫描状态集（backend README §51）
// 造景：提交 → 手工成波次 → 完成拣货。拣货完成只把订单推进到
// PENDING_REVIEW（待复核，复核扫满 + 打包后才到 PENDING_OUTBOUND，
// 与出库三态场景同口径），本节以 WMS 视图回读钉住该中间态。

When(
  '提交一件代发出库单、成波次并完成拣货停留在待复核（预警）',
  { timeout: 60_000 },
  async function (this: FleexWorld) {
    const order = await submittedOutbound(this);
    (this as any).warnOrderId = order.id;
    this.warnDocNo = order.docNo;
    const wave = await this.client.manualWave([order.id]);
    assert.equal(wave.status, 200, `手工建波次 HTTP ${wave.status}：${JSON.stringify(wave.body)}`);
    const picked = await this.client.completePicking(wave.body.data.id);
    assert.equal(picked.status, 200, `完成拣货 HTTP ${picked.status}：${JSON.stringify(picked.body)}`);
    const view = (await this.client.wmsOrderView(order.id)).body.data;
    assert.equal(
      view.order.wmsStatus,
      'PENDING_REVIEW',
      `拣货完成后订单应停留在待复核，实际 ${view.order.wmsStatus}`,
    );
  },
);

Then('新鲜待复核单不产生拣货超时消息', async function (this: FleexWorld) {
  const msgs = await messagesWhere(this, {
    docNo: this.warnDocNo!,
    warningType: 'DROPSHIP_PICKING_TIMEOUT',
  });
  assert.equal(msgs.length, 0, `新鲜待复核单不应产生拣货超时消息，实际 ${JSON.stringify(msgs)}`);
});

Then(
  '该单据拣货超时消息仍恰为 {int} 条（未处理去重）',
  async function (this: FleexWorld, count: number) {
    const msgs = await messagesWhere(this, {
      docNo: this.warnDocNo!,
      warningType: 'DROPSHIP_PICKING_TIMEOUT',
    });
    assert.equal(msgs.length, count);
  },
);

// ---- ORDER_EXCEPTION_DROPSHIP 补转：第 30 轮已接源未转化项。
// 造景走 WP-05 同链：成波次 → 波次内标记异常（移出波次、ABNORMAL_HOLD）
// → 确认异常（原因必填，落 OPEN 异常单）——confirmAbnormal 事务内即时
// 评估 ORDER_EXCEPTION_DROPSHIP；收尾以 RELEASE_AND_CANCEL 处置出清。

When('提交一件代发出库单并成波次待确认异常（预警）', async function (this: FleexWorld) {
  const order = await submittedOutbound(this);
  (this as any).warnOrderId = order.id;
  this.warnDocNo = order.docNo;
  const wave = await this.client.manualWave([order.id]);
  assert.equal(wave.status, 200, `手工建波次 HTTP ${wave.status}：${JSON.stringify(wave.body)}`);
});

When('将本出库单在波次内标记异常', async function (this: FleexWorld) {
  const res = await this.client.markAbnormalInWave((this as any).warnOrderId);
  assert.equal(res.status, 200, `标记异常 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  const view = (await this.client.wmsOrderView((this as any).warnOrderId)).body.data;
  assert.equal(view.order.wmsStatus, 'ABNORMAL_HOLD', `标记异常后应为异常挂起，实际 ${view.order.wmsStatus}`);
});

When('以原因 {string} 确认本出库单异常', async function (this: FleexWorld, reason: string) {
  const res = await this.client.confirmAbnormal((this as any).warnOrderId, reason);
  assert.equal(res.status, 200, `确认异常 HTTP ${res.status}：${JSON.stringify(res.body)}`);
  assert.equal(res.body.data.type, 'ABNORMAL_CONFIRMED');
  assert.equal(res.body.data.status, 'OPEN');
  (this as any).warnExceptionId = res.body.data.id;
});

When('处置本出库单异常收尾（预警）', async function (this: FleexWorld) {
  const res = await this.client.disposeException((this as any).warnExceptionId, 'RELEASE_AND_CANCEL');
  assert.equal(res.status, 200, `处置异常 HTTP ${res.status}：${JSON.stringify(res.body)}`);
});
