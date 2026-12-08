/**
 * 真实 API 客户端层（联调轮 · 前端接真实 REST 的统一边界）。
 *
 * 口径来源（不自创）：
 * - 契约：contracts/omp.openapi.yaml v1.0.14、oms v1.0.13、wms v1.0.16——路径、参数名、响应结构以契约为准；
 * - 统一响应：ApiResponse{code, message, data}，code === "0" 为成功，否则 code 为错误码枚举名
 *   （如 ORDERABLE_INSUFFICIENT / ORDER_LIMIT_EXCEEDED），message 为后端明示文案原文；
 * - 鉴权（安全轮 2026-12-07，后端 backend/README §21/§22/§23）：real 模式走服务端会话令牌——
 *   登录端点 POST /api/{end}/auth/login（仍带 X-Tenant-Id 仅作租户定位）签发不透明令牌，
 *   业务请求带 Authorization: Bearer <token>，身份以令牌为准：real 模式业务请求停发
 *   X-Tenant-Id；OMS 业务请求的 account 参数由本层按令牌账号归一（页面不再自报身份，
 *   与令牌不一致的自报值在客户端边界即被覆写，服务端另有 403 核对兜底）。
 *   OMS /login 已收敛为多阶段链 begin 同形（§23）：响应 StageView 按 stage 分流——
 *   SUCCESS 带令牌、MUST_CHANGE_PASSWORD 转改密阶段、VERIFICATION_REQUIRED 转验证阶段
 *   （续走端点 /login/change-password、/login/verify 同为公开端点，带 X-Tenant-Id 定位、
 *   不带令牌、不走会话失效处置）；登录请求带 deviceId（本层生成、会话级保持，见
 *   getDeviceId），供服务端设备信任判定。登录成功后（及刷新恢复会话时）以
 *   GET /api/{end}/auth/me 装配会话（§22），不再用登录响应过渡装配。
 *   任一业务请求回 401 SESSION_INVALID → 本层清令牌、置「会话失效」提示标记并回调
 *   应用注册的处置钩子（清会话 + 跳登录页）。mock 模式不走本口径（见模式开关）。
 * - DTO 字段与后端实体逐字对齐（WarningEvent / Customer / OutboundOrder / WmsOrderView /
 *   SubmitResult / SelectableProduct），映射到页面既有 Record 形状的动作在本文件收口，
 *   页面不直接消费 DTO。
 *
 * 模式开关：VITE_API_MODE = mock（默认）| real；VITE_API_BASE 为后端基地址；
 * VITE_TENANT_ID 为租户定位（平台单运营方，D0009 定位；默认 1；real 模式仅登录请求用）；
 * VITE_CUSTOMER_ID / VITE_WAREHOUSE_ID 为联调期数值 ID 上下文（真实登录接入后由会话提供）。
 * 单测默认 mock 模式：未显式 configureApi 的页面行为与 Mock 种子完全一致。
 */

import type { CustomerCreditLimitRecord, CustomerRecord, CustomerStatus } from './masterdata'
import type { BillingSettingsRecord, WarningMessageRecord } from './billing'
import type { RentInventoryType, RentTableRecord, RentTierRecord } from './pricing'
import type { DefectiveDisposalRecord } from './disposition'
import type {
  BoxFrameGuideRecord,
  BoxInventoryRecord,
  DiscrepancyRecord,
  DiscrepancyStatus,
  ExceptionDisposition,
  ExceptionParcelActionRecord,
  ExceptionParcelRecord,
  ExceptionQueueRow,
  InboundLine,
  InboundOrderRecord,
  LocationStockRecord,
  StockSummaryRecord,
  StockTransactionRecord,
  StocktakeDetailRecord,
  StocktakeLineRecord,
  TransshipmentLineRecord,
  TransshipmentOrderRecord,
} from './inbound'
import type {
  AddressType,
  ChannelTypeCode,
  OmsOutboundStatus,
  OutboundLineRecord,
  OutboundOrderRecord,
  OutboundParcelRecord,
  WmsOutboundStatus,
  WmsQueueRow,
} from './outbound'

// ---------------------------------------------------------------------------
// 配置与模式
// ---------------------------------------------------------------------------

export type ApiMode = 'mock' | 'real'

/** 联调期数值 ID 上下文（契约的 customerId / warehouseId 均为 int64，与页面用的业务代码不同源） */
export interface ApiContext {
  customerId?: number
  warehouseId?: number
}

export interface ApiConfig {
  mode: ApiMode
  baseUrl: string
  tenantId: string
  context: ApiContext
}

interface ViteEnvShape {
  VITE_API_MODE?: string
  VITE_API_BASE?: string
  VITE_TENANT_ID?: string
  VITE_CUSTOMER_ID?: string
  VITE_WAREHOUSE_ID?: string
}

function readViteEnv(): ViteEnvShape {
  return (import.meta as unknown as { env?: ViteEnvShape }).env ?? {}
}

function envNumber(raw: string | undefined): number | undefined {
  if (raw === undefined || raw.trim() === '') return undefined
  const parsed = Number(raw)
  return Number.isFinite(parsed) ? parsed : undefined
}

let configOverride: Partial<ApiConfig> | null = null

/** 测试与联调注入点：显式覆盖配置（优先于环境变量）。生产代码不调用。 */
export function configureApi(partial: Partial<ApiConfig>): void {
  configOverride = { ...(configOverride ?? {}), ...partial }
}

export function resetApiConfig(): void {
  configOverride = null
}

export function resolveApiConfig(): ApiConfig {
  const env = readViteEnv()
  const defaults: ApiConfig = {
    mode: env.VITE_API_MODE === 'real' ? 'real' : 'mock',
    baseUrl: env.VITE_API_BASE ?? '',
    tenantId: env.VITE_TENANT_ID ?? '1',
    context: {
      customerId: envNumber(env.VITE_CUSTOMER_ID),
      warehouseId: envNumber(env.VITE_WAREHOUSE_ID),
    },
  }
  if (!configOverride) return defaults
  return {
    ...defaults,
    ...configOverride,
    context: { ...defaults.context, ...(configOverride.context ?? {}) },
  }
}

export function isRealApiMode(): boolean {
  return resolveApiConfig().mode === 'real'
}

// ---------------------------------------------------------------------------
// 客户端（fetch 封装；错误码透传）
// ---------------------------------------------------------------------------

/** 业务错误：code 为后端错误码枚举名（页面层据此分支呈现），message 为后端明示文案原文。 */
export class ApiError extends Error {
  readonly code: string
  readonly status: number
  readonly data: unknown

  constructor(code: string, message: string, status: number, data?: unknown) {
    super(message)
    this.name = 'ApiError'
    this.code = code
    this.status = status
    this.data = data ?? null
  }
}

export interface ApiResponseEnvelope<T> {
  code: string
  message: string
  data: T | null
}

// ---------------------------------------------------------------------------
// 令牌存储与会话失效处置（安全轮 2026-12-07；后端 §21.2 知会口径）
// ---------------------------------------------------------------------------

export type AuthEnd = 'omp' | 'oms' | 'wms'

/** 已签发令牌的前端持有形状（DTO 的 token/expiresAt/account 与签发端收口于此）。 */
export interface AuthTokenState {
  token: string
  /** ISO 时刻字符串（后端 Instant 序列化）；仅呈现/诊断用，过期判定以服务端 401 为准 */
  expiresAt: string | null
  account: string
  end: AuthEnd
}

const AUTH_TOKEN_STORAGE_KEY = 'fleex-auth-token'
const SESSION_INVALID_NOTICE_KEY = 'fleex-session-invalid-notice'

/**
 * 存储选型：sessionStorage（会话级）——随标签页会话存续、关页即清，不落 localStorage
 * 持久明文盘。后端令牌为不透明服务端会话令牌、可即时吊销且服务端复查主体状态，
 * 前端只作携带，不作信任根（详见 frontend/README §16.9）。
 */
let authTokenMemory: AuthTokenState | null = null
let authTokenRestored = false

function readStoredAuthToken(): AuthTokenState | null {
  try {
    const raw = sessionStorage.getItem(AUTH_TOKEN_STORAGE_KEY)
    if (!raw) return null
    const parsed = JSON.parse(raw) as AuthTokenState
    if (!parsed || typeof parsed.token !== 'string' || parsed.token === '') return null
    return parsed
  } catch {
    return null
  }
}

export function setAuthToken(state: AuthTokenState): void {
  authTokenMemory = state
  authTokenRestored = true
  try {
    sessionStorage.setItem(AUTH_TOKEN_STORAGE_KEY, JSON.stringify(state))
  } catch {
    // 存储不可用时退化为内存持有（当前页生命周期内有效）
  }
}

export function getAuthToken(): AuthTokenState | null {
  if (!authTokenRestored) {
    authTokenMemory = readStoredAuthToken()
    authTokenRestored = true
  }
  return authTokenMemory
}

export function clearAuthToken(): void {
  authTokenMemory = null
  authTokenRestored = true
  try {
    sessionStorage.removeItem(AUTH_TOKEN_STORAGE_KEY)
  } catch {
    // 忽略：内存已清
  }
}

/** 会话失效提示标记：401 处置置位，登录页挂载时消费一次并呈现「会话已失效，请重新登录」。 */
export function consumeSessionInvalidNotice(): boolean {
  try {
    const flagged = sessionStorage.getItem(SESSION_INVALID_NOTICE_KEY) === '1'
    if (flagged) sessionStorage.removeItem(SESSION_INVALID_NOTICE_KEY)
    return flagged
  } catch {
    return false
  }
}

function markSessionInvalidNotice(): void {
  try {
    sessionStorage.setItem(SESSION_INVALID_NOTICE_KEY, '1')
  } catch {
    // 忽略：提示标记丢失不影响跳登录主流程
  }
}

let sessionInvalidHandler: (() => void) | null = null

/** 应用侧注册 401 SESSION_INVALID 处置（清会话 + 跳登录页）；由各端 router 装配时调用。 */
export function setSessionInvalidHandler(handler: (() => void) | null): void {
  sessionInvalidHandler = handler
}

function handleSessionInvalid(): void {
  clearAuthToken()
  markSessionInvalidNotice()
  try {
    sessionInvalidHandler?.()
  } catch {
    // 处置钩子异常不得掩盖原始 ApiError 的透传
  }
}

export type FetchFn = (input: string, init?: RequestInit) => Promise<Response>

export interface ApiClient {
  get<T>(path: string, query?: Record<string, QueryValue>): Promise<T>
  post<T>(path: string, body?: unknown, query?: Record<string, QueryValue>): Promise<T>
  /** PUT 动词（处置簇接线包新增：PUT /api/wms/disposition-states/{id} 为首个消费方） */
  put<T>(path: string, body?: unknown, query?: Record<string, QueryValue>): Promise<T>
  /** DELETE 动词（账号簇接线包新增：OMP 客户软删 DELETE /api/omp/customers/{id} 为首个消费方） */
  del<T>(path: string, query?: Record<string, QueryValue>): Promise<T>
}

type QueryValue = string | number | boolean | null | undefined

function buildUrl(baseUrl: string, path: string, query?: Record<string, QueryValue>): string {
  const params = new URLSearchParams()
  for (const [key, value] of Object.entries(query ?? {})) {
    if (value === undefined || value === null || value === '') continue
    params.set(key, String(value))
  }
  const qs = params.toString()
  return `${baseUrl}${path}${qs ? `?${qs}` : ''}`
}

export interface ApiClientOptions {
  baseUrl?: string
  tenantId?: string
  fetchFn?: FetchFn
}

export function createApiClient(options: ApiClientOptions = {}): ApiClient {
  const config = resolveApiConfig()
  const baseUrl = options.baseUrl ?? config.baseUrl
  const tenantId = options.tenantId ?? config.tenantId
  const realMode = config.mode === 'real'
  // fetch 在调用时点解析（测试以 stubGlobal 注入、浏览器用原生 fetch），不在构造时捕获
  const fetchFn: FetchFn = options.fetchFn ?? ((input, init) => globalThis.fetch(input, init))

  async function request<T>(
    method: 'GET' | 'POST' | 'PUT' | 'DELETE',
    path: string,
    body?: unknown,
    query?: Record<string, QueryValue>,
  ): Promise<T> {
    // 鉴权口径（安全轮）：登录/登出端点不走会话失效处置；real 模式业务请求以令牌为身份。
    // OMS 多阶段续走端点（change-password / verify）与 /login 同为公开端点：带租户头
    // 定位、不带令牌（阶段间未签发令牌）、错码等 400 不触发会话失效处置。
    const isAuthPath =
      /\/api\/(omp|oms|wms)\/auth\/(login|logout)(\/(begin|change-password|verify))?$/.test(path)
    const isLoginPath =
      /\/api\/(omp|oms|wms)\/auth\/login(\/(begin|change-password|verify))?$/.test(path)
    const headers: Record<string, string> = {}
    // X-Tenant-Id：mock 模式沿骨架期口径每请求必带；real 模式仅登录请求带（租户定位），
    // 业务请求停发（身份归令牌，服务端以令牌租户为准）。
    if (!realMode || isLoginPath) headers['X-Tenant-Id'] = tenantId
    let effectiveQuery = query
    if (realMode && !isLoginPath) {
      const auth = getAuthToken()
      if (auth) {
        headers['Authorization'] = `Bearer ${auth.token}`
        // OMS account 归一：业务请求的 account 参数以令牌账号为准，页面自报值不一致时
        // 在客户端边界覆写（服务端另有不一致 403 的核对兜底）。
        if (auth.end === 'oms' && path.startsWith('/api/oms/') && query && 'account' in query) {
          effectiveQuery = { ...query, account: auth.account }
        }
      }
    }
    if (method === 'POST' || method === 'PUT') headers['Content-Type'] = 'application/json'
    let response: Response
    try {
      response = await fetchFn(buildUrl(baseUrl, path, effectiveQuery), {
        method,
        headers,
        ...(method === 'POST' || method === 'PUT' ? { body: JSON.stringify(body ?? {}) } : {}),
      })
    } catch (cause) {
      throw new ApiError(
        'NETWORK_ERROR',
        `网络请求失败：${cause instanceof Error ? cause.message : String(cause)}`,
        0,
      )
    }
    let envelope: ApiResponseEnvelope<T> | null = null
    try {
      envelope = (await response.json()) as ApiResponseEnvelope<T>
    } catch {
      envelope = null
    }
    if (!envelope) {
      throw new ApiError(
        `HTTP_${response.status}`,
        `服务返回不可解析响应（HTTP ${response.status}）`,
        response.status,
      )
    }
    if (!response.ok || envelope.code !== '0') {
      // 401 SESSION_INVALID（令牌无/伪造/过期/已吊销）：先清令牌并触发应用处置
      // （清会话 + 跳登录页），原始错误仍以 ApiError 透传调用方。
      if (response.status === 401 && envelope.code === 'SESSION_INVALID' && !isAuthPath) {
        handleSessionInvalid()
      }
      throw new ApiError(
        envelope.code || `HTTP_${response.status}`,
        envelope.message || `请求失败（HTTP ${response.status}）`,
        response.status,
        envelope.data,
      )
    }
    return envelope.data as T
  }

  return {
    get: <T>(path: string, query?: Record<string, QueryValue>) =>
      request<T>('GET', path, undefined, query),
    post: <T>(path: string, body?: unknown, query?: Record<string, QueryValue>) =>
      request<T>('POST', path, body, query),
    put: <T>(path: string, body?: unknown, query?: Record<string, QueryValue>) =>
      request<T>('PUT', path, body, query),
    del: <T>(path: string, query?: Record<string, QueryValue>) =>
      request<T>('DELETE', path, undefined, query),
  }
}

/** 按当前配置（模式/基地址/租户）现取客户端；页面统一入口。 */
export function getApiClient(): ApiClient {
  return createApiClient()
}

// ---------------------------------------------------------------------------
// 登录 / 登出 / 会话装配（契约 OMP v1.0.6 / OMS v1.0.6 / WMS v1.0.6 的 auth 端点组）
// ---------------------------------------------------------------------------

/** 与后端 OmpAuthController.TokenView / WmsAuthController.TokenView 逐字对齐 */
export interface EmployeeLoginDto {
  token: string
  expiresAt: string
  account: string
  end: string
}

/**
 * OMS 多阶段登录阶段响应，与后端 OmsStagedLoginService.StageView 逐字对齐
 * （后端 §22.2/§23.1）：stage 三值 SUCCESS / MUST_CHANGE_PASSWORD / VERIFICATION_REQUIRED；
 * token 仅 SUCCESS 非空；challengeId / channel / targetMasked 仅 VERIFICATION_REQUIRED
 * 非空（channel 为 SMS / EMAIL，targetMasked 为掩码投递目标，不回明文）。
 * 单步 /login 已收敛为同一形状（§23），type / customerId / expiresAt 不再随登录下发，
 * 改由 /auth/me 会话装配提供。
 */
export interface OmsStageDto {
  stage: 'SUCCESS' | 'MUST_CHANGE_PASSWORD' | 'VERIFICATION_REQUIRED'
  account: string
  token: string | null
  challengeId: number | null
  channel: string | null
  targetMasked: string | null
}

const DEVICE_ID_STORAGE_KEY = 'fleex-device-id'
let deviceIdMemory: string | null = null

/**
 * 设备标识（OMS 多阶段登录的设备信任判定，后端 §22.2/§23）：前端生成、会话级保持——
 * 存 sessionStorage（键 fleex-device-id），同一标签页会话内（含刷新）稳定，关页即弃；
 * 新会话生成新标识、按未信任设备走二次验证，与服务端「设备信任」口径相符。
 * 员工端登录链无设备维度，不使用本标识。
 */
export function getDeviceId(): string {
  if (deviceIdMemory) return deviceIdMemory
  try {
    const stored = sessionStorage.getItem(DEVICE_ID_STORAGE_KEY)
    if (stored) {
      deviceIdMemory = stored
      return stored
    }
    const generated =
      typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function'
        ? `web-${crypto.randomUUID()}`
        : `web-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 12)}`
    sessionStorage.setItem(DEVICE_ID_STORAGE_KEY, generated)
    deviceIdMemory = generated
    return generated
  } catch {
    // 存储不可用时退化为内存持有（当前页生命周期内稳定）
    deviceIdMemory = `web-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 12)}`
    return deviceIdMemory
  }
}

/** 测试卫生用：清除设备标识（内存 + 存储），下一取重新生成。 */
export function clearDeviceId(): void {
  deviceIdMemory = null
  try {
    sessionStorage.removeItem(DEVICE_ID_STORAGE_KEY)
  } catch {
    // 忽略：内存已清
  }
}

/**
 * 员工登录（OMP/WMS 同一员工账号体系）：成功即把令牌落本层存储，后续业务请求自动携带。
 * 失败以 ApiError 透传后端错误码与文案（AUTH_FAILED 401 / ACCOUNT_DISABLED 403 /
 * FORBIDDEN 403 无该端角色权限），页面层据此明示，不在此吞掉。
 */
export async function loginEmployee(
  client: ApiClient,
  end: 'omp' | 'wms',
  account: string,
  password: string,
): Promise<EmployeeLoginDto> {
  const dto = await client.post<EmployeeLoginDto>(`/api/${end}/auth/login`, { account, password })
  setAuthToken({ token: dto.token, expiresAt: dto.expiresAt, account: dto.account, end })
  return dto
}

/** 阶段响应落令牌：仅 SUCCESS 且 token 非空时落存储；阶段间（改密/验证）不落令牌。 */
function applyOmsStageToken(stage: OmsStageDto): void {
  if (stage.stage === 'SUCCESS' && stage.token) {
    setAuthToken({ token: stage.token, expiresAt: null, account: stage.account, end: 'oms' })
  }
}

/**
 * OMS 登录第一步（POST /login，收敛后与 /login/begin 同形）：回 StageView 供页面按
 * stage 分流。错误沿链本体口径以 ApiError 透传（AUTH_FAILED 401 / ACCOUNT_DISABLED 403 /
 * ACCOUNT_PENDING_ACTIVATION 403，停用拦截在密码之后、验证发起之前）。
 */
export async function loginOmsAccount(
  client: ApiClient,
  account: string,
  password: string,
  deviceId: string,
): Promise<OmsStageDto> {
  const stage = await client.post<OmsStageDto>('/api/oms/auth/login', {
    account,
    password,
    deviceId,
  })
  applyOmsStageToken(stage)
  return stage
}

/**
 * OMS 强制改密阶段（POST /login/change-password）：凭账号 + 旧密码改密（服务层自带
 * 旧密校验与密码策略），成功后按设备信任状态回 StageView 续走分流。
 * 弱密 400 PASSWORD_POLICY_VIOLATION、旧密错 401 AUTH_FAILED 以 ApiError 透传原文。
 */
export async function changeOmsPassword(
  client: ApiClient,
  input: { account: string; oldPassword: string; newPassword: string; deviceId: string },
): Promise<OmsStageDto> {
  const stage = await client.post<OmsStageDto>('/api/oms/auth/login/change-password', input)
  applyOmsStageToken(stage)
  return stage
}

/**
 * OMS 二次验证阶段（POST /login/verify）：凭 challengeId + 验证码完成验证。
 * 码错/过期/已用/挑战不存在一律 400 VERIFICATION_FAILED，以 ApiError 透传原文，
 * 页面保留验证阶段重输；对码回 SUCCESS 并由本层落令牌。
 */
export async function verifyOmsLogin(
  client: ApiClient,
  challengeId: number,
  code: string,
): Promise<OmsStageDto> {
  const stage = await client.post<OmsStageDto>('/api/oms/auth/login/verify', { challengeId, code })
  applyOmsStageToken(stage)
  return stage
}

// ---------------------------------------------------------------------------
// 会话装配（GET /api/{end}/auth/me，后端 §22.1；与 SessionAssemblyService 的
// EmployeeMeView / OmsMeView 逐字对齐）
// ---------------------------------------------------------------------------

export interface MeWarehouseDto {
  id: number
  code: string
  name: string
}

export interface MeCustomerDto {
  id: number
  code: string
  name: string
}

/** 员工装配（OMP/WMS 共用形状）：permissions 按请求端取该端权限集，两棵树不串。 */
export interface EmployeeMeDto {
  end: string
  account: string
  name: string
  roleId: number | null
  roleName: string | null
  permissions: string[]
  warehouses: MeWarehouseDto[]
  customers: MeCustomerDto[]
}

export interface OmsMeCustomerDto {
  id: number
  code: string
  name: string
  status: string
}

/**
 * OMS 账号装配：email / phone 为账号本人字段（F5）；管理员账号无角色
 * （roleId / roleName 为 null、permissions 空集），前端按管理员口径呈现全量菜单。
 */
export interface OmsMeDto {
  account: string
  type: string
  email: string | null
  phone: string | null
  roleId: number | null
  roleName: string | null
  permissions: string[]
  customer: OmsMeCustomerDto
  warehouses: MeWarehouseDto[]
}

/** 员工当前会话装配：凭已落存储的令牌取本端装配（菜单权限集按端下发）。 */
export async function getEmployeeMe(client: ApiClient, end: 'omp' | 'wms'): Promise<EmployeeMeDto> {
  return client.get<EmployeeMeDto>(`/api/${end}/auth/me`)
}

/** OMS 当前会话装配：凭已落存储的令牌取账号本人/客户/角色权限/仓库范围。 */
export async function getOmsMe(client: ApiClient): Promise<OmsMeDto> {
  return client.get<OmsMeDto>('/api/oms/auth/me')
}

/**
 * 登出：尽力通知服务端吊销令牌（请求发出时令牌头已由客户端按当前存储拼好），
 * 无论服务端结果如何都清本地令牌——本地会话不得因服务端异常残留。
 */
export async function logoutFromServer(client: ApiClient, end: AuthEnd): Promise<void> {
  try {
    await client.post<void>(`/api/${end}/auth/logout`)
  } catch {
    // 登出通知失败不阻塞本地清理（令牌另有服务端过期兜底）
  } finally {
    clearAuthToken()
  }
}

// ---------------------------------------------------------------------------
// 金额/字段映射小工具（后端 BigDecimal 经 JSON 为 number，前端口径为字符串）
// ---------------------------------------------------------------------------

function amountString(value: number | string | null | undefined, fallback = '0.0000'): string {
  if (value === null || value === undefined || value === '') return fallback
  return String(value)
}

// ---------------------------------------------------------------------------
// OMP 预警消息（契约 v1.0.2 起：GET /api/omp/warnings、POST /api/omp/warnings/{id}/handle）
// ---------------------------------------------------------------------------

/** 与后端 WarningEvent 实体逐字对齐（契约 WarningEvent schema） */
export interface WarningEventDto {
  id: number
  tenantId?: number
  warningType: string
  customerId: number | null
  message: string
  handled: boolean
  createdAt: string
  updatedAt?: string
}

export interface WarningListFilter {
  customerId?: number
  warningType?: string
  handled?: boolean
}

export function listWarnings(
  client: ApiClient,
  filter: WarningListFilter = {},
): Promise<WarningEventDto[]> {
  return client.get<WarningEventDto[]>('/api/omp/warnings', {
    customerId: filter.customerId,
    warningType: filter.warningType,
    handled: filter.handled,
  })
}

export function handleWarning(client: ApiClient, id: number): Promise<WarningEventDto> {
  return client.post<WarningEventDto>(`/api/omp/warnings/${id}/handle`)
}

/**
 * DTO → 页面记录。契约只有 customerId（数值），客户代码经目录映射回填；
 * 目录未命中时如实呈现数值 ID，不臆造代码。
 */
export function warningEventToRecord(
  dto: WarningEventDto,
  customerCodeById?: ReadonlyMap<number, string>,
): WarningMessageRecord {
  return {
    id: dto.id,
    warningType: dto.warningType,
    customerCode:
      dto.customerId === null
        ? null
        : (customerCodeById?.get(dto.customerId) ?? String(dto.customerId)),
    message: dto.message,
    handled: dto.handled,
    createdAtIso: dto.createdAt,
  }
}

// ---------------------------------------------------------------------------
// 客户（后端 Customer 实体；OMP 列表与 WMS 客户目录共用同一实体形状）
// ---------------------------------------------------------------------------

/** 与后端 Customer 实体逐字对齐（状态为枚举名，金额为 JSON number） */
export interface CustomerDto {
  id: number
  code: string
  name: string
  company: string | null
  country: string | null
  adminAccount: string
  usableWarehouseIds: number[] | null
  productReviewExempt: boolean
  status: string
  balances: Record<string, number | string> | null
  creditLimit: number | string | null
  creditExpiry: string | null
  warningBalance: number | string | null
  orderLimitAmount: number | string | null
  frozenAmount: number | string | null
}

const CUSTOMER_STATUS_FROM_API: Record<string, CustomerStatus> = {
  PENDING_ACTIVATION: '待激活',
  ACTIVE: '可用',
  DISABLED: '停用',
}

export function listOmpCustomers(client: ApiClient): Promise<CustomerDto[]> {
  return client.get<CustomerDto[]>('/api/omp/customers')
}

/** 与后端 CustomerPage 记录逐字对齐（OMP v1.0.4 分页变体响应） */
export interface CustomerPageDto {
  items: CustomerDto[]
  total: number
  page: number
  size: number
}

/**
 * 客户列表服务端分页（OMP v1.0.4）：page 0 起、size 1~200，成对提供才命中分页变体；
 * 参数非法由后端 400 VALIDATION_FAILED 明示（不静默钳制），页面层透传呈现。
 */
export function pageOmpCustomers(
  client: ApiClient,
  page: number,
  size: number,
): Promise<CustomerPageDto> {
  return client.get<CustomerPageDto>('/api/omp/customers', { page, size })
}

export function listWmsCustomers(
  client: ApiClient,
  includeDisabled = true,
): Promise<CustomerDto[]> {
  return client.get<CustomerDto[]>('/api/wms/customers', { includeDisabled })
}

/** 客户目录：数值 ID → 客户代码（预警/队列等只有 customerId 的 DTO 回填代码用） */
export function customerCodeDirectory(customers: CustomerDto[]): Map<number, string> {
  return new Map(customers.map((c) => [c.id, c.code]))
}

export function customerFromDto(
  dto: CustomerDto,
  warehouseCodeById?: ReadonlyMap<number, string>,
): CustomerRecord {
  const balances: Record<string, string> = {}
  for (const [currency, amount] of Object.entries(dto.balances ?? {})) {
    balances[currency] = amountString(amount)
  }
  return {
    code: dto.code,
    name: dto.name,
    company: dto.company ?? '',
    country: dto.country ?? '',
    adminAccount: dto.adminAccount,
    usableWarehouses: (dto.usableWarehouseIds ?? []).map(
      (id) => warehouseCodeById?.get(id) ?? `ID:${id}`,
    ),
    productReviewExempt: dto.productReviewExempt,
    status: CUSTOMER_STATUS_FROM_API[dto.status] ?? '可用',
    balances,
    creditLimit: amountString(dto.creditLimit),
    creditExpiry: dto.creditExpiry,
    warningBalance: amountString(dto.warningBalance),
    orderLimitAmount: amountString(dto.orderLimitAmount),
    frozenAmount: amountString(dto.frozenAmount),
  }
}

// ---------------------------------------------------------------------------
// OMS 出库（建单/提交/截断确认/可选产品）与 WMS 队列
// ---------------------------------------------------------------------------

/** 与后端 OutboundOrder 实体逐字对齐（状态为枚举名） */
export interface OutboundOrderDto {
  id: number
  tenantId?: number
  docNo: string
  customerId: number
  warehouseId: number
  channelCode: string
  channelType: ChannelTypeCode
  recipientName: string | null
  recipientCountry: string | null
  recipientState: string | null
  recipientCity: string | null
  recipientAddress: string | null
  recipientZip: string | null
  addressType: AddressType | null
  currency: string
  omsStatus: string
  wmsStatus: string
  interceptionStatus: string
  reviewed: boolean
  actualWeightKg: number | string | null
  /** 计费重在单头（后端 §20.2 口径：包裹行本身无计费重字段） */
  billingWeightKg?: number | string | null
  labelFileRef: string | null
  waveId: number | null
  createdAt?: string
}

export interface OutboundCreatePayload {
  customerId: number
  warehouseId: number
  channelCode: string
  channelType?: ChannelTypeCode
  recipientName?: string
  recipientCountry?: string
  recipientState?: string
  recipientCity?: string
  recipientAddress?: string
  recipientZip?: string
  currency?: string
  labelFileRef?: string
  addressType?: AddressType
  lines: { productId: number; qty: number }[]
}

/** 与后端 SelectableProduct 记录逐字对齐 */
export interface SelectableProductDto {
  productId: number
  sku: string
  availableQty: number
}

/** 与后端 SubmitResult 记录逐字对齐（outcome 为枚举名） */
export interface SubmitResultDto {
  outcome: 'SUBMITTED' | 'TRUNCATION_CONFIRMATION_REQUIRED' | 'VALIDATION_FAILED_ABNORMAL'
  truncations: {
    productId: number
    sku: string
    requestedQty: number
    availableQty: number
  }[]
  message: string
}

/**
 * OMS 出库单列表（OMS v1.0.2 新增）：客户范围由账号归属在服务端定（不接受自报
 * customerId 扩权）；status 可选（OmsStatus 枚举名）；账号不存在回 404
 * ACCOUNT_NOT_FOUND，页面层明示。
 */
export function listOmsOutboundOrders(
  client: ApiClient,
  account: string,
  status?: string,
): Promise<OutboundOrderDto[]> {
  return client.get<OutboundOrderDto[]>('/api/oms/outbound-orders', { account, status })
}

export function createOutboundOrder(
  client: ApiClient,
  account: string,
  payload: OutboundCreatePayload,
): Promise<OutboundOrderDto> {
  return client.post<OutboundOrderDto>('/api/oms/outbound-orders', payload, { account })
}

export function submitOutboundOrder(
  client: ApiClient,
  account: string,
  id: number,
): Promise<SubmitResultDto> {
  return client.post<SubmitResultDto>(`/api/oms/outbound-orders/${id}/submit`, {}, { account })
}

export function confirmOutboundTruncation(
  client: ApiClient,
  account: string,
  id: number,
): Promise<OutboundOrderDto> {
  return client.post<OutboundOrderDto>(
    `/api/oms/outbound-orders/${id}/confirm-truncation`,
    {},
    { account },
  )
}

export function listSelectableProducts(
  client: ApiClient,
  customerId: number,
  warehouseId: number,
): Promise<SelectableProductDto[]> {
  return client.get<SelectableProductDto[]>('/api/oms/outbound-orders/selectable-products', {
    customerId,
    warehouseId,
  })
}

export const OMS_STATUS_FROM_API: Record<string, OmsOutboundStatus> = {
  DRAFT: 'draft',
  PENDING_SUBMIT: 'pending_submit',
  WAREHOUSE_PROCESSING: 'warehouse_processing',
  SHIPPED: 'shipped',
  ABNORMAL: 'exception',
  CANCELLED: 'cancelled',
}

/** 前端状态机码 → 后端 OmsStatus 枚举名（OMS 列表 status 筛选参数用） */
export const OMS_STATUS_TO_API: Record<string, string> = {
  draft: 'DRAFT',
  pending_submit: 'PENDING_SUBMIT',
  warehouse_processing: 'WAREHOUSE_PROCESSING',
  shipped: 'SHIPPED',
  exception: 'ABNORMAL',
  cancelled: 'CANCELLED',
}

/** ABNORMAL_HOLD / NOT_SYNCED 无前端状态机对应值 → null（挂起标记另由 abnormalHold 呈现） */
export const WMS_STATUS_FROM_API: Record<string, WmsOutboundStatus | null> = {
  PENDING: 'pending',
  PICKING: 'picking',
  PENDING_REVIEW: 'pending_review',
  PENDING_OUTBOUND: 'pending_outbound',
  SHIPPED: 'shipped',
  ABNORMAL_HOLD: null,
  NOT_SYNCED: null,
}

/** 前端状态机码 → 后端 WmsStatus 枚举名（WMS 列表 status 筛选参数用） */
export const WMS_STATUS_TO_API: Record<string, string> = {
  pending: 'PENDING',
  picking: 'PICKING',
  pending_review: 'PENDING_REVIEW',
  pending_outbound: 'PENDING_OUTBOUND',
  shipped: 'SHIPPED',
}

export interface OutboundOrderMapContext {
  customerCode: string
  warehouseCode: string
  /** 建单响应只回订单实体（无行），行由调用方按提交内容回填；列表场景传空数组 */
  lines?: OutboundLineRecord[]
  /**
   * 波次代码（视图级回填，后端 backend/README §37.3）：订单实体本身只有
   * waveId 数值、无代码字段；WMS 队列/列表/详情与 OMS 详情视图在行级回
   * waveCode（波次单号 docNo，未入波次为 null），映射以本字段为准，不再以
   * String(waveId) 冒充。无视图的调用方（OMS 列表 / 建单 / 提交响应只回
   * 实体）不传 → null，页面呈现「未入波次」口径，不回落数值。
   */
  waveCode?: string | null
}

export function outboundOrderFromDto(
  dto: OutboundOrderDto,
  ctx: OutboundOrderMapContext,
): OutboundOrderRecord {
  return {
    id: dto.id,
    code: dto.docNo,
    customerCode: ctx.customerCode,
    warehouseCode: ctx.warehouseCode,
    channelCode: dto.channelCode,
    channelType: dto.channelType,
    recipientName: dto.recipientName ?? '',
    recipientCountry: dto.recipientCountry ?? '',
    recipientState: dto.recipientState ?? '',
    recipientCity: dto.recipientCity ?? '',
    recipientAddress: dto.recipientAddress ?? '',
    recipientZip: dto.recipientZip ?? '',
    addressType: dto.addressType,
    currency: dto.currency,
    labelFileRef: dto.labelFileRef,
    lines: ctx.lines ?? [],
    omsStatus: OMS_STATUS_FROM_API[dto.omsStatus] ?? 'draft',
    wmsStatus: WMS_STATUS_FROM_API[dto.wmsStatus] ?? null,
    // 前端 InterceptionStatus 只有 NONE | REQUESTED 两值：后端 PROCESSING 同属「截单处理中」
    // 可见语义，归入 REQUESTED 保证队列页截单标记不丢（细分状态待前端状态机扩值时再分）
    interceptionStatus: dto.interceptionStatus === 'NONE' ? 'NONE' : 'REQUESTED',
    waveCode: ctx.waveCode ?? null,
    parcels: [],
    reviewed: dto.reviewed,
    reviewedQty: 0,
    weighedWeightKg:
      dto.actualWeightKg === null || dto.actualWeightKg === undefined
        ? null
        : Number(dto.actualWeightKg),
    zone: null,
    trialAmount: null,
    feeAmount: null,
    feeDocCode: null,
    abnormalHold: dto.wmsStatus === 'ABNORMAL_HOLD',
    createdAtIso: dto.createdAt ?? '',
  }
}

// ---------------------------------------------------------------------------
// WMS 出库处理队列（GET /api/wms/outbound-orders/processing-queue?warehouseId=）
// ---------------------------------------------------------------------------

/** 与后端 WmsOrderView 记录逐字对齐（waveCode 为 WMS v1.0.13 行级回填） */
export interface WmsQueueRowDto {
  order: OutboundOrderDto
  customerDisabled: boolean
  disabledNotice: string | null
  /** 波次代码 = 波次单号 docNo；未入波次 / 波次不存在为 null（不回 waveId 数值） */
  waveCode: string | null
}

export function listWmsProcessingQueue(
  client: ApiClient,
  warehouseId: number,
): Promise<WmsQueueRowDto[]> {
  return client.get<WmsQueueRowDto[]>('/api/wms/outbound-orders/processing-queue', { warehouseId })
}

/**
 * WMS 出库单列表（WMS v1.0.3 新增）：按仓全量台账，status 可选（WmsStatus 枚举名）；
 * 已出库页签取 status=SHIPPED。响应与队列同构（WmsOrderView：订单 + 客户停用标记），
 * 映射共用 wmsQueueRowFromDto，停用标记透传口径与队列页一致。
 */
export function listWmsOutboundOrders(
  client: ApiClient,
  warehouseId: number,
  status?: string,
): Promise<WmsQueueRowDto[]> {
  return client.get<WmsQueueRowDto[]>('/api/wms/outbound-orders', { warehouseId, status })
}

export function wmsQueueRowFromDto(
  dto: WmsQueueRowDto,
  ctx: { warehouseCode: string; customerCodeById?: ReadonlyMap<number, string> },
): WmsQueueRow {
  const record = outboundOrderFromDto(dto.order, {
    customerCode: ctx.customerCodeById?.get(dto.order.customerId) ?? String(dto.order.customerId),
    warehouseCode: ctx.warehouseCode,
    lines: [],
    waveCode: dto.waveCode ?? null,
  })
  return {
    ...record,
    customerDisabled: dto.customerDisabled,
    customerDisabledNotice: dto.disabledNotice,
  }
}

// ---------------------------------------------------------------------------
// WMS 入库单列表（GET /api/wms/inbound-orders?warehouseId=&status=，契约 WMS v1.0.2）
// ---------------------------------------------------------------------------

/** 与后端 InboundOrder 实体逐字对齐（状态/到仓方式为枚举名，可空字段后端可为 null） */
export interface InboundOrderDto {
  id: number
  tenantId?: number
  docNo: string
  customerId: number
  warehouseId: number
  arrivalType: string
  loadingType: string | null
  trackingNo: string | null
  stagingLocationId: number | null
  status: string
  hasAbnormal: boolean
  blockedReason: string | null
  createdAt?: string
  updatedAt?: string
}

/**
 * 后端状态 → 前端入库单状态机码。前端状态机（OMS 口径六态）无对应值的后端状态
 * （PENDING_REVIEW 待审核 / REJECTED 已驳回 / CANCELLING 取消中 / CANCELLED 已取消）
 * 不硬套：映射为小写原文码，页面标签层回落原文呈现（与 WMS 出库 ABNORMAL_HOLD
 * 不硬套同一处理原则），待前端状态机扩值时再分。
 */
export const INBOUND_STATUS_FROM_API: Record<string, string> = {
  DRAFT: 'draft',
  SUBMITTED: 'submitted',
  RECEIVING: 'receiving',
  RECEIVED: 'received',
  PUTAWAY_IN_PROGRESS: 'putaway_in_progress',
  COMPLETED: 'completed',
}

/** 前端状态机码 → 后端状态枚举名（列表状态筛选参数用；仅六态可筛） */
export const INBOUND_STATUS_TO_API: Record<string, string> = {
  draft: 'DRAFT',
  submitted: 'SUBMITTED',
  receiving: 'RECEIVING',
  received: 'RECEIVED',
  putaway_in_progress: 'PUTAWAY_IN_PROGRESS',
  completed: 'COMPLETED',
}

export function listWmsInboundOrders(
  client: ApiClient,
  warehouseId: number,
  status?: string,
): Promise<InboundOrderDto[]> {
  return client.get<InboundOrderDto[]>('/api/wms/inbound-orders', { warehouseId, status })
}

/**
 * DTO → 页面记录。列表端点只回单头（无行数据）：lines 置空——行级数量列在 real 模式
 * 呈现为 0，收货录入等行级动作仍走本地口径（本轮只接列表数据源）；箱唛/预计到仓日
 * 单头无此字段，置空串；preCharge 名单快照不在列表口径内，置 false。
 * 客户代码经目录回填，目录未命中时如实呈现数值 ID，不臆造代码。
 */
export function inboundOrderFromDto(
  dto: InboundOrderDto,
  ctx: { warehouseCode: string; customerCodeById?: ReadonlyMap<number, string> },
): InboundOrderRecord {
  return {
    code: dto.docNo,
    customerCode: ctx.customerCodeById?.get(dto.customerId) ?? String(dto.customerId),
    warehouseCode: ctx.warehouseCode,
    trackingNo: dto.trackingNo ?? '',
    boxMark: '',
    expectedArrivalDate: '',
    status: INBOUND_STATUS_FROM_API[dto.status] ?? dto.status.toLowerCase(),
    lines: [],
    createdAtIso: dto.createdAt ?? '',
    preCharge: false,
    loadingType: dto.loadingType,
  }
}

// ---------------------------------------------------------------------------
// 单据行级详情（联调轮·行级数据端点包；后端 backend/README §20.2 口径）
// WMS 入库详情 GET /api/wms/inbound-orders/{id}?warehouseId=（WMS v1.0.4 新增）
// OMS 出库详情 GET /api/oms/outbound-orders/{id}?account=（OMS v1.0.3 起 account 必填守卫）
// WMS 出库详情 GET /api/wms/outbound-orders/{id}?warehouseId=（WMS v1.0.4 响应升 WmsOrderDetailView）
// ---------------------------------------------------------------------------

/** 与后端 OutboundLine 实体逐字对齐 */
export interface OutboundLineDto {
  id: number
  outboundOrderId: number
  productId: number
  sku: string
  requestedQty: number
  /** 成单量：截断确认后按可用量成单，提交校验通过后即按此量锁定（前端 lockedQty 同源） */
  confirmedQty: number
  reviewedQty: number
}

/** 与后端 OutboundParcel 实体逐字对齐（status 为枚举名 PACKED / SHIPPED / REMOVED） */
export interface OutboundParcelDto {
  id: number
  outboundOrderId: number
  parcelNo: number
  weightKg: number | string | null
  lengthCm: number | string | null
  widthCm: number | string | null
  heightCm: number | string | null
  trackingNo: string | null
  status: string
}

/** 与后端 OutboundException 实体逐字对齐（OMS 详情 exceptions[]：含已出清全量，
 * 与异常队列的 OPEN-only 口径不同；本轮 DTO 对齐，页面异常队列接线不在本包范围） */
export interface OutboundExceptionDto {
  id: number
  docNo: string | null
  outboundOrderId: number
  type: string
  reason: string
  status: string
  omsVisible: boolean
  disposition: string | null
  dispositionNote: string | null
  createdAt?: string
}

const PARCEL_STATUS_FROM_API: Record<string, OutboundParcelRecord['status']> = {
  PACKED: 'pending',
  SHIPPED: 'shipped',
  REMOVED: 'removed',
}

function decimalOrNull(value: number | string | null | undefined): number | null {
  if (value === null || value === undefined || value === '') return null
  const parsed = Number(value)
  return Number.isFinite(parsed) ? parsed : null
}

export function outboundLineFromDto(dto: OutboundLineDto): OutboundLineRecord {
  return { sku: dto.sku, qty: dto.requestedQty, lockedQty: dto.confirmedQty }
}

export function outboundParcelFromDto(dto: OutboundParcelDto): OutboundParcelRecord {
  return {
    parcelNo: dto.parcelNo,
    weightKg: decimalOrNull(dto.weightKg),
    lengthCm: decimalOrNull(dto.lengthCm),
    widthCm: decimalOrNull(dto.widthCm),
    heightCm: decimalOrNull(dto.heightCm),
    trackingNo: dto.trackingNo,
    // 包裹行无分区字段：分区在出库完成时于订单级定格（OutboundOrderRecord.zone），行级置 null
    zone: null,
    status: PARCEL_STATUS_FROM_API[dto.status] ?? 'pending',
  }
}

/** 与后端 OmsOrderView 记录逐字对齐（OMS v1.0.3；waveCode 为 v1.0.9 行级回填） */
export interface OmsOutboundOrderDetailDto {
  order: OutboundOrderDto
  lines: OutboundLineDto[]
  parcels: OutboundParcelDto[]
  exceptions: OutboundExceptionDto[]
  /** 波次代码 = 波次单号 docNo；未入波次为 null（不回 waveId 数值） */
  waveCode: string | null
}

/**
 * OMS 出库单详情：account 必填（范围守卫）——账号不存在 404 ACCOUNT_NOT_FOUND、
 * 单据不存在 404 NOT_FOUND、单据属他人客户 403 FORBIDDEN（文案明示），页面层透传呈现。
 */
export function getOmsOutboundOrderDetail(
  client: ApiClient,
  account: string,
  id: number,
): Promise<OmsOutboundOrderDetailDto> {
  return client.get<OmsOutboundOrderDetailDto>(`/api/oms/outbound-orders/${id}`, { account })
}

export function omsOutboundDetailToRecord(
  dto: OmsOutboundOrderDetailDto,
  ctx: { customerCode: string; warehouseCode: string },
): OutboundOrderRecord {
  const record = outboundOrderFromDto(dto.order, {
    customerCode: ctx.customerCode,
    warehouseCode: ctx.warehouseCode,
    lines: dto.lines.map(outboundLineFromDto),
    waveCode: dto.waveCode ?? null,
  })
  record.parcels = dto.parcels.map(outboundParcelFromDto)
  // 订单级已复核量 = 明细行复核量之和（页面 Record 只有订单级字段）
  record.reviewedQty = dto.lines.reduce((sum, line) => sum + line.reviewedQty, 0)
  return record
}

/** 与后端 WmsOrderDetailView 记录逐字对齐（WMS v1.0.4；waveCode 为 v1.0.13 行级回填） */
export interface WmsOutboundOrderDetailDto {
  order: OutboundOrderDto
  customerDisabled: boolean
  disabledNotice: string | null
  lines: OutboundLineDto[]
  parcels: OutboundParcelDto[]
  /** 波次代码 = 波次单号 docNo；未入波次为 null（不回 waveId 数值） */
  waveCode: string | null
}

/** WMS 出库单详情：warehouseId 必填，单据不存在或不属入参仓库均 404 NOT_FOUND（不泄露他仓存在性） */
export function getWmsOutboundOrderDetail(
  client: ApiClient,
  id: number,
  warehouseId: number,
): Promise<WmsOutboundOrderDetailDto> {
  return client.get<WmsOutboundOrderDetailDto>(`/api/wms/outbound-orders/${id}`, { warehouseId })
}

export function wmsOutboundDetailToRow(
  dto: WmsOutboundOrderDetailDto,
  ctx: { warehouseCode: string; customerCodeById?: ReadonlyMap<number, string> },
): WmsQueueRow {
  const record = outboundOrderFromDto(dto.order, {
    customerCode: ctx.customerCodeById?.get(dto.order.customerId) ?? String(dto.order.customerId),
    warehouseCode: ctx.warehouseCode,
    lines: dto.lines.map(outboundLineFromDto),
    waveCode: dto.waveCode ?? null,
  })
  record.parcels = dto.parcels.map(outboundParcelFromDto)
  record.reviewedQty = dto.lines.reduce((sum, line) => sum + line.reviewedQty, 0)
  return {
    ...record,
    customerDisabled: dto.customerDisabled,
    customerDisabledNotice: dto.disabledNotice,
  }
}

/** 与后端 InboundLine 实体逐字对齐（库位/批次不在入库行上，上架落点经 putaway-orders 子端点取） */
export interface InboundLineDto {
  id: number
  inboundOrderId: number
  productId: number
  forecastQty: number
  receivedQty: number
  putawayQty: number
}

/** 与后端 InboundDiscrepancy 实体逐字对齐（type：SHORTAGE / OVERAGE；
 * status：PENDING_CONFIRM / CONFIRMED / TOPUP_RECEIVED） */
export interface InboundDiscrepancyDto {
  id: number
  inboundOrderId: number
  inboundLineId: number
  customerId: number
  warehouseId: number
  type: string
  forecastQty: number
  receivedQty: number
  diffQty: number
  status: string
}

/** 与后端 InboundOrderDetail 记录逐字对齐（WMS v1.0.4） */
export interface InboundOrderDetailDto {
  order: InboundOrderDto
  lines: InboundLineDto[]
  discrepancies: InboundDiscrepancyDto[]
}

/** WMS 入库单详情：warehouseId 必填，单据不存在或不属入参仓库均 404 NOT_FOUND */
export function getWmsInboundOrderDetail(
  client: ApiClient,
  id: number,
  warehouseId: number,
): Promise<InboundOrderDetailDto> {
  return client.get<InboundOrderDetailDto>(`/api/wms/inbound-orders/${id}`, { warehouseId })
}

export function inboundLineFromDto(
  dto: InboundLineDto,
  skuByProductId?: ReadonlyMap<number, string>,
): InboundLine {
  return {
    // 入库行 DTO 只有 productId、无 SKU 字段：经产品目录回填（目录端点接线包
    // 2026-12-08：WMS 产品目录已补齐，backend/README §35），目录未命中时如实
    // 呈现数值 ID，不臆造 SKU
    sku: skuByProductId?.get(dto.productId) ?? String(dto.productId),
    forecastQty: dto.forecastQty,
    receivedQty: dto.receivedQty,
    putawayQty: dto.putawayQty,
  }
}

/** 详情 → 页面记录：单头沿列表映射口径，lines 换成详情行（预报/实收/已上架三量真实值） */
export function inboundDetailToOrder(
  detail: InboundOrderDetailDto,
  ctx: {
    warehouseCode: string
    customerCodeById?: ReadonlyMap<number, string>
    skuByProductId?: ReadonlyMap<number, string>
  },
): InboundOrderRecord {
  const record = inboundOrderFromDto(detail.order, ctx)
  record.lines = detail.lines.map((line) => inboundLineFromDto(line, ctx.skuByProductId))
  return record
}

/**
 * 差异行状态口径对齐（后端 InboundService 语义）：少收在 TOPUP_RECEIVED 前均未闭环——
 * PENDING_CONFIRM 与 CONFIRMED（已确认、仍在补收队列待补收）页面统一呈现「待补收」；
 * 超收 PENDING_CONFIRM 为待确认（overage_pending）、CONFIRMED 呈现为已确认关闭；
 * TOPUP_RECEIVED 为补收完成关闭（closed_topup）。后端差异行无关闭原因字段，closeReason 置 null。
 */
export function inboundDiscrepancyFromDto(
  dto: InboundDiscrepancyDto,
  ctx: { inboundOrderCode: string; customerCode: string; sku: string },
): DiscrepancyRecord {
  const kind: DiscrepancyRecord['kind'] = dto.type === 'OVERAGE' ? 'overage' : 'shortage'
  let status: DiscrepancyStatus
  if (dto.status === 'TOPUP_RECEIVED') {
    status = 'closed_topup'
  } else if (kind === 'overage') {
    status = dto.status === 'CONFIRMED' ? 'closed_customer' : 'overage_pending'
  } else {
    status = 'pending_topup'
  }
  return {
    id: String(dto.id),
    inboundOrderCode: ctx.inboundOrderCode,
    customerCode: ctx.customerCode,
    sku: ctx.sku,
    kind,
    forecastQty: dto.forecastQty,
    receivedQty: dto.receivedQty,
    diffQty: dto.diffQty,
    status,
    closeReason: null,
  }
}

/** 详情差异行批量映射：SKU 经差异行所属入库行（inboundLineId → 行 → productId）解析 */
export function inboundDiscrepanciesFromDetail(
  detail: InboundOrderDetailDto,
  ctx: { customerCode: string; skuByProductId?: ReadonlyMap<number, string> },
): DiscrepancyRecord[] {
  const lineById = new Map(detail.lines.map((line) => [line.id, line]))
  return detail.discrepancies.map((dto) => {
    const line = lineById.get(dto.inboundLineId)
    return inboundDiscrepancyFromDto(dto, {
      inboundOrderCode: detail.order.docNo,
      customerCode: ctx.customerCode,
      // 所属行不在详情行内时无从解析 SKU，置空串不臆造
      sku: line ? inboundLineFromDto(line, ctx.skuByProductId).sku : '',
    })
  })
}

// ---------------------------------------------------------------------------
// WMS 异常件处理（契约 WMS v1.0.7，后端 backend/README §25.4 接线口径）
// 队列 GET /api/wms/exception-parcels（warehouseId 必填，type/status 可筛，
// status 缺省 OPEN）；登记 POST 同路径；详情 GET /{id}（单据 + 留痕）；
// 动作 POST /{id}/move-to-abnormal-zone | convert-to-claim |
// confirm-disposition | request-destruction | approve-destruction |
// reject-destruction。处理动作只作用于现场登记异常件（source=SITE_PARCEL），
// 认领单/差异在队列中只读汇集。错误口径：无去向/参数问题 400
// VALIDATION_FAILED、状态不许 400 ILLEGAL_STATE_TRANSITION、销毁未确认 400
// DESTRUCTION_APPROVAL_REQUIRED，message 明示文案由页面错误区直显。
// ---------------------------------------------------------------------------

/** 与后端 ExceptionParcelService.QueueItem 记录逐字对齐 */
export interface ExceptionParcelQueueItemDto {
  source: string
  sourceId: number
  docNo: string | null
  type: string
  status: string
  queue: string
  warehouseId: number
  customerId: number | null
  trackingNo: string | null
  productId: number | null
  qty: number
  locationId: number | null
  locationCode: string | null
  refDocNo: string | null
  registeredAt: string
  disposition: string | null
}

/** 与后端 ExceptionParcel 实体逐字对齐 */
export interface ExceptionParcelDto {
  id: number
  tenantId?: number
  docNo: string
  warehouseId: number
  customerId: number | null
  trackingNo: string | null
  productId: number | null
  qty: number
  type: string
  sourceDocNo: string | null
  locationId: number
  status: string
  disposition: string | null
  defectiveLocationId: number | null
  convertedClaimDocNo: string | null
  remark: string | null
  closedAt: string | null
  createdAt?: string
  updatedAt?: string
}

/** 与后端 ExceptionParcelAction 实体逐字对齐（createdBy/createdAt 即谁/何时） */
export interface ExceptionParcelActionDto {
  id: number
  parcelId: number
  action: string
  fromStatus: string | null
  toStatus: string | null
  detail: string | null
  remark: string | null
  createdBy: string | null
  createdAt: string
}

/** 与后端 ExceptionParcelService.ParcelDetail 记录逐字对齐（单据 + 全部留痕） */
export interface ExceptionParcelDetailDto {
  parcel: ExceptionParcelDto
  actions: ExceptionParcelActionDto[]
}

/** 登记请求（契约 RegisterRequest：warehouseId/type/locationId 必填，qty 缺省 1） */
export interface ExceptionParcelRegisterPayload {
  warehouseId: number
  type: string
  trackingNo?: string | null
  customerId?: number | null
  productId?: number | null
  qty?: number
  locationId: number
  sourceDocNo?: string | null
  remark?: string | null
}

export function listWmsExceptionParcels(
  client: ApiClient,
  warehouseId: number,
  filter?: { type?: string; status?: string },
): Promise<ExceptionParcelQueueItemDto[]> {
  return client.get<ExceptionParcelQueueItemDto[]>('/api/wms/exception-parcels', {
    warehouseId,
    type: filter?.type,
    status: filter?.status,
  })
}

export function registerWmsExceptionParcel(
  client: ApiClient,
  payload: ExceptionParcelRegisterPayload,
): Promise<ExceptionParcelDto> {
  return client.post<ExceptionParcelDto>('/api/wms/exception-parcels', payload)
}

export function getWmsExceptionParcelDetail(
  client: ApiClient,
  id: number,
): Promise<ExceptionParcelDetailDto> {
  return client.get<ExceptionParcelDetailDto>(`/api/wms/exception-parcels/${id}`)
}

export function listWmsExceptionParcelActions(
  client: ApiClient,
  id: number,
): Promise<ExceptionParcelActionDto[]> {
  return client.get<ExceptionParcelActionDto[]>(`/api/wms/exception-parcels/${id}/actions`)
}

export function moveWmsExceptionParcelToAbnormalZone(
  client: ApiClient,
  id: number,
  remark?: string,
): Promise<ExceptionParcelDto> {
  return client.post<ExceptionParcelDto>(
    `/api/wms/exception-parcels/${id}/move-to-abnormal-zone`,
    remark === undefined ? {} : { remark },
  )
}

export function convertWmsExceptionParcelToClaim(
  client: ApiClient,
  id: number,
  remark?: string,
): Promise<ExceptionParcelDto> {
  return client.post<ExceptionParcelDto>(
    `/api/wms/exception-parcels/${id}/convert-to-claim`,
    remark === undefined ? {} : { remark },
  )
}

export function confirmWmsExceptionParcelDisposition(
  client: ApiClient,
  id: number,
  payload: { disposition: string; defectiveLocationId?: number | null; remark?: string | null },
): Promise<ExceptionParcelDto> {
  return client.post<ExceptionParcelDto>(
    `/api/wms/exception-parcels/${id}/confirm-disposition`,
    payload,
  )
}

export function requestWmsExceptionParcelDestruction(
  client: ApiClient,
  id: number,
  payload: { confirmed: boolean; remark?: string | null },
): Promise<ExceptionParcelDto> {
  return client.post<ExceptionParcelDto>(
    `/api/wms/exception-parcels/${id}/request-destruction`,
    payload,
  )
}

export function approveWmsExceptionParcelDestruction(
  client: ApiClient,
  id: number,
  remark?: string,
): Promise<ExceptionParcelDto> {
  return client.post<ExceptionParcelDto>(
    `/api/wms/exception-parcels/${id}/approve-destruction`,
    remark === undefined ? {} : { remark },
  )
}

export function rejectWmsExceptionParcelDestruction(
  client: ApiClient,
  id: number,
  remark?: string,
): Promise<ExceptionParcelDto> {
  return client.post<ExceptionParcelDto>(
    `/api/wms/exception-parcels/${id}/reject-destruction`,
    remark === undefined ? {} : { remark },
  )
}

/**
 * 队列行 DTO → 页面记录：字段直传（落点编码/关联单据/责任队列端点已下发）；
 * 客户代码经目录回填、未命中如实呈现数值 ID（§16.3 缺口 4 同口径，不臆造）；
 * SKU 经产品目录回填（目录端点接线包 2026-12-08：WMS 产品目录已补齐，
 * backend/README §35），未命中同理如实呈现 productId 数值。
 */
export function exceptionQueueItemFromDto(
  dto: ExceptionParcelQueueItemDto,
  ctx: {
    warehouseCode: string
    customerCodeById?: ReadonlyMap<number, string>
    skuByProductId?: ReadonlyMap<number, string>
  },
): ExceptionQueueRow {
  return {
    key: `${dto.source}:${dto.sourceId}`,
    source: dto.source as ExceptionQueueRow['source'],
    sourceId: String(dto.sourceId),
    docNo: dto.docNo,
    type: dto.type as ExceptionQueueRow['type'],
    status: dto.status,
    queue: dto.queue as ExceptionQueueRow['queue'],
    warehouseCode: ctx.warehouseCode,
    customerCode:
      dto.customerId === null
        ? null
        : (ctx.customerCodeById?.get(dto.customerId) ?? String(dto.customerId)),
    trackingNo: dto.trackingNo,
    sku:
      dto.productId === null
        ? null
        : (ctx.skuByProductId?.get(dto.productId) ?? String(dto.productId)),
    qty: dto.qty,
    locationCode: dto.locationCode,
    refDocNo: dto.refDocNo,
    registeredAtIso: dto.registeredAt,
    disposition: (dto.disposition as ExceptionDisposition | null) ?? null,
  }
}

export function exceptionParcelActionFromDto(
  dto: ExceptionParcelActionDto,
): ExceptionParcelActionRecord {
  return {
    id: String(dto.id),
    action: dto.action as ExceptionParcelActionRecord['action'],
    fromStatus: dto.fromStatus,
    toStatus: dto.toStatus,
    detail: dto.detail,
    remark: dto.remark,
    createdBy: dto.createdBy,
    createdAtIso: dto.createdAt,
  }
}

/**
 * 详情 DTO → 页面记录：单据字段直传；落点只有 locationId（详情 DTO 无编码）——
 * 调用方从队列行带入 locationCode 时优先用之，其次经库位目录回填
 * （目录端点接线包 2026-12-08：WMS 库位目录含系统虚拟库位，Virtual_Location
 * 可正常回显代码），目录未命中才如实呈现 `ID:<locationId>`（§16.3 缺口 4
 * 数值 ID 目录同口径，不臆造编码）；次品入账库位与 SKU 同法。
 */
export function exceptionParcelFromDto(
  dto: ExceptionParcelDto,
  ctx: {
    warehouseCode: string
    customerCodeById?: ReadonlyMap<number, string>
    skuByProductId?: ReadonlyMap<number, string>
    locationCodeById?: ReadonlyMap<number, string>
    locationCode?: string | null
    registeredAtIso?: string
  },
): ExceptionParcelRecord {
  return {
    id: String(dto.id),
    docNo: dto.docNo,
    warehouseCode: ctx.warehouseCode,
    customerCode:
      dto.customerId === null
        ? null
        : (ctx.customerCodeById?.get(dto.customerId) ?? String(dto.customerId)),
    trackingNo: dto.trackingNo,
    sku:
      dto.productId === null
        ? null
        : (ctx.skuByProductId?.get(dto.productId) ?? String(dto.productId)),
    qty: dto.qty,
    type: dto.type as ExceptionParcelRecord['type'],
    sourceDocNo: dto.sourceDocNo,
    locationCode:
      ctx.locationCode ?? ctx.locationCodeById?.get(dto.locationId) ?? `ID:${dto.locationId}`,
    status: dto.status as ExceptionParcelRecord['status'],
    disposition: (dto.disposition as ExceptionDisposition | null) ?? null,
    defectiveLocationCode:
      dto.defectiveLocationId === null
        ? null
        : (ctx.locationCodeById?.get(dto.defectiveLocationId) ?? `ID:${dto.defectiveLocationId}`),
    convertedClaimDocNo: dto.convertedClaimDocNo,
    remark: dto.remark,
    closedAtIso: dto.closedAt,
    registeredAtIso: ctx.registeredAtIso ?? dto.createdAt ?? '',
    actions: [],
  }
}

/** 详情（单据 + 全量留痕）→ 页面记录：actions 按端点顺序（id 升序）直挂 */
export function exceptionDetailToRecord(
  detail: ExceptionParcelDetailDto,
  ctx: {
    warehouseCode: string
    customerCodeById?: ReadonlyMap<number, string>
    skuByProductId?: ReadonlyMap<number, string>
    locationCodeById?: ReadonlyMap<number, string>
    locationCode?: string | null
    registeredAtIso?: string
  },
): ExceptionParcelRecord {
  const record = exceptionParcelFromDto(detail.parcel, ctx)
  record.actions = detail.actions.map(exceptionParcelActionFromDto)
  return record
}

// ---------------------------------------------------------------------------
// 转运单（契约 OMS v1.0.8 / WMS v1.0.9，后端 backend/README §30.3 接线口径）
// OMS：POST /api/oms/transshipment-orders（account 定归属；建单客户与账号归属
// 不一致 403 FORBIDDEN；FBA 无附件 400、destinationType 缺失 400 明示；子账号
// 建单另有 D0004 角色断言，无「转运管理/转运单」节点 403 FORBIDDEN）、
// GET 同路径列表（客户维度由账号归属定，status 可选筛选）、GET /{id} 详情。
// WMS：GET /api/wms/transshipment-orders（warehouseId 必填，status 可选）、
// GET /{id}?warehouseId=（不属该仓 404）、POST /{id}/lines/{lineId}/receive-boxes
// {boxCount}（0 箱 400）、POST /{id}/lines/{lineId}/ship-line {relabelQty 缺省 0}
// （★未收齐 409 ILLEGAL_STATE_TRANSITION + 服务层原文文案，拦截落 SHIP_BLOCKED
// 留痕经详情 traces 下发）。转运全程不生成费用单；计费基数留痕经详情
// lines[].line.feeTraceNote 查询（金额构成不在本层口径内）。
// ---------------------------------------------------------------------------

/** 与后端 TransshipmentOrder 实体逐字对齐（status 为枚举名） */
export interface TransshipmentOrderDto {
  id: number
  tenantId?: number
  docNo: string
  customerId: number
  warehouseId: number
  destinationType: string
  attachmentCount: number
  status: string
  createdAt?: string
  updatedAt?: string
}

/** 与后端 TransshipmentLine 实体逐字对齐（status 为枚举名） */
export interface TransshipmentLineDto {
  id: number
  transshipmentOrderId: number
  productId: number
  sku: string
  boxCount: number
  receivedBoxCount: number
  relabelQty: number
  status: string
  feeTraceNote: string | null
}

/** 与后端 TransshipmentBox 实体逐字对齐（boxWeightKg 为 BigDecimal，JSON number） */
export interface TransshipmentBoxDto {
  id: number
  transshipmentLineId: number
  boxNo: number
  boxWeightKg: number | string | null
  received: boolean
  shipped: boolean
}

/** 与后端 TransshipmentTrace 实体逐字对齐（createdBy/createdAt 即谁/何时） */
export interface TransshipmentTraceDto {
  id: number
  transshipmentOrderId: number
  action: string
  fromStatus: string | null
  toStatus: string | null
  remark: string | null
  createdBy: string | null
  createdAt: string
}

/** 与后端 TransshipmentService.LineView 记录逐字对齐 */
export interface TransshipmentLineViewDto {
  line: TransshipmentLineDto
  boxes: TransshipmentBoxDto[]
}

/** 与后端 TransshipmentService.TransshipmentView 记录逐字对齐 */
export interface TransshipmentViewDto {
  order: TransshipmentOrderDto
  lines: TransshipmentLineViewDto[]
  traces: TransshipmentTraceDto[]
}

/** 建单请求（契约 TransshipmentCreate：customerId/warehouseId/destinationType/lines 必填） */
export interface TransshipmentCreatePayload {
  customerId: number
  warehouseId: number
  destinationType?: string
  attachmentCount?: number
  lines: { productId: number; boxWeightsKg: number[] }[]
}

export function listOmsTransshipmentOrders(
  client: ApiClient,
  account: string,
  status?: string,
): Promise<TransshipmentOrderDto[]> {
  return client.get<TransshipmentOrderDto[]>('/api/oms/transshipment-orders', { account, status })
}

export function createOmsTransshipmentOrder(
  client: ApiClient,
  account: string,
  payload: TransshipmentCreatePayload,
): Promise<TransshipmentOrderDto> {
  return client.post<TransshipmentOrderDto>('/api/oms/transshipment-orders', payload, { account })
}

export function getOmsTransshipmentOrderDetail(
  client: ApiClient,
  account: string,
  id: number,
): Promise<TransshipmentViewDto> {
  return client.get<TransshipmentViewDto>(`/api/oms/transshipment-orders/${id}`, { account })
}

export function listWmsTransshipmentOrders(
  client: ApiClient,
  warehouseId: number,
  status?: string,
): Promise<TransshipmentOrderDto[]> {
  return client.get<TransshipmentOrderDto[]>('/api/wms/transshipment-orders', {
    warehouseId,
    status,
  })
}

export function getWmsTransshipmentOrderDetail(
  client: ApiClient,
  id: number,
  warehouseId: number,
): Promise<TransshipmentViewDto> {
  return client.get<TransshipmentViewDto>(`/api/wms/transshipment-orders/${id}`, { warehouseId })
}

/** 逐箱收货登记：一次至少 1 箱（0 箱 400 VALIDATION_FAILED），行不属该单 404 */
export function receiveWmsTransshipmentBoxes(
  client: ApiClient,
  id: number,
  lineId: number,
  boxCount: number,
): Promise<TransshipmentOrderDto> {
  return client.post<TransshipmentOrderDto>(
    `/api/wms/transshipment-orders/${id}/lines/${lineId}/receive-boxes`,
    { boxCount },
  )
}

/** 按行出库/关单：★未收齐 409 ILLEGAL_STATE_TRANSITION（原文文案 + SHIP_BLOCKED 留痕） */
export function shipWmsTransshipmentLine(
  client: ApiClient,
  id: number,
  lineId: number,
  relabelQty: number,
): Promise<TransshipmentOrderDto> {
  return client.post<TransshipmentOrderDto>(
    `/api/wms/transshipment-orders/${id}/lines/${lineId}/ship-line`,
    { relabelQty },
  )
}

export interface TransshipmentMapContext {
  warehouseCode: string
  /** 客户代码回填目录；未命中如实呈现数值 ID，不臆造代码 */
  customerCodeById?: ReadonlyMap<number, string>
  /** OMS 侧客户即账号所属客户，调用方直接给代码时优先于目录 */
  customerCode?: string
}

function transshipmentCustomerCode(dto: TransshipmentOrderDto, ctx: TransshipmentMapContext) {
  return ctx.customerCode ?? ctx.customerCodeById?.get(dto.customerId) ?? String(dto.customerId)
}

/** 单头 → 页面记录（列表端点无行/留痕：lines / traces 置空，详情回填） */
export function transshipmentOrderFromDto(
  dto: TransshipmentOrderDto,
  ctx: TransshipmentMapContext,
): TransshipmentOrderRecord {
  return {
    id: dto.id,
    code: dto.docNo,
    customerId: dto.customerId,
    customerCode: transshipmentCustomerCode(dto, ctx),
    warehouseId: dto.warehouseId,
    warehouseCode: ctx.warehouseCode,
    destinationType: dto.destinationType,
    attachmentCount: dto.attachmentCount,
    status: dto.status as TransshipmentOrderRecord['status'],
    createdAtIso: dto.createdAt ?? '',
    lines: [],
    traces: [],
  }
}

export function transshipmentLineFromDto(dto: TransshipmentLineViewDto): TransshipmentLineRecord {
  return {
    id: dto.line.id,
    productId: dto.line.productId,
    sku: dto.line.sku,
    boxCount: dto.line.boxCount,
    receivedBoxCount: dto.line.receivedBoxCount,
    relabelQty: dto.line.relabelQty,
    status: dto.line.status as TransshipmentLineRecord['status'],
    feeTraceNote: dto.line.feeTraceNote,
    boxes: dto.boxes.map((box) => ({
      boxNo: box.boxNo,
      weightKg: decimalOrNull(box.boxWeightKg),
      received: box.received,
      shipped: box.shipped,
    })),
  }
}

/** 详情 → 页面记录：单头沿列表映射口径，行（逐箱）与全程留痕（含 SHIP_BLOCKED）回填 */
export function transshipmentViewToRecord(
  view: TransshipmentViewDto,
  ctx: TransshipmentMapContext,
): TransshipmentOrderRecord {
  const record = transshipmentOrderFromDto(view.order, ctx)
  record.lines = view.lines.map(transshipmentLineFromDto)
  record.traces = view.traces.map((trace) => ({
    action: trace.action,
    fromStatus: trace.fromStatus,
    toStatus: trace.toStatus,
    remark: trace.remark,
    createdBy: trace.createdBy,
    createdAtIso: trace.createdAt,
  }))
  return record
}

// ---------------------------------------------------------------------------
// 库存分质量 / 箱库存 / 选箱引导 / 入库设置 / OMP 运维处置
// （库存分质量对齐 + WP-04 新端点接线包 2026-12-08；契约 OMP v1.0.8 /
// WMS v1.0.11，后端 backend/README §33.2 / §34 接线口径）
// 库存汇总：GET /api/{omp,wms}/inventory/stock?customerId&warehouseId&
// productId → StockSummary（total/available/locked/inTransit 全质量汇总 +
// positive*/defective* 分质量六字段；可出库可用以 positiveAvailable 为准）。
// 入库设置：GET /api/wms/inbound-settings?warehouseId → {warehouseId,
// allowOverReceipt}（无设置行默认关）；POST /api/wms/inbound-settings/
// over-receipt {warehouseId, allowOverReceipt} → InboundWarehouseSettings
// （开启后超收仍须收货员二次确认，双闸不变）。
// 箱库存：GET /api/wms/inventory/boxes?customerId&warehouseId&productId →
// BoxInventory[]（只回尚有箱数行）；POST /api/wms/inventory/boxes/{id}/
// convert {boxes} → BoxInventory（越界 400 VALIDATION_FAILED 原文、
// 行不存在 404 NOT_FOUND；转换经库存内核入账，正品入次品区等质量↔库区
// 守卫 400 文案由页面错误区原文呈现，D-23-01）。
// 选箱引导：GET /api/wms/transshipment/box-frame?customerId&warehouseId&
// productId → BoxFrameSelection{kind, boxInventoryIds, productLocationIds}
// （BOX_FRAME / LOOSE_PRODUCT_GUIDANCE / NONE 三态）。
// OMP 运维：POST /api/omp/inbound-orders/{id}/complete-cancel → InboundOrder
// （仅 CANCELLING 可完成、落 CANCELLED；非 CANCELLING 409、不存在 404）；
// POST /api/omp/ops/claim-expiry/run → {expiredCount}（与定时任务同口径）。
// ---------------------------------------------------------------------------

/** 与后端 StockSummary 记录逐字对齐（十字段均为整数数量） */
export interface StockSummaryDto {
  total: number
  available: number
  locked: number
  inTransit: number
  positiveTotal: number
  positiveAvailable: number
  positiveLocked: number
  defectiveTotal: number
  defectiveAvailable: number
  defectiveLocked: number
}

export interface StockQuery {
  customerId: number
  warehouseId: number
  productId: number
}

export function getWmsStockSummary(client: ApiClient, query: StockQuery): Promise<StockSummaryDto> {
  return client.get<StockSummaryDto>('/api/wms/inventory/stock', { ...query })
}

export function getOmpStockSummary(client: ApiClient, query: StockQuery): Promise<StockSummaryDto> {
  return client.get<StockSummaryDto>('/api/omp/inventory/stock', { ...query })
}

/** 汇总 DTO → 页面记录（呈现用客户/产品/仓库代码由调用方回填） */
export function stockSummaryFromDto(
  dto: StockSummaryDto,
  ctx: { customerCode: string; sku: string; warehouseCode: string },
): StockSummaryRecord {
  return { ...ctx, ...dto }
}

/** 与后端 InboundSettingsView 记录逐字对齐（GET 响应） */
export interface InboundSettingsViewDto {
  warehouseId: number
  allowOverReceipt: boolean
}

/** 与后端 InboundWarehouseSettings 实体逐字对齐（POST 响应） */
export interface InboundWarehouseSettingsDto {
  id: number
  tenantId?: number
  warehouseId: number
  allowOverReceipt: boolean
}

export function getWmsInboundSettings(
  client: ApiClient,
  warehouseId: number,
): Promise<InboundSettingsViewDto> {
  return client.get<InboundSettingsViewDto>('/api/wms/inbound-settings', { warehouseId })
}

export function setWmsOverReceipt(
  client: ApiClient,
  warehouseId: number,
  allowOverReceipt: boolean,
): Promise<InboundWarehouseSettingsDto> {
  return client.post<InboundWarehouseSettingsDto>('/api/wms/inbound-settings/over-receipt', {
    warehouseId,
    allowOverReceipt,
  })
}

/** 与后端 BoxInventory 实体逐字对齐（batchNo 为 LocalDate 的 YYYY-MM-DD 串） */
export interface BoxInventoryDto {
  id: number
  tenantId?: number
  customerId: number
  warehouseId: number
  productId: number
  locationId: number
  batchNo: string
  boxBarcode: string
  qtyBoxes: number
  qtyPerBox: number
  status: 'IN_STOCK' | 'DEPLETED'
}

export function listWmsBoxInventory(
  client: ApiClient,
  query: StockQuery,
): Promise<BoxInventoryDto[]> {
  return client.get<BoxInventoryDto[]>('/api/wms/inventory/boxes', { ...query })
}

/** 拆箱转产品：按整箱扣减，件数入产品库存；越界 400、行不存在 404（原文透传） */
export function convertWmsBoxInventory(
  client: ApiClient,
  id: number,
  boxes: number,
): Promise<BoxInventoryDto> {
  return client.post<BoxInventoryDto>(`/api/wms/inventory/boxes/${id}/convert`, { boxes })
}

export interface BoxInventoryMapContext {
  warehouseCode: string
  /** 客户/产品/库位目录回填；未命中如实呈现数值 ID，不臆造代码 */
  customerCodeById?: ReadonlyMap<number, string>
  skuByProductId?: ReadonlyMap<number, string>
  locationCodeById?: ReadonlyMap<number, string>
}

export function boxInventoryFromDto(
  dto: BoxInventoryDto,
  ctx: BoxInventoryMapContext,
): BoxInventoryRecord {
  return {
    id: dto.id,
    customerId: dto.customerId,
    customerCode: ctx.customerCodeById?.get(dto.customerId) ?? String(dto.customerId),
    warehouseId: dto.warehouseId,
    warehouseCode: ctx.warehouseCode,
    productId: dto.productId,
    sku: ctx.skuByProductId?.get(dto.productId) ?? String(dto.productId),
    locationId: dto.locationId,
    locationCode: ctx.locationCodeById?.get(dto.locationId) ?? String(dto.locationId),
    batchNo: dto.batchNo,
    boxBarcode: dto.boxBarcode,
    qtyBoxes: dto.qtyBoxes,
    qtyPerBox: dto.qtyPerBox,
    status: dto.status,
  }
}

/** 与后端 TransshipmentGuardService.BoxFrameSelection 记录逐字对齐 */
export interface BoxFrameSelectionDto {
  kind: 'BOX_FRAME' | 'LOOSE_PRODUCT_GUIDANCE' | 'NONE'
  boxInventoryIds: number[]
  productLocationIds: number[]
}

export function getWmsBoxFrame(
  client: ApiClient,
  query: StockQuery,
): Promise<BoxFrameSelectionDto> {
  return client.get<BoxFrameSelectionDto>('/api/wms/transshipment/box-frame', { ...query })
}

export function boxFrameFromDto(
  dto: BoxFrameSelectionDto,
  locationCodeById?: ReadonlyMap<number, string>,
): BoxFrameGuideRecord {
  return {
    kind: dto.kind,
    boxInventoryIds: dto.boxInventoryIds,
    productLocationIds: dto.productLocationIds,
    // 散件库位经库位目录回填代码（目录端点接线包 2026-12-08）；未命中留空，
    // 页面回落 `#<id>` 呈现，不臆造代码
    productLocationCodes: dto.productLocationIds
      .map((id) => locationCodeById?.get(id))
      .filter((code): code is string => code !== undefined),
  }
}

/** 完成取消（两段式第二段）：仅 CANCELLING 可完成、落终态 CANCELLED */
export function completeCancelOmpInboundOrder(
  client: ApiClient,
  id: number,
): Promise<InboundOrderDto> {
  return client.post<InboundOrderDto>(`/api/omp/inbound-orders/${id}/complete-cancel`)
}

/** 与后端 OmpOpsController.ClaimExpiryRunResult 记录逐字对齐 */
export interface ClaimExpiryRunResultDto {
  expiredCount: number
}

/** 认领到期手动触发：对当前租户执行一次 expireClaims（口径与定时任务一致） */
export function runOmpClaimExpiry(client: ApiClient): Promise<ClaimExpiryRunResultDto> {
  return client.post<ClaimExpiryRunResultDto>('/api/omp/ops/claim-expiry/run')
}

// ---------------------------------------------------------------------------
// 目录 / 列表端点组（目录端点接线包 2026-12-08；契约 OMP v1.0.9 /
// WMS v1.0.12，后端 backend/README §35）：多轮接线登记的数值 ID 目录缺口
// 一次补齐——OMP 入库单列表（租户维度，OpsView 完成取消改拉 CANCELLING
// 清单行级处置）、WMS 库位库存 / 库存流水列表（StockView 两 tab 接 real）、
// 产品目录（OMP 租户维度 / WMS 按仓可见客户）与 WMS 库位目录（含系统虚拟
// 库位）供各页把数值 productId / locationId 回填为 SKU / 库位代码呈现。
// 均为只读查询：分页 page 0 起、size 1~200，非法回 400 VALIDATION_FAILED
// 明示（不静默钳制）；WMS 目录 warehouseId 必填（缺失回 400 信封），仓库
// 不存在 / 跨租户回 404 NOT_FOUND。
// ---------------------------------------------------------------------------

/** 与后端 ProductService.ProductDirectoryEntry 记录逐字对齐（轻量目录） */
export interface ProductDirectoryEntryDto {
  id: number
  customerId: number
  sku: string
  barcode: string | null
  name: string
  status: string
  kind: string
  retired: boolean
  newPending: boolean
}

/** 与后端 Warehouse 实体逐字对齐（GET /api/omp/warehouses 既有契约端点） */
export interface WarehouseDto {
  id: number
  tenantId?: number
  code: string
  name: string
  type: string
  currency: string
  timezone: string
  address: string | null
  enabled: boolean
}

/** 仓库列表·OMP（既有端点，本轮仅作目录回填消费：OpsView 清单仓库代码） */
export function listOmpWarehouses(client: ApiClient): Promise<WarehouseDto[]> {
  return client.get<WarehouseDto[]>('/api/omp/warehouses')
}

/** 仓库目录：数值 ID → 仓库代码 */
export function warehouseCodeDirectory(warehouses: WarehouseDto[]): Map<number, string> {
  return new Map(warehouses.map((w) => [w.id, w.code]))
}

/** 产品目录·OMP（租户维度；customerId 可选筛选，不存在 / 跨租户回 404） */
export function listOmpProducts(
  client: ApiClient,
  customerId?: number,
): Promise<ProductDirectoryEntryDto[]> {
  return client.get<ProductDirectoryEntryDto[]>('/api/omp/products', { customerId })
}

/** 产品目录·WMS（按仓可见客户范围；warehouseId 必填，customerId 可选筛选） */
export function listWmsProducts(
  client: ApiClient,
  warehouseId: number,
  customerId?: number,
): Promise<ProductDirectoryEntryDto[]> {
  return client.get<ProductDirectoryEntryDto[]>('/api/wms/products', { warehouseId, customerId })
}

/** 产品目录：数值 ID → SKU（各页 productId 回填呈现用） */
export function productSkuDirectory(entries: ProductDirectoryEntryDto[]): Map<number, string> {
  return new Map(entries.map((e) => [e.id, e.sku]))
}

/** 与后端 WarehouseService.LocationDirectoryEntry 记录逐字对齐（按仓扁平目录） */
export interface LocationDirectoryEntryDto {
  id: number
  code: string
  zoneId: number
  zoneCode: string
  zoneType: string
  warehouseId: number
  enabled: boolean
  systemVirtual: boolean
}

/** 库位目录·WMS（warehouseId 必填；含系统虚拟库位，Virtual_Location 可回显） */
export function listWmsLocations(
  client: ApiClient,
  warehouseId: number,
): Promise<LocationDirectoryEntryDto[]> {
  return client.get<LocationDirectoryEntryDto[]>('/api/wms/locations', { warehouseId })
}

/** 库位目录：数值 ID → 库位代码（各页 locationId 回填呈现用） */
export function locationCodeDirectory(entries: LocationDirectoryEntryDto[]): Map<number, string> {
  return new Map(entries.map((e) => [e.id, e.code]))
}

/** 分页响应信封（与后端 {items, total, page, size} 记录逐字对齐） */
export interface PageDto<T> {
  items: T[]
  total: number
  page: number
  size: number
}

export interface OmpInboundOrderListQuery {
  status?: string
  customerId?: number
  warehouseId?: number
  page?: number
  size?: number
}

/** OMP 入库单列表（租户维度监管；只回单头，筛选均可选） */
export function listOmpInboundOrders(
  client: ApiClient,
  query: OmpInboundOrderListQuery = {},
): Promise<PageDto<InboundOrderDto>> {
  return client.get<PageDto<InboundOrderDto>>('/api/omp/inbound-orders', { ...query })
}

/** 与后端 Inventory 实体逐字对齐（batchNo / expiryDate 为 LocalDate 串，可空） */
export interface LocationStockDto {
  id: number
  tenantId?: number
  customerId: number
  warehouseId: number
  productId: number
  locationId: number
  batchNo: string | null
  expiryDate: string | null
  quality: string
  qtyTotal: number
  qtyAvailable: number
  qtyLocked: number
  qtyInTransit: number
  stocktakeId?: number | null
}

export interface LocationStockQuery {
  warehouseId: number
  customerId?: number
  productId?: number
  locationId?: number
  page?: number
  size?: number
}

/** WMS 库位库存列表（账本行粒度；warehouseId 必填） */
export function listWmsLocationStock(
  client: ApiClient,
  query: LocationStockQuery,
): Promise<PageDto<LocationStockDto>> {
  return client.get<PageDto<LocationStockDto>>('/api/wms/inventory/location-stock', { ...query })
}

export interface LocationStockMapContext {
  customerCodeById?: ReadonlyMap<number, string>
  skuByProductId?: ReadonlyMap<number, string>
  /** 库位目录条目（代码 + 库区一次回填；未命中回落数值 ID） */
  locationById?: ReadonlyMap<number, LocationDirectoryEntryDto>
}

export function locationStockFromDto(
  dto: LocationStockDto,
  ctx: LocationStockMapContext,
): LocationStockRecord {
  const location = ctx.locationById?.get(dto.locationId)
  return {
    id: dto.id,
    customerId: dto.customerId,
    customerCode: ctx.customerCodeById?.get(dto.customerId) ?? String(dto.customerId),
    warehouseId: dto.warehouseId,
    productId: dto.productId,
    sku: ctx.skuByProductId?.get(dto.productId) ?? String(dto.productId),
    locationId: dto.locationId,
    locationCode: location?.code ?? String(dto.locationId),
    zoneCode: location?.zoneCode ?? '',
    zoneType: location?.zoneType ?? null,
    batchNo: dto.batchNo,
    expiryDate: dto.expiryDate,
    quality: dto.quality,
    qtyTotal: dto.qtyTotal,
    qtyAvailable: dto.qtyAvailable,
    qtyLocked: dto.qtyLocked,
    qtyInTransit: dto.qtyInTransit,
  }
}

/** 与后端 InventoryTransaction 实体逐字对齐（occurredAt 为 Instant 串） */
export interface StockTransactionDto {
  id: number
  tenantId?: number
  inventoryId: number
  customerId: number
  warehouseId: number
  productId: number
  type: string
  docType: string | null
  docNo: string | null
  deltaTotal: number
  deltaAvailable: number
  deltaLocked: number
  beforeTotal: number
  beforeAvailable: number
  beforeLocked: number
  afterTotal: number
  afterAvailable: number
  afterLocked: number
  operator: string | null
  remark: string | null
  occurredAt: string
  warehouseLocalTime: string | null
}

export interface StockTransactionQuery {
  warehouseId: number
  productId?: number
  docNo?: string
  type?: string
  from?: string
  to?: string
  page?: number
  size?: number
}

/** WMS 库存流水列表（warehouseId 必填；时间窗为 occurredAt 的 ISO-8601 UTC） */
export function listWmsStockTransactions(
  client: ApiClient,
  query: StockTransactionQuery,
): Promise<PageDto<StockTransactionDto>> {
  return client.get<PageDto<StockTransactionDto>>('/api/wms/inventory/transactions', { ...query })
}

export function stockTransactionFromDto(
  dto: StockTransactionDto,
  ctx: {
    customerCodeById?: ReadonlyMap<number, string>
    skuByProductId?: ReadonlyMap<number, string>
  },
): StockTransactionRecord {
  return {
    id: dto.id,
    inventoryId: dto.inventoryId,
    customerId: dto.customerId,
    customerCode: ctx.customerCodeById?.get(dto.customerId) ?? String(dto.customerId),
    warehouseId: dto.warehouseId,
    productId: dto.productId,
    sku: ctx.skuByProductId?.get(dto.productId) ?? String(dto.productId),
    type: dto.type,
    docType: dto.docType,
    docNo: dto.docNo,
    deltaTotal: dto.deltaTotal,
    deltaAvailable: dto.deltaAvailable,
    deltaLocked: dto.deltaLocked,
    afterTotal: dto.afterTotal,
    afterAvailable: dto.afterAvailable,
    afterLocked: dto.afterLocked,
    operator: dto.operator,
    remark: dto.remark,
    occurredAtIso: dto.occurredAt,
    warehouseLocalTime: dto.warehouseLocalTime,
  }
}

// ---------------------------------------------------------------------------
// 库存调整 / 盘点单详情（库存调整 REST 端点小包接线 2026-12-08；契约
// WMS v1.0.13，后端 backend/README §36）：
// POST /api/wms/inventory/adjustments {inventoryId*, delta, docNo?} →
// 调整后的 Inventory 行（即时生效、流水留痕 type=ADJUST、不收费）；
// 守卫原文由服务层透出（均 400 VALIDATION_FAILED）：调整量不可为 0 /
// 仅可调整产生过流水的库存（无流水幽灵行）/ 调整后可用库存为负；
// 库存行不存在 / 跨租户 404「库存行不存在: <id>」；docNo 省略时服务端
// 生成 ADJ-<行号>-<毫秒时间戳>。
// GET /api/wms/inventory/adjustments → 调整记录（流水 ADJUST 子集，
// 与 transactions 同分页口径：warehouseId 必填，productId / docNo 可选）。
// GET /api/wms/inventory/stocktakes/{id} → {order, lines[]} 盘点单详情
// （行级 bookQty / countedQty / diffQty 全留痕）；不存在 / 跨租户
// 404「盘点单不存在: <id>」。
// ---------------------------------------------------------------------------

export interface InventoryAdjustPayload {
  inventoryId: number
  /** 调整量（可正可负，不可为 0） */
  delta: number
  /** 关联单据号（可选；省略时服务端生成 ADJ-<行号>-<毫秒时间戳>） */
  docNo?: string | null
}

/** 库存调整提交 → 调整后的库存行（响应与 Inventory 实体逐字对齐，同 LocationStockDto） */
export function submitWmsInventoryAdjustment(
  client: ApiClient,
  payload: InventoryAdjustPayload,
): Promise<LocationStockDto> {
  return client.post<LocationStockDto>('/api/wms/inventory/adjustments', payload)
}

export interface InventoryAdjustmentQuery {
  warehouseId: number
  productId?: number
  docNo?: string
  page?: number
  size?: number
}

/** 调整记录列表（流水 type=ADJUST 子集；warehouseId 必填） */
export function listWmsInventoryAdjustments(
  client: ApiClient,
  query: InventoryAdjustmentQuery,
): Promise<PageDto<StockTransactionDto>> {
  return client.get<PageDto<StockTransactionDto>>('/api/wms/inventory/adjustments', { ...query })
}

/** 与后端 StocktakeOrder 实体逐字对齐（无独立单号字段，以 id 标识） */
export interface StocktakeOrderDto {
  id: number
  tenantId?: number
  scopeType: string
  customerId: number
  warehouseId: number
  productId: number | null
  locationId: number | null
  status: string
  createdAt?: string
}

/** 与后端 StocktakeLine 实体逐字对齐（countedQty / diffQty 未提交时为 null） */
export interface StocktakeLineDto {
  id: number
  stocktakeId: number
  inventoryId: number
  bookQty: number
  countedQty: number | null
  diffQty: number | null
}

/** 与后端盘点详情视图 {order, lines[]} 逐字对齐 */
export interface StocktakeDetailDto {
  order: StocktakeOrderDto
  lines: StocktakeLineDto[]
}

/** 盘点单详情（单头 + 全部盘点行留痕）；不存在 / 跨租户 404 */
export function getWmsStocktakeDetail(client: ApiClient, id: number): Promise<StocktakeDetailDto> {
  return client.get<StocktakeDetailDto>(`/api/wms/inventory/stocktakes/${id}`)
}

export interface StocktakeDetailMapContext {
  customerCodeById?: ReadonlyMap<number, string>
  warehouseCode: string
  skuByProductId?: ReadonlyMap<number, string>
  locationCodeById?: ReadonlyMap<number, string>
}

export function stocktakeLineFromDto(dto: StocktakeLineDto): StocktakeLineRecord {
  return {
    id: dto.id,
    stocktakeId: dto.stocktakeId,
    inventoryId: dto.inventoryId,
    bookQty: dto.bookQty,
    countedQty: dto.countedQty,
    diffQty: dto.diffQty,
  }
}

/** 盘点详情 DTO → 页面记录（客户 / 产品 / 库位经目录回填，未命中如实回落数值 ID） */
export function stocktakeDetailFromDto(
  dto: StocktakeDetailDto,
  ctx: StocktakeDetailMapContext,
): StocktakeDetailRecord {
  const order = dto.order
  return {
    id: order.id,
    scopeType: order.scopeType,
    status: order.status,
    customerId: order.customerId,
    customerCode: ctx.customerCodeById?.get(order.customerId) ?? String(order.customerId),
    warehouseId: order.warehouseId,
    warehouseCode: ctx.warehouseCode,
    productId: order.productId,
    sku:
      order.productId !== null
        ? (ctx.skuByProductId?.get(order.productId) ?? String(order.productId))
        : null,
    locationId: order.locationId,
    locationCode:
      order.locationId !== null
        ? (ctx.locationCodeById?.get(order.locationId) ?? String(order.locationId))
        : null,
    createdAtIso: order.createdAt ?? '',
    lines: dto.lines.map(stocktakeLineFromDto),
  }
}

// ---------------------------------------------------------------------------
// 计费设置面（计费设置面接线包 2026-12-08；契约 OMP v1.0.10 / OMS v1.0.10，
// 后端 backend/README §39）：计费侧端点补齐包的五项前端接线——
// ① OMS 入库建单 loadingType 录入面（省略 = 未录入 null、无默认值，与
// arrivalType 省略默认 CARTON 有意不同：强行落默认会伪造条件事实使整柜
// 卸货费 LOADING_TYPE 条件假命中，条件求值对 null 不命中）；
// ③ 预警余额设置（POST /api/omp/customers/{id}/warning-balance；传 null =
// 清除为未配置——未配置是不预警的合法终态，负数 400；读面 = 客户实体
// warningBalance 字段）；
// ④ 方案仓租表（POST/GET /api/omp/pricing-plans/{id}/rent-tables，整表
// 替换、缺月报警随响应明示、未配表 404 明示不返回空壳）+ 仓租日结手动
// 触发（POST /api/omp/ops/rent-settlement/run，rentDate 省略 = 前一日）；
// ⑤ 授信矩阵（GET/POST /api/omp/customers/{id}/credit-limits，客户 × 币种
// 逐行，D0006）+ 授信到期清零手动触发（POST /api/omp/ops/credit-expiry/run）；
// ⑥ 计费全局设置（GET /api/omp/billing-settings + POST .../pre-charge，
// 名单空 = 开关开启时对全客户）。
// 运维触发两端点均沿 claim-expiry/run 先例：与定时任务同一 service 方法、
// 生产调度配置不变，本面只供运营处置与口径验证。
// ---------------------------------------------------------------------------

/** 与后端 CustomerCreditLimit 实体逐字对齐（金额为 JSON number，expiryDate 为 LocalDate 串） */
export interface CustomerCreditLimitDto {
  id: number
  tenantId?: number
  customerId: number
  currency: string
  limitAmount: number | string
  expiryDate: string | null
}

export interface CreditLimitPayload {
  currency: string
  /** 省略 = 0（服务层既有口径）；负数回 400 VALIDATION_FAILED */
  limitAmount?: number | null
  /** 可空 = 无到期日 */
  expiryDate?: string | null
}

/** 授信矩阵查询（客户不存在回 404，不以空列冒充） */
export function listOmpCustomerCreditLimits(
  client: ApiClient,
  customerId: number,
): Promise<CustomerCreditLimitDto[]> {
  return client.get<CustomerCreditLimitDto[]>(`/api/omp/customers/${customerId}/credit-limits`)
}

/** 授信行设定：新增或覆盖该币种行，其他币种不受影响 */
export function setOmpCustomerCreditLimit(
  client: ApiClient,
  customerId: number,
  payload: CreditLimitPayload,
): Promise<CustomerCreditLimitDto> {
  return client.post<CustomerCreditLimitDto>(
    `/api/omp/customers/${customerId}/credit-limits`,
    payload,
  )
}

/** DTO → 页面记录（客户代码由调用方回填；金额归一为内部字符串口径） */
export function creditLimitFromDto(
  dto: CustomerCreditLimitDto,
  customerCode: string,
): CustomerCreditLimitRecord {
  return {
    customerCode,
    currency: dto.currency,
    limitAmount: amountString(dto.limitAmount),
    expiryDate: dto.expiryDate,
  }
}

/**
 * 预警余额设置 → 更新后的 Customer 实体。warningBalance 传 null = 清除为
 * 未配置（合法终态）；负数回 400 VALIDATION_FAILED（后端原文透传）。
 */
export function setOmpCustomerWarningBalance(
  client: ApiClient,
  customerId: number,
  warningBalance: number | null,
): Promise<CustomerDto> {
  return client.post<CustomerDto>(`/api/omp/customers/${customerId}/warning-balance`, {
    warningBalance,
  })
}

/** 与后端 PricingPlan 实体逐字对齐（方案列表回读面；页面记录映射不在本层扩围） */
export interface PricingPlanDto {
  id: number
  tenantId?: number
  code: string
  name: string
  type: string
  customerId: number
  warehouseId: number
  currency: string
  validFrom: string
  validTo: string
  status: string
  fuelPct: number | string | null
}

/** 方案列表（OMP 租户维度；仓租表维护的方案选择面） */
export function listOmpPricingPlans(client: ApiClient): Promise<PricingPlanDto[]> {
  return client.get<PricingPlanDto[]>('/api/omp/pricing-plans')
}

/** 与后端 PlanRentTable 实体逐字对齐 */
export interface RentTableDto {
  id: number
  tenantId?: number
  planId: number
  inventoryType: string
  minBillableVolumeCbm: number | string | null
}

/** 仓租表回读档（monthlyRates 仅含已配置月份，键为月份字符串 "1".."12"） */
export interface RentTierViewDto {
  fromAgeDays: number
  toAgeDays: number | null
  monthlyRates: Record<string, number | string>
}

export interface RentTableViewDto {
  table: RentTableDto
  tiers: RentTierViewDto[]
}

export interface RentTableSaveResultDto {
  table: RentTableDto
  missingMonthWarnings: string[]
}

export interface RentTierPayload {
  fromAgeDays: number
  toAgeDays: number | null
  monthlyRates: Record<string, number>
}

export interface RentTableSavePayload {
  inventoryType: RentInventoryType
  minBillableVolumeCbm?: number | null
  tiers: RentTierPayload[]
}

/** 仓租表查询：方案不存在 / 未配表均 404 明示（ApiError 原文由页面呈现） */
export function getOmpPlanRentTable(
  client: ApiClient,
  planId: number,
  inventoryType: RentInventoryType,
): Promise<RentTableViewDto> {
  return client.get<RentTableViewDto>(`/api/omp/pricing-plans/${planId}/rent-tables`, {
    inventoryType,
  })
}

/** 仓租表保存（整表替换）→ 保存后表 + 缺月报警清单（缺月不拦截、逐条明示） */
export function saveOmpPlanRentTable(
  client: ApiClient,
  planId: number,
  payload: RentTableSavePayload,
): Promise<RentTableSaveResultDto> {
  return client.post<RentTableSaveResultDto>(
    `/api/omp/pricing-plans/${planId}/rent-tables`,
    payload,
  )
}

/** 页面档记录 → 保存入参（费率字符串转数值；空串视同缺月、不入矩阵） */
export function rentTierToPayload(tier: RentTierRecord): RentTierPayload {
  const monthlyRates: Record<string, number> = {}
  for (const [month, rate] of Object.entries(tier.monthlyRates)) {
    if (rate !== '') monthlyRates[month] = Number(rate)
  }
  return { fromAgeDays: tier.fromAgeDays, toAgeDays: tier.toAgeDays, monthlyRates }
}

/** 仓租表回读视图 → 页面记录（planKey = 方案数值 id 的字符串形） */
export function rentTableFromView(dto: RentTableViewDto): RentTableRecord {
  return {
    planKey: String(dto.table.planId),
    inventoryType: dto.table.inventoryType as RentInventoryType,
    minBillableVolumeCbm:
      dto.table.minBillableVolumeCbm === null ? null : String(dto.table.minBillableVolumeCbm),
    tiers: dto.tiers.map((tier) => {
      const monthlyRates: Record<number, string> = {}
      for (const [month, rate] of Object.entries(tier.monthlyRates)) {
        monthlyRates[Number(month)] = String(rate)
      }
      return { fromAgeDays: tier.fromAgeDays, toAgeDays: tier.toAgeDays, monthlyRates }
    }),
  }
}

/** 与后端 RentSettlementRunResult 记录逐字对齐 */
export interface RentSettlementRunResultDto {
  rentDate: string
  createdCount: number
}

/**
 * 仓租日结手动触发：对当前租户执行一次 generateDailyRent（与定时任务同一
 * service 方法，重复调用不重复出单）；rentDate 省略 = 前一日（T+1 同口径）。
 */
export function runOmpRentSettlement(
  client: ApiClient,
  rentDate?: string,
): Promise<RentSettlementRunResultDto> {
  return client.post<RentSettlementRunResultDto>(
    '/api/omp/ops/rent-settlement/run',
    rentDate ? { rentDate } : undefined,
  )
}

/** 与后端 CreditExpiryRunResult 记录逐字对齐 */
export interface CreditExpiryRunResultDto {
  clearedCount: number
}

/** 授信到期清零手动触发：对当前租户执行一次 expireCreditLimits（今日口径） */
export function runOmpCreditExpiry(client: ApiClient): Promise<CreditExpiryRunResultDto> {
  return client.post<CreditExpiryRunResultDto>('/api/omp/ops/credit-expiry/run')
}

/** 与后端 BillingSettings 实体逐字对齐（preChargeCustomerIds 为客户数值 ID 集） */
export interface BillingSettingsDto {
  id?: number
  tenantId?: number
  preChargeEnabled: boolean
  preChargeCustomerIds: number[]
}

export interface PreChargePayload {
  preChargeEnabled: boolean
  /** 指定客户名单（数值 ID）；空 = 开关开启时对全客户 */
  preChargeCustomerIds: number[]
}

/** 计费全局设置回读（未保存过回服务层默认：开关关、名单空） */
export function getOmpBillingSettings(client: ApiClient): Promise<BillingSettingsDto> {
  return client.get<BillingSettingsDto>('/api/omp/billing-settings')
}

/** 前置计费开关/名单维护 → 保存后设置 */
export function setOmpPreCharge(
  client: ApiClient,
  payload: PreChargePayload,
): Promise<BillingSettingsDto> {
  return client.post<BillingSettingsDto>('/api/omp/billing-settings/pre-charge', payload)
}

/** DTO → 页面记录（名单数值 ID 经客户目录回填代码；未命中如实回落 `ID:<id>`） */
export function billingSettingsFromDto(
  dto: BillingSettingsDto,
  customerCodeById?: ReadonlyMap<number, string>,
): BillingSettingsRecord {
  return {
    preChargeEnabled: dto.preChargeEnabled,
    preChargeCustomerCodes: (dto.preChargeCustomerIds ?? []).map(
      (id) => customerCodeById?.get(id) ?? `ID:${id}`,
    ),
  }
}

/** 与契约 OMS InboundCreate 逐字对齐（loadingType 可空，省略/ null = 未录入） */
export interface OmsInboundCreatePayload {
  customerId: number
  warehouseId: number
  arrivalType?: string | null
  loadingType?: 'PALLETIZED' | 'FLOOR_LOADED' | null
  trackingNo?: string | null
  stagingLocationId?: number | null
  lines: { productId: number; forecastQty: number }[]
}

/** OMS 新建入库预报（account 与令牌账号核对，不一致回 403） */
export function createOmsInboundOrder(
  client: ApiClient,
  account: string,
  payload: OmsInboundCreatePayload,
): Promise<InboundOrderDto> {
  return client.post<InboundOrderDto>('/api/oms/inbound-orders', payload, { account })
}

// ---------------------------------------------------------------------------
// 账号簇（账号簇前端接线包 2026-12-08；契约 OMS v1.0.12 新增面 / OMP v1.0.12 新增面，
// 现行 OMS v1.0.13 / OMP v1.0.14）：OMS 权限树枚举、OMS 角色管理、OMS 子账号管理、
// OMP 员工详情/数据范围/启停、OMP 审计日志查询、OMP 客户软删与 SSO 发起、
// OMS 仓库业务下拉（主数据面包，仓库范围设置的选项源）。
// 范围守卫口径（后端 OmsAccountAdminController 钉死）：账号/角色管理面仅客户
// 管理员账号可操作，子账号操作员一律 403 FORBIDDEN「仅客户管理员账号可管理
// 子账号与角色」；管理范围恒为操作者所属客户，他客户资源 404 不泄露；
// 账号视图不回 passwordHash。页面层据 ApiError 透传原文呈现，不预拦截改写。
// ---------------------------------------------------------------------------

/** 与后端 OmsPermissionCatalogController.NodeView 逐字对齐 */
export interface OmsPermissionNodeDto {
  code: string
  level: number
  name: string
  parentCode: string | null
}

/** 与后端 OmsPermissionCatalogController.PermissionTreeView 逐字对齐（OMS 树 348 = 17/50/281） */
export interface OmsPermissionTreeDto {
  tree: string
  total: number
  level1Count: number
  level2Count: number
  level3Count: number
  nodes: OmsPermissionNodeDto[]
}

/** OMS 权限树全量枚举：任意已登录 OMS 账号可读（目录为静态口径数据） */
export function getOmsPermissionTree(client: ApiClient): Promise<OmsPermissionTreeDto> {
  return client.get<OmsPermissionTreeDto>('/api/oms/permissions/tree')
}

/** 与后端 OmsRole 实体逐字对齐（menuPermissions 为目录节点码集，原样落存不级联展开） */
export interface OmsRoleDto {
  id: number
  tenantId?: number
  customerId: number
  name: string
  menuPermissions: string[]
}

export function listOmsRoles(client: ApiClient, account: string): Promise<OmsRoleDto[]> {
  return client.get<OmsRoleDto[]>('/api/oms/roles', { account })
}

export function getOmsRole(client: ApiClient, account: string, id: number): Promise<OmsRoleDto> {
  return client.get<OmsRoleDto>(`/api/oms/roles/${id}`, { account })
}

/** 建角色：重名回 409 DUPLICATE_CODE，文案原文由页面层透传 */
export function createOmsRole(
  client: ApiClient,
  account: string,
  payload: { name: string; menuPermissions?: string[] | null },
): Promise<OmsRoleDto> {
  return client.post<OmsRoleDto>('/api/oms/roles', payload, { account })
}

/** 改角色：name / menuPermissions 为 null 表示不改该项（契约 OmsRoleUpdate 口径） */
export function updateOmsRole(
  client: ApiClient,
  account: string,
  id: number,
  payload: { name?: string | null; menuPermissions?: string[] | null },
): Promise<OmsRoleDto> {
  return client.post<OmsRoleDto>(`/api/oms/roles/${id}`, payload, { account })
}

/** 与后端 OmsAccountAdminController.OmsAccountView 逐字对齐（不含 passwordHash） */
export interface OmsAccountDto {
  id: number
  account: string
  /** ADMIN = 客户管理员账号 / SUB = 子账号 */
  type: string
  customerId: number
  omsRoleId: number | null
  email: string | null
  phone: string | null
  enabled: boolean
  mustChangePassword: boolean
  warehouseScopeAll: boolean
  warehouseIds: number[]
}

export function listOmsAccounts(client: ApiClient, account: string): Promise<OmsAccountDto[]> {
  return client.get<OmsAccountDto[]>('/api/oms/accounts', { account })
}

export function getOmsAccount(
  client: ApiClient,
  account: string,
  targetAccount: string,
): Promise<OmsAccountDto> {
  return client.get<OmsAccountDto>(`/api/oms/accounts/${targetAccount}`, { account })
}

/**
 * 建子账号：omsRoleId 刻意不做前端必填预拦截——为空时须由后端回 400
 * ROLE_REQUIRED「角色不能为空」定案原文（TC-WP01-003），页面层透传呈现；
 * 账号重复回 409。
 */
export function createOmsSubAccount(
  client: ApiClient,
  account: string,
  payload: {
    account: string
    password: string
    omsRoleId?: number | null
    email?: string | null
    phone?: string | null
    warehouseScopeAll?: boolean | null
    warehouseIds?: number[] | null
  },
): Promise<OmsAccountDto> {
  return client.post<OmsAccountDto>('/api/oms/accounts', payload, { account })
}

/** 子账号密码重置：换哈希 + 置强制改密标记，后续走强制改密 → 新设备二次验证链 */
export function resetOmsSubAccountPassword(
  client: ApiClient,
  account: string,
  targetAccount: string,
  newPassword: string,
): Promise<OmsAccountDto> {
  return client.post<OmsAccountDto>(
    `/api/oms/accounts/${targetAccount}/reset-password`,
    { newPassword },
    { account },
  )
}

/** 子账号仓库数据范围：scopeAll=true 全部可用仓；false 时以 warehouseIds 为准 */
export function setOmsSubAccountWarehouseScope(
  client: ApiClient,
  account: string,
  targetAccount: string,
  payload: { scopeAll: boolean; warehouseIds?: number[] | null },
): Promise<OmsAccountDto> {
  return client.post<OmsAccountDto>(`/api/oms/accounts/${targetAccount}/warehouse-scope`, payload, {
    account,
  })
}

/** 子账号启停：停用即失效（会话链逐请求复查）；管理员账号在此停用回 400 原文 */
export function setOmsSubAccountStatus(
  client: ApiClient,
  account: string,
  targetAccount: string,
  enabled: boolean,
): Promise<OmsAccountDto> {
  return client.post<OmsAccountDto>(
    `/api/oms/accounts/${targetAccount}/status`,
    { enabled },
    { account },
  )
}

/** 与后端 Warehouse 实体逐字对齐的下拉子集（业务下拉只回启用仓） */
export interface OmsBusinessWarehouseDto {
  id: number
  code: string
  name: string
  enabled: boolean
}

/** OMS 仓库业务下拉：仓库范围设置与建单选仓的选项源（数值 ID 与代码同源下发） */
export function listOmsBusinessWarehouses(client: ApiClient): Promise<OmsBusinessWarehouseDto[]> {
  return client.get<OmsBusinessWarehouseDto[]>('/api/oms/warehouses/business')
}

// ---------------------------------------------------------------------------
// OMP 员工列表 / 详情 / 数据范围 / 启停（契约 OMP v1.0.12 新增详情面，
// v1.0.15 补员工列表端点 GET /api/omp/employees；员工页 real 模式 ID 直查
// 过渡面随列表端点落地退役，见前端进度 §25）
// ---------------------------------------------------------------------------

/** 与后端 EmployeeController.EmployeeView 逐字对齐（不回 passwordHash） */
export interface EmployeeDto {
  id: number
  account: string
  name: string
  /** ENABLED / DISABLED */
  status: string
  roleId: number | null
  wmsVisibleWarehouseIds: number[]
  ompVisibleWarehouseIds: number[]
  visibleCustomerIds: number[]
}

export interface EmployeePageDto {
  items: EmployeeDto[]
  total: number
  page: number
  size: number
}

export interface EmployeeListFilter {
  /** 账号或姓名包含匹配（大小写不敏感），空白不过滤 */
  keyword?: string
  /** ENABLED / DISABLED */
  status?: string
  page?: number
  /** 1~200，非法由后端 400 明示（不静默钳制） */
  size?: number
}

/** 员工列表：服务端分页（page 0 起）+ keyword/status 筛选，响应不含 passwordHash */
export function listOmpEmployees(
  client: ApiClient,
  filter: EmployeeListFilter = {},
): Promise<EmployeePageDto> {
  return client.get<EmployeePageDto>('/api/omp/employees', {
    keyword: filter.keyword,
    status: filter.status,
    page: filter.page,
    size: filter.size,
  })
}

export function getOmpEmployee(client: ApiClient, id: number): Promise<EmployeeDto> {
  return client.get<EmployeeDto>(`/api/omp/employees/${id}`)
}

/** 员工数据范围设置：三维独立，null 维 = 不改该维（契约口径，页面按变更维下发） */
export function setOmpEmployeeDataScope(
  client: ApiClient,
  id: number,
  payload: {
    wmsVisibleWarehouseIds?: number[] | null
    ompVisibleWarehouseIds?: number[] | null
    visibleCustomerIds?: number[] | null
  },
): Promise<EmployeeDto> {
  return client.post<EmployeeDto>(`/api/omp/employees/${id}/data-scope`, payload)
}

/** 员工启用/禁用：禁用即时生效，活跃令牌下一次请求即失效（TC-WP01-011 禁用腿） */
export function setOmpEmployeeStatus(
  client: ApiClient,
  id: number,
  status: 'ENABLED' | 'DISABLED',
): Promise<EmployeeDto> {
  return client.post<EmployeeDto>(`/api/omp/employees/${id}/status`, { status })
}

// ---------------------------------------------------------------------------
// OMP 审计日志只读查询（契约 OMP v1.0.12 新增面；TC-WP01-015 / TC-WP09-008）
// ---------------------------------------------------------------------------

/** 与后端 AuditLog 实体逐字对齐（只增不改，本面无写入口） */
export interface AuditLogDto {
  id: number
  tenantId?: number
  /** EMPLOYEE / OMS_ACCOUNT / SYSTEM */
  actorType: string
  actorAccount: string | null
  action: string
  targetType: string | null
  targetId: string | null
  detail: string | null
  createdAt?: string
}

export interface AuditLogPageDto {
  items: AuditLogDto[]
  total: number
  page: number
  size: number
}

export interface AuditLogFilter {
  targetType?: string
  targetId?: string
  action?: string
  actorAccount?: string
  /** ISO date-time（含时区偏移，如 2026-12-08T00:00:00+08:00） */
  from?: string
  to?: string
  page?: number
  /** 1~200，非法由后端 400 明示（不静默钳制） */
  size?: number
}

export function listOmpAuditLogs(
  client: ApiClient,
  filter: AuditLogFilter = {},
): Promise<AuditLogPageDto> {
  return client.get<AuditLogPageDto>('/api/omp/audit-logs', {
    targetType: filter.targetType,
    targetId: filter.targetId,
    action: filter.action,
    actorAccount: filter.actorAccount,
    from: filter.from,
    to: filter.to,
    page: filter.page,
    size: filter.size,
  })
}

// ---------------------------------------------------------------------------
// OMP 客户软删与 SSO 发起（契约 OMP v1.0.12 新增面）
// ---------------------------------------------------------------------------

/**
 * 客户软删：业务列表不可见、代码永久保留不复用；响应回 deleted=true 的客户实体，
 * 重复删除幂等（TC-WP01-012）。
 */
export function deleteOmpCustomer(client: ApiClient, id: number): Promise<CustomerDto> {
  return client.del<CustomerDto>(`/api/omp/customers/${id}`)
}

/** 与后端 CustomerController.SsoLoginView 逐字对齐 */
export interface SsoLoginDto {
  /** 客户管理员账号 */
  account: string
  sessionToken: string
  bearerToken: string
  /** 阶段原文（如 SUCCESS）；页面如实呈现，不臆断阶段语义 */
  stage: string
}

/**
 * 跳转 OMS 登录 SSO 发起：免密免验证直签客户管理员会话；多客户互斥（同员工既有
 * SSO 会话被挤下线）；停用客户回 403 ACCOUNT_DISABLED 原文（TC-WP01-009）。
 */
export function startOmpCustomerSsoLogin(client: ApiClient, id: number): Promise<SsoLoginDto> {
  return client.post<SsoLoginDto>(`/api/omp/customers/${id}/sso-login`)
}

// ---------------------------------------------------------------------------
// 处置簇（D0010 定案，backend/README §42；契约 WMS v1.0.15 新增 / v1.0.16 现行）
// - 处置状态配置集：GET/POST /api/wms/disposition-states、PUT /{id}——状态数据化
//   （code 大写蛇形、租户内唯一、建后不可变；落点动作/适用部分建后不可变；
//   可变字段 = name / billingAction / destinationRequired / sortOrder / enabled）。
//   首访懒种子三内置态：BRAND_NEW 全新入库（PUTAWAY_POSITIVE / GOOD、无计费
//   标识）/ REPAIR_RETURN 返修商家（RETURN_TO_MERCHANT / DEFECTIVE、计费标识
//   REPAIR_QTY、去向必填）/ DISPOSE 弃置（DISPOSE / DEFECTIVE、计费标识
//   DISPOSED_QTY、去向必填）。
// - 退件次品处置：POST /api/wms/return-orders/{id}/process-defective 按
//   dispositionCode 数据驱动执行（不再写死枚举）；DISPOSE 动作回 400
//   VALIDATION_FAILED「弃置须走二次确认 + 审批流程（requestDestruction），
//   不可直接处置」，须改走 POST /{id}/request-destruction 三段链。
// - 次品弃置单（已入账侧）：POST /api/wms/inventory/defective-disposals 申请
//   （confirmed 二次确认，未确认回 DESTRUCTION_APPROVAL_REQUIRED 原文；
//   destination 必填；仅次品行；同行待审批去重回既有单）+ GET 列表
//   （warehouseId 必填、status 可选）/ 详情 + POST /{id}/approve（执行出仓 +
//   费用单回填 feeDocNo）/ reject。
// 错误口径：参数/状态问题 400 VALIDATION_FAILED、量不足 400
// INSUFFICIENT_STOCK、未确认 400 DESTRUCTION_APPROVAL_REQUIRED、重复审批
// 409 ILLEGAL_STATE_TRANSITION、不存在/跨租户 404 NOT_FOUND，message 明示
// 文案由页面错误区直显（不吞、不改写）。
// ---------------------------------------------------------------------------

/** 处置状态落点动作（后端 DispositionState.ActionType 枚举名，建后不可变） */
export type DispositionActionType =
  'PUTAWAY_POSITIVE' | 'PUTAWAY_DEFECTIVE' | 'RETURN_TO_MERCHANT' | 'DISPOSE'

/** 处置状态适用部分（后端 DispositionState.TargetPart 枚举名，建后不可变） */
export type DispositionTargetPart = 'GOOD' | 'DEFECTIVE'

/** 与后端 DispositionState 实体逐字对齐（BaseEntity 字段一并下发） */
export interface DispositionStateDto {
  id: number
  tenantId?: number
  code: string
  name: string
  actionType: DispositionActionType
  targetPart: DispositionTargetPart
  billingAction: string | null
  destinationRequired: boolean
  builtIn: boolean
  enabled: boolean
  sortOrder: number
  createdAt?: string
  updatedAt?: string
}

export interface DispositionStateCreatePayload {
  code: string
  name: string
  actionType: DispositionActionType
  targetPart: DispositionTargetPart
  billingAction?: string | null
  destinationRequired: boolean
  sortOrder: number
}

/** 可变字段补丁：null 字段不动（与后端 UpdateDispositionStateRequest 同口径） */
export interface DispositionStateUpdatePayload {
  name?: string | null
  billingAction?: string | null
  destinationRequired?: boolean | null
  sortOrder?: number | null
  enabled?: boolean | null
}

/** 处置状态列表：sortOrder 升序（同序按 id）；首访懒种子三内置态 */
export function listDispositionStates(client: ApiClient): Promise<DispositionStateDto[]> {
  return client.get<DispositionStateDto[]>('/api/wms/disposition-states')
}

/** 新增自定义状态：code 格式/重名、名称为空等回 400 VALIDATION_FAILED 原文 */
export function createDispositionState(
  client: ApiClient,
  payload: DispositionStateCreatePayload,
): Promise<DispositionStateDto> {
  return client.post<DispositionStateDto>('/api/wms/disposition-states', payload)
}

/** 修改可变字段与启停：不存在/跨租户回 404 NOT_FOUND 原文 */
export function updateDispositionState(
  client: ApiClient,
  id: number,
  payload: DispositionStateUpdatePayload,
): Promise<DispositionStateDto> {
  return client.put<DispositionStateDto>(`/api/wms/disposition-states/${id}`, payload)
}

/** 与后端 ReturnOrder 实体逐字对齐（process-defective 响应 = 处置后单头） */
export interface ReturnOrderHeadDto {
  id: number
  tenantId?: number
  docNo: string
  type: string
  customerId: number
  warehouseId: number
  trackingNo: string | null
  status: string
  arrivalStatus: string
}

export interface ProcessDefectivePayload {
  lineId: number
  dispositionCode: string
  locationId?: number | null
  destination?: string | null
}

/**
 * 退件次品处置（数据驱动）：按 dispositionCode 解析处置状态并执行其落点动作。
 * 状态不存在/已停用/不适用次品部分/去向缺失/次品上架未指定库位均回 400
 * VALIDATION_FAILED 原文；DISPOSE 动作同回 400 指向 request-destruction。
 */
export function processWmsReturnDefective(
  client: ApiClient,
  returnOrderId: number,
  payload: ProcessDefectivePayload,
): Promise<ReturnOrderHeadDto> {
  return client.post<ReturnOrderHeadDto>(
    `/api/wms/return-orders/${returnOrderId}/process-defective`,
    payload,
  )
}

/** 与后端 DestructionAudit 实体逐字对齐（销毁三段链：申请 → 审批 → 执行留痕） */
export interface DestructionAuditDto {
  id: number
  tenantId?: number
  returnOrderId: number
  returnLineId: number
  locationId: number
  qty: number
  operator: string
  approver: string | null
  status: string
  requestedAt: string
  executedAt: string | null
}

export interface RequestDestructionPayload {
  lineId: number
  locationId: number
  confirmed: boolean
}

/**
 * 退件次品销毁申请（DISPOSE 态的正路）：confirmed=false 回 400
 * DESTRUCTION_APPROVAL_REQUIRED 原文；同行已有待审批申请回既有单不重复建。
 */
export function requestWmsReturnDestruction(
  client: ApiClient,
  returnOrderId: number,
  payload: RequestDestructionPayload,
): Promise<DestructionAuditDto> {
  return client.post<DestructionAuditDto>(
    `/api/wms/return-orders/${returnOrderId}/request-destruction`,
    payload,
  )
}

/** 弃置单状态（后端 DefectiveDisposal.Status 枚举名） */
export type DefectiveDisposalStatus = 'PENDING_APPROVAL' | 'EXECUTED' | 'REJECTED'

/** 与后端 DefectiveDisposal 实体逐字对齐（单头含库存行/客户/仓/产品/库位快照） */
export interface DefectiveDisposalDto {
  id: number
  tenantId?: number
  docNo: string
  inventoryId: number
  customerId: number
  warehouseId: number
  productId: number
  locationId: number
  qty: number
  destination: string
  remark: string | null
  operator: string
  approver: string | null
  status: DefectiveDisposalStatus
  requestedAt: string
  executedAt: string | null
  /** 执行后回填的弃置费用单号（来源 DEFECTIVE_DISPOSAL）；未执行为 null */
  feeDocNo: string | null
  createdAt?: string
  updatedAt?: string
}

export interface RequestDefectiveDisposalPayload {
  inventoryId: number
  qty: number
  destination: string
  remark?: string | null
  confirmed: boolean
}

/**
 * 次品弃置申请：confirmed=false 回 400 DESTRUCTION_APPROVAL_REQUIRED 原文；
 * 正品行 400 VALIDATION_FAILED、量超可用 400 INSUFFICIENT_STOCK、行不存在
 * 404；同行已有待审批申请回既有单（status=PENDING_APPROVAL）不重复建。
 */
export function requestDefectiveDisposal(
  client: ApiClient,
  payload: RequestDefectiveDisposalPayload,
): Promise<DefectiveDisposalDto> {
  return client.post<DefectiveDisposalDto>('/api/wms/inventory/defective-disposals', payload)
}

/** 弃置单列表：warehouseId 必填，status 可选筛选；仓库维度 id 降序（待审批列表即弃置队列） */
export function listDefectiveDisposals(
  client: ApiClient,
  warehouseId: number,
  status?: DefectiveDisposalStatus,
): Promise<DefectiveDisposalDto[]> {
  return client.get<DefectiveDisposalDto[]>('/api/wms/inventory/defective-disposals', {
    warehouseId,
    status,
  })
}

/** 弃置单详情：不存在/跨租户回 404 NOT_FOUND 原文 */
export function getDefectiveDisposal(client: ApiClient, id: number): Promise<DefectiveDisposalDto> {
  return client.get<DefectiveDisposalDto>(`/api/wms/inventory/defective-disposals/${id}`)
}

/**
 * 弃置审批执行：同事务出仓（DEFECTIVE_DISPOSE 流水，单据号 = 弃置单号）+
 * 生成弃置费用单回填 feeDocNo；执行时复核可用量，不足回 400
 * INSUFFICIENT_STOCK 且弃置单保持待审批；非待审批回 409。
 */
export function approveDefectiveDisposal(
  client: ApiClient,
  id: number,
): Promise<DefectiveDisposalDto> {
  return client.post<DefectiveDisposalDto>(`/api/wms/inventory/defective-disposals/${id}/approve`)
}

/** 弃置审批驳回：落 REJECTED 终态、库存不动；非待审批回 409 */
export function rejectDefectiveDisposal(
  client: ApiClient,
  id: number,
): Promise<DefectiveDisposalDto> {
  return client.post<DefectiveDisposalDto>(`/api/wms/inventory/defective-disposals/${id}/reject`)
}

/** DTO → 弃置单页面记录：客户/SKU/库位代码经目录回填，未命中如实回落数值 ID */
export function defectiveDisposalFromDto(
  dto: DefectiveDisposalDto,
  ctx: {
    customerCodeById?: ReadonlyMap<number, string>
    skuByProductId?: ReadonlyMap<number, string>
    locationCodeById?: ReadonlyMap<number, string>
  },
): DefectiveDisposalRecord {
  return {
    ...dto,
    customerCode: ctx.customerCodeById?.get(dto.customerId) ?? String(dto.customerId),
    sku: ctx.skuByProductId?.get(dto.productId) ?? String(dto.productId),
    locationCode: ctx.locationCodeById?.get(dto.locationId) ?? String(dto.locationId),
  }
}
