#!/usr/bin/env node
/**
 * QA 第 46 轮 D-45-01 同族补面独立抽核。
 *
 * 前置：dev 后端已以严格模式启动、演示种子与 QA 员工已自举
 * （run-all.sh 全量模式会留下 /tmp/fleex-dev-seed.env 与
 * /tmp/fleex-qa-employee.env；后端停服后以严格模式重启即可复跑）。
 *
 * 两条断言：
 * 1) 模板同步同分区参数拷贝：物流费已有 Z1 参数，模板同分区改参后
 *    一键同步应成功，回读恰一行 Z1 且为新值（删除旧行后同键插入）。
 * 2) 省州费率二次保存的 REST 可达形态：POST /surcharges 无既有
 *    附加费 ID 入参、恒新建，故同名同省州二次 POST 应成功并形成
 *    两条独立附加费、各自省州行完整；同一附加费实体内的省州行
 *    全量替换在 REST 面不可达，由后端 ReplaceFlushOrderEndpointsTest
 *    服务级回归覆盖，本脚本不冒充该路径的黑盒证据。
 */
import * as fs from 'node:fs';

const base = (process.env.FLEEX_API_BASE ?? 'http://localhost:8080').replace(/\/$/, '');
let checks = 0;

function parseEnv(file) {
  const out = {};
  for (const line of fs.readFileSync(file, 'utf8').split('\n')) {
    const m = line.match(/^([A-Z0-9_]+)=(.*)$/);
    if (m) out[m[1]] = m[2].trim();
  }
  return out;
}

function assert(cond, message) {
  checks += 1;
  if (!cond) throw new Error(`断言失败：${message}`);
}

async function call(method, path, token, body, tenantId) {
  const resp = await fetch(`${base}${path}`, {
    method,
    headers: {
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...(tenantId ? { 'X-Tenant-Id': String(tenantId) } : {}),
      ...(body !== undefined ? { 'Content-Type': 'application/json' } : {}),
    },
    body: body !== undefined ? JSON.stringify(body) : undefined,
  });
  const text = await resp.text();
  let json;
  try {
    json = JSON.parse(text);
  } catch {
    json = { message: text };
  }
  return { status: resp.status, body: json };
}

function mustOk(res, label) {
  assert(
    res.status === 200 && res.body.code === '0',
    `${label} 应成功，实际 HTTP ${res.status} ${JSON.stringify(res.body)}`,
  );
  return res.body.data;
}

const seed = parseEnv(process.env.FLEEX_SEED_ENV_FILE ?? '/tmp/fleex-dev-seed.env');
const employee = parseEnv(
  process.env.FLEEX_QA_EMPLOYEE_ENV_FILE ?? '/tmp/fleex-qa-employee.env',
);
const suffix = String(Date.now()).slice(-8);

const login = await call(
  'POST',
  '/api/omp/auth/login',
  null,
  { account: employee.QA_EMP_ACCOUNT, password: employee.QA_EMP_PASSWORD },
  seed.TENANT_ID,
);
const token = mustOk(login, 'QA 员工登录').token;
assert(Boolean(token), '登录应签发令牌');

// ---------------------------------------------------------- 模板同步同分区参数
const scheme = mustOk(
  await call('POST', '/api/omp/freight/zone-schemes', token, {
    name: `R46-分区-${suffix}`,
    country: 'US',
    rows: [{ zoneCode: 'Z1', matchType: 'RANGE', zipFrom: '90000', zipTo: '99999' }],
  }),
  '新建分区方案',
).scheme;

const template = mustOk(
  await call('POST', '/api/omp/freight/templates', token, {
    name: `R46-公式模板-${suffix}`,
    zoneSchemeId: scheme.id,
    method: 'FORMULA',
    unitSystem: 'KG',
    divisor: 6000,
    weightCarry: false,
  }),
  '新建公式模板',
);

mustOk(
  await call('POST', `/api/omp/freight/templates/${template.id}/zone-params`, token, {
    zoneCode: 'Z1',
    baseFee: 3,
    unitPrice: 2.5,
    minCharge: 8,
  }),
  '模板保存 Z1 参数 v1',
);

const freight = mustOk(
  await call('POST', '/api/omp/freight/freights/from-template', token, {
    templateId: template.id,
    name: `R46-同步物流费-${suffix}`,
    channelCode: `R46S${suffix}`,
  }),
  '由模板生成物流费',
);

let params = mustOk(
  await call('GET', `/api/omp/freight/freights/${freight.id}/zone-params`, token),
  '同步前物流费分区参数回读',
);
assert(params.length === 1 && params[0].zoneCode === 'Z1', '同步前应恰有一行 Z1 参数');
assert(Number(params[0].baseFee) === 3, '同步前 Z1 基础费应为 3');

mustOk(
  await call('POST', `/api/omp/freight/templates/${template.id}/zone-params`, token, {
    zoneCode: 'Z1',
    baseFee: 4,
    unitPrice: 3,
    minCharge: 9,
  }),
  '模板同分区 Z1 改参 v2',
);

mustOk(
  await call('POST', `/api/omp/freight/freights/${freight.id}/sync-from-template`, token, {}),
  '物流费从模板一键同步（同分区参数覆盖）',
);

params = mustOk(
  await call('GET', `/api/omp/freight/freights/${freight.id}/zone-params`, token),
  '同步后物流费分区参数回读',
);
assert(params.length === 1, `同步后分区参数应恰 1 行，实际 ${params.length}`);
assert(params[0].zoneCode === 'Z1', '同步后参数分区应仍为 Z1');
assert(Number(params[0].baseFee) === 4, '同步后 Z1 基础费应更新为 4');
assert(Number(params[0].unitPrice) === 3, '同步后 Z1 单价应更新为 3');
assert(Number(params[0].minCharge) === 9, '同步后 Z1 最低收费应更新为 9');
console.log('R46-SPOT-01 模板同步同分区参数拷贝 PASS（Z1 恰一行，3/2.5/8 → 4/3/9）');

// ---------------------------------------------------------- 省州费率二次保存（REST 形态）
const direct = mustOk(
  await call('POST', '/api/omp/freight/freights', token, {
    name: `R46-省州物流费-${suffix}`,
    channelCode: `R46P${suffix}`,
    method: 'BAND_TOTAL',
    unitSystem: 'KG',
    divisor: 5000,
    weightCarry: false,
  }),
  '直建省州抽核物流费',
);

const surchargeName = `R46-省州税-${suffix}`;
const surchargeBody = (ca, ny) => ({
  freightId: direct.id,
  name: surchargeName,
  category: 'TAX',
  calcType: 'PERCENT',
  ratePct: 3,
  pctBase: 'BASE_FREIGHT',
  provinceRates: [
    { province: 'CA', ratePct: ca },
    { province: 'NY', ratePct: ny },
  ],
});

mustOk(
  await call('POST', '/api/omp/freight/surcharges', token, surchargeBody(5, 7)),
  '省州费率首次保存',
);
mustOk(
  await call('POST', '/api/omp/freight/surcharges', token, surchargeBody(9, 11)),
  '省州费率同名同省州二次保存（REST 恒新建形态）',
);

const views = mustOk(
  await call('GET', `/api/omp/freight/freights/${direct.id}/surcharges`, token),
  '附加费回读',
).filter((v) => v.surcharge?.name === surchargeName);
assert(views.length === 2, `同名附加费应恰 2 条，实际 ${views.length}`);
assert(
  views[0].surcharge.id !== views[1].surcharge.id,
  'REST 二次保存应形成两条独立附加费（无既有 ID 入参）',
);
const rateSets = views
  .map((v) =>
    Object.fromEntries(v.provinceRates.map((r) => [r.province, Number(r.ratePct)])),
  )
  .sort((a, b) => a.CA - b.CA);
assert(
  JSON.stringify(rateSets) === JSON.stringify([{ CA: 5, NY: 7 }, { CA: 9, NY: 11 }]),
  `两条附加费省州行应分别为 CA5/NY7 与 CA9/NY11，实际 ${JSON.stringify(rateSets)}`,
);
console.log(
  'R46-SPOT-02 省州费率二次保存 REST 形态 PASS（同名同省州二次 POST 成功，两条独立附加费各 2 行）',
);
console.log(`D45-01 FAMILY SPOTCHECK ALL PASS (${checks} assertions)`);
