import { execFile } from 'node:child_process';
import * as fs from 'node:fs';
import * as os from 'node:os';
import * as path from 'node:path';
import { promisify } from 'node:util';
import {
  BACKEND_BASE,
  EMPLOYEE,
  OMS_CUSTOMER,
  OMS_TRUSTED_DEVICE_ID,
  SEED_CUSTOMER_ID,
  SEED_PRODUCT_ID,
  SEED_TENANT_ID,
  SEED_WAREHOUSE_CODE,
  SEED_WAREHOUSE_ID,
} from './env';

/**
 * B10 页面卷的 REST 夹具预置层（G1，2026-12-12）。
 *
 * 口径（qa/e2e/README 路线图 G1）：子账号/角色经 OMS 账号管理 REST
 * 预置，断言全走页面——本层只负责「有这样一个子账号」，不构成
 * 账号管理面的页面覆盖冒充。
 *
 * 唯一写例外 = 设备信任行：REST 建号的子账号不在种子信任名单内，
 * 二次验证验证码随机且只存哈希、黑盒不可达 verify 链（与
 * qa/automation lib/db 设备信任夹具同先例、FEATURE-MAP 多轮登记）。
 * 本层经仓库 scripts/DbTool.java 给该子账号补一行 oms_trusted_device
 * （设备 id 与种子一致），登录与全部断言仍走真实页面链路。
 * 连接坐标 = E2E 专用 PG（run-e2e.sh 注入 DEV_PG_* 环境覆盖，
 * 缺省回落本套件专用口径 15461 / fleex_e2e，绝不打 dev 库）。
 */

const execFileAsync = promisify(execFile);
const REPO_ROOT = path.resolve(__dirname, '../../..');

interface ApiBody<T> {
  code: string;
  message?: string;
  data: T;
}

async function api<T>(
  method: string,
  urlPath: string,
  opts: { token?: string; body?: unknown } = {},
): Promise<T> {
  const resp = await fetch(`${BACKEND_BASE}${urlPath}`, {
    method,
    headers: {
      'X-Tenant-Id': String(SEED_TENANT_ID),
      'Content-Type': 'application/json',
      ...(opts.token ? { Authorization: `Bearer ${opts.token}` } : {}),
    },
    body: opts.body === undefined ? undefined : JSON.stringify(opts.body),
  });
  const body = (await resp.json().catch(() => ({}))) as ApiBody<T>;
  if (resp.status !== 200 || body.code !== '0') {
    throw new Error(
      `夹具 REST 失败 ${method} ${urlPath}：HTTP ${resp.status} ${JSON.stringify(body)}`,
    );
  }
  return body.data;
}

let adminTokenCache: string | null = null;

/** 种子主客户管理员令牌（受信任设备直达，与页面登录同口径）。 */
export async function omsAdminToken(): Promise<string> {
  if (adminTokenCache) return adminTokenCache;
  const data = await api<{ stage: string; token?: string }>('POST', '/api/oms/auth/login', {
    body: {
      account: OMS_CUSTOMER.account,
      password: OMS_CUSTOMER.password,
      deviceId: OMS_TRUSTED_DEVICE_ID,
    },
  });
  if (data.stage !== 'SUCCESS' || !data.token) {
    throw new Error(`OMS 管理员夹具登录未直达：stage=${data.stage}`);
  }
  adminTokenCache = data.token;
  return data.token;
}

function jdbcClasspath(): string {
  const m2 = path.join(os.homedir(), '.m2', 'repository');
  const pgDir = path.join(m2, 'org', 'postgresql');
  const found: string[] = [];
  const walk = (dir: string) => {
    for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
      const p = path.join(dir, e.name);
      if (e.isDirectory()) walk(p);
      else if (e.name.startsWith('postgresql-') && e.name.endsWith('.jar') && !e.name.includes('sources'))
        found.push(p);
    }
  };
  walk(pgDir);
  const pgJar = found.sort().pop();
  if (!pgJar) throw new Error(`未在 ${pgDir} 找到 pgjdbc jar（先跑 run-e2e.sh 全量模式）`);
  return [
    pgJar,
    path.join(m2, 'com/kohlschutter/junixsocket/junixsocket-common/2.10.1/junixsocket-common-2.10.1.jar'),
    path.join(m2, 'com/kohlschutter/junixsocket/junixsocket-native-common/2.10.1/junixsocket-native-common-2.10.1.jar'),
  ].join(':');
}

async function runSql(sql: string): Promise<string[]> {
  const javaHome = process.env.JAVA_HOME ?? path.join(os.homedir(), 'workspace', 'tools', 'jdk21');
  const port = process.env.DEV_PG_PORT ?? '15461';
  const { stdout } = await execFileAsync(
    path.join(javaHome, 'bin', 'java'),
    ['-cp', jdbcClasspath(), path.join(REPO_ROOT, 'scripts', 'DbTool.java'), 'sql', sql],
    {
      env: {
        ...process.env,
        DEV_PG_PORT: port,
        DEV_PG_SOCKET: process.env.DEV_PG_SOCKET ?? `/tmp/.s.PGSQL.${port}`,
        DEV_PG_DB: process.env.DEV_PG_DB ?? 'fleex_e2e',
      },
      timeout: 60_000,
    },
  );
  return stdout.split('\n').map((l) => l.trim()).filter(Boolean);
}

const sqlStr = (v: string) => `'${v.replace(/'/g, "''")}'`;

export interface SubAccountFixture {
  account: string;
  password: string;
  roleId: number;
}

/**
 * 经 OMS 账号管理 REST 建角色（指定权限节点集）+ 子账号，并补设备信任行。
 * 账号/角色名带时间戳后缀防撞（套件可重跑）；口令复用种子演示口令值
 * （运行时读 DevSeedRunner 常量，不写字面量）。
 */
export async function createOmsSubAccountFixture(
  label: string,
  menuPermissions: string[],
): Promise<SubAccountFixture> {
  const token = await omsAdminToken();
  const suffix = `${Date.now().toString(36)}${Math.floor(Math.random() * 1296).toString(36)}`;
  const role = await api<{ id: number }>(
    'POST',
    `/api/oms/roles?account=${encodeURIComponent(OMS_CUSTOMER.account)}`,
    { token, body: { name: `B10-${label}-${suffix}`, menuPermissions } },
  );
  const account = `b10${label}${suffix}`.slice(0, 32);
  const created = await api<{ id: number; account: string }>(
    'POST',
    `/api/oms/accounts?account=${encodeURIComponent(OMS_CUSTOMER.account)}`,
    {
      token,
      body: {
        account,
        password: OMS_CUSTOMER.password,
        omsRoleId: role.id,
        warehouseScopeAll: true,
      },
    },
  );
  // 设备信任夹具（写例外，见文件头）：补一行使页面登录直达 SUCCESS。
  await runSql(
    `INSERT INTO oms_trusted_device (tenant_id, created_at, updated_at, created_by, account_id, device_id) ` +
      `SELECT ${SEED_TENANT_ID}, now(), now(), 'qa-e2e-fixture', ${created.id}, ${sqlStr(OMS_TRUSTED_DEVICE_ID)} ` +
      `WHERE NOT EXISTS (SELECT 1 FROM oms_trusted_device WHERE account_id=${created.id} AND device_id=${sqlStr(OMS_TRUSTED_DEVICE_ID)}) ` +
      `RETURNING id`,
  );
  return { account, password: OMS_CUSTOMER.password, roleId: role.id };
}

let employeeTokenCache: string | null = null;

/** QA 员工令牌（OMP 签发；G5/G6 的主数据与预警余额夹具预置用）。 */
export async function employeeToken(): Promise<string> {
  if (employeeTokenCache) return employeeTokenCache;
  const data = await api<{ token?: string }>('POST', '/api/omp/auth/login', {
    body: { account: EMPLOYEE.account, password: EMPLOYEE.password },
  });
  if (!data.token) throw new Error('员工夹具登录未回令牌');
  employeeTokenCache = data.token;
  return data.token;
}

/** 读种子主客户当前预警余额（G5 设值前留底、收尾恢复用）。 */
export async function seedCustomerWarningBalance(): Promise<number | null> {
  const token = await employeeToken();
  const customer = await api<{ warningBalance?: number | string | null }>(
    'GET',
    `/api/omp/customers/${SEED_CUSTOMER_ID}`,
    { token },
  );
  return customer.warningBalance == null ? null : Number(customer.warningBalance);
}

/** 经 OMP REST 设/清种子主客户预警余额（null = 未配置、不预警）。 */
export async function setSeedCustomerWarningBalance(value: number | null): Promise<void> {
  const token = await employeeToken();
  await api('POST', `/api/omp/customers/${SEED_CUSTOMER_ID}/warning-balance`, {
    token,
    body: { warningBalance: value },
  });
}

export interface WarehouseFixture {
  id: number;
  code: string;
  enabled: boolean;
}

/**
 * 经 OMP REST 建一座场景仓（编码带时间戳防撞）；enabled=false 时建后
 * 立即停用。G6 页面下拉断言以此为正/反对照，断言全走页面。
 */
export async function createWarehouseFixture(
  label: string,
  enabled: boolean,
): Promise<WarehouseFixture> {
  const token = await employeeToken();
  const suffix = `${Date.now().toString(36)}${Math.floor(Math.random() * 1296).toString(36)}`;
  const code = `B10${label}${suffix}`.toUpperCase().slice(0, 32);
  const created = await api<{ id: number; code: string; enabled: boolean }>(
    'POST',
    '/api/omp/warehouses',
    {
      token,
      body: {
        code,
        name: `B10 ${label} 场景仓 ${code}`,
        currency: 'USD',
        timezone: 'America/Los_Angeles',
      },
    },
  );
  if (!enabled) {
    const updated = await api<{ id: number; code: string; enabled: boolean }>(
      'PUT',
      `/api/omp/warehouses/${created.id}`,
      { token, body: { enabled: false } },
    );
    if (updated.enabled !== false) throw new Error(`场景仓 ${code} 停用回读仍为启用`);
    return updated;
  }
  return created;
}

/**
 * 经 OMS REST 建一单种子客户出库草稿（G7 页签计数数据变更夹具）：
 * 只负责制造「多了一单待提交」的真实数据变化，计数断言全走页面。
 */
export async function createSeedOutboundDraft(): Promise<{ id: number; docNo?: string }> {
  const token = await omsAdminToken();
  return api(
    'POST',
    `/api/oms/outbound-orders?account=${encodeURIComponent(OMS_CUSTOMER.account)}`,
    {
      token,
      body: {
        customerId: SEED_CUSTOMER_ID,
        warehouseId: SEED_WAREHOUSE_ID,
        channelCode: 'USPS',
        channelType: 'WAREHOUSE_LABEL',
        recipientName: 'B10 G7',
        recipientCountry: 'US',
        recipientState: 'CA',
        recipientCity: 'Los Angeles',
        recipientAddress: '1 Main St',
        recipientZip: '90012',
        currency: 'USD',
        lines: [{ productId: SEED_PRODUCT_ID, qty: 1 }],
      },
    },
  );
}

/**
 * 经 OMS REST 提交种子客户出库单（G7 TC-WP10-002 状态一致夹具）：
 * 只负责制造「单据已提交仓库」的真实状态变化，呈现断言全走页面。
 */
export async function submitSeedOutboundOrder(orderId: number): Promise<void> {
  const token = await omsAdminToken();
  await api(
    'POST',
    `/api/oms/outbound-orders/${orderId}/submit?account=${encodeURIComponent(OMS_CUSTOMER.account)}`,
    { token },
  );
}

export interface SeedStockSummary {
  stockInWarehouse: number;
  stockInTransit: number;
  stockTotalOmsCaliber: number;
  approvedProductCount: number;
}

/** 种子主客户 OMS 首页库存汇总 REST 真源（TC-WP10-007 页面回读对照）。 */
export async function seedStockSummary(): Promise<SeedStockSummary> {
  const token = await omsAdminToken();
  return api(
    'GET',
    `/api/oms/report/stock?account=${encodeURIComponent(OMS_CUSTOMER.account)}`,
    { token },
  );
}

export interface SeedBalanceWarningRow {
  currency: string;
  balance: number | string;
  creditLimit: number | string;
  orderableAmount: number | string;
  warningBalance: number | string | null;
}

/** 种子主客户逐币种资产 REST 真源（TC-WP10-006 首页资产卡对照）。 */
export async function seedBalanceWarningRows(): Promise<SeedBalanceWarningRow[]> {
  const token = await omsAdminToken();
  return api(
    'GET',
    `/api/oms/billing/balance-warning?account=${encodeURIComponent(OMS_CUSTOMER.account)}`,
    { token },
  );
}

export interface SelectableProductFixture {
  productId: number;
  sku: string;
  availableQty: number;
}

/** 种子仓出库可选产品 REST 真源（TC-WP10-004 选品弹窗对照）。 */
export async function seedSelectableProducts(): Promise<SelectableProductFixture[]> {
  const token = await omsAdminToken();
  return api(
    'GET',
    `/api/oms/outbound-orders/selectable-products?customerId=${SEED_CUSTOMER_ID}&warehouseId=${SEED_WAREHOUSE_ID}`,
    { token },
  );
}

/**
 * 经 REST 新建并审核一个无库存产品（TC-WP10-004 反对照）：
 * 已审核只决定 OMS 可用 SKU 主数据口径，不应使无可用库存产品进入
 * 出库选品弹窗。SKU 带时间戳防撞，套件可重跑。
 */
export async function createApprovedSeedProductWithoutStock(): Promise<{
  id: number;
  sku: string;
  status: string;
}> {
  const omsToken = await omsAdminToken();
  const suffix = `${Date.now().toString(36)}${Math.floor(Math.random() * 1296).toString(36)}`.toUpperCase();
  const sku = `B10-HOME-NOSTOCK-${suffix}`.slice(0, 48);
  const created = await api<{ id: number; sku: string; status: string }>(
    'POST',
    `/api/oms/products?customerId=${SEED_CUSTOMER_ID}&account=${encodeURIComponent(OMS_CUSTOMER.account)}`,
    {
      token: omsToken,
      body: {
        sku,
        name: `B10 首页口径无库存产品 ${suffix}`,
        lengthCm: 10,
        widthCm: 8,
        heightCm: 5,
        weightKg: 0.5,
        declaredPrice: 1,
        origin: 'CN',
        type: 'GENERAL',
      },
    },
  );
  // 种子主客户为免审口径时创建即 APPROVED；需审核时才走 OMP 审核。
  if (created.status === 'APPROVED') return created;
  if (created.status !== 'PENDING_REVIEW') {
    throw new Error(`无库存反对照产品创建后状态异常：${created.status}`);
  }
  const empToken = await employeeToken();
  const approved = await api<{ id: number; sku: string; status: string }>(
    'POST',
    `/api/omp/products/${created.id}/approve`,
    { token: empToken },
  );
  if (approved.status !== 'APPROVED') {
    throw new Error(`无库存反对照产品审核后状态异常：${approved.status}`);
  }
  return approved;
}

/**
 * 经 REST 新建、提交并审核一单种子产品入库预报（TC-WP10-007
 * 在途增量造景）：审核后进入 SUBMITTED，预报量应计入 OMS 首页在途。
 */
export async function createApprovedSeedInboundForecast(
  forecastQty: number,
): Promise<{ id: number; docNo?: string; status: string }> {
  const omsToken = await omsAdminToken();
  const suffix = `${Date.now().toString(36)}${Math.floor(Math.random() * 1296).toString(36)}`.toUpperCase();
  const created = await api<{ id: number; docNo?: string; status: string }>(
    'POST',
    `/api/oms/inbound-orders?account=${encodeURIComponent(OMS_CUSTOMER.account)}`,
    {
      token: omsToken,
      body: {
        customerId: SEED_CUSTOMER_ID,
        warehouseId: SEED_WAREHOUSE_ID,
        arrivalType: 'CARTON',
        trackingNo: `B10-HOME-${suffix}`,
        lines: [{ productId: SEED_PRODUCT_ID, forecastQty }],
      },
    },
  );
  await api(
    'POST',
    `/api/oms/inbound-orders/${created.id}/submit?account=${encodeURIComponent(OMS_CUSTOMER.account)}`,
    { token: omsToken },
  );
  const empToken = await employeeToken();
  const approved = await api<{ id: number; docNo?: string; status: string }>(
    'POST',
    `/api/omp/inbound-orders/${created.id}/approve`,
    { token: empToken },
  );
  if (approved.status !== 'SUBMITTED') {
    throw new Error(`入库预报审核后状态异常：${approved.status}`);
  }
  return approved;
}

export { SEED_CUSTOMER_ID };

// ---- 第 55 轮公告附件页面腿夹具（D0014） ----
// qaauto 角色无 OMP-7 节点，附件上传/移除/追溯下载服务端真校验
// （OMP-7.2.3/7.2.6、7.2.1）——经 REST 建具公告权限员工为页面
// 主体（同 Cucumber 第 55 轮身份造景口径）；公告本体六操作维持
// 过渡口径。OMS 腿的已发布带附件公告经 REST 预置、收尾废弃，
// 断言全走页面下载。

export interface AnnouncementAdminFixture {
  account: string;
  password: string;
  token: string;
}

let annAdminCache: AnnouncementAdminFixture | null = null;

/** 具公告详情/编辑/新建三节点的员工（进程内缓存，RUN 后缀隔离）。 */
export async function announcementAdminFixture(): Promise<AnnouncementAdminFixture> {
  if (annAdminCache) return annAdminCache;
  const token = await employeeToken();
  const suffix = Date.now().toString(36);
  const role = await api<{ id: number }>('POST', '/api/omp/roles', {
    token,
    body: {
      name: `R55公告管理员角色-${suffix}`,
      ompPermissions: ['OMP-7.2.1', 'OMP-7.2.3', 'OMP-7.2.6'],
      wmsPermissions: [],
    },
  });
  const account = `r55ann${suffix}`;
  const password = 'R55Ann!2345';
  await api('POST', '/api/omp/employees', {
    token,
    body: { account, name: 'R55公告管理员', password, roleId: role.id },
  });
  const data = await api<{ token?: string }>('POST', '/api/omp/auth/login', {
    body: { account, password },
  });
  if (!data.token) throw new Error('公告管理员夹具登录未回令牌');
  annAdminCache = { account, password, token: data.token };
  return annAdminCache;
}

export interface PublishedAnnouncementFixture {
  announcementId: number;
  attachmentId: number;
  title: string;
}

/** 预置一条已发布（全员）带 PDF 附件公告；bytes 由调用方钉下载一致。 */
export async function publishAnnouncementWithAttachmentFixture(
  fileName: string,
  bytes: Buffer,
): Promise<PublishedAnnouncementFixture> {
  const admin = await announcementAdminFixture();
  const title = `R55附件公告-${Date.now().toString(36)}`;
  const ann = await api<{ id: number }>('POST', '/api/omp/announcements', {
    token: admin.token,
    body: { title, contentHtml: '<p>R55 附件页面腿</p>', audience: 'ALL', permanent: true },
  });
  const form = new FormData();
  form.append('file', new Blob([new Uint8Array(bytes)]), fileName);
  const resp = await fetch(`${BACKEND_BASE}/api/omp/announcements/${ann.id}/attachments`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${admin.token}` },
    body: form,
  });
  const body = (await resp.json().catch(() => ({}))) as ApiBody<{ id: number }>;
  if (resp.status !== 200 || body.code !== '0') {
    throw new Error(`夹具附件上传失败：HTTP ${resp.status} ${JSON.stringify(body)}`);
  }
  await api('POST', `/api/omp/announcements/${ann.id}/publish`, { token: admin.token });
  return { announcementId: ann.id, attachmentId: body.data.id, title };
}

/** 废弃夹具公告至终态（OMS 不再可见，避免污染后续页面腿）。 */
export async function discardAnnouncementFixture(announcementId: number): Promise<void> {
  const admin = await announcementAdminFixture();
  await api('POST', `/api/omp/announcements/${announcementId}/discard`, { token: admin.token });
}

/** 预置一条已发布（全员、常驻）指定正文公告（第 79 轮消毒渲染页面腿）。 */
export async function publishAnnouncementContentFixture(
  title: string,
  contentHtml: string,
): Promise<{ announcementId: number; title: string }> {
  const admin = await announcementAdminFixture();
  const ann = await api<{ id: number }>('POST', '/api/omp/announcements', {
    token: admin.token,
    body: { title, contentHtml, audience: 'ALL', permanent: true },
  });
  await api('POST', `/api/omp/announcements/${ann.id}/publish`, { token: admin.token });
  return { announcementId: ann.id, title };
}

export interface EmployeeFixture {
  account: string;
  password: string;
  token: string;
}

/** 经 REST 建指定权限员工夹具（第 79 轮仓租费锁藏页面腿：持报价设置节点）。 */
export async function employeeFixture(
  label: string,
  ompPermissions: string[],
  wmsPermissions: string[] = [],
): Promise<EmployeeFixture> {
  const token = await employeeToken();
  const suffix = `${Date.now().toString(36)}${Math.floor(Math.random() * 1296).toString(36)}`;
  const role = await api<{ id: number }>('POST', '/api/omp/roles', {
    token,
    body: { name: `E2E-${label}角色-${suffix}`, ompPermissions, wmsPermissions },
  });
  const account = `e2e${label}${suffix}`.slice(0, 32);
  const password = 'E2eFix!2345';
  await api('POST', '/api/omp/employees', {
    token,
    body: { account, name: `E2E ${label} 员工`, password, roleId: role.id },
  });
  const data = await api<{ token?: string }>('POST', '/api/omp/auth/login', {
    body: { account, password },
  });
  if (!data.token) throw new Error(`员工夹具 ${label} 登录未回令牌`);
  return { account, password, token: data.token };
}

// ---- 第 56 轮外部对接一期页面腿夹具（D0015，frontend/README §62/§63） ----

export interface IntegrationAdminFixture {
  account: string;
  password: string;
  token: string;
}

let intAdminCache: IntegrationAdminFixture | null = null;

/** 具 OMP-11.7 对接管理权限员工夹具（qaauto 无此节点，服务端真校验）。 */
export async function integrationAdminFixture(): Promise<IntegrationAdminFixture> {
  if (intAdminCache) return intAdminCache;
  const token = await employeeToken();
  const suffix = Date.now().toString(36);
  const role = await api<{ id: number }>('POST', '/api/omp/roles', {
    token,
    body: {
      name: `R56对接管理员角色-${suffix}`,
      ompPermissions: ['OMP-11.7'],
      wmsPermissions: [],
    },
  });
  const account = `r56int${suffix}`;
  const password = 'R56Int!2345';
  await api('POST', '/api/omp/employees', {
    token,
    body: { account, name: 'R56对接管理员', password, roleId: role.id },
  });
  const data = await api<{ token?: string }>('POST', '/api/omp/auth/login', {
    body: { account, password },
  });
  if (!data.token) throw new Error('对接管理员夹具登录未回令牌');
  intAdminCache = { account, password, token: data.token };
  return intAdminCache;
}

let routingAdminCache: IntegrationAdminFixture | null = null;

/** 具 OMP-6.4 物流优选权限员工夹具（qaauto 无此节点，服务端真校验，第 66 轮）。 */
export async function routingAdminFixture(): Promise<IntegrationAdminFixture> {
  if (routingAdminCache) return routingAdminCache;
  const token = await employeeToken();
  const suffix = Date.now().toString(36);
  const role = await api<{ id: number }>('POST', '/api/omp/roles', {
    token,
    body: {
      name: `R66物流优选角色-${suffix}`,
      ompPermissions: ['OMP-6.4'],
      wmsPermissions: [],
    },
  });
  const account = `r66route${suffix}`;
  const password = 'R66Route!2345';
  await api('POST', '/api/omp/employees', {
    token,
    body: { account, name: 'R66物流优选管理员', password, roleId: role.id },
  });
  const data = await api<{ token?: string }>('POST', '/api/omp/auth/login', {
    body: { account, password },
  });
  if (!data.token) throw new Error('物流优选管理员夹具登录未回令牌');
  routingAdminCache = { account, password, token: data.token };
  return routingAdminCache;
}

export interface IntegrationConnectionFixture {
  connectionId: number;
  sourceSystemCode: string;
  appKey: string;
  secret: string;
}

/** REST 预置已开通连接（页面腿二造景；连接开通本身的页面覆盖在腿一）。 */
export async function openIntegrationConnectionFixture(
  callbackUrl?: string,
): Promise<IntegrationConnectionFixture> {
  const admin = await integrationAdminFixture();
  const sourceSystemCode = `R56E2E-${Date.now().toString(36).toUpperCase()}`;
  const conn = await api<{ id: number }>('POST', '/api/omp/integration/connections', {
    token: admin.token,
    body: {
      customerId: SEED_CUSTOMER_ID,
      sourceSystemCode,
      environment: 'PRODUCTION',
      warehouseIds: [SEED_WAREHOUSE_ID],
      directRelease: false,
      ...(callbackUrl ? { callbackUrl } : {}),
    },
  });
  const issued = await api<{ appKey: string; secret: string }>(
    'POST',
    `/api/omp/integration/connections/${conn.id}/approve`,
    { token: admin.token },
  );
  return { connectionId: conn.id, sourceSystemCode, appKey: issued.appKey, secret: issued.secret };
}

/** 以连接凭证签名推一单（外部 ERP 角色；断言仍走页面）。 */
export async function pushSignedOrderFixture(
  appKey: string,
  secret: string,
  externalOrderNo: string,
  lines: Array<Record<string, unknown>>,
): Promise<{ outcome: string; status: string; poolDocNo?: string }> {
  const { createHmac } = await import('node:crypto');
  const body = JSON.stringify({
    externalOrderNo,
    businessIdentityKey: `PLAT-${externalOrderNo}`,
    platformOrderNo: `PLAT-${externalOrderNo}`,
    externalWarehouseCode: SEED_WAREHOUSE_CODE,
    externalChannelCode: 'USPS',
    recipientName: 'Buyer',
    recipientCountry: 'US',
    recipientState: 'CA',
    recipientCity: 'Los Angeles',
    recipientAddress: '1 Main St',
    recipientZip: '90210',
    lines,
  });
  const ts = String(Math.floor(Date.now() / 1000));
  const signature = createHmac('sha256', secret).update(`${ts}.${body}`).digest('hex');
  const resp = await fetch(`${BACKEND_BASE}/openapi/v1/orders`, {
    method: 'POST',
    headers: {
      'X-App-Key': appKey,
      'X-Timestamp': ts,
      'X-Signature': signature,
      'Content-Type': 'application/json',
    },
    body,
  });
  const parsed = (await resp.json().catch(() => ({}))) as ApiBody<{
    outcome: string;
    status: string;
    poolDocNo?: string;
  }>;
  if (resp.status !== 200 || parsed.code !== '0' || !parsed.data) {
    throw new Error(`夹具推单失败：HTTP ${resp.status} ${JSON.stringify(parsed)}`);
  }
  return parsed.data;
}

/** 以连接凭证签名推一单预报（外部 ERP 角色；第 60 轮预报池页面腿造景）。 */
export async function pushSignedForecastFixture(
  appKey: string,
  secret: string,
  kind: 'inbound' | 'return',
  externalForecastNo: string,
  lines: Array<Record<string, unknown>>,
): Promise<{ outcome: string; status: string; poolDocNo?: string; documentDocNo?: string }> {
  const { createHmac } = await import('node:crypto');
  const body = JSON.stringify({
    externalForecastNo,
    businessIdentityKey: `FC-${externalForecastNo}`,
    externalWarehouseCode: SEED_WAREHOUSE_CODE,
    trackingNo: `TRK-${externalForecastNo}`,
    ...(kind === 'inbound' ? { arrivalType: 'CARTON' } : { returnType: 'BUYER' }),
    lines,
  });
  const ts = String(Math.floor(Date.now() / 1000));
  const signature = createHmac('sha256', secret).update(`${ts}.${body}`).digest('hex');
  const resp = await fetch(
    `${BACKEND_BASE}/openapi/v1/${kind === 'inbound' ? 'inbound-forecasts' : 'return-forecasts'}`,
    {
      method: 'POST',
      headers: {
        'X-App-Key': appKey,
        'X-Timestamp': ts,
        'X-Signature': signature,
        'Content-Type': 'application/json',
      },
      body,
    },
  );
  const parsed = (await resp.json().catch(() => ({}))) as ApiBody<{
    outcome: string;
    status: string;
    poolDocNo?: string;
    documentDocNo?: string;
  }>;
  if (resp.status !== 200 || parsed.code !== '0' || !parsed.data) {
    throw new Error(`夹具推预报失败：HTTP ${resp.status} ${JSON.stringify(parsed)}`);
  }
  return parsed.data;
}


// ---- 第 58 轮三端首页真实数据页面腿真源（WP-10 盘点 #1–#5） ----

export interface OmpHomeSummary {
  scope: string;
  customerTotal: number;
  customerActive: number;
  customerPending: number;
  customerDisabled: number;
  warehouseTotal: number;
  warehouseEnabled: number;
  zoneTotal: number;
  zoneEnabled: number;
  locationTotal: number;
  locationEnabled: number;
  pendingReviewProductCount: number;
  employeeTotal: number;
  employeeEnabled: number;
  availableSkuCount: number;
  availableSkuCaliber: string;
  stockInWarehouseTotal: number;
  stockInWarehouseCaliber: string;
}

/** OMP 首页汇总 REST 真源（全租户范围；页面数值/口径名对照）。 */
export async function ompHomeSummary(): Promise<OmpHomeSummary> {
  const token = await employeeToken();
  return api('GET', '/api/omp/home/summary', { token });
}

export interface WmsHomeSummary {
  scope: string;
  warehouseId: number;
  availableSkuCount: number;
  availableSkuCaliber: string;
  stockInWarehouseTotal: number;
  stockInWarehouseCaliber: string;
  pendingReceivingCount: number;
  pendingPutawayCount: number;
  pendingOutboundCount: number;
  pendingInterceptionCount: number;
  pendingRelabelCount: number;
}

/** WMS 首页汇总 REST 真源（当前种子仓库；五队列/两值页面对照）。 */
export async function wmsHomeSummary(): Promise<WmsHomeSummary> {
  const token = await employeeToken();
  return api('GET', `/api/wms/home/summary?warehouseId=${SEED_WAREHOUSE_ID}`, { token });
}

// ---- 第 59 轮首页区间单量/费用卡页面腿真源（WP-10 盘点 #6/#7，D0016） ----

export interface HomeRangeFeeRow {
  currency: string;
  amount: number;
  documentCount: number;
}

export interface HomeRangeSummary {
  scope: string;
  warehouseId?: number;
  customerId?: number;
  from: string;
  to: string;
  dayAttribution: string;
  serverTimezone: string;
  inboundOrderCount: number;
  outboundOrderCount: number;
  feeCaliber: string;
  feeCaliberLabel: string;
  feesByCurrency: HomeRangeFeeRow[];
}

export interface HomeRangeQuery {
  from?: string;
  to?: string;
  feeCaliber?: 'INCURRED' | 'SETTLED';
}

function rangeParams(q: HomeRangeQuery): URLSearchParams {
  const p = new URLSearchParams();
  if (q.from) p.set('from', q.from);
  if (q.to) p.set('to', q.to);
  if (q.feeCaliber) p.set('feeCaliber', q.feeCaliber);
  return p;
}

/** OMP 首页区间汇总 REST 真源（全租户；默认近 7 日）。 */
export async function ompHomeRange(q: HomeRangeQuery = {}): Promise<HomeRangeSummary> {
  const token = await employeeToken();
  return api('GET', `/api/omp/home/range?${rangeParams(q)}`, { token });
}

/** WMS 首页区间汇总 REST 真源（当前种子仓库）。 */
export async function wmsHomeRange(q: HomeRangeQuery = {}): Promise<HomeRangeSummary> {
  const token = await employeeToken();
  const p = rangeParams(q);
  p.set('warehouseId', String(SEED_WAREHOUSE_ID));
  return api('GET', `/api/wms/home/range?${p}`, { token });
}

/** OMS 首页区间汇总 REST 真源（种子客户管理员账号定界）。 */
export async function omsHomeRange(q: HomeRangeQuery = {}): Promise<HomeRangeSummary> {
  const token = await omsAdminToken();
  const p = rangeParams(q);
  p.set('account', OMS_CUSTOMER.account);
  return api('GET', `/api/oms/home/range?${p}`, { token });
}

// ------------------------------------------------------------ 第 62 轮 A14–A21 页面腿夹具
// 口径：盘点 A14 确认框 testid / A15 方案缩短确认（TC-WP07-017）/
// A17 分区行增删 / A18 OMS 详情异常表 / A19 箱·退货库存页 /
// A20 新建当场选 / A21 OMS 通用费用明细（frontend §70/§71、
// backend §89/§90）。本层只预置真实数据，断言全走页面；
// 通用费用记账须财务权限身份（qaauto 无 OMP-10.1.7，同
// Cucumber generic-fee 卷口径建角色/员工以本人令牌记账）。

const r62Suffix = () =>
  `${Date.now().toString(36)}${Math.floor(Math.random() * 1296).toString(36)}`;

export interface BoxStockFixture {
  boxBarcode: string;
  qtyPerBox: number;
}

/** 种子仓按箱入库上架 1 箱（箱条码唯一），供箱库存页查询呈现。 */
export async function createBoxStockFixture(): Promise<BoxStockFixture> {
  const token = await employeeToken();
  const oms = await omsAdminToken();
  const suffix = r62Suffix();
  const boxBarcode = `R62-BOX-${suffix}`;
  const qtyPerBox = 6;
  const inbound = await api<{ id: number }>(
    'POST',
    `/api/oms/inbound-orders?account=${encodeURIComponent(OMS_CUSTOMER.account)}`,
    {
      token: oms,
      body: {
        customerId: SEED_CUSTOMER_ID,
        warehouseId: SEED_WAREHOUSE_ID,
        arrivalType: 'CARTON',
        trackingNo: `R62-IN-${suffix}`,
        lines: [{ productId: SEED_PRODUCT_ID, forecastQty: qtyPerBox }],
      },
    },
  );
  await api(
    'POST',
    `/api/oms/inbound-orders/${inbound.id}/submit?account=${encodeURIComponent(OMS_CUSTOMER.account)}`,
    { token: oms },
  );
  await api('POST', `/api/omp/inbound-orders/${inbound.id}/approve`, { token });
  await api('POST', '/api/wms/inbound-orders/receive-box', {
    token,
    body: {
      orderId: inbound.id,
      boxMarkNo: `R62-MARK-${suffix}`,
      productId: SEED_PRODUCT_ID,
      qty: qtyPerBox,
      confirmOverReceipt: false,
      boxBarcode,
      asBox: true,
    },
  });
  await api('POST', `/api/wms/inbound-orders/${inbound.id}/finish-receiving`, { token });
  const zones = await api<Array<{ id: number; type: string; systemVirtual: boolean }>>(
    'GET',
    `/api/omp/warehouses/${SEED_WAREHOUSE_ID}/zones`,
    { token },
  );
  const positive = zones.find((z) => z.type === 'POSITIVE' && !z.systemVirtual);
  if (!positive) throw new Error('种子仓未找到正品库区');
  const locations = await api<Array<{ id: number; systemVirtual: boolean; enabled: boolean }>>(
    'GET',
    `/api/omp/zones/${positive.id}/locations`,
    { token },
  );
  const loc = locations.find((l) => !l.systemVirtual && l.enabled);
  if (!loc) throw new Error('种子正品库区未找到可用库位');
  const pos = await api<Array<{ id: number }>>(
    'GET',
    `/api/wms/inbound-orders/${inbound.id}/putaway-orders`,
    { token },
  );
  const lines = await api<Array<{ id: number }>>(
    'GET',
    `/api/wms/putaway-orders/${pos[0].id}/lines`,
    { token },
  );
  await api('POST', `/api/wms/putaway-orders/${pos[0].id}/complete-line`, {
    token,
    body: { lineId: lines[0].id, locationId: loc.id, qty: qtyPerBox },
  });
  return { boxBarcode, qtyPerBox };
}

/** 未分区邮编建单提交落异常（ZONE_WEIGH_VALIDATION），供 OMS 详情异常表。 */
export async function createAbnormalOutboundFixture(): Promise<{ id: number; docNo: string }> {
  const token = await omsAdminToken();
  const order = await api<{ id: number; docNo: string }>(
    'POST',
    `/api/oms/outbound-orders?account=${encodeURIComponent(OMS_CUSTOMER.account)}`,
    {
      token,
      body: {
        customerId: SEED_CUSTOMER_ID,
        warehouseId: SEED_WAREHOUSE_ID,
        channelCode: 'USPS',
        channelType: 'WAREHOUSE_LABEL',
        recipientName: 'R62 Abnormal',
        recipientCountry: 'US',
        recipientState: 'IL',
        recipientCity: 'Chicago',
        recipientAddress: '1 Main St',
        recipientZip: '60601',
        currency: 'USD',
        lines: [{ productId: SEED_PRODUCT_ID, qty: 1 }],
      },
    },
  );
  await api(
    'POST',
    `/api/oms/outbound-orders/${order.id}/submit?account=${encodeURIComponent(OMS_CUSTOMER.account)}`,
    { token },
  );
  return order;
}

export interface GenericFeeFixture {
  id: number;
  docNo: string;
  amount: number;
  remark: string;
  voidRecord: () => Promise<void>;
}

/** 财务身份为种子客户记一笔通用费用（未出账），供 OMS 明细页呈现；voidRecord 清理。 */
export async function createGenericFeeFixture(): Promise<GenericFeeFixture> {
  const admin = await employeeToken();
  const suffix = r62Suffix();
  const role = await api<{ id: number }>('POST', '/api/omp/roles', {
    token: admin,
    body: { name: `R62通用费用-${suffix}`, ompPermissions: ['OMP-10.1.7', 'OMP-10.1.1'], wmsPermissions: [] },
  });
  const account = `r62fin${suffix}`.slice(0, 32);
  await api('POST', '/api/omp/employees', {
    token: admin,
    body: { account, name: `R62财务-${suffix}`, password: EMPLOYEE.password, roleId: role.id },
  });
  const login = await api<{ token: string }>('POST', '/api/omp/auth/login', {
    body: { account, password: EMPLOYEE.password },
  });
  const remark = `R62通用费用明细-${suffix}`;
  const amount = 19.75;
  const record = await api<{ id: number; docNo: string }>('POST', '/api/omp/generic-fee-records', {
    token: login.token,
    body: { customerId: SEED_CUSTOMER_ID, amount, currency: 'USD', remark },
  });
  return {
    id: record.id,
    docNo: record.docNo,
    amount,
    remark,
    voidRecord: async () => {
      await api('POST', `/api/omp/generic-fee-records/${record.id}/void`, {
        token: login.token,
        body: { reason: 'R62 E2E 清理' },
      });
    },
  };
}

/** 建唯一名平台角色，供新建员工当场选角色页面腿点选。 */
export async function createRoleFixture(): Promise<{ id: number; name: string }> {
  const token = await employeeToken();
  const name = `R62角色-${r62Suffix()}`;
  const role = await api<{ id: number; name: string }>('POST', '/api/omp/roles', {
    token,
    body: { name, ompPermissions: ['OMP-15'], wmsPermissions: [] },
  });
  return { id: role.id, name: role.name };
}

/** 按账号查员工详情角色 id（新建员工选角色落库对照）。 */
export async function employeeRoleIdByAccount(account: string): Promise<number | null> {
  const token = await employeeToken();
  // D-151-01：同 D-150-01 客户口径——keyword 模糊匹配随种子增长把目标挤出
  // 首 10 条，按 total 穷尽翻页精确找全，失败带诊断（total/已查页数）。
  let row: { id: number; account: string } | undefined;
  let total = 0;
  let pages = 0;
  for (let p = 0; !row; p++) {
    const page = await api<{
      items: Array<{ id: number; account: string }>;
      total: number;
    }>('GET', `/api/omp/employees?page=${p}&size=200`, { token });
    total = page.total;
    pages = p + 1;
    row = page.items.find((e) => e.account === account);
    if (page.items.length === 0 || (p + 1) * 200 >= page.total) break;
  }
  // D-151-01：未找到返回 null 而非抛错——expect.poll 遇抛错即失败不重试，
  // 创建落库可见性有延迟时须让 poll 等到超时才判失败（断言不变）。
  if (!row) {
    console.warn(`员工列表未找到账号 ${account}（total=${total}，已查 ${pages} 页）`);
    return null;
  }
  const detail = await api<{ roleId?: number | null }>('GET', `/api/omp/employees/${row.id}`, {
    token,
  });
  return detail.roleId ?? null;
}

/** 按客户名查绑定负责员工账号（新建客户当场选落库对照）。 */
export async function responsibleAccountByCustomerName(
  customerName: string,
): Promise<string | null> {
  const token = await employeeToken();
  // D-150-01：客户列表无 keyword 参数，种子增长后新建客户落首200条外——按 total 翻页找全。
  let row: { id: number; name: string } | undefined;
  let total = 0;
  let pages = 0;
  for (let p = 0; !row; p++) {
    const page = await api<{ items: Array<{ id: number; name: string }>; total: number }>(
      'GET',
      `/api/omp/customers?page=${p}&size=200`,
      { token },
    );
    total = page.total;
    pages = p + 1;
    row = page.items.find((c) => c.name === customerName);
    if (page.items.length === 0 || (p + 1) * 200 >= page.total) break;
  }
  if (!row) {
    console.warn(`客户列表未找到客户 ${customerName}（total=${total}，已查 ${pages} 页）`);
    return null;
  }
  const binding = await api<{ employeeAccount?: string | null }>(
    'GET',
    `/api/omp/customers/${row.id}/responsible-employee`,
    { token },
  );
  return binding.employeeAccount ?? null;
}

export interface IsolatedWarehouseLocationsFixture {
  warehouseId: number;
  warehouseCode: string;
  enabledLocationCode: string;
  disabledLocationCode: string;
}

/**
 * 第 65 轮 A26 夹具：隔离仓 + 正品区 + 启用/停用两库位。
 * 库位停用无 REST 面（契约仅删除），停用态经 DbTool 直写
 * md_location.enabled=false（同设备信任夹具先例，黑盒不可达
 * 造景，页面断言仍走真浏览器选择器）。
 */
export async function createIsolatedWarehouseLocationsFixture(): Promise<IsolatedWarehouseLocationsFixture> {
  const token = await employeeToken();
  const suffix = `${Date.now().toString(36)}${Math.floor(Math.random() * 1296).toString(36)}`.toUpperCase();
  const warehouseCode = `R65W${suffix}`.slice(0, 24);
  const wh = await api<{ id: number; code: string }>('POST', '/api/omp/warehouses', {
    token,
    body: { code: warehouseCode, name: `R65 隔离仓 ${warehouseCode}`, currency: 'USD', timezone: 'America/Los_Angeles' },
  });
  const zone = await api<{ id: number }>('POST', `/api/omp/warehouses/${wh.id}/zones`, {
    token,
    body: { code: `${warehouseCode}-A01`, type: 'POSITIVE' },
  });
  const enabledLocationCode = `${warehouseCode}-ON01`;
  const disabledLocationCode = `${warehouseCode}-OFF01`;
  await api('POST', `/api/omp/zones/${zone.id}/locations`, {
    token,
    body: { code: enabledLocationCode, systemVirtual: false },
  });
  const disabled = await api<{ id: number }>('POST', `/api/omp/zones/${zone.id}/locations`, {
    token,
    body: { code: disabledLocationCode, systemVirtual: false },
  });
  await runSql(
    `UPDATE md_location SET enabled=false WHERE id=${disabled.id} RETURNING id`,
  );
  return { warehouseId: wh.id, warehouseCode, enabledLocationCode, disabledLocationCode };
}

/**
 * 第 86 轮流水夹具：OMS 提交充值 + OMP 审核入账，落一条真实
 * RECHARGE_CREDIT 流水（备注含流水号 serialNo）。frontend §91
 * 资产页流水改 real 分页取数后，种子客户本身无流水行，页面
 * 回显断言须以真实夹具流水为锚（旧 mock 演示链 RC-261124-001
 * 不再呈现于 real 模式）。
 */
export async function seedRechargeFlowFixture(
  serialNo: string,
): Promise<{ serialNo: string; docNo?: string }> {
  const oms = await omsAdminToken();
  const order = await api<{ id: number; docNo?: string }>(
    'POST',
    `/api/oms/billing/recharges?account=${encodeURIComponent(OMS_CUSTOMER.account)}&customerId=${SEED_CUSTOMER_ID}`,
    { token: oms, body: { currency: 'USD', amount: 0.01, serialNo } },
  );
  const emp = await employeeToken();
  const approved = await api<{ docNo?: string }>(
    'POST',
    `/api/omp/recharges/${order.id}/approve`,
    { token: emp, body: {} },
  );
  return { serialNo, docNo: approved.docNo ?? order.docNo };
}

/**
 * 第 105 轮契约缺口三面夹具：经 OMP REST 建唯一分区方案+运费
 * 模板（挂该方案）+燃油表，运费设置三页签列表呈现断言全走
 * 页面（E2E 种子无方案/模板/燃油表，空态表不呈现）。
 */
export async function createFreightSetupFixture(): Promise<{
  schemeName: string;
  templateName: string;
  fuelName: string;
}> {
  const token = await employeeToken();
  const suffix = Date.now().toString(36).toUpperCase();
  const schemeName = `R105分区${suffix}`;
  const templateName = `R105模板${suffix}`;
  const fuelName = `R105燃油${suffix}`;
  const scheme = await api<{ scheme: { id: number } }>('POST', '/api/omp/freight/zone-schemes', {
    token,
    body: {
      name: schemeName,
      country: 'US',
      rows: [{ zoneCode: 'Z2', matchType: 'RANGE', zipFrom: '90000', zipTo: '96199' }],
    },
  });
  await api('POST', '/api/omp/freight/templates', {
    token,
    body: {
      name: templateName,
      zoneSchemeId: scheme.scheme.id,
      method: 'BAND_TOTAL',
      unitSystem: 'KG',
      divisor: 5000,
      weightCarry: false,
    },
  });
  await api('POST', '/api/omp/freight/fuel-rate-tables', {
    token,
    body: { sourceCode: `R105-${suffix}`, name: fuelName },
  });
  return { schemeName, templateName, fuelName };
}

/**
 * 第 106 轮剩余契约面夹具：经 OMP REST 建唯一分区方案+运费
 * 模板（导入两分区两段段表）+燃油表（乱序追加两段）+物流费
 * +附加费（携带最低计费重 10、窗口/省州子行），运费设置
 * 段表/燃油段回读呈现与附加费编辑断言全走页面。
 */
export async function createFreightGaps2Fixture(): Promise<{
  templateName: string;
  fuelName: string;
  freightName: string;
  surchargeId: number;
  surchargeName: string;
}> {
  const token = await employeeToken();
  const suffix = `${Date.now().toString(36)}${Math.floor(Math.random() * 1296).toString(36)}`.toUpperCase();
  const schemeName = `R106分区${suffix}`;
  const templateName = `R106模板${suffix}`;
  const fuelName = `R106燃油${suffix}`;
  const freightName = `R106物流费${suffix}`;
  const surchargeName = `R106附加费${suffix}`;
  const scheme = await api<{ scheme: { id: number } }>('POST', '/api/omp/freight/zone-schemes', {
    token,
    body: {
      name: schemeName,
      country: 'US',
      rows: [
        { zoneCode: 'Z2', matchType: 'RANGE', zipFrom: '90000', zipTo: '96199' },
        { zoneCode: 'Z3', matchType: 'RANGE', zipFrom: '97000', zipTo: '97999' },
      ],
    },
  });
  const template = await api<{ id: number }>('POST', '/api/omp/freight/templates', {
    token,
    body: {
      name: templateName,
      zoneSchemeId: scheme.scheme.id,
      method: 'BAND_TOTAL',
      unitSystem: 'KG',
      divisor: 5000,
      weightCarry: false,
    },
  });
  await api('POST', `/api/omp/freight/templates/${template.id}/bands/import`, {
    token,
    body: {
      targetUnit: 'KG',
      overwriteConfirmed: false,
      rows: [
        { rowNo: 1, endWeight: 2, unit: 'KG', priceByZone: { Z3: 8.5, Z2: 7.25 } },
        { rowNo: 2, endWeight: 1, unit: 'KG', priceByZone: { Z3: 6.5, Z2: 5.25 } },
      ],
    },
  });
  const fuel = await api<{ id: number }>('POST', '/api/omp/freight/fuel-rate-tables', {
    token,
    body: { sourceCode: `R106-${suffix}`, name: fuelName },
  });
  await api('POST', `/api/omp/freight/fuel-rate-tables/${fuel.id}/rows`, {
    token,
    body: { periodFrom: '2026-02-01', periodTo: '2026-02-28', ratePct: 31.5 },
  });
  await api('POST', `/api/omp/freight/fuel-rate-tables/${fuel.id}/rows`, {
    token,
    body: { periodFrom: '2026-01-01', periodTo: '2026-01-31', ratePct: 29.25 },
  });
  const freight = await api<{ id: number }>('POST', '/api/omp/freight/freights', {
    token,
    body: {
      name: freightName,
      channelCode: `R106-${suffix}`,
      method: 'BAND_TOTAL',
      unitSystem: 'KG',
      divisor: 5000,
      weightCarry: false,
    },
  });
  await api('POST', '/api/omp/freight/surcharges', {
    token,
    body: {
      freightId: freight.id,
      name: surchargeName,
      category: 'GENERAL',
      calcType: 'FIXED',
      amount: 5.5,
      minBillingWeight: 10,
      sortOrder: 3,
      windows: [{ fromDate: '2026-11-01', toDate: '2026-12-31' }],
      provinceRates: [{ province: 'CA', ratePct: 2.5 }],
    },
  });
  const views = await api<Array<{ surcharge: { id: number; name: string } }>>(
    'GET',
    `/api/omp/freight/freights/${freight.id}/surcharges`,
    { token },
  );
  const view = views.find((v) => v.surcharge.name === surchargeName);
  if (!view) throw new Error(`R106 夹具附加费回读缺失：${JSON.stringify(views)}`);
  return { templateName, fuelName, freightName, surchargeId: view.surcharge.id, surchargeName };
}

/**
 * 第 109 轮夹具：种子仓预置一单认领（跟踪号带时间戳），到仓扫描页
 * 真列表（backend §139）应回读呈现既有台账，非本次会话创建。
 */
export async function createClaimFixture(): Promise<{ trackingNo: string }> {
  const token = await employeeToken();
  const locations = await api<Array<{ id: number; code: string }>>(
    'GET',
    `/api/wms/locations?warehouseId=${SEED_WAREHOUSE_ID}`,
    { token },
  );
  if (!locations.length) throw new Error('种子仓无库位，认领夹具不可建');
  const trackingNo = `R109-E2E-${Date.now().toString(36).toUpperCase()}`;
  await api('POST', '/api/wms/claims', {
    token,
    body: {
      warehouseId: SEED_WAREHOUSE_ID,
      trackingNo,
      stagingLocationId: locations[0].id,
    },
  });
  return { trackingNo };
}

/**
 * 第 110 轮夹具：种子仓预置 12 单认领（跟踪号同前缀），到仓扫描页
 * 分页控件（frontend §110）总数应 ≥12、翻第二页换行呈现。
 */
export async function createClaimPageFixture(): Promise<{ prefix: string }> {
  const token = await employeeToken();
  const locations = await api<Array<{ id: number; code: string }>>(
    'GET',
    `/api/wms/locations?warehouseId=${SEED_WAREHOUSE_ID}`,
    { token },
  );
  if (!locations.length) throw new Error('种子仓无库位，认领分页夹具不可建');
  const prefix = `R110-E2E-${Date.now().toString(36).toUpperCase()}`;
  for (let i = 1; i <= 12; i += 1) {
    await api('POST', '/api/wms/claims', {
      token,
      body: {
        warehouseId: SEED_WAREHOUSE_ID,
        trackingNo: `${prefix}-${String(i).padStart(2, '0')}`,
        stagingLocationId: locations[0].id,
      },
    });
  }
  return { prefix };
}

/**
 * 第 110 轮夹具：新建非免审客户 → 设备信任补行（同子账号夹具写例外）
 * → OMS 登录建带尺寸产品（PENDING_REVIEW 入 OMP 产品审核队列，
 * frontend §110 尺寸/重量/体积重列消费目录字段）。
 */
export async function createPendingProductFixture(): Promise<{ sku: string }> {
  const empToken = await employeeToken();
  const suffix = `${Date.now().toString(36)}${Math.floor(Math.random() * 1296).toString(36)}`.toLowerCase();
  const account = `r110c${suffix}`.slice(0, 32);
  const customer = await api<{ id: number }>('POST', '/api/omp/customers', {
    token: empToken,
    body: {
      name: `R110非免审客户-${suffix}`,
      adminAccount: account,
      adminPassword: OMS_CUSTOMER.password,
      email: `${account}@example.com`,
      phone: '13900000000',
      productReviewExempt: false,
      overseasWarehouseCustomer: true,
      usableWarehouseIds: [SEED_WAREHOUSE_ID],
    },
  });
  await api('POST', `/api/omp/customers/${customer.id}/status`, {
    token: empToken,
    body: { target: 'ACTIVE' },
  });
  await runSql(
    `INSERT INTO oms_trusted_device (tenant_id, created_at, updated_at, created_by, account_id, device_id) ` +
      `SELECT ${SEED_TENANT_ID}, now(), now(), 'qa-e2e-fixture', id, ${sqlStr(OMS_TRUSTED_DEVICE_ID)} ` +
      `FROM oms_account WHERE tenant_id=${SEED_TENANT_ID} AND account=${sqlStr(account)} ` +
      `AND NOT EXISTS (SELECT 1 FROM oms_trusted_device d WHERE d.account_id=oms_account.id AND d.device_id=${sqlStr(OMS_TRUSTED_DEVICE_ID)}) ` +
      `RETURNING id`,
  );
  const login = await api<{ stage: string; token?: string }>('POST', '/api/oms/auth/login', {
    body: { account, password: OMS_CUSTOMER.password, deviceId: OMS_TRUSTED_DEVICE_ID },
  });
  if (login.stage !== 'SUCCESS' || !login.token) {
    throw new Error(`R110 非免审客户登录未直达：stage=${login.stage}`);
  }
  const sku = `R110-DIM-${suffix.toUpperCase()}`.slice(0, 48);
  const created = await api<{ id: number; sku: string; status: string }>(
    'POST',
    `/api/oms/products?customerId=${customer.id}&account=${encodeURIComponent(account)}`,
    {
      token: login.token,
      body: {
        sku,
        name: `R110 尺寸产品 ${suffix}`,
        lengthCm: 30,
        widthCm: 20,
        heightCm: 10,
        weightKg: 1.5,
        declaredPrice: 9.9,
        origin: 'CN',
        type: 'GENERAL',
      },
    },
  );
  if (created.status !== 'PENDING_REVIEW') {
    throw new Error(`R110 产品应待审核入队，实际 ${created.status}`);
  }
  return { sku };
}

/**
 * 第 115 轮移库夹具（frontend §113 页面腿）：种子仓内入库上架 7 件后
 * 建一张在途移库单（移 3 件至另一库位，docNo 唯一），页面断言以
 * docNo 为锚。目标库位不足两个可用位时经 OMP 在正品区补建一位。
 */
export async function createTransferFixture(): Promise<{ id: number; docNo: string }> {
  const token = await employeeToken();
  const oms = await omsAdminToken();
  const suffix = r62Suffix();
  const docNo = `R115-TF-${suffix}`;
  const inbound = await api<{ id: number }>(
    'POST',
    `/api/oms/inbound-orders?account=${encodeURIComponent(OMS_CUSTOMER.account)}`,
    {
      token: oms,
      body: {
        customerId: SEED_CUSTOMER_ID,
        warehouseId: SEED_WAREHOUSE_ID,
        arrivalType: 'CARTON',
        trackingNo: `R115-IN-${suffix}`,
        lines: [{ productId: SEED_PRODUCT_ID, forecastQty: 7 }],
      },
    },
  );
  await api(
    'POST',
    `/api/oms/inbound-orders/${inbound.id}/submit?account=${encodeURIComponent(OMS_CUSTOMER.account)}`,
    { token: oms },
  );
  await api('POST', `/api/omp/inbound-orders/${inbound.id}/approve`, { token });
  const detail = await api<{ lines: Array<{ id: number }> }>(
    'GET',
    `/api/wms/inbound-orders/${inbound.id}?warehouseId=${SEED_WAREHOUSE_ID}`,
    { token },
  );
  await api('POST', '/api/wms/inbound-orders/receive', {
    token,
    body: { orderId: inbound.id, lines: [{ lineId: detail.lines[0].id, qty: 7 }], confirmOverReceipt: false },
  });
  await api('POST', `/api/wms/inbound-orders/${inbound.id}/finish-receiving`, { token });
  const zones = await api<Array<{ id: number; type: string; systemVirtual: boolean }>>(
    'GET',
    `/api/omp/warehouses/${SEED_WAREHOUSE_ID}/zones`,
    { token },
  );
  const positive = zones.find((z) => z.type === 'POSITIVE' && !z.systemVirtual);
  if (!positive) throw new Error('种子仓未找到正品库区');
  let locations = await api<Array<{ id: number; systemVirtual: boolean; enabled: boolean }>>(
    'GET',
    `/api/omp/zones/${positive.id}/locations`,
    { token },
  );
  let usable = locations.filter((l) => !l.systemVirtual && l.enabled);
  if (usable.length < 2) {
    await api('POST', `/api/omp/zones/${positive.id}/locations`, {
      token,
      body: { code: `R115-KW-${suffix}`, systemVirtual: false },
    });
    locations = await api('GET', `/api/omp/zones/${positive.id}/locations`, { token });
    usable = locations.filter((l) => !l.systemVirtual && l.enabled);
  }
  if (usable.length < 2) throw new Error('种子正品区可用库位不足两个');
  const [sourceLoc, targetLoc] = usable;
  const pos = await api<Array<{ id: number }>>(
    'GET',
    `/api/wms/inbound-orders/${inbound.id}/putaway-orders`,
    { token },
  );
  for (const po of pos) {
    const lines = await api<Array<{ id: number; plannedQty: number; doneQty: number }>>(
      'GET',
      `/api/wms/putaway-orders/${po.id}/lines`,
      { token },
    );
    for (const line of lines) {
      const rest = line.plannedQty - line.doneQty;
      if (rest > 0) {
        await api('POST', `/api/wms/putaway-orders/${po.id}/complete-line`, {
          token,
          body: { lineId: line.id, locationId: sourceLoc.id, qty: rest },
        });
      }
    }
  }
  const stock = await api<{ items?: Array<{ id: number; qtyTotal: number }> } | Array<{ id: number; qtyTotal: number }>>(
    'GET',
    `/api/wms/inventory/location-stock?warehouseId=${SEED_WAREHOUSE_ID}&customerId=${SEED_CUSTOMER_ID}&productId=${SEED_PRODUCT_ID}&locationId=${sourceLoc.id}&page=0&size=50`,
    { token },
  );
  const rows = Array.isArray(stock) ? stock : (stock.items ?? []);
  const row = rows.find((r) => r.qtyTotal >= 3);
  if (!row) throw new Error('源库位未找到可移库库存行');
  const transfer = await api<{ id: number; docNo: string; status: string }>(
    'POST',
    '/api/wms/inventory/transfers',
    { token, body: { fromInventoryId: row.id, toLocationId: targetLoc.id, qty: 3, docNo } },
  );
  if (transfer.status !== 'IN_TRANSIT') throw new Error(`移库单应 IN_TRANSIT，实际 ${transfer.status}`);
  return { id: transfer.id, docNo: transfer.docNo ?? docNo };
}

/**
 * 第 117 轮：经 OMP REST 建隔离客户（唯一名/账号），客户编辑
 * 页面腿的预置——断言全走页面，编辑保存走真实更新端点。
 */
export async function createCustomerFixture(): Promise<{
  id: number;
  code: string;
  name: string;
}> {
  const token = await employeeToken();
  const run = Date.now().toString(36).toLowerCase();
  const name = `R117页面客户-${run}`;
  const created = await api<{ id: number; code: string; name: string }>(
    'POST',
    '/api/omp/customers',
    {
      token,
      body: {
        name,
        adminAccount: `r117e2e${run}`,
        adminPassword: 'R117E2e!2345',
        email: `r117e2e${run}@example.com`,
        phone: '13900000000',
        overseasWarehouseCustomer: true,
        usableWarehouseIds: [SEED_WAREHOUSE_ID],
      },
    },
  );
  return { id: created.id, code: created.code, name: created.name ?? name };
}
