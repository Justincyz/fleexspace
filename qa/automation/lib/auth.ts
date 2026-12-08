import { loadSeedEnv } from './seed-env';
import { loadEmployeeEnv } from './employee-env';
import { DEMO_CREDENTIALS } from '../fixtures/scenarios';

/**
 * 令牌鉴权调用层（安全轮适配，2026-12-07）：Playwright API 套件与
 * Cucumber step 定义共用。口径与后端安全轮定案一致（backend/README §21）：
 * - 登录端点为公开路径，仍带 X-Tenant-Id 仅作租户定位；
 *   OMS `POST /api/oms/auth/login`、员工 `POST /api/omp|wms/auth/login`
 *   （同一员工账号体系，两端登录端点都可签发、令牌跨 OMP/WMS 通用）。
 * - 业务请求只带 `Authorization: Bearer <token>`，不再自报租户头；
 *   OMS 业务调用保留 account 参数（服务端与令牌账号核对，不一致 403）。
 * - OMS 单步 /login 已收敛多阶段口径（契约 v1.0.6）：未信任设备只回
 *   stage=VERIFICATION_REQUIRED、无令牌。种子为演示账号预置了固定
 *   deviceId 的设备信任（backend/README §24），loginOms 带该 deviceId
 *   （优先读种子 env 的 OMS_DEVICE_ID，缺失时常量兜底）调 /login，
 *   断言 stage=SUCCESS 后取令牌；员工登录无设备信任概念，不带 deviceId。
 * - 凭据出处：OMS 演示账号密码见 fixtures/scenarios.ts DEMO_CREDENTIALS
 *   （database/seed/dev-demo-dataset.md）；员工凭据经 bootstrap-employee.mjs
 *   自举后写入 /tmp/fleex-qa-employee.env（lib/employee-env.ts）。
 *
 * 基于 Node 原生 fetch 实现（与 lib/api-client.ts 同先例：本层供两套件的
 * 鉴权/造单辅助共用；套件本体仍用 Playwright request 上下文打业务端点）。
 */

const base = () => (process.env.FLEEX_API_BASE ?? 'http://localhost:8080').replace(/\/$/, '');

interface LoginData {
  token: string;
  expiresAt?: string;
  /** OMS /login 收敛后的 StageView 阶段（员工端点不回此字段）。 */
  stage?: string;
  challengeId?: number | null;
  channel?: string | null;
}

/** 种子 env 未输出 OMS_DEVICE_ID 时的兜底（与 DevSeedRunner 常量一致，backend/README §24）。 */
const FALLBACK_OMS_DEVICE_ID = 'dev-automation-device';

async function login(
  path: string,
  account: string,
  password: string,
  opts?: { deviceId?: string; requireToken?: boolean },
): Promise<LoginData> {
  const resp = await fetch(`${base()}${path}`, {
    method: 'POST',
    headers: {
      'X-Tenant-Id': String(loadSeedEnv().TENANT_ID),
      'Content-Type': 'application/json',
    },
    body: JSON.stringify({
      account,
      password,
      ...(opts?.deviceId ? { deviceId: opts.deviceId } : {}),
    }),
  });
  const body = (await resp.json().catch(() => ({}))) as {
    code?: string;
    message?: string;
    data?: LoginData;
  };
  // OMS 收敛口径下 VERIFICATION_REQUIRED 也是 HTTP 200 + code '0'、只是无令牌，
  // 故 requireToken=false 时不在此拦截，交由 loginOms 按 stage 断言给出明确报错。
  if (
    resp.status !== 200 ||
    body.code !== '0' ||
    !body.data ||
    (opts?.requireToken !== false && !body.data.token)
  ) {
    throw new Error(
      `登录失败 ${path} account=${account}：HTTP ${resp.status} ${JSON.stringify(body)}`,
    );
  }
  return body.data;
}

/**
 * OMS 账号登录（每次新签一张令牌，不走缓存——登出失效场景需独立令牌）。
 * 带种子预置信任的 deviceId 调单步 /login，断言 stage=SUCCESS 后取令牌；
 * stage 非 SUCCESS（如 VERIFICATION_REQUIRED）说明设备信任未命中，直接抛错带阶段信息。
 */
export async function loginOms(account: string): Promise<LoginData> {
  const deviceId = loadSeedEnv().OMS_DEVICE_ID || FALLBACK_OMS_DEVICE_ID;
  const data = await login('/api/oms/auth/login', account, DEMO_CREDENTIALS.omsPassword, {
    deviceId,
    requireToken: false,
  });
  if (data.stage !== 'SUCCESS' || !data.token) {
    throw new Error(
      `OMS 登录未直达 account=${account} deviceId=${deviceId}：stage=${data.stage} ` +
        `challengeId=${data.challengeId ?? 'null'} channel=${data.channel ?? 'null'}（期望 SUCCESS；` +
        '种子设备信任未命中时只回 VERIFICATION_REQUIRED 且无令牌，见 backend/README §24）',
    );
  }
  return data;
}

/** 员工登录（end 决定签发端；令牌本身跨 OMP/WMS 通用）。 */
export function loginEmployee(end: 'omp' | 'wms'): Promise<LoginData> {
  const emp = loadEmployeeEnv();
  return login(`/api/${end}/auth/login`, emp.QA_EMP_ACCOUNT, emp.QA_EMP_PASSWORD);
}

const tokenCache = new Map<string, string>();

async function cached(key: string, issue: () => Promise<LoginData>): Promise<string> {
  const hit = tokenCache.get(key);
  if (hit) return hit;
  const { token } = await issue();
  tokenCache.set(key, token);
  return token;
}

/** OMS 账号令牌（进程内缓存，套件常规调用用）。 */
export function omsToken(account: string): Promise<string> {
  return cached(`oms:${account}`, () => loginOms(account));
}

/**
 * 清空进程内令牌缓存。客户被停用时其 OMS 会话即刻失效（规格 §8.3 /
 * 批次 E §33 口径：已登录会话在停用后死亡），缓存里的旧令牌字符串随之
 * 作废——凡场景里做过停用→恢复的，恢复后必须调本函数再取新令牌，
 * 否则后续场景会拿着死令牌吃 401。
 */
export function invalidateTokenCache(): void {
  tokenCache.clear();
}

/** 员工令牌（进程内缓存；OMP 签发，WMS 业务端点同样可用）。 */
export function employeeToken(): Promise<string> {
  return cached('employee', () => loginEmployee('omp'));
}

/** 登出：令牌立即失效（服务端会话吊销）。 */
export async function logout(end: 'omp' | 'oms' | 'wms', token: string): Promise<number> {
  const resp = await fetch(`${base()}/api/${end}/auth/logout`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${token}` },
  });
  await resp.text().catch(() => undefined);
  return resp.status;
}

/** 业务请求头（令牌口径：只带 Authorization，不再自报 X-Tenant-Id）。 */
export function bearerHeaders(token: string): Record<string, string> {
  return { Authorization: `Bearer ${token}` };
}
