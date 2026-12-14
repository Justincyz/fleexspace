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
