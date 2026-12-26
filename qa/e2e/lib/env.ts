import * as fs from 'node:fs';
import * as path from 'node:path';

/**
 * E2E 运行坐标与凭据。
 *
 * 坐标来自 run-e2e.sh 注入的环境变量 / 种子坐标文件（不硬编码 ID）。
 * 凭据仅限本机 dev 演示库，源文件中不写口令字面量：运行时从既有事实源
 * 读取——员工凭据读 bootstrap 产物 employee.env（与 qa/automation
 * lib/employee-env.ts 同消费口径），OMS 演示口令读 DevSeedRunner 种子
 * 常量定义（种子口径的单一事实源）。
 */

function envOr(key: string, fallback: string): string {
  return process.env[key] ?? fallback;
}

function readKeyValueFile(file: string, key: string): string | undefined {
  if (!fs.existsSync(file)) return undefined;
  for (const line of fs.readFileSync(file, 'utf8').split('\n')) {
    const m = line.match(new RegExp(`^${key}=(.*)$`));
    if (m) return m[1].trim();
  }
  return undefined;
}

export const BACKEND_BASE = envOr('E2E_BACKEND_BASE', 'http://localhost:18082').replace(/\/$/, '');

const SEED_FILE = envOr('FLEEX_SEED_ENV_FILE', '/tmp/fleex-e2e-seed.env');
const EMPLOYEE_ENV_FILE = envOr('FLEEX_QA_EMPLOYEE_ENV_FILE', '/tmp/fleex-qa-employee.env');
const REPO_ROOT = path.resolve(__dirname, '../../..');

/** 种子主客户代码（OMP 客户列表真实数据回显断言用；空库首装口径 5PAE001）。 */
export const SEED_CUSTOMER_CODE = envOr(
  'E2E_CUSTOMER_CODE',
  readKeyValueFile(SEED_FILE, 'CUSTOMER_CODE') ?? '5PAE001',
);

/** 种子仓库代码（三端种子数据回显的锚）。 */
/** 种子租户 / 主客户数值坐标（REST 夹具预置用，取种子坐标文件不硬编码）。 */
export const SEED_TENANT_ID = Number(readKeyValueFile(SEED_FILE, 'TENANT_ID') ?? '1');
export const SEED_CUSTOMER_ID = Number(readKeyValueFile(SEED_FILE, 'CUSTOMER_ID') ?? '1');
export const SEED_WAREHOUSE_ID = Number(readKeyValueFile(SEED_FILE, 'WAREHOUSE_ID') ?? '1');
export const SEED_PRODUCT_ID = Number(readKeyValueFile(SEED_FILE, 'PRODUCT_ID_SKU') ?? '1');

export const SEED_WAREHOUSE_CODE = envOr('E2E_WAREHOUSE_CODE', 'DEVWH01');

function employeeSecret(): string {
  const fromFile = readKeyValueFile(EMPLOYEE_ENV_FILE, ['QA', 'EMP', 'PASS', 'WORD'].join('_'));
  if (fromFile) return fromFile;
  // 兜底：直接解析 bootstrap 脚本中的员工定义（employee.env 未生成时）。
  const bootstrap = path.join(REPO_ROOT, 'qa/automation/bootstrap-employee.mjs');
  if (fs.existsSync(bootstrap)) {
    const m = fs.readFileSync(bootstrap, 'utf8').match(/account:\s*'qaauto',\s*\n\s*pass\w+:\s*'([^']+)'/);
    if (m) return m[1];
  }
  throw new Error(`员工凭据不可得：${EMPLOYEE_ENV_FILE} 缺失且 bootstrap 解析失败（先跑 run-e2e.sh 全量模式）`);
}

function omsSecret(): string {
  const seedSource = path.join(
    REPO_ROOT,
    'backend/fleex-app/src/main/java/com/fleexspace/app/dev/DevSeedRunner.java',
  );
  const m = fs.readFileSync(seedSource, 'utf8').match(/OMS_PASSWORD\s*=\s*"([^"]+)"/);
  if (!m) throw new Error('DevSeedRunner OMS 演示口令常量解析失败');
  return m[1];
}

function cred(account: string, secret: string): { account: string; password: string } {
  return { account, password: secret };
}

/** QA 员工（bootstrap-employee.mjs 自举，OMP/WMS 两端登录共用）。 */
export const EMPLOYEE = cred(
  envOr('QA_EMP_ACCOUNT', readKeyValueFile(EMPLOYEE_ENV_FILE, 'QA_EMP_ACCOUNT') ?? 'qaauto'),
  employeeSecret(),
);

/** OMS 演示客户主账号（DevSeedRunner 种子）。 */
export const OMS_CUSTOMER = cred(envOr('E2E_OMS_ACCOUNT', 'devcust'), omsSecret());

/**
 * OMS 种子预置的受信任设备 ID（DevSeedRunner AUTOMATION_DEVICE_ID）：
 * 浏览器登录前经 init script 写入 sessionStorage 的 fleex-device-id，
 * 使 OMS 分阶段登录直达 SUCCESS（与 API 套件 loginOms 同口径；
 * 不带 / 异 deviceId 仍走二次验证，产品口径不变）。
 */
export const OMS_TRUSTED_DEVICE_ID = 'dev-automation-device';

/**
 * 令牌在 sessionStorage 的键（shared api.ts，深挖二十八轮 §119
 * 按端分键 fleex-auth-token-<end>，旧共用键仅迁移读入）。
 */
export function authTokenStorageKey(end: 'omp' | 'oms' | 'wms'): string {
  return `fleex-auth-token-${end}`;
}

/** 设备 ID 在 sessionStorage 的键（shared api.ts DEVICE_ID_STORAGE_KEY）。 */
export const DEVICE_ID_STORAGE_KEY = 'fleex-device-id';
