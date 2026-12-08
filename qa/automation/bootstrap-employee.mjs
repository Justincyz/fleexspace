#!/usr/bin/env node
/**
 * bootstrap-employee.mjs — QA 自动化员工账号自举（安全轮适配，2026-12-07）。
 *
 * 为什么需要：演示种子（DevSeedRunner）只建 OMS 客户账号、不建平台员工，
 * 而严格模式下 OMP/WMS 业务端点都要员工令牌；第一个员工只能在 legacy
 * 过渡开态下经 OMP「建角色 / 建员工」端点创建（与后端安全轮真服务抽验
 * §21.4 同一路径）。run-all.sh 全量模式在严格模式重启前自动执行本脚本；
 * SKIP_SERVER 模式下如需手动自举，先确保目标服务处于 legacy 开态再跑。
 *
 * 行为（幂等）：
 *   1) 先试登录（员工已存在则直接跳到第 4 步）；
 *   2) POST /api/omp/roles 建「QA自动化全权限角色」（权限取目录一级节点名，
 *      建角色时按权限树级联展开）；
 *   3) POST /api/omp/employees 建员工 qaauto 并绑角色；
 *   4) OMP / WMS 两端登录各验一次（两端都要能签发令牌）；
 *   5) 凭据写 /tmp/fleex-qa-employee.env（lib/employee-env.ts 消费）。
 *
 * 凭据常量与 fixtures/scenarios.ts 的 DEMO_CREDENTIALS.employee 同口径，
 * 仅限本机 dev 演示库。环境变量：FLEEX_API_BASE（默认 http://localhost:8080）、
 * FLEEX_SEED_ENV_FILE、FLEEX_QA_EMPLOYEE_ENV_FILE。
 */
import * as fs from 'node:fs';

const BASE = (process.env.FLEEX_API_BASE ?? 'http://localhost:8080').replace(/\/$/, '');
const SEED_FILE = process.env.FLEEX_SEED_ENV_FILE ?? '/tmp/fleex-dev-seed.env';
const OUT_FILE = process.env.FLEEX_QA_EMPLOYEE_ENV_FILE ?? '/tmp/fleex-qa-employee.env';

const EMP = {
  account: 'qaauto',
  password: 'QaAuto!2345',
  name: 'QA 自动化员工',
  roleName: 'QA自动化全权限角色',
  ompPermissions: ['客户管理', '产品审核', '仓库管理'],
  wmsPermissions: ['入库', '出库', '基础数据'],
};

function readTenantId() {
  if (!fs.existsSync(SEED_FILE)) {
    throw new Error(`缺少种子坐标文件 ${SEED_FILE}：先执行 scripts/dev-up.sh --seed`);
  }
  for (const line of fs.readFileSync(SEED_FILE, 'utf8').split('\n')) {
    const m = line.match(/^TENANT_ID=(.*)$/);
    if (m) return m[1].trim();
  }
  throw new Error(`种子坐标 TENANT_ID 缺失（文件 ${SEED_FILE}）`);
}

const tenantId = readTenantId();

async function call(method, path, { token, body } = {}) {
  const resp = await fetch(`${BASE}${path}`, {
    method,
    headers: {
      // 自举阶段服务处于 legacy 开态：建角色/员工靠租户头口径；
      // 登录端点本身也以租户头作租户定位（令牌口径下同样如此）。
      'X-Tenant-Id': tenantId,
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...(body !== undefined ? { 'Content-Type': 'application/json' } : {}),
    },
    body: body !== undefined ? JSON.stringify(body) : undefined,
  });
  const json = await resp.json().catch(() => ({}));
  return { status: resp.status, body: json };
}

async function tryLogin(end) {
  const r = await call('POST', `/api/${end}/auth/login`, {
    body: { account: EMP.account, password: EMP.password },
  });
  return r.status === 200 && r.body.code === '0' ? r.body.data.token : undefined;
}

async function main() {
  let token = await tryLogin('omp');
  if (!token) {
    const role = await call('POST', '/api/omp/roles', {
      body: {
        name: EMP.roleName,
        ompPermissions: EMP.ompPermissions,
        wmsPermissions: EMP.wmsPermissions,
      },
    });
    if (role.status !== 200 || role.body.code !== '0') {
      throw new Error(`建角色失败：HTTP ${role.status} ${JSON.stringify(role.body)}（目标服务须处于 legacy 过渡开态）`);
    }
    const emp = await call('POST', '/api/omp/employees', {
      body: { account: EMP.account, name: EMP.name, password: EMP.password, roleId: role.body.data.id },
    });
    if (emp.status !== 200 || emp.body.code !== '0') {
      throw new Error(`建员工失败：HTTP ${emp.status} ${JSON.stringify(emp.body)}`);
    }
    console.log(`[bootstrap] 已建角色 #${role.body.data.id} 与员工 ${EMP.account}（#${emp.body.data.id}）`);
    token = await tryLogin('omp');
    if (!token) throw new Error('员工建成后 OMP 登录仍失败');
  } else {
    console.log(`[bootstrap] 员工 ${EMP.account} 已存在，跳过创建`);
  }
  const wmsToken = await tryLogin('wms');
  if (!wmsToken) throw new Error('员工 WMS 端登录失败（角色 WMS 权限树应非空）');
  fs.writeFileSync(OUT_FILE, `QA_EMP_ACCOUNT=${EMP.account}\nQA_EMP_PASSWORD=${EMP.password}\n`);
  console.log(`[bootstrap] OMP/WMS 登录验证通过，凭据已写入 ${OUT_FILE}`);
}

main().catch((e) => {
  console.error(`[bootstrap] 失败：${e.message}`);
  process.exit(1);
});
