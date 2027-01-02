import { When, Then, DataTable } from '@cucumber/cucumber';
import { expect } from '@playwright/test';
import { FleexWorld } from '../support/world';
import { loadSeedEnv } from '../../../lib/seed-env';
import { mustOk, feeDocOf, resolveFixtureDate } from './wp07.steps';

// WP-08 物流费引擎卷 step（B6 批次，TC-WP08-001~041 + 跨卷 TC-WP07-010）。
// 口径与 FEATURE-MAP B6 注记一致：
// - 配置面（分区方案/模板/物流费/段表/附加费/费率表）全部场景内自建，
//   配置回读（段价/字段/费率）是场景自设输入的持久化核对，照常钉死；
// - 计算面只走种子方案/种子物流费（只读消费）：试算与实扣断结构——
//   行构成、calcTrace 的分区命中/落段/计费重管线/续重构成——金额受
//   机制版黄金数据集批准门，一律不断言；
// - 方案↔物流费关联（attachToPlan）与分区参数（saveZoneParam）无
//   REST 端点（B6 缺口①②）、OMS 无试算端点（缺口③），相关用例腿
//   不在此造场景，逐条登记于 FEATURE-MAP。

const SEED_FREIGHT_NAME = 'DEV-USPS物流费';

function trialToday(): string {
  return new Date().toISOString().slice(0, 10);
}

function occurrences(text: string, needle: string): number {
  return text.split(needle).length - 1;
}

// ------------------------------------------------------------ 分区方案

function schemeRows(table: DataTable) {
  return table.hashes().map((r) => ({
    zoneCode: r.zoneCode,
    matchType: 'RANGE',
    zipFrom: r.zipFrom === '' ? null : r.zipFrom,
    zipTo: r.zipTo === '' ? null : r.zipTo,
  }));
}

When(
  '运营新建分区方案 {string}，行如下：',
  async function (this: FleexWorld, alias: string, table: DataTable) {
    const res = await this.client.saveZoneScheme({
      name: `B6-${alias}`,
      country: 'US',
      rows: schemeRows(table),
    });
    mustOk(res, `建分区方案 ${alias}`);
    this.wp08Result = res;
    this.wp08Schemes[alias] = (res.body.data as any).scheme.id as number;
  },
);

When(
  '运营快速导入分区方案 {string}，行如下：',
  async function (this: FleexWorld, alias: string, table: DataTable) {
    // 快速导入端点收行数组、由控制器拼文本——空邮编止原样透传为空串，
    // 服务层解析出行残缺即整批报错并指出行号（TC-WP08-028 错误腿）。
    const rows = table.hashes().map((r) => ({
      zoneCode: r.zoneCode,
      zipFrom: r.zipFrom,
      zipTo: r.zipTo,
    }));
    const res = await this.client.quickImportZoneScheme({
      name: `B6-${alias}`,
      country: 'US',
      rows,
    });
    this.wp08Result = res;
    if (res.status === 200) {
      this.wp08Schemes[alias] = (res.body.data as any).scheme.id as number;
    }
  },
);

When('运营保存邮编起止倒置的分区方案', async function (this: FleexWorld) {
  const res = await this.client.saveZoneScheme({
    name: 'B6-倒置',
    country: 'US',
    rows: [{ zoneCode: 'Z5', matchType: 'RANGE', zipFrom: '99999', zipTo: '90000' }],
  });
  this.wp08Result = res;
});

Then('方案保存报警含 {string}', function (this: FleexWorld, text: string) {
  const warnings = ((this.wp08Result!.body.data as any).warnings ?? []) as string[];
  expect(
    warnings.some((w) => w.includes(text)),
    `保存报警应含「${text}」，实际：${JSON.stringify(warnings)}`,
  ).toBeTruthy();
});

Then('方案保存无报警', function (this: FleexWorld) {
  const warnings = ((this.wp08Result!.body.data as any).warnings ?? []) as string[];
  expect(warnings, `哨兵行不应触发报警，实际：${JSON.stringify(warnings)}`).toEqual([]);
});

Then('方案保存被拒，原因含 {string}', function (this: FleexWorld, text: string) {
  expect(this.wp08Result!.status, `应 400，原文：${JSON.stringify(this.wp08Result!.body)}`).toBe(400);
  expect(String(this.wp08Result!.body.message ?? '')).toContain(text);
});

Then(
  '方案 {string} 分区行回读为 {int} 行',
  async function (this: FleexWorld, alias: string, count: number) {
    const res = await this.client.listZoneSchemeRows(this.wp08Schemes[alias]);
    mustOk(res, '分区行回读');
    expect((res.body.data as any[]).length).toBe(count);
  },
);

Then(
  '方案 {string} 分区行回读为 {int} 行，且含邮编段 {string} 至 {string}',
  async function (this: FleexWorld, alias: string, count: number, from: string, to: string) {
    const res = await this.client.listZoneSchemeRows(this.wp08Schemes[alias]);
    mustOk(res, '分区行回读');
    const rows = res.body.data as any[];
    expect(rows.length).toBe(count);
    expect(
      rows.some((r) => r.zipFrom === from && r.zipTo === to),
      `应含邮编段 ${from}-${to}，实际：${JSON.stringify(rows.map((r) => [r.zoneCode, r.zipFrom, r.zipTo]))}`,
    ).toBeTruthy();
  },
);

// ------------------------------------------------------------ 模板 / 物流费建置

When(
  '运营新建运费模板 {string}（方案 {string}，方式 {word}，单位 {word}，除数 {int}）',
  async function (
    this: FleexWorld,
    alias: string,
    schemeAlias: string,
    method: string,
    unit: string,
    divisor: number,
  ) {
    const res = await this.client.saveFreightTemplate({
      name: `B6-${alias}`,
      zoneSchemeId: this.wp08Schemes[schemeAlias],
      method,
      unitSystem: unit,
      divisor,
      weightCarry: false,
    });
    mustOk(res, `建运费模板 ${alias}`);
    this.wp08Templates[alias] = (res.body.data as any).id as number;
  },
);

Then(
  '模板 {string} 配置回读：单位 {word} 且除数为 {int}',
  async function (this: FleexWorld, alias: string, unit: string, divisor: number) {
    const res = await this.client.getFreightTemplate(this.wp08Templates[alias]);
    mustOk(res, '模板回读');
    const t = res.body.data as any;
    expect(t.unitSystem).toBe(unit);
    expect(Number(t.divisor)).toBe(divisor);
  },
);

When(
  '运营直建物流费 {string}，渠道 {string}（KG 段总价）',
  async function (this: FleexWorld, alias: string, channel: string) {
    const res = await this.client.createFreightDirect({
      name: `B6-${alias}`,
      channelCode: channel,
      method: 'BAND_TOTAL',
      unitSystem: 'KG',
      divisor: 5000,
      weightCarry: false,
    });
    mustOk(res, `直建物流费 ${alias}`);
    this.wp08Freights[alias] = (res.body.data as any).id as number;
  },
);

When(
  '运营直建物流费 {string}，渠道 {string}（KG 段总价），进位步长 {float}',
  async function (this: FleexWorld, alias: string, channel: string, step: number) {
    const res = await this.client.createFreightDirect({
      name: `B6-${alias}`,
      channelCode: channel,
      method: 'BAND_TOTAL',
      unitSystem: 'KG',
      divisor: 5000,
      weightCarry: true,
      carryStep: step,
    });
    mustOk(res, `直建物流费 ${alias}`);
    this.wp08Freights[alias] = (res.body.data as any).id as number;
  },
);

When(
  '运营直建物流费 {string}，渠道 {string}（KG 段总价），进位关',
  async function (this: FleexWorld, alias: string, channel: string) {
    const res = await this.client.createFreightDirect({
      name: `B6-${alias}`,
      channelCode: channel,
      method: 'BAND_TOTAL',
      unitSystem: 'KG',
      divisor: 5000,
      weightCarry: false,
    });
    mustOk(res, `直建物流费 ${alias}`);
    this.wp08Freights[alias] = (res.body.data as any).id as number;
  },
);

Then(
  '物流费 {string} 配置回读：进位开且步长为 {float}',
  async function (this: FleexWorld, alias: string, step: number) {
    const res = await this.client.getFreight(this.wp08Freights[alias]);
    mustOk(res, '物流费回读');
    const f = res.body.data as any;
    expect(f.weightCarry).toBe(true);
    expect(Number(f.carryStep)).toBe(step);
  },
);

Then('物流费 {string} 配置回读：进位关且步长为空', async function (this: FleexWorld, alias: string) {
  const res = await this.client.getFreight(this.wp08Freights[alias]);
  mustOk(res, '物流费回读');
  const f = res.body.data as any;
  expect(f.weightCarry).toBe(false);
  expect(f.carryStep ?? null).toBeNull();
});

When(
  '运营由模板 {string} 生成物流费 {string}，渠道 {string}',
  async function (this: FleexWorld, templateAlias: string, alias: string, channel: string) {
    const res = await this.client.createFreightFromTemplate({
      templateId: this.wp08Templates[templateAlias],
      name: `B6-${alias}`,
      channelCode: channel,
    });
    mustOk(res, `由模板生成物流费 ${alias}`);
    this.wp08Freights[alias] = (res.body.data as any).id as number;
  },
);

When(
  '运营尝试由模板 {string} 生成物流费 {string} 但不填渠道',
  async function (this: FleexWorld, templateAlias: string, alias: string) {
    const res = await this.client.createFreightFromTemplate({
      templateId: this.wp08Templates[templateAlias],
      name: `B6-${alias}`,
    });
    this.wp08Result = res;
  },
);

Then('物流费生成被拒，原因含 {string}', function (this: FleexWorld, text: string) {
  expect(this.wp08Result!.status, `应 400，原文：${JSON.stringify(this.wp08Result!.body)}`).toBe(400);
  expect(String(this.wp08Result!.body.message ?? '')).toContain(text);
});

Then(
  '物流费 {string} 来源模板为 {string}',
  async function (this: FleexWorld, alias: string, templateAlias: string) {
    const res = await this.client.getFreight(this.wp08Freights[alias]);
    mustOk(res, '物流费回读');
    expect((res.body.data as any).sourceTemplateId).toBe(this.wp08Templates[templateAlias]);
  },
);

// ------------------------------------------------------------ 段表导入

interface BandRowInput {
  rowNo: number;
  endWeight: number;
  unit: string;
  priceByZone: Record<string, number>;
}

function bandRowsFromTable(table: DataTable): BandRowInput[] {
  const grouped = new Map<string, BandRowInput>();
  for (const r of table.hashes()) {
    const key = `${r.endWeight}|${r.unit}`;
    let row = grouped.get(key);
    if (!row) {
      row = {
        rowNo: grouped.size + 1,
        endWeight: Number(r.endWeight),
        unit: r.unit,
        priceByZone: {},
      };
      grouped.set(key, row);
    }
    row.priceByZone[r.zone] = Number(r.price);
  }
  return [...grouped.values()];
}

/** TC-WP08-010 的 36 行阶梯：违规版步长 0.0625（奇数行 4 位小数）；修正版四舍五入到 3 位。 */
function ladderRows(roundTo3: boolean): BandRowInput[] {
  const rows: BandRowInput[] = [];
  for (let i = 1; i <= 36; i++) {
    const raw = i * 0.0625;
    const endWeight = roundTo3 ? Math.round(raw * 1000) / 1000 : raw;
    rows.push({ rowNo: i, endWeight, unit: 'LB', priceByZone: { Z1: 1 } });
  }
  return rows;
}

/** TC-WP08-021 段表：行号即结束重量（LB），抽查行钉原表段价，其余行以确定性填充价生成。 */
function fedexRows(count: number, spots: Record<number, Record<string, number>>): BandRowInput[] {
  const rows: BandRowInput[] = [];
  for (let i = 1; i <= count; i++) {
    rows.push({
      rowNo: i,
      endWeight: i,
      unit: 'LB',
      priceByZone: spots[i] ?? { Z8: Math.round((7 + i * 0.01) * 10000) / 10000 },
    });
  }
  return rows;
}

When(
  '运营向物流费 {string} 导入段表（目标单位 {word}），行如下：',
  async function (this: FleexWorld, alias: string, targetUnit: string, table: DataTable) {
    this.wp08Result = await this.client.importFreightBands(this.wp08Freights[alias], {
      targetUnit,
      rows: bandRowsFromTable(table),
    });
  },
);

When(
  '运营向模板 {string} 导入段表（目标单位 {word}），行如下：',
  async function (this: FleexWorld, alias: string, targetUnit: string, table: DataTable) {
    this.wp08Result = await this.client.importTemplateBands(this.wp08Templates[alias], {
      targetUnit,
      rows: bandRowsFromTable(table),
    });
  },
);

When(
  '运营向模板 {string} 确认覆盖导入段表（目标单位 {word}），行如下：',
  async function (this: FleexWorld, alias: string, targetUnit: string, table: DataTable) {
    const res = await this.client.importTemplateBands(this.wp08Templates[alias], {
      targetUnit,
      rows: bandRowsFromTable(table),
      overwriteConfirmed: true,
    });
    mustOk(res, '模板段表覆盖导入');
    this.wp08Result = res;
  },
);

When(
  '运营向物流费 {string} 导入违规小数段表（36 行，步长 0.0625）',
  async function (this: FleexWorld, alias: string) {
    this.wp08Result = await this.client.importFreightBands(this.wp08Freights[alias], {
      targetUnit: 'LB',
      rows: ladderRows(false),
    });
  },
);

When(
  '运营向物流费 {string} 导入修正段表（36 行，3 位小数）',
  async function (this: FleexWorld, alias: string) {
    this.wp08Result = await this.client.importFreightBands(this.wp08Freights[alias], {
      targetUnit: 'LB',
      rows: ladderRows(true),
    });
  },
);

When(
  '运营确认覆盖向物流费 {string} 重新导入修正段表',
  async function (this: FleexWorld, alias: string) {
    this.wp08Result = await this.client.importFreightBands(this.wp08Freights[alias], {
      targetUnit: 'LB',
      rows: ladderRows(true),
      overwriteConfirmed: true,
    });
  },
);

When(
  '运营向模板 {string} 导入联邦地面段表（150 行）',
  async function (this: FleexWorld, alias: string) {
    this.wp08Result = await this.client.importTemplateBands(this.wp08Templates[alias], {
      targetUnit: 'LB',
      rows: fedexRows(150, { 1: { Z8: 7.6719 }, 20: { Z8: 10.6572, Z2: 7.3188 } }),
    });
  },
);

When(
  '运营向模板 {string} 导入联邦经济段表（70 行）',
  async function (this: FleexWorld, alias: string) {
    this.wp08Result = await this.client.importTemplateBands(this.wp08Templates[alias], {
      targetUnit: 'LB',
      rows: fedexRows(70, { 1: { Z8: 7.7468 }, 20: { Z8: 8.9773 } }),
    });
  },
);

Then(
  '段表导入成功，写入 {int} 行 {int} 条段',
  function (this: FleexWorld, rowsWritten: number, bandsWritten: number) {
    expect(
      this.wp08Result!.status,
      `导入应 200，原文：${JSON.stringify(this.wp08Result!.body)}`,
    ).toBe(200);
    const d = this.wp08Result!.body.data as any;
    expect(d.rowsWritten).toBe(rowsWritten);
    expect(d.bandsWritten).toBe(bandsWritten);
  },
);

Then('段表导入被拒，原因含 {string}', function (this: FleexWorld, text: string) {
  expect(this.wp08Result!.status, `应 400，原文：${JSON.stringify(this.wp08Result!.body)}`).toBe(400);
  expect(String(this.wp08Result!.body.message ?? '')).toContain(text);
});

Then('段表导入需二次确认', function (this: FleexWorld) {
  expect(this.wp08Result!.body.code).toBe('CONFIRMATION_REQUIRED');
});

Then('物流费 {string} 段表回读为空', async function (this: FleexWorld, alias: string) {
  const res = await this.client.getFreightBands(this.wp08Freights[alias]);
  mustOk(res, '段表回读');
  const bands = res.body.data as Record<string, any[]>;
  const total = Object.values(bands).reduce((n, arr) => n + arr.length, 0);
  expect(total, `段表应为空，实际：${JSON.stringify(bands)}`).toBe(0);
});

Then(
  '物流费 {string} 分区 {string} 段表回读为 {int} 条',
  async function (this: FleexWorld, alias: string, zone: string, count: number) {
    const res = await this.client.getFreightBands(this.wp08Freights[alias]);
    mustOk(res, '段表回读');
    const bands = (res.body.data as Record<string, any[]>)[zone] ?? [];
    expect(bands.length).toBe(count);
  },
);

Then(
  /^物流费 "([^"]+)" 分区 "([^"]+)" 结束重量 ([\d.]+) 段价为 ([\d.]+)$/,
  async function (this: FleexWorld, alias: string, zone: string, endWeightS: string, priceS: string) {
    const endWeight = Number(endWeightS);
    const price = Number(priceS);
    const res = await this.client.getFreightBands(this.wp08Freights[alias]);
    mustOk(res, '段表回读');
    const bands = (res.body.data as Record<string, any[]>)[zone] ?? [];
    const band = bands.find((b) => Number(b.endWeight) === endWeight);
    expect(band, `分区 ${zone} 应有结束重量 ${endWeight} 段，实际：${JSON.stringify(bands.map((b) => b.endWeight))}`).toBeTruthy();
    expect(Number(band!.price)).toBe(price);
  },
);

// ------------------------------------------------------------ 模板同步

Then(
  '物流费 {string} 同步状态为 {string}',
  async function (this: FleexWorld, alias: string, status: string) {
    const res = await this.client.freightSyncStatus(this.wp08Freights[alias]);
    mustOk(res, '同步状态');
    expect((res.body.data as any).status).toBe(status);
  },
);

Then(
  '物流费 {string} 同步状态为 {string}，摘要含 {string}',
  async function (this: FleexWorld, alias: string, status: string, text: string) {
    const res = await this.client.freightSyncStatus(this.wp08Freights[alias]);
    mustOk(res, '同步状态');
    const d = res.body.data as any;
    expect(d.status).toBe(status);
    expect(String(d.summary ?? '')).toContain(text);
  },
);

When('运营将物流费 {string} 从模板一键同步', async function (this: FleexWorld, alias: string) {
  const res = await this.client.syncFreightFromTemplate(this.wp08Freights[alias]);
  mustOk(res, '一键同步');
  this.wp08Result = res;
});

Then('同步结果受影响方案清单为空', function (this: FleexWorld) {
  expect(((this.wp08Result!.body.data as any).affectedPlanCodes ?? []) as string[]).toEqual([]);
});

// ------------------------------------------------------------ 附加费

When(
  '运营为物流费 {string} 保存勾选计算燃油的附加费 {string}',
  async function (this: FleexWorld, alias: string, name: string) {
    this.wp08Result = await this.client.saveSurcharge({
      freightId: this.wp08Freights[alias],
      name: `B6-${name}`,
      category: 'GENERAL',
      calcType: 'FIXED',
      amount: 1,
      calcFuel: true,
    });
  },
);

When(
  '运营为物流费 {string} 保存燃油附加费 {string}（比例 {int}）',
  async function (this: FleexWorld, alias: string, name: string, ratePct: number) {
    this.wp08Result = await this.client.saveSurcharge({
      freightId: this.wp08Freights[alias],
      name: `B6-${name}`,
      category: 'FUEL',
      calcType: 'PERCENT',
      ratePct,
      pctBase: 'BASE_FREIGHT',
    });
  },
);

When(
  '运营为物流费 {string} 保存附加费 {string}，生效窗 {string} 至 {string}',
  async function (this: FleexWorld, alias: string, name: string, from: string, to: string) {
    this.wp08Result = await this.client.saveSurcharge({
      freightId: this.wp08Freights[alias],
      name: `B6-${name}`,
      category: 'GENERAL',
      calcType: 'FIXED',
      amount: 1,
      windows: [{ fromDate: from, toDate: to }],
    });
  },
);

When(
  '运营为物流费 {string} 保存附加费 {string}，双生效窗 {string} 至 {string} 与 {string} 至 {string}',
  async function (
    this: FleexWorld,
    alias: string,
    name: string,
    from1: string,
    to1: string,
    from2: string,
    to2: string,
  ) {
    this.wp08Result = await this.client.saveSurcharge({
      freightId: this.wp08Freights[alias],
      name: `B6-${name}`,
      category: 'GENERAL',
      calcType: 'FIXED',
      amount: 1,
      windows: [
        { fromDate: from1, toDate: to1 },
        { fromDate: from2, toDate: to2 },
      ],
    });
  },
);

When(
  '运营为物流费 {string} 保存无生效窗附加费 {string}',
  async function (this: FleexWorld, alias: string, name: string) {
    this.wp08Result = await this.client.saveSurcharge({
      freightId: this.wp08Freights[alias],
      name: `B6-${name}`,
      category: 'GENERAL',
      calcType: 'FIXED',
      amount: 1,
    });
  },
);

Then('附加费保存成功', function (this: FleexWorld) {
  expect(this.wp08Result!.status, `应 200，原文：${JSON.stringify(this.wp08Result!.body)}`).toBe(200);
});

Then('附加费保存被拒，原因含 {string}', function (this: FleexWorld, text: string) {
  expect(this.wp08Result!.status, `应 400，原文：${JSON.stringify(this.wp08Result!.body)}`).toBe(400);
  expect(String(this.wp08Result!.body.message ?? '')).toContain(text);
});

// ------------------------------------------------------------ 外挂燃油费率表

When('运营新建外挂燃油费率表 {string}', async function (this: FleexWorld, alias: string) {
  const res = await this.client.createFuelRateTable({
    sourceCode: `B6-${alias}-${Date.now()}`,
    name: `B6-${alias}`,
  });
  mustOk(res, '建燃油费率表');
  this.wp08FuelTableId = (res.body.data as any).id as number;
});

When(
  '运营向费率表追加费率行 {string} 至 {string} 费率 {int}',
  async function (this: FleexWorld, periodFrom: string, periodTo: string, ratePct: number) {
    this.wp08Result = await this.client.appendFuelRateRow(this.wp08FuelTableId!, {
      periodFrom: resolveFixtureDate(periodFrom),
      periodTo: resolveFixtureDate(periodTo),
      ratePct,
    });
  },
);

When(
  '运营向费率表追加费率行 {string} 起费率 {int}',
  async function (this: FleexWorld, periodFrom: string, ratePct: number) {
    this.wp08Result = await this.client.appendFuelRateRow(this.wp08FuelTableId!, {
      periodFrom: resolveFixtureDate(periodFrom),
      ratePct,
    });
  },
);

Then('费率行追加成功', function (this: FleexWorld) {
  expect(this.wp08Result!.status, `应 200，原文：${JSON.stringify(this.wp08Result!.body)}`).toBe(200);
});

Then('费率行追加被拒，原因含 {string}', function (this: FleexWorld, text: string) {
  expect(this.wp08Result!.status, `应 400，原文：${JSON.stringify(this.wp08Result!.body)}`).toBe(400);
  expect(String(this.wp08Result!.body.message ?? '')).toContain(text);
});

Then('费率表费率行回读为 {int} 行', async function (this: FleexWorld, count: number) {
  const res = await this.client.listFuelRateRows(this.wp08FuelTableId!);
  mustOk(res, '费率行回读');
  expect((res.body.data as any[]).length).toBe(count);
});

// ------------------------------------------------------------ 试算（种子方案/种子物流费，只读）

async function seedTrial(world: FleexWorld, body: Record<string, unknown>) {
  const seed = loadSeedEnv();
  const res = await world.client.trialOutbound({
    customerId: seed.CUSTOMER_ID,
    warehouseId: seed.WAREHOUSE_ID,
    channelCode: 'USPS',
    businessDate: trialToday(),
    recipientZip: '90210',
    recipientCountry: 'US',
    qty: 1,
    ...body,
  });
  mustOk(res, '种子试算');
  world.wp08Trial = res.body.data as any;
}

// 实重文本整数/小数混写（35 / 1 / 0.45），{float} 不匹配无小数点文本，故用正则。
When(
  /^试算演示客户种子仓 USPS 出库（实重 ([\d.]+) kg，无尺寸，邮编 "([^"]+)"）$/,
  async function (this: FleexWorld, weight: string, zip: string) {
    await seedTrial(this, { actualWeightKg: Number(weight), recipientZip: zip });
  },
);

When(
  /^试算演示客户种子仓 USPS 出库（实重 ([\d.]+) kg，尺寸 (\d+)×(\d+)×(\d+) cm，邮编 "([^"]+)"）$/,
  async function (
    this: FleexWorld,
    weight: string,
    l: string,
    w: string,
    h: string,
    zip: string,
  ) {
    await seedTrial(this, {
      actualWeightKg: Number(weight),
      lengthCm: Number(l),
      widthCm: Number(w),
      heightCm: Number(h),
      recipientZip: zip,
    });
  },
);

function trialFreightLine(world: FleexWorld): any {
  const line = (world.wp08Trial.lines as any[]).find((l) => l.kind === 'FREIGHT');
  expect(line, `试算应含物流费行，实际：${JSON.stringify(world.wp08Trial.lines)}`).toBeTruthy();
  return line;
}

Then('试算行构成含物流费、燃油费与操作费', function (this: FleexWorld) {
  const kinds = new Set((this.wp08Trial.lines as any[]).map((l) => l.kind));
  expect(kinds.has('FREIGHT'), `行构成缺 FREIGHT：${[...kinds]}`).toBeTruthy();
  expect(kinds.has('FUEL'), `行构成缺 FUEL：${[...kinds]}`).toBeTruthy();
  expect(kinds.has('OPERATION_FEE'), `行构成缺 OPERATION_FEE：${[...kinds]}`).toBeTruthy();
});

Then('试算物流费痕迹含 {string}', function (this: FleexWorld, text: string) {
  const trace = String(trialFreightLine(this).calcTrace ?? '');
  expect(trace, `试算物流费痕迹应含「${text}」`).toContain(text);
});

// ------------------------------------------------------------ 实扣（种子仓出库全链）

async function seedOutboundComplete(
  world: FleexWorld,
  productId: number,
  qty: number,
  parcels: Record<string, unknown>[],
): Promise<number> {
  const seed = loadSeedEnv();
  const created = await world.client.createOutboundOrder(
    seed.OMS_ACCOUNT,
    seed.CUSTOMER_ID,
    productId,
    qty,
  );
  mustOk(created, '建出库单');
  const orderId = (created.body.data as any).id as number;
  mustOk(await world.client.submitOutboundOrder(seed.OMS_ACCOUNT, orderId), '提交出库单');
  const waves = await world.client.manualWave([orderId]);
  mustOk(waves, '手动波次');
  const pickingId = (waves.body.data as any).id as number;
  mustOk(await world.client.completePicking(pickingId), '拣货完成');
  mustOk(await world.client.inspectOrder(orderId), '验货');
  mustOk(await world.client.packOrder(orderId, parcels), '打包称重');
  mustOk(await world.client.completeOutbound(orderId), '出库完成');
  world.wp08OrderIds.push(orderId);
  world.wp08FeeDoc = await feeDocOf(world, seed.CUSTOMER_ID, 'OUTBOUND', orderId);
  return orderId;
}

When(
  '演示客户先为种子产品入库上架 {int} 件至种子仓',
  async function (this: FleexWorld, qty: number) {
    const seed = loadSeedEnv();
    const created = await this.client.createInboundOrder(seed.OMS_ACCOUNT, {
      customerId: seed.CUSTOMER_ID,
      warehouseId: seed.WAREHOUSE_ID,
      arrivalType: 'CARTON',
      trackingNo: `WP08-IN-${Date.now()}`,
      lines: [{ productId: seed.PRODUCT_ID_SKU, forecastQty: qty }],
    });
    mustOk(created, '建种子入库单');
    const inboundId = (created.body.data as any).id as number;
    mustOk(await this.client.submitInboundOrder(seed.OMS_ACCOUNT, inboundId), '提交入库单');
    mustOk(await this.client.approveInbound(inboundId), '审核入库单');
    const detail = await this.client.wmsInboundDetailIn(inboundId, seed.WAREHOUSE_ID);
    mustOk(detail, '入库详情');
    const lineId = ((detail.body.data as any).lines[0] as any).id as number;
    mustOk(await this.client.receiveInbound(inboundId, [{ lineId, qty }]), '收货');
    mustOk(await this.client.finishReceiving(inboundId), '结束收货');
    const locationId = await this.client.seedPositiveLocationId();
    const pos = await this.client.putawayOrders(inboundId);
    mustOk(pos, '上架单列表');
    for (const po of pos.body.data as any[]) {
      const lines = await this.client.putawayLines(po.id);
      mustOk(lines, '上架行');
      for (const line of lines.body.data as any[]) {
        const rest = line.plannedQty - line.doneQty;
        if (rest > 0) {
          mustOk(
            await this.client.completePutawayLine(po.id, line.id, locationId, rest),
            '完成上架',
          );
        }
      }
    }
  },
);

When(
  '演示客户在种子仓完成出库单（种子重货 {int} 件）',
  async function (this: FleexWorld, qty: number) {
    const seed = loadSeedEnv();
    await seedOutboundComplete(this, seed.PRODUCT_ID_HEAVY, qty, [
      { weightKg: 35, lengthCm: 50, widthCm: 40, heightCm: 30 },
    ]);
  },
);

When(
  '演示客户在种子仓完成出库单（种子产品 {int} 件，打包 {int} 箱每箱 {float} kg）',
  async function (this: FleexWorld, qty: number, boxes: number, weightKg: number) {
    const seed = loadSeedEnv();
    const parcels = Array.from({ length: boxes }, () => ({
      weightKg,
      lengthCm: 10,
      widthCm: 8,
      heightCm: 5,
    }));
    await seedOutboundComplete(this, seed.PRODUCT_ID_SKU, qty, parcels);
  },
);

function feeDocLine(world: FleexWorld, name: string): any {
  const lines = (world.wp08FeeDoc.lines as any[]) ?? [];
  const line = lines.find((l) => l.feeItemName === name);
  expect(
    line,
    `费用单应含行「${name}」，实际：${JSON.stringify(lines.map((l) => l.feeItemName))}`,
  ).toBeTruthy();
  return line;
}

Then('出库单费用单行构成含物流费、燃油费与操作费', function (this: FleexWorld) {
  const names = ((this.wp08FeeDoc.lines as any[]) ?? []).map((l) => l.feeItemName as string);
  expect(names).toContain(SEED_FREIGHT_NAME);
  expect(names.some((n) => n.includes('燃油')), `行构成缺燃油行：${names}`).toBeTruthy();
  expect(names).toContain('出库操作费');
});

Then('出库单费用单物流费行痕迹含 {string}', function (this: FleexWorld, text: string) {
  const trace = String(feeDocLine(this, SEED_FREIGHT_NAME).calcTrace ?? '');
  expect(trace, `费用单物流费痕迹应含「${text}」`).toContain(text);
});

Then('出库单费用单物流费行痕迹不含 {string}', function (this: FleexWorld, text: string) {
  const trace = String(feeDocLine(this, SEED_FREIGHT_NAME).calcTrace ?? '');
  expect(trace, `费用单物流费痕迹不应含「${text}」`).not.toContain(text);
});

Then(
  '出库单费用单物流费行痕迹中 {string} 出现 {int} 次',
  function (this: FleexWorld, text: string, count: number) {
    const trace = String(feeDocLine(this, SEED_FREIGHT_NAME).calcTrace ?? '');
    expect(occurrences(trace, text), `痕迹中「${text}」出现次数`).toBe(count);
  },
);

Then('出库单费用单操作费行痕迹含 {string}', function (this: FleexWorld, text: string) {
  const trace = String(feeDocLine(this, '出库操作费').calcTrace ?? '');
  expect(trace, `费用单操作费痕迹应含「${text}」`).toContain(text);
});
