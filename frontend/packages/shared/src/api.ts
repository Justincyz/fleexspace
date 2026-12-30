/**
 * 真实 API 客户端层（联调轮 · 前端接真实 REST 的统一边界）。
 *
 * 口径来源（不自创）：
 * - 契约：contracts/omp.openapi.yaml v1.0.14、oms v1.0.14、wms v1.0.16——路径、参数名、响应结构以契约为准；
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
 * VITE_DEVICE_ID 为构建期固定设备标识覆盖（仅测试环境构建注入种子已信任设备，
 * 默认不设、行为不变；正式构建禁止注入，见 getDeviceId）；
 * 数值 ID 上下文（customerId / warehouseId）取会话装配真源（A23，见 session-context.ts），
 * 不再有构建期 VITE_CUSTOMER_ID / VITE_WAREHOUSE_ID 静态注入。
 * 单测默认 mock 模式：未显式 configureApi 的页面行为与 Mock 种子完全一致。
 */

import type {
  ApiKeyViewRecord,
  AuditLogCategory,
  BoxTypeRecord,
  CustomerCreditLimitRecord,
  CustomerRecord,
  CustomerStatus,
  ProductRecord,
  SourcePlatformRecord,
  StoreRecord,
  WarehouseRecord,
} from './masterdata'
import type {
  AsyncTaskRecord,
  BalanceFlowPage,
  BalanceFlowRecord,
  BalanceFlowType,
  RechargeRecord,
  RechargeStatus,
  RechargeVoucherAttachment,
  BillRecord,
  BillStatus,
  BillingSettingsRecord,
  FeeDocumentRecord,
  FeeDocumentStatus,
  GlobalOrderRow,
  VoucherRetentionCleanupResult,
  WarningMessageRecord,
} from './billing'
import { assertVoucherRetentionDays } from './billing'
import type {
  PdaBindTokenCleanupResult,
  PdaBindTokenFilter,
  PdaBindTokenMeta,
  PdaBindTokenPage,
  PdaBindTokenResult,
  PdaDeviceFilter,
  PdaDevicePage,
  PdaDeviceRecord,
} from './pda'
import { assertPdaBindTokenRetentionDays } from './pda'
import { feeItemLadderFromRules } from './pricing'
import { beginPageRequest, endPageRequest } from './page-state'
import type {
  BandRow,
  FeeItem,
  Freight,
  LogisticsCarrier,
  LogisticsChannel,
  PricingPlan,
  FeeItemRule,
  FuelRateSegment,
  RentInventoryType,
  RentTableRecord,
  RentTierRecord,
  ZoneRow,
} from './pricing'
import type { DefectiveDisposalRecord } from './disposition'
import type { ReturnLine, ReturnRecord } from './inbound'
import type {
  AnnouncementAttachment,
  AnnouncementAttachmentDownload,
  AnnouncementAttachmentScanStatus,
  AnnouncementAttachmentStatus,
  AnnouncementAttachmentUploadFile,
  AnnouncementAttachmentUploadProgress,
  AnnouncementRecord,
  AnnouncementSaveInput,
  AttachmentCapacityLevel,
  OmsAnnouncementRecord,
} from './announcements'
import type { MenuNode } from './permissions'
import type {
  GenericFeeRecord,
  GenericFeeRecordStatus,
  GenericFeeRelatedDocType,
} from './generic-fee'
import type {
  IntegrationConnection,
  IntegrationConnectionStatus,
  IntegrationCredentialReceipt,
  IntegrationDispatchResult,
  IntegrationEnvironment,
  IntegrationExceptionRecord,
  IntegrationExceptionStatus,
  IntegrationExceptionType,
  IntegrationMessage,
  IntegrationMessageDirection,
  IntegrationMessageStatus,
  ForecastPoolEntry,
  ForecastPoolStatus,
  ForecastType,
  IntegrationPairingStatus,
  IntegrationPairingType,
  OrderPoolEntry,
  OrderPoolStatus,
} from './integration'
import type {
  CreatePlatformConnectionInput,
  PlatformAuthorizationStart,
  PlatformConfirmShipmentInput,
  PlatformConnection,
  PlatformAuthMethod,
  PlatformConnectionStatus,
  PlatformConnectionHealth,
  PlatformCustomTokenInput,
  PlatformHealth,
  PlatformPatrolResult,
  PlatformInventoryMode,
  PlatformLocationMapping,
  PlatformLocationMappingInput,
  PlatformMappingStatus,
  PlatformSkuMapping,
  PlatformSkuMappingInput,
  PlatformSyncRun,
  PlatformSyncRunStatus,
  PlatformSyncRunType,
  PlatformSyncSettingsInput,
  PlatformThresholdAction,
} from './platform'
import type {
  CarrierZoneInput,
  CarrierZoneRow,
  CarrierZoneRule,
  WarehouseRoutingConfig,
  WarehouseRoutingConfigInput,
} from './routing'
import type { OrderRule, RuleConditions } from './order-rules'
import { emptyRuleConditions } from './order-rules'
import type {
  CustomerResponsibleEmployeeDto,
  EmployeeDisablePreviewDto,
  EmployeeDisableResultDto,
  ResponsibilityFallbackDto,
  ResponsibilityVacuumTodoDto,
} from './responsibility'
import type {
  BoxFrameGuideRecord,
  BoxInventoryRecord,
  ClaimRecord,
  DiscrepancyRecord,
  DiscrepancyStatus,
  ExceptionParcelActionRecord,
  ExceptionParcelRecord,
  ExceptionQueueRow,
  InboundBoxRecord,
  InboundLine,
  InboundOrderRecord,
  LocationStockRecord,
  PutawayLine,
  PutawayOrderRecord,
  ReturnOrderPageRecord,
  StockSummaryRecord,
  StockTransactionRecord,
  StocktakeDetailRecord,
  StocktakeLineRecord,
  StocktakeSummaryRecord,
  TransferOrderRecord,
  TransshipmentLineRecord,
  TransshipmentOrderRecord,
} from './inbound'
import type {
  AddressType,
  BalanceWarningRow,
  ChannelTypeCode,
  OmsOutboundStatus,
  OutboundExceptionRecord,
  OutboundLineRecord,
  OutboundOrderRecord,
  OutboundParcelRecord,
  PickLine,
  WaveRecord,
  InterceptionRequestRecord,
  ReturnToStockRecord,
  WmsOutboundStatus,
  WmsQueueRow,
} from './outbound'

// ---------------------------------------------------------------------------
// 配置与模式
// ---------------------------------------------------------------------------

export type ApiMode = 'mock' | 'real'

export interface ApiConfig {
  mode: ApiMode
  baseUrl: string
  tenantId: string
  /** 构建期固定设备标识覆盖（VITE_DEVICE_ID，仅测试构建注入；默认空） */
  deviceId: string
}

interface ViteEnvShape {
  VITE_API_MODE?: string
  VITE_API_BASE?: string
  VITE_TENANT_ID?: string
  VITE_DEVICE_ID?: string
}

function readViteEnv(): ViteEnvShape {
  return (import.meta as unknown as { env?: ViteEnvShape }).env ?? {}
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
    deviceId: env.VITE_DEVICE_ID?.trim() ?? '',
  }
  if (!configOverride) return defaults
  return { ...defaults, ...configOverride }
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

/** 无权限判定（首页数据面权限门 B16② 等）：403 或 FORBIDDEN 错误码 */
export function isForbiddenError(error: unknown): boolean {
  return error instanceof ApiError && (error.status === 403 || error.code === 'FORBIDDEN')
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
// 深挖二十八轮：令牌按端分键——三端生产同源单入口（/omp/ /oms/ /wms/），
// 共用一键时 OMS 登录覆盖 OMP 令牌，回 OMP 呈假登录态带错端令牌吃 401。
// 各端装配时 configureAuthEnd 声明本端；旧共用键仅当 end 与本端一致时
// 迁移读入（升级不丢会话），异端旧键不读不清（归属端自清）。
let configuredAuthEnd: AuthEnd | null = null

export function configureAuthEnd(end: AuthEnd): void {
  if (configuredAuthEnd === end) return
  configuredAuthEnd = end
  authTokenMemory = null
  authTokenRestored = false
}

function authTokenStorageKey(end: AuthEnd | null): string {
  return end ? `${AUTH_TOKEN_STORAGE_KEY}-${end}` : AUTH_TOKEN_STORAGE_KEY
}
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
    const parse = (raw: string | null): AuthTokenState | null => {
      if (!raw) return null
      const parsed = JSON.parse(raw) as AuthTokenState
      if (!parsed || typeof parsed.token !== 'string' || parsed.token === '') return null
      return parsed
    }
    const own = parse(sessionStorage.getItem(authTokenStorageKey(configuredAuthEnd)))
    if (own && (!configuredAuthEnd || own.end === configuredAuthEnd)) return own
    const legacy = parse(sessionStorage.getItem(AUTH_TOKEN_STORAGE_KEY))
    if (legacy && (!configuredAuthEnd || legacy.end === configuredAuthEnd)) return legacy
    return null
  } catch {
    return null
  }
}

/**
 * 会话代际（深挖三十轮）：每次登录落令牌/登出清令牌递增。合并键带
 * 代际+令牌指纹——同账号登出重登后，旧会话在途请求不被新会话的
 * 同形请求合并（旧结果归旧会话，合并会把旧响应喂给新会话）。
 */
let authSessionGeneration = 0

export function setAuthToken(state: AuthTokenState): void {
  authSessionGeneration += 1
  authTokenMemory = state
  authTokenRestored = true
  try {
    sessionStorage.setItem(authTokenStorageKey(state.end), JSON.stringify(state))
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
  authSessionGeneration += 1
  const memoryEnd = authTokenMemory?.end ?? null
  authTokenMemory = null
  authTokenRestored = true
  try {
    sessionStorage.removeItem(authTokenStorageKey(configuredAuthEnd))
    // 内存令牌所属端键一并清（401 处置时 configured 与令牌端可能不一致）
    if (memoryEnd && memoryEnd !== configuredAuthEnd) {
      sessionStorage.removeItem(authTokenStorageKey(memoryEnd))
    }
    // 旧共用键仅清本端归属的，避免清掉另一端尚未迁移的会话
    const legacyRaw = sessionStorage.getItem(AUTH_TOKEN_STORAGE_KEY)
    if (legacyRaw) {
      const legacy = JSON.parse(legacyRaw) as AuthTokenState
      if (!configuredAuthEnd || legacy?.end === configuredAuthEnd) {
        sessionStorage.removeItem(AUTH_TOKEN_STORAGE_KEY)
      }
    }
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

export interface ApiUploadOptions {
  query?: Record<string, QueryValue>
  onProgress?: (progress: AnnouncementAttachmentUploadProgress) => void
}

export interface ApiClient {
  get<T>(path: string, query?: Record<string, QueryValue>): Promise<T>
  post<T>(
    path: string,
    body?: unknown,
    query?: Record<string, QueryValue>,
    headers?: Record<string, string>,
  ): Promise<T>
  /** PUT 动词（处置簇接线包新增：PUT /api/wms/disposition-states/{id} 为首个消费方） */
  put<T>(path: string, body?: unknown, query?: Record<string, QueryValue>): Promise<T>
  /** DELETE 动词（账号簇接线包新增：OMP 客户软删 DELETE /api/omp/customers/{id} 为首个消费方） */
  del<T>(path: string, query?: Record<string, QueryValue>): Promise<T>
  /** multipart 单文件上传；浏览器走 XHR 取得真实上传进度，响应仍是统一 JSON 信封。 */
  upload<T>(path: string, formData: FormData, options?: ApiUploadOptions): Promise<T>
  /** 鉴权代理二进制下载；成功回 Blob，失败仍解析统一 JSON 错误信封。 */
  download(
    path: string,
    query?: Record<string, QueryValue>,
  ): Promise<AnnouncementAttachmentDownload>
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
  /** 深挖二十八轮：请求超时（默认 30s）——无超时时 fetch 挂死使在途
   * 合并表条目永不清、相同变更永久合并到死 promise、加载条永不归零。 */
  requestTimeoutMs?: number
  /** 上传超时（默认 120s，大文件档） */
  uploadTimeoutMs?: number
}

/**
 * 深挖二轮·重复提交防护（frontend/README §92）：84 视图多数提交按钮无在途
 * 禁用，real 模式双击即双发变更请求（重复建单/重复审核）。客户端边界收口：
 * 在途的相同变更请求（method+url+body+租户/账号身份）合并为一次发送，
 * 后到调用共享同一结果；落定即清在途，同请求随后可再发（合法重复不受影响），
 * 不同 body 不合并、GET 不合并。模块级登记——getApiClient() 每调用新建实例，
 * 跨实例双击同样合并。键仅在途期间驻留内存，不落盘不记录。
 */
const inFlightMutations = new Map<string, Promise<unknown>>()

/**
 * 上传在途去重（§92 登记销项，幂等键前端接包）：FormData 不在变更
 * 合并面，双击上传即双发附件。按 url+租户/账号身份+表单指纹合并
 * 在途相同上传（文件以 name/size/type 元数据指纹，不读文件内容、
 * 不取 lastModified——重建 FormData/重选同一文件修改时刻会变；
 * 同名同大小同类型的不同内容在途会被误合并，落定即清在途、随后
 * 可再传）。
 */
interface InFlightUpload {
  promise: Promise<unknown>
  /** 合并后到调用的进度监听（深挖三十轮：双路 onProgress 都收到） */
  progressListeners: Set<(progress: AnnouncementAttachmentUploadProgress) => void>
  lastProgress: AnnouncementAttachmentUploadProgress | null
}

const inFlightUploads = new Map<string, InFlightUpload>()

/** 令牌指纹（cyrb53，非密码学）：合并键只带指纹不带令牌明文 */
function tokenFingerprint(token: string): string {
  let h1 = 0xdeadbeef
  let h2 = 0x41c6ce57
  for (let i = 0; i < token.length; i += 1) {
    const ch = token.charCodeAt(i)
    h1 = Math.imul(h1 ^ ch, 2654435761)
    h2 = Math.imul(h2 ^ ch, 1597334677)
  }
  h1 = Math.imul(h1 ^ (h1 >>> 16), 2246822507) ^ Math.imul(h2 ^ (h2 >>> 13), 3266489909)
  h2 = Math.imul(h2 ^ (h2 >>> 16), 2246822507) ^ Math.imul(h1 ^ (h1 >>> 13), 3266489909)
  return `${(h2 >>> 0).toString(16)}${(h1 >>> 0).toString(16)}`
}

/** 合并键身份段：端+账号+会话代际+令牌指纹（无令牌时仅代际） */
function authMergeKeyPart(): string {
  const auth = getAuthToken()
  return auth
    ? `${auth.end}:${auth.account}:g${authSessionGeneration}:${tokenFingerprint(auth.token)}`
    : `anon:g${authSessionGeneration}`
}

function formDataFingerprint(formData: FormData): string {
  const parts: string[] = []
  formData.forEach((value, key) => {
    if (typeof value === 'object' && value !== null && 'size' in value) {
      const file = value as File
      parts.push(`file:${key}:${file.name ?? ''}:${file.size}:${file.type ?? ''}`)
    } else {
      parts.push(`field:${key}:${String(value)}`)
    }
  })
  return parts.join('\n')
}

export function createApiClient(options: ApiClientOptions = {}): ApiClient {
  const config = resolveApiConfig()
  const baseUrl = options.baseUrl ?? config.baseUrl
  const tenantId = options.tenantId ?? config.tenantId
  const realMode = config.mode === 'real'
  // fetch 在调用时点解析（测试以 stubGlobal 注入、浏览器用原生 fetch），不在构造时捕获
  const fetchFn: FetchFn = options.fetchFn ?? ((input, init) => globalThis.fetch(input, init))
  const requestTimeoutMs = options.requestTimeoutMs ?? 30000
  const uploadTimeoutMs = options.uploadTimeoutMs ?? 120000

  /**
   * 请求截止覆盖 body 读取（深挖三十轮）：同一 AbortController 截止
   * fetch 与 response.text()/blob()/json()——此前 fetch 返回即清
   * 定时器，body 挂死（慢滴/半开连接）使请求永不落定、在途合并表
   * 条目永不清。read 回调在截止内执行；截止到点 abort 真连接并以
   * AbortError 落定（body 读取不接 signal 的实现靠 race 同样落定）。
   */
  async function fetchAndRead<T>(
    url: string,
    init: RequestInit,
    timeoutMs: number,
    read: (response: Response) => Promise<T>,
  ): Promise<T> {
    const controller = new AbortController()
    const timer = setTimeout(() => controller.abort(), timeoutMs)
    let onAbort: (() => void) | null = null
    const aborted = new Promise<never>((_resolve, reject) => {
      onAbort = () => reject(new DOMException('The operation was aborted', 'AbortError'))
      controller.signal.addEventListener('abort', onAbort, { once: true })
    })
    try {
      return await Promise.race([
        (async () => read(await fetchFn(url, { ...init, signal: controller.signal })))(),
        aborted,
      ])
    } finally {
      clearTimeout(timer)
      if (onAbort) controller.signal.removeEventListener('abort', onAbort)
    }
  }

  function networkError(cause: unknown, mutation: boolean): ApiError {
    const timedOut = cause instanceof Error && cause.name === 'AbortError'
    const base = timedOut
      ? '网络请求失败：请求超时'
      : `网络请求失败：${cause instanceof Error ? cause.message : String(cause)}`
    // 变更请求响应丢失时服务端可能已落账：明示结果未知，防盲目重试重复落单
    return new ApiError(
      'NETWORK_ERROR',
      mutation ? `${base}（结果未知，请先刷新核对再重试）` : base,
      0,
    )
  }

  function prepareRequest(
    path: string,
    query?: Record<string, QueryValue>,
  ): { url: string; headers: Record<string, string>; isAuthPath: boolean } {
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
    return { url: buildUrl(baseUrl, path, effectiveQuery), headers, isAuthPath }
  }

  function throwEnvelopeError<T>(
    status: number,
    envelope: ApiResponseEnvelope<T> | null,
    isAuthPath: boolean,
  ): never {
    if (!envelope) {
      throw new ApiError(`HTTP_${status}`, `服务返回不可解析响应（HTTP ${status}）`, status)
    }
    // 401 SESSION_INVALID（令牌无/伪造/过期/已吊销）：先清令牌并触发应用处置
    // （清会话 + 跳登录页），原始错误仍以 ApiError 透传调用方。
    if (status === 401 && envelope.code === 'SESSION_INVALID' && !isAuthPath) {
      handleSessionInvalid()
    }
    throw new ApiError(
      envelope.code || `HTTP_${status}`,
      envelope.message || `请求失败（HTTP ${status}）`,
      status,
      envelope.data,
    )
  }

  function parseEnvelope<T>(status: number, text: string, isAuthPath: boolean): T {
    let envelope: ApiResponseEnvelope<T> | null = null
    try {
      envelope = JSON.parse(text) as ApiResponseEnvelope<T>
    } catch {
      envelope = null
    }
    if (!envelope || status < 200 || status >= 300 || envelope.code !== '0') {
      return throwEnvelopeError(status, envelope, isAuthPath)
    }
    // 深挖二十八轮：成功信封缺 data 字段此前回 undefined，调用方远处崩
    if (!('data' in envelope)) return throwEnvelopeError(status, null, isAuthPath)
    return envelope.data as T
  }

  async function request<T>(
    method: 'GET' | 'POST' | 'PUT' | 'DELETE',
    path: string,
    body?: unknown,
    query?: Record<string, QueryValue>,
    extraHeaders?: Record<string, string>,
  ): Promise<T> {
    if (method !== 'GET') {
      const key = [
        method,
        buildUrl(baseUrl, path, query),
        tenantId,
        authMergeKeyPart(),
        JSON.stringify(body ?? null),
        // 幂等键等自定义头参与合并键：同键双击合并、异键不合并
        JSON.stringify(extraHeaders ?? null),
      ].join('\n')
      const inFlight = inFlightMutations.get(key)
      if (inFlight) return inFlight as Promise<T>
      const promise = (async (): Promise<T> => {
        beginPageRequest()
        try {
          return await requestInner<T>(method, path, body, query, extraHeaders)
        } finally {
          endPageRequest()
          inFlightMutations.delete(key)
        }
      })()
      inFlightMutations.set(key, promise)
      return promise
    }
    beginPageRequest()
    try {
      return await requestInner<T>(method, path, body, query, extraHeaders)
    } finally {
      endPageRequest()
    }
  }

  async function requestInner<T>(
    method: 'GET' | 'POST' | 'PUT' | 'DELETE',
    path: string,
    body?: unknown,
    query?: Record<string, QueryValue>,
    extraHeaders?: Record<string, string>,
  ): Promise<T> {
    const prepared = prepareRequest(path, query)
    const headers = { ...prepared.headers, ...(extraHeaders ?? {}) }
    if (method === 'POST' || method === 'PUT') headers['Content-Type'] = 'application/json'
    let result: { status: number; text: string }
    try {
      result = await fetchAndRead(
        prepared.url,
        {
          method,
          headers,
          ...(method === 'POST' || method === 'PUT' ? { body: JSON.stringify(body ?? {}) } : {}),
        },
        requestTimeoutMs,
        async (response) => ({ status: response.status, text: await response.text() }),
      )
    } catch (cause) {
      throw networkError(cause, method !== 'GET')
    }
    return parseEnvelope<T>(result.status, result.text, prepared.isAuthPath)
  }

  async function upload<T>(
    path: string,
    formData: FormData,
    uploadOptions: ApiUploadOptions = {},
  ): Promise<T> {
    const key = [
      buildUrl(baseUrl, path, uploadOptions.query),
      tenantId,
      authMergeKeyPart(),
      formDataFingerprint(formData),
    ].join('\n')
    const inFlight = inFlightUploads.get(key)
    if (inFlight) {
      // 合并后到调用：进度监听并入同一在途上传（深挖三十轮），
      // 先补发最近一次进度，后续进度双路同收
      if (uploadOptions.onProgress) {
        inFlight.progressListeners.add(uploadOptions.onProgress)
        if (inFlight.lastProgress) uploadOptions.onProgress(inFlight.lastProgress)
      }
      return inFlight.promise as Promise<T>
    }
    const entry: InFlightUpload = {
      promise: Promise.resolve(),
      progressListeners: new Set(uploadOptions.onProgress ? [uploadOptions.onProgress] : []),
      lastProgress: null,
    }
    const emitProgress = (progress: AnnouncementAttachmentUploadProgress) => {
      entry.lastProgress = progress
      for (const listener of entry.progressListeners) listener(progress)
    }
    entry.promise = (async (): Promise<T> => {
      try {
        return await uploadInner<T>(path, formData, {
          ...uploadOptions,
          onProgress: emitProgress,
        })
      } finally {
        inFlightUploads.delete(key)
      }
    })()
    inFlightUploads.set(key, entry)
    return entry.promise as Promise<T>
  }

  async function uploadInner<T>(
    path: string,
    formData: FormData,
    uploadOptions: ApiUploadOptions = {},
  ): Promise<T> {
    const prepared = prepareRequest(path, uploadOptions.query)
    const file = formData.get('file')
    const fileSize =
      file && typeof file === 'object' && 'size' in file && typeof file.size === 'number'
        ? file.size
        : 0
    uploadOptions.onProgress?.({ loaded: 0, total: fileSize, percent: 0 })

    // fetch 没有上传进度事件；浏览器环境用 XHR，鉴权头与错误信封仍走同一收口。
    // 不手写 multipart Content-Type，boundary 必须由浏览器生成。
    if (typeof XMLHttpRequest !== 'undefined' && !options.fetchFn) {
      return new Promise<T>((resolve, reject) => {
        const xhr = new XMLHttpRequest()
        xhr.open('POST', prepared.url)
        for (const [name, value] of Object.entries(prepared.headers)) {
          xhr.setRequestHeader(name, value)
        }
        xhr.upload.onprogress = (event) => {
          const total = event.lengthComputable && event.total > 0 ? event.total : fileSize
          const percent = total > 0 ? Math.min(100, Math.floor((event.loaded / total) * 100)) : 0
          uploadOptions.onProgress?.({ loaded: event.loaded, total, percent })
        }
        xhr.onload = () => {
          try {
            const data = parseEnvelope<T>(xhr.status, xhr.responseText, prepared.isAuthPath)
            uploadOptions.onProgress?.({
              loaded: fileSize,
              total: fileSize,
              percent: 100,
            })
            resolve(data)
          } catch (error) {
            reject(error)
          }
        }
        xhr.timeout = uploadTimeoutMs
        xhr.ontimeout = () =>
          reject(
            new ApiError(
              'NETWORK_ERROR',
              '网络请求失败：附件上传超时（结果未知，请先刷新核对再重试）',
              0,
            ),
          )
        // 变更类口径对齐（深挖三十轮）：连接中断/取消时服务端可能已
        // 落账，同超时明示结果未知，防盲目重试重复上传
        xhr.onerror = () =>
          reject(
            new ApiError(
              'NETWORK_ERROR',
              '网络请求失败：附件上传连接中断（结果未知，请先刷新核对再重试）',
              0,
            ),
          )
        xhr.onabort = () =>
          reject(
            new ApiError(
              'NETWORK_ERROR',
              '网络请求失败：附件上传已取消（结果未知，请先刷新核对再重试）',
              0,
            ),
          )
        xhr.send(formData)
      })
    }

    let result: { status: number; text: string }
    try {
      result = await fetchAndRead(
        prepared.url,
        { method: 'POST', headers: prepared.headers, body: formData },
        uploadTimeoutMs,
        async (response) => ({ status: response.status, text: await response.text() }),
      )
    } catch (cause) {
      throw networkError(cause, true)
    }
    const data = parseEnvelope<T>(result.status, result.text, prepared.isAuthPath)
    uploadOptions.onProgress?.({ loaded: fileSize, total: fileSize, percent: 100 })
    return data
  }

  async function download(
    path: string,
    query?: Record<string, QueryValue>,
  ): Promise<AnnouncementAttachmentDownload> {
    const prepared = prepareRequest(path, query)
    // 下载 blob 与错误信封 json 同纳入请求截止（深挖三十轮）
    type DownloadRead =
      | { kind: 'error'; status: number; envelope: ApiResponseEnvelope<unknown> | null }
      | { kind: 'ok'; blob: Blob; contentType: string | null; disposition: string | null }
    let read: DownloadRead
    try {
      read = await fetchAndRead(
        prepared.url,
        { method: 'GET', headers: prepared.headers },
        requestTimeoutMs,
        async (response): Promise<DownloadRead> => {
          if (!response.ok) {
            return {
              kind: 'error',
              status: response.status,
              envelope: await readErrorEnvelope(response),
            }
          }
          return {
            kind: 'ok',
            blob: await response.blob(),
            contentType: response.headers.get('content-type'),
            disposition: response.headers.get('content-disposition'),
          }
        },
      )
    } catch (cause) {
      throw networkError(cause, false)
    }
    if (read.kind === 'error') {
      return throwEnvelopeError(read.status, read.envelope, prepared.isAuthPath)
    }
    return {
      fileName: fileNameFromContentDisposition(read.disposition),
      contentType: read.contentType || read.blob.type || 'application/octet-stream',
      sizeBytes: read.blob.size,
      blob: read.blob,
    }
  }

  async function readErrorEnvelope(
    response: Response,
  ): Promise<ApiResponseEnvelope<unknown> | null> {
    try {
      return (await response.json()) as ApiResponseEnvelope<unknown>
    } catch (cause) {
      // 截止 abort 不吞成空信封：超时须按超时落定（深挖三十轮）
      if (cause instanceof Error && cause.name === 'AbortError') throw cause
      return null
    }
  }

  return {
    get: <T>(path: string, query?: Record<string, QueryValue>) =>
      request<T>('GET', path, undefined, query),
    post: <T>(
      path: string,
      body?: unknown,
      query?: Record<string, QueryValue>,
      headers?: Record<string, string>,
    ) => request<T>('POST', path, body, query, headers),
    put: <T>(path: string, body?: unknown, query?: Record<string, QueryValue>) =>
      request<T>('PUT', path, body, query),
    del: <T>(path: string, query?: Record<string, QueryValue>) =>
      request<T>('DELETE', path, undefined, query),
    upload: async <T>(path: string, formData: FormData, uploadOptions?: ApiUploadOptions) => {
      beginPageRequest()
      try {
        return await upload<T>(path, formData, uploadOptions)
      } finally {
        endPageRequest()
      }
    },
    download: async (path: string, query?: Record<string, QueryValue>) => {
      beginPageRequest()
      try {
        return await download(path, query)
      } finally {
        endPageRequest()
      }
    },
  }
}

function fileNameFromContentDisposition(header: string | null): string {
  if (!header) return 'attachment'
  const encoded = /filename\*=UTF-8''([^;]+)/i.exec(header)?.[1]
  if (encoded) {
    try {
      return decodeURIComponent(encoded.replace(/^"|"$/g, ''))
    } catch {
      return encoded
    }
  }
  const plain = /filename="?([^";]+)"?/i.exec(header)?.[1]
  return plain ? plain.trim() : 'attachment'
}

/**
 * 把鉴权代理下载得到的 Blob 交给浏览器保存。对象 URL 只在本次点击内
 * 短暂存在，不形成可分享的公开直链；文件名优先用服务端回执。
 */
export function saveBlobAsDownload(download: AnnouncementAttachmentDownload): void {
  const url = URL.createObjectURL(download.blob)
  const anchor = document.createElement('a')
  anchor.href = url
  anchor.download = download.fileName
  anchor.rel = 'noopener'
  document.body.appendChild(anchor)
  anchor.click()
  anchor.remove()
  window.setTimeout(() => URL.revokeObjectURL(url), 1000)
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
 * 构建期覆盖：VITE_DEVICE_ID 非空时恒返回该固定值（不落存储）——仅供测试环境
 * 构建注入种子已信任设备，使浏览器演示登录不被 SMS 二次验证挡住（种子手机号
 * 为假号）；默认不设、行为不变，正式构建禁止注入。
 */
export function getDeviceId(): string {
  const fixed = resolveApiConfig().deviceId
  if (fixed) return fixed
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
  /** 仓库实体时区原值（D-53-02 后端腿：三端 /me 逐仓下发，契约 OMS/OMP v1.0.25、WMS v1.0.21） */
  timezone: string
  /** 仓库结算币种（D0019 B16① 随 /me 下发；旧载荷可缺，缺时装配置空串） */
  currency?: string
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

// ---------------------------------------------------------------------------
// 菜单装配（GET /api/{end}/auth/menus，后端 §58；与 SessionAssemblyService 的
// MenuView / MenuNodeView / PageEntryView 逐字对齐）——菜单↔权限目录映射已收归
// 后端权威：节点树/页内入口/锁定标记/同级排序均以下发为准，前端本地
// menu-catalog.ts 自此只供 mock 模式装配与基线完备性断言（见 mock.ts）。
// ---------------------------------------------------------------------------

/** 菜单节点下发：path / placement / catalogCode 无值时为 null；children 恒为数组（叶子为空）。 */
export interface MenuNodeDto {
  code: string
  title: string
  path: string | null
  placement: string | null
  locked: boolean
  catalogCode: string | null
  sortOrder: number
  children: MenuNodeDto[]
}

/** 页内入口键下发：非菜单节点，仅给对应目录节点与按当前账号判定的可见性。 */
export interface PageEntryDto {
  code: string
  catalogCode: string | null
  visible: boolean
}

/** 菜单装配下发：end（OMP/WMS/OMS 大写）+ 过滤后菜单树 + 页内入口键可见性。 */
export interface AuthMenusDto {
  end: string
  menus: MenuNodeDto[]
  pageEntries: PageEntryDto[]
}

/** 员工菜单装配：凭令牌回按请求端权限集过滤的权威菜单树（与 /me 同一权限集）。 */
export async function getEmployeeMenus(
  client: ApiClient,
  end: 'omp' | 'wms',
): Promise<AuthMenusDto> {
  return client.get<AuthMenusDto>(`/api/${end}/auth/menus`)
}

/** OMS 菜单装配：管理员直通全量、子账号按客户内角色菜单权限集过滤（后端装配）。 */
export async function getOmsMenus(client: ApiClient): Promise<AuthMenusDto> {
  return client.get<AuthMenusDto>('/api/oms/auth/menus')
}

/**
 * 菜单下发 → 前端 MenuNode 的规范化映射（本文件收口，页面不直接消费 DTO）：
 * 与本地菜单树字面形状逐项对齐——path 空串/null 不落字段、placement 仅 'topbar'
 * 落字段、locked 仅 true 落字段、children 空数组不落字段；同级顺序即下发序
 * （后端已按 sortOrder 排定），不重排。
 */
export function menuNodesFromDto(nodes: MenuNodeDto[]): MenuNode[] {
  return nodes.map((dto) => {
    const node: MenuNode = { code: dto.code, title: dto.title }
    if (dto.path !== null && dto.path !== '') node.path = dto.path
    if (dto.placement === 'topbar') node.placement = 'topbar'
    if (dto.locked) node.locked = true
    if (dto.children.length > 0) node.children = menuNodesFromDto(dto.children)
    return node
  })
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
  contactEmail?: string | null
  contactPhone?: string | null
}

const CUSTOMER_STATUS_FROM_API: Record<string, CustomerStatus> = {
  PENDING_ACTIVATION: '待激活',
  ACTIVE: '可用',
  DISABLED: '停用',
}

/** 新建客户（自动生成 OMS 管理员账号与 API 密钥对；adminPassword 经安全通道提交不回显） */
export function createOmpCustomer(
  client: ApiClient,
  payload: {
    name: string
    company?: string | null
    country?: string | null
    adminAccount: string
    adminPassword: string
    productReviewExempt?: boolean
    usableWarehouseIds?: number[]
    contactEmail?: string | null
    contactPhone?: string | null
  },
): Promise<CustomerDto> {
  return client.post<CustomerDto>('/api/omp/customers', payload)
}

export function listOmpCustomers(client: ApiClient): Promise<CustomerDto[]> {
  return client.get<CustomerDto[]>('/api/omp/customers')
}

/**
 * 客户资料更新（契约 OMP v1.0.56，backend §145）：null 维不改、空串清除
 * 可空维（company/country/contactEmail/contactPhone）、名称空白 400、
 * 可用仓库须本租户真实仓库、软删 409；code/adminAccount/status/财务
 * 字段不在本面（各有专用端点）。
 */
export function updateOmpCustomer(
  client: ApiClient,
  id: number,
  payload: {
    name?: string | null
    company?: string | null
    country?: string | null
    productReviewExempt?: boolean | null
    usableWarehouseIds?: number[] | null
    contactEmail?: string | null
    contactPhone?: string | null
  },
): Promise<CustomerDto> {
  return client.post<CustomerDto>(`/api/omp/customers/${id}`, payload)
}

/** 客户状态变更（契约既有面；深挖十九轮接线，target 枚举与后端对位） */
export function changeOmpCustomerStatus(
  client: ApiClient,
  id: number,
  target: 'PENDING_ACTIVATION' | 'ACTIVE' | 'DISABLED',
): Promise<CustomerDto> {
  return client.post<CustomerDto>(`/api/omp/customers/${id}/status`, { target })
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
    contactEmail: dto.contactEmail ?? '',
    contactPhone: dto.contactPhone ?? '',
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
  /** 多仓选仓留痕（D0018，契约 OMP v1.0.40）；未启用选仓为 null */
  routingCarrier?: string | null
  routingZone?: number | null
  routingTrace?: string | null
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

/** 与后端 OmsOrderListView 记录逐字对齐（OMS v1.0.20；waveCode 为列表行级回填） */
export interface OmsOrderListViewDto {
  order: OutboundOrderDto
  /** 波次代码 = 波次单号 docNo；未入波次为 null（不回 waveId 数值） */
  waveCode: string | null
}

/**
 * OMS 出库单列表（OMS v1.0.2 新增；v1.0.20 响应行改视图行 {order, waveCode}）：
 * 客户范围由账号归属在服务端定（不接受自报 customerId 扩权）；status 可选
 * （OmsStatus 枚举名）；账号不存在回 404 ACCOUNT_NOT_FOUND，页面层明示。
 */
export function listOmsOutboundOrders(
  client: ApiClient,
  account: string,
  status?: string,
): Promise<OmsOrderListViewDto[]> {
  return client.get<OmsOrderListViewDto[]>('/api/oms/outbound-orders', { account, status })
}

export function omsOrderListViewToRecord(
  dto: OmsOrderListViewDto,
  ctx: { customerCode: string; warehouseCode: string },
): OutboundOrderRecord {
  return outboundOrderFromDto(dto.order, {
    customerCode: ctx.customerCode,
    warehouseCode: ctx.warehouseCode,
    lines: [],
    waveCode: dto.waveCode ?? null,
  })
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

/**
 * OMS 本客户异常队列（仅 OPEN，契约 OMS /outbound-orders/exceptions；
 * D-50-01 首页异常卡 real 计数供数）。customerId 为 /me 装配下发的
 * 所属客户数值 ID；响应行与后端 OutboundException 实体同形。
 */
export function listOmsOutboundExceptions(
  client: ApiClient,
  customerId: number,
): Promise<OutboundExceptionDto[]> {
  return client.get<OutboundExceptionDto[]>('/api/oms/outbound-orders/exceptions', { customerId })
}

/**
 * OMS 账户余额（按币种，契约 OMS /billing/balance；D-50-01 首页资产卡
 * real 供数）。响应为单一金额数值，规范化为金额字符串。
 */
export async function getOmsBalance(
  client: ApiClient,
  customerId: number,
  currency = 'USD',
): Promise<string> {
  const value = await client.get<number | string>('/api/oms/billing/balance', {
    customerId,
    currency,
  })
  return amountString(value)
}

/** 契约 OMS v1.0.24 BalanceWarningView 原始行（金额为 JSON number） */
interface BalanceWarningViewDto {
  currency: string
  balance: number | string
  creditLimit: number | string
  orderableAmount: number | string
  warningBalance: number | string | null
}

/**
 * OMS 余额预警逐币种读面（契约 OMS v1.0.24 GET /billing/balance-warning，
 * D-50-01 后端腿 backend/README §74）：账号定界，逐币种回余额/有效授信/
 * 可下单/预警阈值（未配置 null = 不预警）；金额规范化为字符串、阈值
 * null 原样保留（不得落 0 冒充已配置）。判定喂 balanceWarningStateForRows。
 */
export async function listOmsBalanceWarnings(
  client: ApiClient,
  account: string,
): Promise<BalanceWarningRow[]> {
  const rows = await client.get<BalanceWarningViewDto[]>('/api/oms/billing/balance-warning', {
    account,
  })
  return rows.map((row) => ({
    currency: row.currency,
    balance: amountString(row.balance),
    creditLimit: amountString(row.creditLimit),
    orderableAmount: amountString(row.orderableAmount),
    warningBalance: row.warningBalance === null ? null : amountString(row.warningBalance),
  }))
}

/** 资金流水原始行（后端 BalanceFlow 实体序列化，金额为 JSON number） */
interface BalanceFlowDto {
  id: number
  customerId: number
  currency: string
  type: string
  amount: number | string
  balanceAfter: number | string
  refType: string
  refId: number | null
  refDocNo: string
  note: string
  createdAt: string
}

interface BalanceFlowPageDto {
  items: BalanceFlowDto[]
  total: number
  page: number
  size: number
}

function balanceFlowPageFromDto(dto: BalanceFlowPageDto): BalanceFlowPage {
  return {
    items: (dto.items ?? []).map((row): BalanceFlowRecord => ({
      id: row.id,
      customerCode: '',
      currency: row.currency,
      type: row.type as BalanceFlowType,
      amount: moneyString(row.amount),
      balanceAfter: moneyString(row.balanceAfter),
      refType: row.refType ?? '',
      refDocNo: row.refDocNo ?? '',
      note: row.note ?? '',
      createdAtIso: row.createdAt ?? '',
    })),
    total: dto.total ?? 0,
    page: dto.page ?? 0,
    size: dto.size ?? 50,
  }
}

/**
 * 资金流水分页（backend §120，契约 OMP v1.0.50 / OMS v1.0.35）：page 默认 0、
 * size 默认 50 且后端钳制 1~200，响应 {items,total,page,size}；OMP 与 OMS
 * 同源同序（TC-WP09-013），仅端点不同。
 */
export async function listOmpBalanceFlows(
  client: ApiClient,
  customerId: number,
  currency: string,
  page = 0,
  size = 50,
): Promise<BalanceFlowPage> {
  const dto = await client.get<BalanceFlowPageDto>('/api/omp/balances/flows', {
    customerId,
    currency,
    page,
    size,
  })
  return balanceFlowPageFromDto(dto)
}

export async function listOmsBalanceFlows(
  client: ApiClient,
  customerId: number,
  currency: string,
  page = 0,
  size = 50,
): Promise<BalanceFlowPage> {
  const dto = await client.get<BalanceFlowPageDto>('/api/oms/billing/flows', {
    customerId,
    currency,
    page,
    size,
  })
  return balanceFlowPageFromDto(dto)
}

/** 充值单原始行（后端 RechargeOrder 实体序列化，金额为 JSON number，幂等键不回显） */
interface RechargeOrderDto {
  id: number
  docNo: string
  customerId: number
  currency: string
  amount: number | string
  serialNo?: string | null
  voucherRef?: string | null
  status: string
  auditedBy?: string | null
  auditNote?: string | null
  createdAt?: string
}

function rechargeRecordFromDto(dto: RechargeOrderDto): RechargeRecord {
  return {
    id: dto.id,
    docNo: dto.docNo,
    customerCode: '',
    currency: dto.currency,
    amount: moneyString(dto.amount),
    serialNo: dto.serialNo ?? null,
    voucherRef: dto.voucherRef ?? null,
    status: dto.status as RechargeStatus,
    auditedBy: dto.auditedBy ?? null,
    auditNote: dto.auditNote ?? null,
    createdAtIso: dto.createdAt ?? '',
  }
}

export interface SubmitRechargePayload {
  currency: string
  /** 金额字符串（页面口径）；下发转 JSON number 同后端 BigDecimal */
  amount: string
  serialNo?: string | null
  voucherRef?: string | null
}

/**
 * OMS 提交充值（backend §122，契约 OMS v1.0.36）：Idempotency-Key 头
 * 必带（页面以 createSubmitIntent 生成/复用）——同客户同键同载荷
 * 重复提交回原单不重复落单，同键异载荷 409 DUPLICATE_CODE 原文
 * 透传。customerId/account 双参同契约（服务端守卫核对归属）。
 */
export async function submitOmsRecharge(
  client: ApiClient,
  customerId: number,
  account: string,
  payload: SubmitRechargePayload,
  idempotencyKey: string,
): Promise<RechargeRecord> {
  const dto = await client.post<RechargeOrderDto>(
    '/api/oms/billing/recharges',
    {
      currency: payload.currency,
      amount: Number(payload.amount),
      serialNo: payload.serialNo ?? null,
      voucherRef: payload.voucherRef ?? null,
    },
    { customerId, account },
    { 'Idempotency-Key': idempotencyKey },
  )
  return rechargeRecordFromDto(dto)
}

/** OMS 本客户充值记录（GET /api/oms/billing/recharges?customerId=） */
export async function listOmsRecharges(
  client: ApiClient,
  customerId: number,
): Promise<RechargeRecord[]> {
  const rows = await client.get<RechargeOrderDto[]>('/api/oms/billing/recharges', {
    customerId,
  })
  return (rows ?? []).map(rechargeRecordFromDto)
}

// ---------------------------------------------------------------------------
// 充值凭证附件（backend §125/§126，契约 OMS v1.0.37 / OMP v1.0.51）：
// OMS 上传/清单/下载（account 定归属、他客户 404、仅待审可上传、
// 单单最多 5 份、≤10MB 文件头校验+扫描 fail-closed）；OMP 审核面
// 清单/下载（仅 READY，隔离件呈现状态不可下载）。
// ---------------------------------------------------------------------------

/** 与后端 VoucherDto 逐字对齐（storage_key 永不回前端） */
export interface RechargeVoucherDto {
  id: number
  rechargeOrderId: number
  fileName: string
  extension: string
  contentType?: string | null
  sizeBytes: number
  status: string
  scanStatus: string
  downloadable: boolean
}

export function rechargeVoucherFromDto(dto: RechargeVoucherDto): RechargeVoucherAttachment {
  return {
    id: dto.id,
    rechargeOrderId: dto.rechargeOrderId,
    fileName: dto.fileName,
    extension: dto.extension,
    contentType: dto.contentType ?? null,
    sizeBytes: dto.sizeBytes,
    status: dto.status as RechargeVoucherAttachment['status'],
    scanStatus: dto.scanStatus as RechargeVoucherAttachment['scanStatus'],
    // 深挖三十二轮：仅 READY 可下载，REMOVED/QUARANTINED 即使 DTO 误报 true 也不放行
    downloadable: dto.status === 'READY' && dto.downloadable === true,
  }
}

/** OMS 上传凭证（multipart 单文件 file；进度由 shared XHR 客户端回传） */
export async function uploadOmsRechargeVoucher(
  client: ApiClient,
  account: string,
  rechargeId: number,
  file: AnnouncementAttachmentUploadFile,
  onProgress?: (progress: AnnouncementAttachmentUploadProgress) => void,
): Promise<RechargeVoucherAttachment> {
  const formData = new FormData()
  formData.append('file', file as unknown as Blob, file.name)
  const dto = await client.upload<RechargeVoucherDto>(
    `/api/oms/billing/recharges/${rechargeId}/voucher`,
    formData,
    { query: { account }, onProgress },
  )
  return rechargeVoucherFromDto(dto)
}

/** OMS 本客户充值单凭证清单（READY/QUARANTINED 状态明示） */
export async function listOmsRechargeVouchers(
  client: ApiClient,
  account: string,
  rechargeId: number,
): Promise<RechargeVoucherAttachment[]> {
  const rows = await client.get<RechargeVoucherDto[]>(
    `/api/oms/billing/recharges/${rechargeId}/voucher`,
    { account },
  )
  return (rows ?? []).map(rechargeVoucherFromDto)
}

/** OMS 凭证下载代理（仅 READY，他客户/隔离 404 原文透传） */
export function downloadOmsRechargeVoucher(
  client: ApiClient,
  account: string,
  rechargeId: number,
  attachmentId: number,
): Promise<AnnouncementAttachmentDownload> {
  return client.download(
    `/api/oms/billing/recharges/${rechargeId}/voucher/${attachmentId}/download`,
    { account },
  )
}

/** OMP 待审充值列表（GET /api/omp/recharges/pending） */
export async function listOmpPendingRecharges(client: ApiClient): Promise<RechargeRecord[]> {
  const rows = await client.get<RechargeOrderDto[]>('/api/omp/recharges/pending')
  return (rows ?? []).map(rechargeRecordFromDto)
}

/** OMP 审核前更正（仅待审；金额 JSON number 同后端 BigDecimal） */
export async function correctOmpRecharge(
  client: ApiClient,
  id: number,
  patch: { amount: string; serialNo?: string | null },
): Promise<RechargeRecord> {
  const dto = await client.post<RechargeOrderDto>(`/api/omp/recharges/${id}/correct`, {
    amount: Number(patch.amount),
    serialNo: patch.serialNo ?? null,
  })
  return rechargeRecordFromDto(dto)
}

/** OMP 审核通过入账（走余额账本唯一入口） */
export async function approveOmpRecharge(client: ApiClient, id: number): Promise<RechargeRecord> {
  const dto = await client.post<RechargeOrderDto>(`/api/omp/recharges/${id}/approve`, {})
  return rechargeRecordFromDto(dto)
}

/** OMP 驳回充值（终态、不入账） */
export async function rejectOmpRecharge(
  client: ApiClient,
  id: number,
  note?: string | null,
): Promise<RechargeRecord> {
  const dto = await client.post<RechargeOrderDto>(`/api/omp/recharges/${id}/reject`, {
    note: note ?? null,
  })
  return rechargeRecordFromDto(dto)
}

/** OMP 审核面凭证清单（隔离件呈现状态不可下载） */
export async function listOmpRechargeVouchers(
  client: ApiClient,
  rechargeId: number,
): Promise<RechargeVoucherAttachment[]> {
  const rows = await client.get<RechargeVoucherDto[]>(`/api/omp/recharges/${rechargeId}/voucher`)
  return (rows ?? []).map(rechargeVoucherFromDto)
}

/** OMP 审核面凭证下载代理（仅 READY，隔离 404 原文透传） */
export function downloadOmpRechargeVoucher(
  client: ApiClient,
  rechargeId: number,
  attachmentId: number,
): Promise<AnnouncementAttachmentDownload> {
  return client.download(`/api/omp/recharges/${rechargeId}/voucher/${attachmentId}/download`)
}

/**
 * 充值凭证容量汇总（深挖四十轮，契约 OMP v1.0.65 / OMS v1.0.46，
 * 与公告/工单附件 summary 同形，maxCount=5）：前端呈现不臆造上限；
 * OMS 本客户定界、OMP 审核面租户定界，不可见统一 404 原文透传。
 */
export type RechargeVoucherSummary = AnnouncementAttachmentSummary

export function getOmpRechargeVoucherSummary(
  client: ApiClient,
  rechargeId: number,
): Promise<RechargeVoucherSummary> {
  return client.get<RechargeVoucherSummary>(`/api/omp/recharges/${rechargeId}/voucher/summary`)
}

export function getOmsRechargeVoucherSummary(
  client: ApiClient,
  account: string,
  rechargeId: number,
): Promise<RechargeVoucherSummary> {
  return client.get<RechargeVoucherSummary>(
    `/api/oms/billing/recharges/${rechargeId}/voucher/summary`,
    { account },
  )
}

/** 充值凭证容量呈现文案（与公告/工单 summary 同口径） */
export function rechargeVoucherSummaryText(summary: RechargeVoucherSummary): string {
  return ticketAttachmentSummaryText(summary)
}

/** mock 充值凭证容量汇总（与清单同源，上限同后端 maxCount=5/单文件 10MB） */
export function mockRechargeVoucherSummary(
  vouchers: Pick<RechargeVoucherAttachment, 'sizeBytes'>[],
): RechargeVoucherSummary {
  return {
    count: vouchers.length,
    totalSizeBytes: vouchers.reduce((sum, v) => sum + v.sizeBytes, 0),
    maxCount: 5,
    maxFileSizeBytes: 10 * 1024 * 1024,
    remainingCount: Math.max(5 - vouchers.length, 0),
  }
}

/**
 * OMP 凭证保留期手动清理（backend §153，契约 OMP v1.0.58）：租户隔离、
 * retentionDays 显式 1~36500（前端先拦同口径）、dryRun 显式传参
 * （页面先预览后真清，不靠后端省略默认）、调用落审计。
 */
export async function cleanupOmpVoucherRetention(
  client: ApiClient,
  retentionDays: number,
  dryRun: boolean,
): Promise<VoucherRetentionCleanupResult> {
  assertVoucherRetentionDays(retentionDays)
  return client.post<VoucherRetentionCleanupResult>(
    '/api/omp/recharges/voucher-retention/cleanup',
    { retentionDays, dryRun },
  )
}

// ---------------------------------------------------------------------------
// OMP PDA 设备管理（backend §128，契约 OMP v1.0.52）：绑定令牌签发
// （明文仅回一次、24h 一次性）/ 设备列表（仓库/启停筛选、分页、
// 永不回凭证哈希）/ 停用启用（停用即全扫码端点 403，他租户 404）。
// ---------------------------------------------------------------------------

/** 与后端 DeviceView 逐字对齐（credentialHash 永不回前端） */
export interface PdaDeviceDto {
  id: number
  warehouseId: number
  deviceSerial: string
  vendor?: string | null
  model?: string | null
  appVersion?: string | null
  enabled: boolean
  lastHeartbeatAt?: string | null
  batteryPercent?: number | null
  pendingSyncCount?: number | null
  createdAt?: string | null
  updatedAt?: string | null
}

export function pdaDeviceFromDto(dto: PdaDeviceDto): PdaDeviceRecord {
  return {
    id: dto.id,
    warehouseId: dto.warehouseId,
    deviceSerial: dto.deviceSerial,
    vendor: dto.vendor ?? null,
    model: dto.model ?? null,
    appVersion: dto.appVersion ?? null,
    enabled: dto.enabled === true,
    lastHeartbeatAt: dto.lastHeartbeatAt ?? null,
    batteryPercent: dto.batteryPercent ?? null,
    pendingSyncCount: dto.pendingSyncCount ?? null,
    createdAt: dto.createdAt ?? null,
    updatedAt: dto.updatedAt ?? null,
  }
}

/** 签发一次性绑定令牌（明文仅此一次回显供生成二维码，未知仓库 404 原文透传） */
export function issueOmpPdaBindToken(
  client: ApiClient,
  warehouseId: number,
): Promise<PdaBindTokenResult> {
  return client.post<PdaBindTokenResult>('/api/omp/pda/bind-tokens', { warehouseId })
}

/**
 * 绑定令牌列表（深挖三十八轮，契约 OMP v1.0.63）：默认 ACTIVE，
 * status=CONSUMED/REVOKED/EXPIRED 回查、warehouseId 可选、分页；
 * 只下发元数据，不回显明文/哈希（DTO 原样映射不增字段）。
 */
export async function listOmpPdaBindTokens(
  client: ApiClient,
  filter: PdaBindTokenFilter,
  page: number,
  size: number,
): Promise<PdaBindTokenPage> {
  const dto = await client.get<PdaBindTokenPage>('/api/omp/pda/bind-tokens', {
    warehouseId: filter.warehouseId,
    status: filter.status,
    page,
    size,
  })
  return {
    items: dto?.items ?? [],
    total: dto?.total ?? 0,
    page: dto?.page ?? page,
    size: dto?.size ?? size,
  }
}

/** 撤销绑定令牌（撤销即失效、已撤销幂等、已消费/已过期拒绝原文透传） */
export function revokeOmpPdaBindToken(
  client: ApiClient,
  id: number,
): Promise<PdaBindTokenMeta> {
  return client.post<PdaBindTokenMeta>(`/api/omp/pda/bind-tokens/${id}/revoke`, {})
}

/**
 * 绑定令牌过期件清理（深挖四十一轮，契约 OMP v1.0.66）：只删终态
 * 超保留期者、活跃永不删；dryRun/retentionDays 显式传参（页面先
 * 预览后真清，不靠后端省略默认），天数 0~36500 前端先拦同口径。
 */
export async function cleanupOmpPdaBindTokens(
  client: ApiClient,
  retentionDays: number,
  dryRun: boolean,
): Promise<PdaBindTokenCleanupResult> {
  assertPdaBindTokenRetentionDays(retentionDays)
  return client.post<PdaBindTokenCleanupResult>('/api/omp/pda/bind-tokens/cleanup', {
    dryRun,
    retentionDays,
  })
}

/** 设备列表（warehouseId/enabled 可选筛选，page 0 起、size 1~200 服务端钳制） */
export async function listOmpPdaDevices(
  client: ApiClient,
  filter: PdaDeviceFilter,
  page: number,
  size: number,
): Promise<PdaDevicePage> {
  const dto = await client.get<{
    items: PdaDeviceDto[]
    total: number
    page: number
    size: number
  }>('/api/omp/pda/devices', {
    warehouseId: filter.warehouseId,
    enabled: filter.enabled,
    page,
    size,
  })
  return {
    items: (dto?.items ?? []).map(pdaDeviceFromDto),
    total: dto?.total ?? 0,
    page: dto?.page ?? page,
    size: dto?.size ?? size,
  }
}

/** 停用设备（停用即全扫码端点 403，他租户 id 404 原文透传） */
export async function disableOmpPdaDevice(client: ApiClient, id: number): Promise<PdaDeviceRecord> {
  return pdaDeviceFromDto(await client.post<PdaDeviceDto>(`/api/omp/pda/devices/${id}/disable`, {}))
}

/** 启用设备（他租户 id 404 原文透传） */
export async function enableOmpPdaDevice(client: ApiClient, id: number): Promise<PdaDeviceRecord> {
  return pdaDeviceFromDto(await client.post<PdaDeviceDto>(`/api/omp/pda/devices/${id}/enable`, {}))
}

/** OMS 库存汇总（契约 OMS v1.0.24 /report/stock 数据面，OMS 口径） */
export interface OmsStockSummary {
  /** 在库含锁定 */
  stockInWarehouse: number
  stockInTransit: number
  /** OMS 口径合计 = 在库（含锁定）+ 在途（TC-WP10-007） */
  stockTotalOmsCaliber: number
  /**
   * OMS 可用 SKU = 已审核在册产品数（规格 §6.1，客户口径、退役不计，
   * 子账号仓库权限不收窄；契约 OMS v1.0.27，WP-10 盘点 #1）
   */
  approvedProductCount: number
}

/**
 * OMS 首页库存卡 real 供数（GET /api/oms/report/stock?account=）：
 * 账号定界、仓库范围按账号生效集合收窄；无产品库存菜单回 403 原文。
 */
export async function getOmsStockSummary(
  client: ApiClient,
  account: string,
): Promise<OmsStockSummary> {
  const dto = await client.get<OmsStockSummary>('/api/oms/report/stock', { account })
  return {
    stockInWarehouse: dto.stockInWarehouse,
    stockInTransit: dto.stockInTransit,
    stockTotalOmsCaliber: dto.stockTotalOmsCaliber,
    approvedProductCount: dto.approvedProductCount,
  }
}

/**
 * OMP 首页汇总（契约 OMP v1.0.30 GET /api/omp/home/summary，WP-10 盘点
 * #2/#3/#4，backend/README §81）：全租户范围单点（scope=ALL_TENANT，
 * OMP 无仓库切换壳），四卡真实数 + 库存两值，口径名随响应下发与 OMS
 * 同名不同义分开命名（可用 SKU = 有可用库存的 SKU 数；在库总数不含在途）。
 */
export interface OmpHomeSummary {
  scope: string
  customerTotal: number
  customerActive: number
  customerPending: number
  customerDisabled: number
  warehouseTotal: number
  warehouseEnabled: number
  zoneTotal: number
  zoneEnabled: number
  locationTotal: number
  locationEnabled: number
  pendingReviewProductCount: number
  employeeTotal: number
  employeeEnabled: number
  availableSkuCount: number
  availableSkuCaliber: string
  stockInWarehouseTotal: number
  stockInWarehouseCaliber: string
}

export async function getOmpHomeSummary(client: ApiClient): Promise<OmpHomeSummary> {
  return client.get<OmpHomeSummary>('/api/omp/home/summary')
}

/**
 * WMS 首页汇总（契约 WMS v1.0.22 GET /api/wms/home/summary?warehouseId=，
 * WP-10 盘点 #2/#3/#5，backend/README §81）：当前仓库范围
 * （scope=WAREHOUSE），库存两值（口径名随响应）+ 五队列真实计数，
 * 队列状态集合后端单点定义。
 */
export interface WmsHomeSummary {
  scope: string
  warehouseId: number
  availableSkuCount: number
  availableSkuCaliber: string
  stockInWarehouseTotal: number
  stockInWarehouseCaliber: string
  pendingReceivingCount: number
  pendingPutawayCount: number
  pendingOutboundCount: number
  pendingInterceptionCount: number
  pendingRelabelCount: number
}

export async function getWmsHomeSummary(
  client: ApiClient,
  warehouseId: number,
): Promise<WmsHomeSummary> {
  return client.get<WmsHomeSummary>('/api/wms/home/summary', { warehouseId })
}

/**
 * 三端首页自定义区间单量/费用（D0016，WP-10 盘点 #6/#7，backend/README
 * §82；契约 OMP v1.0.31 / OMS v1.0.28 / WMS v1.0.23）：区间可自定义、
 * 默认近 7 日，出/入库双值按创建时间，当前服务端日期归日，逐仓保留
 * 仓库时区与当地时间；费用逐币种单列不折算，默认已产生，后台保留
 * 已结算（已出账）口径可切换。人效卡按裁定本期不做。
 */
export type HomeFeeCaliber = 'INCURRED' | 'SETTLED'

export interface HomeRangeQuery {
  from?: string
  to?: string
  feeCaliber?: HomeFeeCaliber
}

export interface HomeRangeFeeByCurrency {
  currency: string
  /** 金额规范化字符串（后端 BigDecimal JSON number 在此收口） */
  amount: string
  documentCount: number
}

export interface HomeRangeWarehouseBreakdown {
  warehouseId: number
  warehouseTimezone: string
  inboundOrderCount: number
  outboundOrderCount: number
  rangeStartWarehouseLocalTime: string
  rangeEndWarehouseLocalTime: string
  latestOrderCreatedAtWarehouseLocalTime: string | null
}

export interface HomeRangeSummary {
  scope: 'ALL_TENANT' | 'WAREHOUSE' | 'CUSTOMER'
  warehouseId: number | null
  customerId: number | null
  from: string
  to: string
  serverTimezone: string
  dayAttribution: 'SERVER_DATE'
  inboundOrderCount: number
  outboundOrderCount: number
  feeCaliber: HomeFeeCaliber
  feeCaliberLabel: string
  feesByCurrency: HomeRangeFeeByCurrency[]
  warehouseBreakdowns: HomeRangeWarehouseBreakdown[]
}

interface HomeRangeSummaryDto extends Omit<HomeRangeSummary, 'feesByCurrency'> {
  feesByCurrency: Array<{
    currency: string
    amount: number | string
    documentCount: number
  }>
}

function homeRangeFromDto(dto: HomeRangeSummaryDto): HomeRangeSummary {
  return {
    ...dto,
    feesByCurrency: dto.feesByCurrency.map((row) => ({
      currency: row.currency,
      amount: amountString(row.amount),
      documentCount: row.documentCount,
    })),
  }
}

export async function getOmpHomeRange(
  client: ApiClient,
  query: HomeRangeQuery = {},
): Promise<HomeRangeSummary> {
  return homeRangeFromDto(
    await client.get<HomeRangeSummaryDto>('/api/omp/home/range', { ...query }),
  )
}

export async function getOmsHomeRange(
  client: ApiClient,
  account: string,
  query: HomeRangeQuery = {},
): Promise<HomeRangeSummary> {
  return homeRangeFromDto(
    await client.get<HomeRangeSummaryDto>('/api/oms/home/range', { account, ...query }),
  )
}

export async function getWmsHomeRange(
  client: ApiClient,
  warehouseId: number,
  query: HomeRangeQuery = {},
): Promise<HomeRangeSummary> {
  return homeRangeFromDto(
    await client.get<HomeRangeSummaryDto>('/api/wms/home/range', { warehouseId, ...query }),
  )
}

/**
 * B5 看板字段目录三面（D0017 / P0017 规格 §9.2，backend/README §91；
 * 契约 OMP v1.0.36 / OMS v1.0.31 / WMS v1.0.24）：字段目录全量备齐
 * 按适用端过滤、前端按 key 一一映射；勾选配置按归属保存（OMS 客户
 * 账号 / OMP 租户 / WMS 仓库）；取值显式 keys 优先、未给按保存配置
 * 可见项。逐币种金额在此收口为规范化字符串；人效 NOT_COLLECTED
 * value=null 明示。类型真源在 dashboard.ts（mock 同语义）。
 */
import type {
  DashboardConfig,
  DashboardConfigItem,
  DashboardFieldCatalog,
  DashboardValues,
} from './dashboard'

export interface DashboardValuesQuery {
  from?: string
  to?: string
  keys?: string[]
}

interface DashboardValuesDto extends Omit<DashboardValues, 'values'> {
  values: Array<
    Omit<DashboardValues['values'][number], 'valuesByCurrency'> & {
      valuesByCurrency: Array<{
        currency: string
        amount: number | string
        documentCount: number
      }> | null
    }
  >
}

function dashboardValuesFromDto(dto: DashboardValuesDto): DashboardValues {
  return {
    ...dto,
    values: dto.values.map((row) => ({
      ...row,
      valuesByCurrency: row.valuesByCurrency
        ? row.valuesByCurrency.map((r) => ({
            currency: r.currency,
            amount: amountString(r.amount),
            documentCount: r.documentCount,
          }))
        : null,
    })),
  }
}

function dashboardValuesQuery(query: DashboardValuesQuery): Record<string, QueryValue> {
  const out: Record<string, QueryValue> = {}
  if (query.from) out.from = query.from
  if (query.to) out.to = query.to
  if (query.keys?.length) out.keys = query.keys.join(',')
  return out
}

export async function getOmpDashboardFields(client: ApiClient): Promise<DashboardFieldCatalog> {
  return client.get<DashboardFieldCatalog>('/api/omp/dashboard/fields')
}
export async function getOmpDashboardConfig(client: ApiClient): Promise<DashboardConfig> {
  return client.get<DashboardConfig>('/api/omp/dashboard/config')
}
export async function saveOmpDashboardConfig(
  client: ApiClient,
  items: DashboardConfigItem[],
): Promise<DashboardConfig> {
  return client.put<DashboardConfig>('/api/omp/dashboard/config', { items })
}
export async function getOmpDashboardValues(
  client: ApiClient,
  query: DashboardValuesQuery = {},
): Promise<DashboardValues> {
  return dashboardValuesFromDto(
    await client.get<DashboardValuesDto>('/api/omp/dashboard/values', dashboardValuesQuery(query)),
  )
}

export async function getOmsDashboardFields(
  client: ApiClient,
  account: string,
): Promise<DashboardFieldCatalog> {
  return client.get<DashboardFieldCatalog>('/api/oms/dashboard/fields', { account })
}
export async function getOmsDashboardConfig(
  client: ApiClient,
  account: string,
): Promise<DashboardConfig> {
  return client.get<DashboardConfig>('/api/oms/dashboard/config', { account })
}
export async function saveOmsDashboardConfig(
  client: ApiClient,
  account: string,
  items: DashboardConfigItem[],
): Promise<DashboardConfig> {
  return client.put<DashboardConfig>('/api/oms/dashboard/config', { items }, { account })
}
export async function getOmsDashboardValues(
  client: ApiClient,
  account: string,
  query: DashboardValuesQuery = {},
): Promise<DashboardValues> {
  return dashboardValuesFromDto(
    await client.get<DashboardValuesDto>('/api/oms/dashboard/values', {
      account,
      ...dashboardValuesQuery(query),
    }),
  )
}

export async function getWmsDashboardFields(
  client: ApiClient,
  warehouseId: number,
): Promise<DashboardFieldCatalog> {
  return client.get<DashboardFieldCatalog>('/api/wms/dashboard/fields', { warehouseId })
}
export async function getWmsDashboardConfig(
  client: ApiClient,
  warehouseId: number,
): Promise<DashboardConfig> {
  return client.get<DashboardConfig>('/api/wms/dashboard/config', { warehouseId })
}
export async function saveWmsDashboardConfig(
  client: ApiClient,
  warehouseId: number,
  items: DashboardConfigItem[],
): Promise<DashboardConfig> {
  return client.put<DashboardConfig>('/api/wms/dashboard/config', { items }, { warehouseId })
}
export async function getWmsDashboardValues(
  client: ApiClient,
  warehouseId: number,
  query: DashboardValuesQuery = {},
): Promise<DashboardValues> {
  return dashboardValuesFromDto(
    await client.get<DashboardValuesDto>('/api/wms/dashboard/values', {
      warehouseId,
      ...dashboardValuesQuery(query),
    }),
  )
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
   * waveId 数值、无代码字段；WMS 队列/列表/详情与 OMS 列表/详情视图在行级回
   * waveCode（波次单号 docNo，未入波次为 null），映射以本字段为准，不再以
   * String(waveId) 冒充。无视图的调用方（建单 / 提交响应只回实体）不传 →
   * null，页面呈现「未入波次」口径，不回落数值。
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
    routingCarrier: dto.routingCarrier ?? null,
    routingZone: dto.routingZone ?? null,
    routingTrace: dto.routingTrace ?? null,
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
  /** 预计到达日期（yyyy-MM-dd，服务端落库三端同源，契约 OMS v1.0.32；未申报 null） */
  expectedArrivalDate: string | null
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
 * 呈现为 0，收货录入等行级动作仍走本地口径（本轮只接列表数据源）；箱唛单头无此
 * 字段置空串；预计到达为服务端字段（OMS v1.0.32）同源回读、未申报 null 置空串；
 * preCharge 名单快照不在列表口径内，置 false。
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
    expectedArrivalDate: dto.expectedArrivalDate ?? '',
    status: INBOUND_STATUS_FROM_API[dto.status] ?? dto.status.toLowerCase(),
    lines: [],
    createdAtIso: dto.createdAt ?? '',
    preCharge: false,
    loadingType: dto.loadingType,
    // 单头阻塞原因原文透传（新品维护门等拦截留痕，页面映射呈现不改写）
    blockedReason: dto.blockedReason,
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
 * 与异常队列的 OPEN-only 口径不同；映射入页面状态见 outboundExceptionFromDto，盘点 A18） */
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

/**
 * 详情异常行 → 页面记录（盘点 A18，销 §16.8 缺口登记②「exceptions[] 未映射进
 * 页面状态」）：id 优先单号 docNo、缺省回落数值 id 字符串；status 与后端枚举
 * OPEN/RESOLVED/CANCELLED 同集，未知值如实回落 OPEN 不丢行（异常必有落点）；
 * outboundCode/customerCode 由所属订单上下文补（DTO 本身无此两字段）。
 */
export function outboundExceptionFromDto(
  dto: OutboundExceptionDto,
  ctx: { outboundCode: string; customerCode: string },
): OutboundExceptionRecord {
  return {
    id: dto.docNo ?? String(dto.id),
    outboundCode: ctx.outboundCode,
    customerCode: ctx.customerCode,
    type: dto.type,
    reason: dto.reason,
    status: dto.status === 'RESOLVED' || dto.status === 'CANCELLED' ? dto.status : 'OPEN',
    omsVisible: dto.omsVisible,
    createdAtIso: dto.createdAt ?? '',
  }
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
  // 异常记录映射入页面状态（盘点 A18）：含已出清全量，与异常队列 OPEN-only 不同口径
  record.exceptions = dto.exceptions.map((e) =>
    outboundExceptionFromDto(e, { outboundCode: record.code, customerCode: ctx.customerCode }),
  )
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

/**
 * 按行收货（契约 WMS v1.0.30，深挖二十二轮接线）：POST
 * /api/wms/inbound-orders/receive，qty 为**增量**（非累计），仅
 * SUBMITTED/RECEIVING、qty>0、lines 非空；超收双闸（仓库开关 + 本参
 * confirmOverReceipt 二次确认）服务端复检，新品门回
 * NEW_PRODUCT_MAINTENANCE_REQUIRED。无幂等键——页面 submitting 守卫防双发。
 * receive-box / topup 不在本包。
 */
export interface ReceiveWmsInboundOrderPayload {
  orderId: number
  lines: { lineId: number; qty: number }[]
  confirmOverReceipt: boolean
}

export function receiveWmsInboundOrder(
  client: ApiClient,
  payload: ReceiveWmsInboundOrderPayload,
): Promise<InboundOrderDto> {
  return client.post<InboundOrderDto>('/api/wms/inbound-orders/receive', payload)
}

/**
 * 结束收货（契约 WMS v1.0.30）：POST /api/wms/inbound-orders/{id}/
 * finish-receiving，**无业务 body**（客户端边界统一 '{}'，既有口径）；仅
 * RECEIVING，生成差异/上架单并转 RECEIVED。
 */
export function finishWmsInboundReceiving(client: ApiClient, id: number): Promise<InboundOrderDto> {
  return client.post<InboundOrderDto>(`/api/wms/inbound-orders/${id}/finish-receiving`)
}

export function inboundLineFromDto(
  dto: InboundLineDto,
  skuByProductId?: ReadonlyMap<number, string>,
): InboundLine {
  return {
    // 行 id/productId 透传（深挖二十二轮：receive 按 lineId 增量提交寻址，
    // 此前丢弃 DTO id 致收货写端点无从接线；照 PutawayLine 先例）
    id: dto.id,
    productId: dto.productId,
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
// WMS 异常件处理（契约 WMS v1.0.7，后端 backend/README §25.4 接线口径；
// v1.0.17 异常件处置数据驱动化，backend/README §56）
// 队列 GET /api/wms/exception-parcels（warehouseId 必填，type/status 可筛，
// status 缺省 OPEN）；登记 POST 同路径；详情 GET /{id}（单据 + 留痕）；
// 动作 POST /{id}/move-to-abnormal-zone | convert-to-claim |
// confirm-disposition | request-destruction | approve-destruction |
// reject-destruction。处理动作只作用于现场登记异常件（source=SITE_PARCEL），
// 认领单/差异在队列中只读汇集。错误口径：无去向/参数问题 400
// VALIDATION_FAILED、状态不许 400 ILLEGAL_STATE_TRANSITION、销毁未确认 400
// DESTRUCTION_APPROVAL_REQUIRED，message 明示文案由页面错误区直显。
// v1.0.17：确认处置入参 disposition（写死枚举）废止，改 dispositionCode
// （处置状态配置集 EXCEPTION_PARCEL 面代码）+ 新增 destination（状态
// destinationRequired 时必填、填了即留痕）；回读 disposition 改为
// dispositionCode + dispositionDestination。队列行字段名曾与契约 schema
// 不一致（后端 QueueItem record 组件名为 disposition），Backend 已对齐
// 为 dispositionCode（backend/README §57，契约 WMS v1.0.17 不变），映射层
// 单读 dispositionCode、旧名不再消费。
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
  /** 关闭去向 = 处置状态配置集代码（契约 v1.0.17 schema 名 dispositionCode） */
  dispositionCode?: string | null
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
  /** 关闭去向 = 处置状态配置集代码（v1.0.17 由 disposition 枚举改名数据化） */
  dispositionCode: string | null
  /** 处置去向留痕（confirm 时 destination 填了即录） */
  dispositionDestination: string | null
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

/**
 * 确认异常处置并关闭（数据驱动，契约 v1.0.17）：dispositionCode 按配置集
 * EXCEPTION_PARCEL 面解析执行落点动作；destination 在状态
 * destinationRequired 时必填（缺失 400 原文）、填了即留痕回读
 * dispositionDestination；DISPOSE 动作在此入口 400 指向 request-destruction。
 */
export function confirmWmsExceptionParcelDisposition(
  client: ApiClient,
  id: number,
  payload: {
    dispositionCode: string
    defectiveLocationId?: number | null
    destination?: string | null
    remark?: string | null
  },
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
    dispositionCode: dto.dispositionCode ?? null,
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
    dispositionCode: dto.dispositionCode ?? null,
    dispositionDestination: dto.dispositionDestination ?? null,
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

/** OMP 全局库存·箱库存（OMP-12.2，盘点 A19，契约 OMP v1.0.35）：与 WMS 同源只读 */
export function listOmpBoxInventory(
  client: ApiClient,
  query: StockQuery,
): Promise<BoxInventoryDto[]> {
  return client.get<BoxInventoryDto[]>('/api/omp/inventory/boxes', { ...query })
}

/** 与后端 Inventory 账本行逐字对齐（退货库存面只回 quality=DEFECTIVE 行） */
export interface ReturnStockDto {
  id: number
  customerId: number
  warehouseId: number
  productId: number
  locationId: number
  batchNo: string
  expiryDate: string | null
  quality: 'POSITIVE' | 'DEFECTIVE'
  qtyTotal: number
  qtyAvailable: number
  qtyLocked: number
}

/** OMP 全局库存·退货库存（OMP-12.3，盘点 A19）：次品行尚有存量，与汇总 defective* 同源 */
export function listOmpReturnStock(
  client: ApiClient,
  query: StockQuery,
): Promise<ReturnStockDto[]> {
  return client.get<ReturnStockDto[]>('/api/omp/inventory/returns', { ...query })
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
// OMP 认领读面（盘点 A25，契约 OMP v1.0.38，后端 backend/README §95）：
// 租户维度监管列表（status/customerId/warehouseId/keyword 可选筛选、id 降序、
// page 0 起 size 1~200 服务端分页、只回单头）+ 详情（单头全字段含暂存落点/
// 失效日期；不存在或跨租户 404 不泄露存在性）。只读监管，认领/转单作业在
// WMS/OMS。
// ---------------------------------------------------------------------------

/** 与后端 ClaimOrder 实体逐字对齐（状态/操作类型为枚举名，可空字段后端可为 null） */
export interface ClaimOrderDto {
  id: number
  tenantId?: number
  docNo: string
  warehouseId: number
  trackingNo: string
  operationType: string
  customerId: number | null
  stagingLocationId: number | null
  remark: string | null
  imageUrls: string[]
  expiryDate: string
  status: string
  abnormalLocationId: number | null
  expiredAt: string | null
  convertedDocNo: string | null
  createdAt?: string
  updatedAt?: string
}

/** OMP 认领单列表查询（status 为后端 Status 枚举名） */
export interface OmpClaimListQuery {
  status?: string
  customerId?: number
  warehouseId?: number
  /** 单号或跟踪号子串（大小写不敏感） */
  keyword?: string
  /** 0 起 */
  page?: number
  /** 1~200 */
  size?: number
}

export function listOmpClaims(
  client: ApiClient,
  query: OmpClaimListQuery = {},
): Promise<PageDto<ClaimOrderDto>> {
  return client.get<PageDto<ClaimOrderDto>>('/api/omp/claims', { ...query })
}

export function getOmpClaim(client: ApiClient, id: number): Promise<ClaimOrderDto> {
  return client.get<ClaimOrderDto>(`/api/omp/claims/${id}`)
}

const CLAIM_STATUS_FROM_API: Record<string, ClaimRecord['status']> = {
  PENDING_CLAIM: 'pending',
  CLAIMED: 'claimed',
  CONVERTED: 'converted',
  EXPIRED: 'expired',
}

/**
 * DTO → 页面记录：客户/仓库代码经目录回填，未命中如实呈现数值 ID；
 * 未认领客户 customerId null 显式保留 null；暂存/异常库位无 OMP 库位目录，
 * 以数值 ID 呈现（异常区落点标注），不臆造库位代码。
 */
export function claimFromDto(
  dto: ClaimOrderDto,
  ctx: {
    customerCodeById?: ReadonlyMap<number, string>
    warehouseCodeById?: ReadonlyMap<number, string>
    locationCodeById?: ReadonlyMap<number, string>
  } = {},
): ClaimRecord {
  return {
    id: dto.id,
    code: dto.docNo,
    trackingNo: dto.trackingNo,
    opType: dto.operationType === 'UNPACK_COUNT' ? '拆包清点' : '直接创建',
    customerCode:
      dto.customerId === null
        ? null
        : (ctx.customerCodeById?.get(dto.customerId) ?? String(dto.customerId)),
    expiryDate: dto.expiryDate,
    stagingLocationCode:
      dto.stagingLocationId === null
        ? '—'
        : (ctx.locationCodeById?.get(dto.stagingLocationId) ?? `库位ID:${dto.stagingLocationId}`),
    status: CLAIM_STATUS_FROM_API[dto.status] ?? 'pending',
    createdDate: (dto.createdAt ?? '').slice(0, 10),
    remark: dto.remark ?? '',
    imageCount: dto.imageUrls?.length ?? 0,
    warehouseCode: ctx.warehouseCodeById?.get(dto.warehouseId) ?? String(dto.warehouseId),
    convertedDocNo: dto.convertedDocNo,
    abnormalLocationCode:
      dto.abnormalLocationId === null
        ? null
        : (ctx.locationCodeById?.get(dto.abnormalLocationId) ??
          `异常区库位ID:${dto.abnormalLocationId}`),
    expiredAtIso: dto.expiredAt,
    imageUrls: dto.imageUrls ?? [],
  }
}

/**
 * OMS 认领面（深挖十一轮，契约 OMS 既有面此前未消费——认领页此前纯
 * mock、认领假成功）：本客户认领单列表 + 认领无主件（customerId 与
 * 令牌不一致后端 403、他人件口径见契约）。
 */
export function listOmsClaims(client: ApiClient, customerId: number): Promise<ClaimOrderDto[]> {
  return client.get<ClaimOrderDto[]>('/api/oms/inbound-orders/claims', { customerId })
}

export function claimOmsClaim(
  client: ApiClient,
  claimId: number,
  customerId: number,
  account: string,
): Promise<ClaimOrderDto> {
  return client.post<ClaimOrderDto>(`/api/oms/inbound-orders/claims/${claimId}/claim`, undefined, {
    customerId,
    account,
  })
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
  /** backend §139 目录尺寸重量（BigDecimal；未维护回 null 不造数） */
  lengthCm: number | string | null
  widthCm: number | string | null
  heightCm: number | string | null
  weightKg: number | string | null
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

/**
 * 深挖九轮：仓库管理页 real 接线（此前该页 real 模式仍纯 mock 假保存，
 * 契约既有端点未消费）。载荷与后端 Create/UpdateWarehouseRequest 逐字对齐；
 * type 后端一期固定 SELF_OPERATED（创建面不下发，呈现映射自营仓）。
 */
export interface WarehouseCreateInput {
  code: string
  name: string
  currency: string
  timezone: string
  address?: string
}

export interface WarehouseUpdateInput {
  code?: string
  name?: string
  currency?: string
  timezone?: string
  address?: string
  enabled?: boolean
}

export function createOmpWarehouse(
  client: ApiClient,
  input: WarehouseCreateInput,
): Promise<WarehouseDto> {
  return client.post<WarehouseDto>('/api/omp/warehouses', input)
}

export function updateOmpWarehouse(
  client: ApiClient,
  id: number,
  input: WarehouseUpdateInput,
): Promise<WarehouseDto> {
  return client.put<WarehouseDto>(`/api/omp/warehouses/${id}`, input)
}

/** 与后端 Zone 实体逐字对齐（GET /api/omp/warehouses/{id}/zones） */
export interface WarehouseZoneDto {
  id: number
  warehouseId: number
  code: string
  type: string
  enabled: boolean
  systemVirtual: boolean
}

export function listOmpWarehouseZones(
  client: ApiClient,
  warehouseId: number,
): Promise<WarehouseZoneDto[]> {
  return client.get<WarehouseZoneDto[]>(`/api/omp/warehouses/${warehouseId}/zones`)
}

/** 与后端 Location 实体逐字对齐（GET /api/omp/zones/{zoneId}/locations） */
export interface ZoneLocationDto {
  id: number
  zoneId: number
  code: string
  enabled: boolean
  systemVirtual: boolean
}

export function listOmpZoneLocations(
  client: ApiClient,
  zoneId: number,
): Promise<ZoneLocationDto[]> {
  return client.get<ZoneLocationDto[]>(`/api/omp/zones/${zoneId}/locations`)
}

/**
 * 库区/库位写面（深挖十一轮，契约 OMP 既有面此前未消费）：
 * 新建库区 type 为后端 ZoneType 枚举名（POSITIVE/DEFECTIVE，省略后端
 * 明示拒绝）；新建库位 systemVirtual 一期业务面恒 false（系统虚拟位
 * 只由系统流程写入）；删除系统虚拟区/位后端回 SYSTEM_OBJECT_PROTECTED。
 */
export function createOmpWarehouseZone(
  client: ApiClient,
  warehouseId: number,
  input: { code: string; type: 'POSITIVE' | 'DEFECTIVE' },
): Promise<WarehouseZoneDto> {
  return client.post<WarehouseZoneDto>(`/api/omp/warehouses/${warehouseId}/zones`, input)
}

export function createOmpZoneLocation(
  client: ApiClient,
  zoneId: number,
  input: { code: string; systemVirtual: boolean },
): Promise<ZoneLocationDto> {
  return client.post<ZoneLocationDto>(`/api/omp/zones/${zoneId}/locations`, input)
}

export function deleteOmpZone(client: ApiClient, zoneId: number): Promise<void> {
  return client.del<void>(`/api/omp/zones/${zoneId}`)
}

export function deleteOmpLocation(client: ApiClient, locationId: number): Promise<void> {
  return client.del<void>(`/api/omp/locations/${locationId}`)
}

/** DTO → 页面记录：type 枚举呈现、timezone→timeZone、空地址防御空串 */
export function warehouseRecordFromDto(dto: WarehouseDto): WarehouseRecord & { id: number } {
  return {
    id: dto.id,
    code: dto.code,
    name: dto.name,
    type: dto.type === 'AGENT' || dto.type === '代理仓' ? '代理仓' : '自营仓',
    currency: dto.currency,
    timeZone: dto.timezone,
    address: dto.address ?? '',
    enabled: dto.enabled,
  }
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

// ---------------------------------------------------------------------------
// 移库（D-49-01 修复 2026-12-12；契约 WMS 移库两段式，内核 TC-WP03-006/007）：
// POST /api/wms/inventory/transfers {fromInventoryId*, toLocationId*, qty*,
// docNo?} 创建即离源行进 IN_TRANSIT；POST /{id}/complete 落目标库位行、
// 质量由目标库区类型定死。backend §142（契约 WMS v1.0.29）新增按仓
// 列表 GET ?warehouseId=&status=（IN_TRANSIT/COMPLETED，id 降序）——
// 在途单可经台账找回完成，不再只靠同次操作保留 id。backend §143
// （契约 WMS v1.0.30）新增 POST /{id}/cancel（在途量全量退回源行、
// 终态 CANCELLED，盘点冻结期间拒绝）与 olderThanHours 在途滞留筛选。
// ---------------------------------------------------------------------------

/** 与后端 TransferOrder 实体逐字对齐（batchNo 为 LocalDate 串） */
export interface TransferOrderDto {
  id: number
  tenantId?: number
  fromInventoryId: number
  toLocationId: number
  customerId: number
  warehouseId: number
  productId: number
  batchNo: string | null
  expiryDate: string | null
  fromQuality: string
  toQuality: string
  qty: number
  status: string
  docNo: string | null
  createdAt?: string
}

export interface TransferCreatePayload {
  fromInventoryId: number
  toLocationId: number
  qty: number
  docNo?: string | null
}

/** 新建移库（创建即执行第一段：源行扣出、进在途）→ 移库单（IN_TRANSIT） */
export function createWmsTransfer(
  client: ApiClient,
  payload: TransferCreatePayload,
): Promise<TransferOrderDto> {
  return client.post<TransferOrderDto>('/api/wms/inventory/transfers', payload)
}

/** 完成移库（第二段：落目标库位行）→ 移库单（COMPLETED）；非在途回 400 原文 */
export function completeWmsTransfer(client: ApiClient, id: number): Promise<TransferOrderDto> {
  return client.post<TransferOrderDto>(`/api/wms/inventory/transfers/${id}/complete`)
}

/** 取消移库（backend §143 / WMS v1.0.30：在途量全量退回源行、终态 CANCELLED；终态再取消/盘点冻结回 400 原文） */
export function cancelWmsTransfer(client: ApiClient, id: number): Promise<TransferOrderDto> {
  return client.post<TransferOrderDto>(`/api/wms/inventory/transfers/${id}/cancel`)
}

/** 移库单按仓列表（backend §142 / WMS v1.0.29；在途出清找回路径，id 降序；§143 status 扩 CANCELLED、olderThanHours 在途滞留筛选） */
export function listWmsTransfers(
  client: ApiClient,
  warehouseId: number,
  status?: 'IN_TRANSIT' | 'COMPLETED' | 'CANCELLED',
  olderThanHours?: number,
): Promise<TransferOrderDto[]> {
  return client.get<TransferOrderDto[]>('/api/wms/inventory/transfers', {
    warehouseId,
    ...(status ? { status } : {}),
    ...(olderThanHours !== undefined ? { olderThanHours } : {}),
  })
}

export function transferOrderFromDto(
  dto: TransferOrderDto,
  ctx: {
    customerCodeById?: ReadonlyMap<number, string>
    skuByProductId?: ReadonlyMap<number, string>
    locationCodeById?: ReadonlyMap<number, string>
  },
): TransferOrderRecord {
  return {
    id: dto.id,
    docNo: dto.docNo,
    fromInventoryId: dto.fromInventoryId,
    toLocationId: dto.toLocationId,
    toLocationCode: ctx.locationCodeById?.get(dto.toLocationId) ?? String(dto.toLocationId),
    customerCode: ctx.customerCodeById?.get(dto.customerId) ?? String(dto.customerId),
    sku: ctx.skuByProductId?.get(dto.productId) ?? String(dto.productId),
    batchNo: dto.batchNo,
    fromQuality: dto.fromQuality,
    toQuality: dto.toQuality,
    qty: dto.qty,
    status: dto.status,
    createdAt: dto.createdAt ?? null,
  }
}

// ---------------------------------------------------------------------------
// 应收账单（D-49-02 修复 2026-12-12；契约 OMP 账单端点组，WP-09 服务层）：
// GET /api/omp/bills/billable-documents?customerId= 可出账费用单；
// POST /api/omp/bills {customerId*, feeDocIds*} 生成（费用单转已出账，
// 账单号/账期/总额服务端派生——生成日期无契约字段，页面日期面为生成
// 日期内部值口径，规格 §9.1 允许选今日）；GET /api/omp/bills?customerId=
// 账单列表（含未审核）；GET /{id}/documents 账单内费用单；
// POST /{id}/audit|write-off{amount*}|discard|export 审核/核销/废弃/导出
// （导出经任务中心，响应任务记录）。real 模式页面只呈现服务端数据，
// 不回落 MOCK_BILLS 演示数据。
// ---------------------------------------------------------------------------

/** 与后端 Bill 实体逐字对齐（金额为 JSON number，账期为 LocalDate 串） */
export interface BillDto {
  id: number
  tenantId?: number
  docNo: string
  customerId: number
  warehouseId: number | null
  currency: string
  periodStart: string
  periodEnd: string
  totalAmount: number | string
  status: string
  writtenOffAmount: number | string
  /** 账单生成日期（契约 OMP v1.0.29 持久化回读；存量回填 created_at 日期） */
  generateDate?: string | null
  createdAt?: string
}

/** 与后端 FeeDocument 实体对齐（可出账/账单内费用单共用；行明细不在此面） */
export interface FeeDocumentDto {
  id: number
  tenantId?: number
  docNo: string
  sourceType: string
  sourceId: number | null
  sourceDocNo: string | null
  customerId: number
  warehouseId: number | null
  totalAmount: number | string
  status: string
  businessDate: string | null
  currency: string | null
  billId: number | null
  settlementAmount: number | string | null
  adjusted: boolean
  costStatus: string
  costTotalAmount: number | string | null
  createdAt?: string
}

/** 与后端 AsyncTask 实体对齐（账单导出响应；fileContent 为 base64 串） */
export interface BillExportTaskDto {
  id: number
  type: string
  status: string
  failureReason: string | null
  fileName: string | null
}

/** 可出账费用单（已计费未出账；customerId 必填） */
export function listOmpBillableDocuments(
  client: ApiClient,
  customerId: number,
): Promise<FeeDocumentDto[]> {
  return client.get<FeeDocumentDto[]>('/api/omp/bills/billable-documents', { customerId })
}

/**
 * 生成账单（勾选费用单/通用费用记录汇集，生成即转已出账）→ 账单。
 * D0003：genericFeeRecordIds 可与 feeDocIds 混合、也可只含通用费用，
 * 两者至少一项非空由服务层校验（契约 OMP v1.0.24）。
 */
export function generateOmpBill(
  client: ApiClient,
  payload: {
    customerId: number
    feeDocIds?: number[]
    genericFeeRecordIds?: number[]
    /** 账单生成日期（契约 OMP v1.0.29；省略 = 服务端当日，未来日拒绝） */
    generateDate?: string
  },
): Promise<BillDto> {
  return client.post<BillDto>('/api/omp/bills', payload)
}

/** 账单列表（OMP 口径含未审核；customerId 必填） */
export function listOmpBills(client: ApiClient, customerId: number): Promise<BillDto[]> {
  return client.get<BillDto[]>('/api/omp/bills', { customerId })
}

/**
 * OMS 账单列表（深挖二十八轮接线，契约 OMS GET /api/oms/billing/bills）：
 * 仅 OMP 审核后可见、核销状态同步显示；customerId 必填，响应 Bill 实体行。
 */
export function listOmsBills(client: ApiClient, customerId: number): Promise<BillDto[]> {
  return client.get<BillDto[]>('/api/oms/billing/bills', { customerId })
}

/**
 * OMS 确认账单（契约 OMS POST /api/oms/billing/bills/{id}/confirm）：
 * 不可逆；account 查询参数定归属，他客户 id 服务端回 404。
 */
export function confirmOmsBill(client: ApiClient, account: string, id: number): Promise<BillDto> {
  return client.post<BillDto>(`/api/oms/billing/bills/${id}/confirm`, {}, { account })
}

/** 账单内费用单（详情回读汇集单号） */
export function listOmpBillDocuments(client: ApiClient, id: number): Promise<FeeDocumentDto[]> {
  return client.get<FeeDocumentDto[]>(`/api/omp/bills/${id}/documents`)
}

/** 审核账单（审核后 OMS 可见） */
export function auditOmpBill(client: ApiClient, id: number): Promise<BillDto> {
  return client.post<BillDto>(`/api/omp/bills/${id}/audit`)
}

/** 核销账单（可部分核销，超额服务端拦截原文） */
export function writeOffOmpBill(client: ApiClient, id: number, amount: string): Promise<BillDto> {
  return client.post<BillDto>(`/api/omp/bills/${id}/write-off`, { amount: Number(amount) })
}

/** 废弃账单（费用单回滚为未出账） */
export function discardOmpBill(client: ApiClient, id: number): Promise<BillDto> {
  return client.post<BillDto>(`/api/omp/bills/${id}/discard`)
}

/** 导出账单（任务中心异步执行器，响应任务记录） */
export function exportOmpBill(client: ApiClient, id: number): Promise<BillExportTaskDto> {
  return client.post<BillExportTaskDto>(`/api/omp/bills/${id}/export`)
}

function moneyString(value: number | string | null | undefined): string {
  if (value === null || value === undefined) return '0.000000'
  const n = typeof value === 'number' ? value : Number(value)
  return Number.isFinite(n) ? n.toFixed(6) : String(value)
}

export function billFromDto(
  dto: BillDto,
  ctx: {
    customerCodeById?: ReadonlyMap<number, string>
    feeDocNos?: string[]
    genericFeeDocNos?: string[]
  },
): BillRecord {
  return {
    id: dto.id,
    docNo: dto.docNo,
    customerCode: ctx.customerCodeById?.get(dto.customerId) ?? String(dto.customerId),
    currency: dto.currency,
    periodStart: dto.periodStart,
    periodEnd: dto.periodEnd,
    totalAmount: moneyString(dto.totalAmount),
    status: dto.status as BillStatus,
    writtenOffAmount: moneyString(dto.writtenOffAmount),
    feeDocNos: ctx.feeDocNos ?? [],
    genericFeeDocNos: ctx.genericFeeDocNos ?? [],
    // 生成日期为账单业务日期面（mock 同口径落 createdAtIso）；存量无
    // generateDate 时回落服务端 createdAt，不臆造。
    createdAtIso: dto.generateDate ? `${dto.generateDate}T00:00:00.000Z` : (dto.createdAt ?? ''),
  }
}

/**
 * 可出账费用单 → 页面行形状（只填生成面呈现字段：单号/业务日期/结算金额；
 * 行明细与成本面不在账单页呈现，空置不臆造）。
 */
export function billableDocumentFromDto(
  dto: FeeDocumentDto,
  ctx: { customerCodeById?: ReadonlyMap<number, string> },
): FeeDocumentRecord {
  return {
    id: dto.id,
    docNo: dto.docNo,
    sourceType: dto.sourceType as FeeDocumentRecord['sourceType'],
    sourceDocNo: dto.sourceDocNo ?? '',
    customerCode: ctx.customerCodeById?.get(dto.customerId) ?? String(dto.customerId),
    warehouseCode: dto.warehouseId === null ? '' : String(dto.warehouseId),
    businessDate: dto.businessDate ?? '',
    currency: dto.currency ?? '',
    status: dto.status as FeeDocumentStatus,
    planCode: null,
    settlementAmount: dto.settlementAmount === null ? null : moneyString(dto.settlementAmount),
    adjusted: dto.adjusted,
    costStatus: dto.costStatus as FeeDocumentRecord['costStatus'],
    costTotalAmount: dto.costTotalAmount === null ? null : moneyString(dto.costTotalAmount),
    costNote: null,
    billDocNo: null,
    lines: [],
    createdAtIso: dto.createdAt ?? '',
  }
}

// ---------------------------------------------------------------------------
// 通用费用记录（D0003，契约 OMP v1.0.24 新增 6 操作，backend/README §73）：
// POST /api/omp/generic-fee-records 创建补入费用（只记账不扣款，权限
// OMP-10.1.7）；GET 列表（customerId 必填、status 可选含已作废，权限
// OMP-10.1.1）；GET /{id} 详情；POST /{id}/void 作废（仅未出账终态、
// 无 DELETE 面，权限 OMP-10.1.7 或 OMP-10.1.5）；账单面
// GET /api/omp/bills/billable-generic-fee-records 可出账候选、
// GET /api/omp/bills/{id}/generic-fee-records 账单内含记录。
// ---------------------------------------------------------------------------

/** 与契约 GenericFeeRecordView 逐字对齐（金额为 JSON number） */
export interface GenericFeeRecordDto {
  id: number
  docNo: string
  customerId: number
  amount: number | string
  currency: string
  remark: string | null
  relatedDocType: string | null
  relatedDocNo: string | null
  businessDate: string
  status: string
  billId: number | null
  createdBy: string | null
  createdAt: string
  updatedAt: string
  voidedBy: string | null
  voidedAt: string | null
  voidReason: string | null
}

export interface CreateGenericFeeRecordPayload {
  customerId: number
  /** 非零可负；服务端行级四舍五入 4 位 */
  amount: number
  currency: string
  remark?: string | null
  relatedDocType?: GenericFeeRelatedDocType | null
  relatedDocNo?: string | null
  /** 省略 = 记账当日 */
  businessDate?: string | null
}

/** 创建通用费用记录（只记账不扣款）→ 记录 */
export function createOmpGenericFeeRecord(
  client: ApiClient,
  payload: CreateGenericFeeRecordPayload,
): Promise<GenericFeeRecordDto> {
  return client.post<GenericFeeRecordDto>('/api/omp/generic-fee-records', payload)
}

/** 通用费用记录列表（customerId 必填、status 可选含已作废） */
export function listOmpGenericFeeRecords(
  client: ApiClient,
  customerId: number,
  status?: GenericFeeRecordStatus,
): Promise<GenericFeeRecordDto[]> {
  return client.get<GenericFeeRecordDto[]>('/api/omp/generic-fee-records', {
    customerId,
    ...(status ? { status } : {}),
  })
}

/** 通用费用记录详情 */
export function getOmpGenericFeeRecord(
  client: ApiClient,
  id: number,
): Promise<GenericFeeRecordDto> {
  return client.get<GenericFeeRecordDto>(`/api/omp/generic-fee-records/${id}`)
}

/** 作废通用费用记录（仅未出账、终态不物理删除；reason 入审计） */
export function voidOmpGenericFeeRecord(
  client: ApiClient,
  id: number,
  reason?: string | null,
): Promise<GenericFeeRecordDto> {
  return client.post<GenericFeeRecordDto>(`/api/omp/generic-fee-records/${id}/void`, {
    reason: reason ?? null,
  })
}

/** OMS 本客户通用费用明细（盘点 A21，契约 OMS v1.0.30）：账号定归属，未作废记录 */
export function listOmsGenericFeeRecords(
  client: ApiClient,
  account: string,
): Promise<GenericFeeRecordDto[]> {
  return client.get<GenericFeeRecordDto[]>('/api/oms/billing/generic-fee-records', { account })
}

/** 可出账通用费用记录（客户名下未出账；账单汇集勾选面） */
export function listOmpBillableGenericFeeRecords(
  client: ApiClient,
  customerId: number,
): Promise<GenericFeeRecordDto[]> {
  return client.get<GenericFeeRecordDto[]>('/api/omp/bills/billable-generic-fee-records', {
    customerId,
  })
}

/** 账单内含通用费用记录（详情回读） */
export function listOmpBillGenericFeeRecords(
  client: ApiClient,
  id: number,
): Promise<GenericFeeRecordDto[]> {
  return client.get<GenericFeeRecordDto[]>(`/api/omp/bills/${id}/generic-fee-records`)
}

/** 通用费用记录 DTO → 页面行形状（客户代码/账单号经目录回填，缺失不臆造） */
export function genericFeeRecordFromDto(
  dto: GenericFeeRecordDto,
  ctx: {
    customerCodeById?: ReadonlyMap<number, string>
    billDocNoById?: ReadonlyMap<number, string>
  },
): GenericFeeRecord {
  return {
    id: dto.id,
    docNo: dto.docNo,
    customerCode: ctx.customerCodeById?.get(dto.customerId) ?? String(dto.customerId),
    amount: moneyString(dto.amount),
    currency: dto.currency,
    remark: dto.remark,
    relatedDocType: (dto.relatedDocType as GenericFeeRelatedDocType | null) ?? null,
    relatedDocNo: dto.relatedDocNo,
    businessDate: dto.businessDate,
    status: dto.status as GenericFeeRecordStatus,
    billDocNo:
      dto.billId === null ? null : (ctx.billDocNoById?.get(dto.billId) ?? String(dto.billId)),
    createdBy: dto.createdBy,
    createdAtIso: dto.createdAt,
    voidedBy: dto.voidedBy,
    voidedAtIso: dto.voidedAt,
    voidReason: dto.voidReason,
  }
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

export interface StocktakeListQuery {
  /** 仓库必填维度（沿 WMS 仓库隔离口径：他仓单不出现、跨租户空列） */
  warehouseId: number
  /** 状态枚举名（IN_PROGRESS / COMPLETED / CANCELLED） */
  status?: string
  /** 范围枚举名（PRODUCT / LOCATION） */
  scopeType?: string
  customerId?: number
  /** 创建时间窗下界（ISO-8601 UTC，含界） */
  from?: string
  /** 创建时间窗上界（ISO-8601 UTC，含界） */
  to?: string
  /** 0 起页码 */
  page?: number
  /** 每页条数（1~200，非法回 400「分页参数非法」明示） */
  size?: number
}

/**
 * 盘点单列表（盘点单列表端点补面包新增，契约 WMS v1.0.19，后端 §59）：
 * GET /api/wms/inventory/stocktakes——仓库必填维度 + status / scopeType /
 * customerId / 创建时间窗 from/to 可选筛选，id 降序服务端分页回单头集
 * {items, total, page, size}；行明细仍走详情端点。
 */
export function listWmsStocktakes(
  client: ApiClient,
  query: StocktakeListQuery,
): Promise<PageDto<StocktakeOrderDto>> {
  return client.get<PageDto<StocktakeOrderDto>>('/api/wms/inventory/stocktakes', { ...query })
}

// ---------------------------------------------------------------------------
// 盘点发起 / 提交 / 取消（盘点链前端接线包 2026-12-09；契约 WMS v1.0.17，
// 端点自 WP-10 契约轮次即在册，本包补前端接线）：
// POST /api/wms/inventory/stocktakes {customerId*, warehouseId*, scopeType*,
// productId?, locationId?} → StocktakeOrder（IN_PROGRESS，范围内行即时冻结、
// 账面快照落盘点行）；守卫原文（均 400 VALIDATION_FAILED）：按产品盘点
// 必须给 productId / 按库位盘点必须给 locationId / 盘点范围内无库存 /
// 范围内已有进行中的盘点（inventory=<id>）；BV 缺必填回「客户不能为空」等。
// POST /api/wms/inventory/stocktakes/{id}/submit {<inventoryId>: <实盘数>}
// → StocktakeOrder（COMPLETED，差异即时落账：盘亏 STOCKTAKE_LOSS / 盘盈
// STOCKTAKE_GAIN 流水、单据号 ST-<id>；提交即落账，无独立审核 / 过账环节）；
// 全行实盘必填，缺 / 负回 400「缺合法实盘数（inventory=<id>）」；D0002 盘亏
// 超可用量（被锁定占用）回 400「盘亏超过可用库存（部分被锁定占用），请先
// 处理锁定单据（inventory=<id>）」；非进行中回 409 ILLEGAL_STATE_TRANSITION
// 「只有进行中的盘点单可提交，当前状态: <status>」；不存在 404。
// POST /api/wms/inventory/stocktakes/{id}/cancel → StocktakeOrder
// （CANCELLED，解冻不落账）；非进行中回 409「只有进行中的盘点单可取消，
// 当前状态: <status>」；不存在 404。盘点单列表端点后由盘点单列表端点
// 补面包补齐（GET 同路径，契约 WMS v1.0.19，见上方 listWmsStocktakes）。
// ---------------------------------------------------------------------------

export interface StartStocktakePayload {
  customerId: number
  warehouseId: number
  /** 后端 ScopeType 枚举名：PRODUCT 按产品 / LOCATION 按库位 */
  scopeType: string
  productId?: number | null
  locationId?: number | null
}

/** 发起盘点 → 新盘点单（IN_PROGRESS） */
export function startWmsStocktake(
  client: ApiClient,
  payload: StartStocktakePayload,
): Promise<StocktakeOrderDto> {
  return client.post<StocktakeOrderDto>('/api/wms/inventory/stocktakes', payload)
}

/** 提交盘点结果（入参为 inventoryId → 实盘数 映射，全行必填）→ 已完成盘点单 */
export function submitWmsStocktake(
  client: ApiClient,
  id: number,
  countedByInventoryId: Record<number, number>,
): Promise<StocktakeOrderDto> {
  return client.post<StocktakeOrderDto>(
    `/api/wms/inventory/stocktakes/${id}/submit`,
    countedByInventoryId,
  )
}

/** 取消盘点（解冻不落账）→ 已取消盘点单 */
export function cancelWmsStocktake(client: ApiClient, id: number): Promise<StocktakeOrderDto> {
  return client.post<StocktakeOrderDto>(`/api/wms/inventory/stocktakes/${id}/cancel`)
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

/** 盘点单头 DTO → 页面单头记录（客户 / 产品 / 库位经目录回填，未命中如实回落数值 ID） */
export function stocktakeSummaryFromDto(
  order: StocktakeOrderDto,
  ctx: StocktakeDetailMapContext,
): StocktakeSummaryRecord {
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
  }
}

/** 盘点详情 DTO → 页面记录（单头映射与列表同源 + 行级留痕） */
export function stocktakeDetailFromDto(
  dto: StocktakeDetailDto,
  ctx: StocktakeDetailMapContext,
): StocktakeDetailRecord {
  return {
    ...stocktakeSummaryFromDto(dto.order, ctx),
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

/** 与契约 OMS InboundCreate 逐字对齐（loadingType/expectedArrivalDate 可空，省略/ null = 未录入/未申报） */
export interface OmsInboundCreatePayload {
  customerId: number
  warehouseId: number
  arrivalType?: string | null
  loadingType?: 'PALLETIZED' | 'FLOOR_LOADED' | null
  trackingNo?: string | null
  /** 预计到达日期 yyyy-MM-dd（OMS v1.0.32 服务端落库三端同源；null = 未申报） */
  expectedArrivalDate?: string | null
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
// OMS 入库单读面与单据动作（OMS 入库列表/详情接真包 2026-12-09；real 升级小包
// 同日续，契约 OMS v1.0.14）
//
// v1.0.13 时 OMS 入库面只有建单 / 提交 / 取消 / 状态 / 差异 / 认领，客户维度
// 列表、行级详情、差异确认三端点缺失（frontend/README §29 登记），real 模式
// 曾降级为「本页建单回执集合 + 逐单状态回读 + 差异只读」。后端三缺口补面包
// （backend/README §55）落地后三端点齐备，本段全量升级：
// - 列表 GET /api/oms/inbound-orders：客户维度服务端分页——范围由 account
//   归属客户在服务端定死（**不接受自报 customerId 扩权**，与 OMS 出库列表
//   同口径），status / warehouseId / keyword（单号或跟踪号、大小写不敏感
//   子串）/ createdFrom / createdTo（双闭窗，from 晚于 to 回 400）筛选，
//   page 0 起、size 1~200、id 降序，只回单头；
// - 详情 GET /api/oms/inbound-orders/{id}：单头 + 行三量（预报/实收/已上架）
//   + 箱明细 + 差异行，他人单据回 404 NOT_FOUND 不泄露存在性；
// - 差异确认 POST /api/oms/inbound-orders/discrepancies/{id}/confirm：服务层
//   confirmDiscrepancy 口径（PENDING_CONFIRM → CONFIRMED），重复确认回 409
//   ILLEGAL_STATE_TRANSITION 服务层原文，他人差异回 404。
// 页面状态仍以服务端回读为准、不本地推演（详情回读即最新状态真源）。
// ---------------------------------------------------------------------------

/** OMS 入库单列表查询（契约 OMS v1.0.14；status 为后端 Status 枚举名） */
export interface OmsInboundOrderListQuery {
  status?: string
  warehouseId?: number
  keyword?: string
  /** 创建时间窗下界（含），ISO date-time */
  createdFrom?: string
  /** 创建时间窗上界（含），ISO date-time */
  createdTo?: string
  /** 0 起 */
  page?: number
  /** 1~200 */
  size?: number
}

/**
 * OMS 入库单列表（客户维度服务端分页）：范围由 account 归属客户决定，
 * 筛选/分页参数与契约逐项对齐；只回单头（行级数据走详情端点）。
 */
export function listOmsInboundOrders(
  client: ApiClient,
  account: string,
  query: OmsInboundOrderListQuery = {},
): Promise<PageDto<InboundOrderDto>> {
  return client.get<PageDto<InboundOrderDto>>('/api/oms/inbound-orders', { account, ...query })
}

/** 与后端 InboundBox 实体逐字对齐（分箱收货：一箱一行，每箱一张独立上架单） */
export interface InboundBoxDto {
  id: number
  tenantId?: number
  inboundOrderId: number
  boxMarkNo: string
  boxBarcode: string | null
  productId: number
  qty: number
  asBox: boolean
  putawayOrderId: number | null
  createdAt?: string
  updatedAt?: string
}

/** 与后端 InboundOrderCustomerDetail 记录逐字对齐（OMS v1.0.14 行级详情） */
export interface OmsInboundOrderDetailDto {
  order: InboundOrderDto
  lines: InboundLineDto[]
  boxes: InboundBoxDto[]
  discrepancies: InboundDiscrepancyDto[]
}

/** OMS 入库单行级详情（客户维度；他人单据 404 NOT_FOUND 不泄露存在性） */
export function getOmsInboundOrderDetail(
  client: ApiClient,
  account: string,
  id: number,
): Promise<OmsInboundOrderDetailDto> {
  return client.get<OmsInboundOrderDetailDto>(`/api/oms/inbound-orders/${id}`, { account })
}

/**
 * 差异客户确认（PENDING_CONFIRM → CONFIRMED，回确认后差异实体）；
 * 重复确认回 409 ILLEGAL_STATE_TRANSITION 服务层原文，他人差异回 404。
 */
export function confirmOmsInboundDiscrepancy(
  client: ApiClient,
  account: string,
  discrepancyId: number,
): Promise<InboundDiscrepancyDto> {
  return client.post<InboundDiscrepancyDto>(
    `/api/oms/inbound-orders/discrepancies/${discrepancyId}/confirm`,
    {},
    { account },
  )
}

/** 箱明细 DTO → 页面记录：SKU 经产品目录回填，未命中如实呈现数值 ID（不臆造） */
export function inboundBoxFromDto(
  dto: InboundBoxDto,
  skuByProductId?: ReadonlyMap<number, string>,
): InboundBoxRecord {
  return {
    boxMarkNo: dto.boxMarkNo,
    boxBarcode: dto.boxBarcode ?? '',
    sku: skuByProductId?.get(dto.productId) ?? String(dto.productId),
    qty: dto.qty,
    asBox: dto.asBox,
    putawayOrderId: dto.putawayOrderId,
  }
}

/**
 * 客户详情 → 页面记录：单头/行映射复用 WMS 详情同源口径（预报/实收/已上架
 * 三量真实值），另附箱明细；差异行经 inboundDiscrepanciesFromDetail 映射。
 */
export function omsInboundDetailToOrder(
  detail: OmsInboundOrderDetailDto,
  ctx: {
    warehouseCode: string
    customerCodeById?: ReadonlyMap<number, string>
    skuByProductId?: ReadonlyMap<number, string>
  },
): InboundOrderRecord {
  const record = inboundDetailToOrder(detail, ctx)
  record.boxes = detail.boxes.map((box) => inboundBoxFromDto(box, ctx.skuByProductId))
  return record
}

/**
 * OMS 入库单状态回读（GET /{id}/status?account= → 后端 Status 枚举名
 * 原文，如 SUBMITTED；account 契约 OMS v1.0.36 新增必填，账号定归属
 * 客户、他客户 id 回 404，backend §122）。
 */
export function getOmsInboundOrderStatus(
  client: ApiClient,
  account: string,
  id: number,
): Promise<string> {
  return client.get<string>(`/api/oms/inbound-orders/${id}/status`, { account })
}

/** OMS 提交预报（DRAFT / REJECTED → PENDING_REVIEW；回保存后实体） */
export function submitOmsInboundOrder(
  client: ApiClient,
  account: string,
  id: number,
): Promise<InboundOrderDto> {
  return client.post<InboundOrderDto>(`/api/oms/inbound-orders/${id}/submit`, {}, { account })
}

/** OMS 取消预报（→ CANCELLING，待 OMP 完成取消落 CANCELLED；回保存后实体） */
export function cancelOmsInboundOrder(
  client: ApiClient,
  account: string,
  id: number,
): Promise<InboundOrderDto> {
  return client.post<InboundOrderDto>(`/api/oms/inbound-orders/${id}/cancel`, {}, { account })
}

/** OMS 本客户差异列表（GET /discrepancies?customerId=，少收必有落点、客户可见） */
export function listOmsInboundDiscrepancies(
  client: ApiClient,
  customerId: number,
): Promise<InboundDiscrepancyDto[]> {
  return client.get<InboundDiscrepancyDto[]>('/api/oms/inbound-orders/discrepancies', {
    customerId,
  })
}

/**
 * 后端 Status 枚举名 → 后端中文标签（InboundService.STATUS_LABEL 逐字对齐）。
 * 前端入库状态机六态外的后端状态（PENDING_REVIEW / REJECTED / CANCELLING /
 * CANCELLED）不硬套前端状态机，以后端标签原文呈现（与 INBOUND_STATUS_FROM_API
 * 回落小写原文码同一处理原则）。
 */
export const INBOUND_STATUS_LABEL_FROM_API: Record<string, string> = {
  DRAFT: '新建',
  PENDING_REVIEW: '待审核',
  REJECTED: '已驳回',
  SUBMITTED: '待入库',
  RECEIVING: '收货中',
  RECEIVED: '已收货',
  PUTAWAY_IN_PROGRESS: '上架中',
  COMPLETED: '已完成',
  CANCELLING: '取消中',
  CANCELLED: '已取消',
}

export function inboundStatusLabelFromApi(apiStatus: string): string {
  return INBOUND_STATUS_LABEL_FROM_API[apiStatus] ?? apiStatus
}

/**
 * 客户差异行 → 页面差异记录：差异面不回行级数据，SKU 无从解析（inboundLineId
 * 指向服务端行 ID、本面不回行），sku 置空串、页面以「—」呈现，不臆造；
 * 状态口径复用 inboundDiscrepancyFromDto（少收未闭环统一待补收、超收待确认/
 * 已确认关闭、补收完成关闭）。
 */
export function omsDiscrepancyFromDto(
  dto: InboundDiscrepancyDto,
  ctx: { inboundOrderCode: string; customerCode: string },
): DiscrepancyRecord {
  return inboundDiscrepancyFromDto(dto, { ...ctx, sku: '' })
}

// ---------------------------------------------------------------------------
// OMS 异常件只读可见面（OMS 异常件只读页接线包 2026-12-10；契约 OMS v1.0.16，
// 后端 backend/README §60）
//
// 规格 §10.1「异常件（破损/缺货）」行定队列 = WMS 异常件队列 + OMS 可见：
// 现场登记异常件（ExceptionParcel）此前只有 WMS 面，本段补 OMS 客户只读腿：
// - 列表 GET /api/oms/exception-parcels：客户维度服务端分页——范围由 account
//   归属客户在服务端定死（**不接受自报 customerId 扩权**，与 OMS 入库列表
//   同口径；账号不存在回 404 ACCOUNT_NOT_FOUND），只回 source=SITE_PARCEL
//   行（认领/差异行走各自既有面、不在此重复汇集），无主件（customerId 为空）
//   不对任何客户可见；status（来源实体状态原文 PENDING / DESTRUCTION_PENDING
//   / CLOSED）/ type（DAMAGED / SHORTAGE）/ warehouseId / createdFrom /
//   createdTo（双闭窗，from 晚于 to 回 400）筛选，page 0 起、size 1~200、
//   id 降序，只回队列行（行形状与 WMS 队列行同 schema：落点 locationId +
//   locationCode 恒呈现、不得为空——「异常必有落点」）；
// - 详情 GET /api/oms/exception-parcels/{id}：单据本体 + 落点编码
//   （locationCode / defectiveLocationCode）+ 全部处置留痕 actions（id 升序），
//   不存在/他人客户/无主件一律 404 NOT_FOUND 不泄露存在性；
// - 本面纯只读：控制器只有两个 GET、无任何写映射（处置确认/转认领/销毁
//   审批仍走 WMS 既有链，写方法回 405），页面不落任何写动作。
// ---------------------------------------------------------------------------

/** OMS 异常件列表查询（契约 OMS v1.0.16；status/type 为后端枚举名原文） */
export interface OmsExceptionParcelListQuery {
  status?: string
  type?: string
  warehouseId?: number
  /** 创建时间窗下界（含），ISO date-time */
  createdFrom?: string
  /** 创建时间窗上界（含），ISO date-time */
  createdTo?: string
  /** 0 起 */
  page?: number
  /** 1~200 */
  size?: number
}

/**
 * OMS 异常件列表（客户维度服务端分页）：范围由 account 归属客户决定，
 * 筛选/分页参数与契约逐项对齐；只回队列行（单据本体与留痕走详情端点）。
 */
export function listOmsExceptionParcels(
  client: ApiClient,
  account: string,
  query: OmsExceptionParcelListQuery = {},
): Promise<PageDto<ExceptionParcelQueueItemDto>> {
  return client.get<PageDto<ExceptionParcelQueueItemDto>>('/api/oms/exception-parcels', {
    account,
    ...query,
  })
}

/** 与后端 ExceptionParcelCustomerDetail 记录逐字对齐（OMS v1.0.16 详情） */
export interface OmsExceptionParcelDetailDto {
  parcel: ExceptionParcelDto
  /** 当前落点库位编码（恒呈现） */
  locationCode: string | null
  /** 转次品入账库位编码（未转次品为 null） */
  defectiveLocationCode: string | null
  actions: ExceptionParcelActionDto[]
}

/** OMS 异常件详情（客户维度；他人/无主/不存在 404 NOT_FOUND 不泄露存在性） */
export function getOmsExceptionParcelDetail(
  client: ApiClient,
  account: string,
  id: number,
): Promise<OmsExceptionParcelDetailDto> {
  return client.get<OmsExceptionParcelDetailDto>(`/api/oms/exception-parcels/${id}`, { account })
}

/**
 * 客户详情 → 页面记录：单据映射复用 WMS 详情同源口径（exceptionParcelFromDto），
 * 落点编码以详情回读直传为准（locationCode 优先于目录回填）；次品入账库位
 * 编码同理由 defectiveLocationCode 直传覆盖（详情 DTO 已下发编码，不再经
 * 库位目录反查）；actions 按端点顺序（id 升序）直挂为处置留痕时间线。
 */
export function omsExceptionDetailToRecord(
  detail: OmsExceptionParcelDetailDto,
  ctx: {
    warehouseCode: string
    customerCodeById?: ReadonlyMap<number, string>
    skuByProductId?: ReadonlyMap<number, string>
    locationCodeById?: ReadonlyMap<number, string>
  },
): ExceptionParcelRecord {
  const record = exceptionParcelFromDto(detail.parcel, {
    ...ctx,
    locationCode: detail.locationCode,
  })
  record.defectiveLocationCode = detail.defectiveLocationCode
  record.actions = detail.actions.map(exceptionParcelActionFromDto)
  return record
}

// ---------------------------------------------------------------------------
// OMS 处置状态配置只读面（OMS 异常件页状态名解析接线包 2026-12-10；契约 OMS
// v1.0.17，后端 backend/README §61）
//
// 异常件关闭去向只回 dispositionCode，名称解析须查处置状态配置集——配置
// 端点此前仅 WMS 端，OMS 页对自定义态只能回落代码原文（§36 登记限制）。
// 本面包 OMS 只读腿：GET /api/oms/disposition-states 与 WMS 配置面同一服务
// 出口，回当前租户配置集的**客户可见子集**（最小披露：仅 code / name /
// scope / actionType / enabled / sortOrder 六字段；billingAction /
// destinationRequired / builtIn / targetPart 等运营侧字段不出面）；scope
// 可选筛选（缺省两面全回）；停用态照常回读（历史单据去向名称解析不断链）；
// 处置状态为租户级配置目录、不按 account 分范围；本面纯只读（配置增改停
// 仍走 WMS 面，集合路径写方法回 405、单条 /{id} 无映射回 404）。
// ---------------------------------------------------------------------------

/** 与后端 OmsDispositionStateView 逐字对齐（客户可见子集六字段，OMS v1.0.17） */
export interface OmsDispositionStateDto {
  code: string
  name: string
  scope: DispositionScope
  actionType: DispositionActionType
  enabled: boolean
  sortOrder: number
}

/**
 * OMS 处置状态配置只读回读：sortOrder 升序（同序 id 升序，与 WMS 面一致）；
 * scope 给定时按适用面筛选（后端 ?scope= 同口径）。供 OMS 只读页按
 * dispositionCode 解析名称——内置态与自定义态同一解析路径。
 */
export function listOmsDispositionStates(
  client: ApiClient,
  scope?: DispositionScope,
): Promise<OmsDispositionStateDto[]> {
  return scope
    ? client.get<OmsDispositionStateDto[]>('/api/oms/disposition-states', { scope })
    : client.get<OmsDispositionStateDto[]>('/api/oms/disposition-states')
}

// ---------------------------------------------------------------------------
// OMS 退件单 · 退货出库（OMS 退货出库页接线包 2026-12-10；退货出库页 real
// 列表接线小包同日续，契约 OMS v1.0.20 现行，后端 OmsReturnController /
// ReturnService / ReturnQueryService）：
// - 列表 GET /api/oms/return-orders：客户维度服务端分页——范围由 account
//   归属客户在服务端定死（**不接受自报 customerId 扩权**，与 OMS 入库列表
//   /异常件面同口径；账号不存在回 404 ACCOUNT_NOT_FOUND），status /
//   requested（退货出库申请标记）/ warehouseId / keyword（单号或跟踪号、
//   大小写不敏感子串）/ createdFrom / createdTo（双闭窗，from 晚于 to 回
//   400）筛选，page 0 起、size 1~200、id 降序，只回单头（明细行走 lines
//   端点）。本端点为后端退件列表补面包（backend/README §64）新增，§40
//   登记的 real 列表缺口自此销项；
// - 详情 GET /api/oms/return-orders/{id} + 明细行 GET /{id}/lines：v1.0.19
//   定界收口——新增必填 account 参数，范围由账号归属客户决定，不存在或
//   属他人客户一律 404 NOT_FOUND「退件单不存在: {id}」不泄露存在性
//   （此前为租户维度、仅凭 id 可读同租户他人单据）；明细行含 D0010 次品
//   处置留痕三字段；
// - 申请退货出库 POST /api/oms/return-orders/{id}/request-return-outbound
//   （account 下发；**定界先于守卫**——他人单据一律 404，本人非 FBA 仍回
//   400 VALIDATION_FAILED「退货出库仅适用于 FBA 退件」原文；服务端无
//   状态守卫、仅置 returnOutboundRequested 标记，TC-WP04-012）。
// 建单面（POST 集合 / creatable-types）属退货入库页范围，不在本节。
// ---------------------------------------------------------------------------

/** 与后端 ReturnOrder 实体逐字对齐（BaseEntity 字段一并下发，OMS v1.0.20） */
export interface OmsReturnOrderDto {
  id: number
  tenantId?: number
  docNo: string
  type: string
  customerId: number
  warehouseId: number
  trackingNo: string | null
  removalOrderNo: string | null
  fba: boolean
  status: string
  arrivalStatus: string
  returnOutboundRequested: boolean
  createdAt?: string
  updatedAt?: string
  createdBy?: string | null
  updatedBy?: string | null
}

/** 与后端 ReturnLine 实体逐字对齐（OMS v1.0.20） */
export interface OmsReturnLineDto {
  id: number
  tenantId?: number
  returnOrderId: number
  productId: number
  forecastQty: number
  countedGoodQty: number
  countedDefectiveQty: number
  goodProcessed: boolean
  defectiveProcessed: boolean
  defectiveDispositionCode: string | null
  dispositionDocNo: string | null
  dispositionDestination: string | null
}

/** OMS 退件单列表查询（契约 OMS v1.0.20；status 为后端 Status 枚举名） */
export interface OmsReturnOrderListQuery {
  status?: string
  /** 退货出库申请标记（true = 已申请 / false = 未申请；缺省全部） */
  requested?: boolean
  warehouseId?: number
  /** 关键词：单号（docNo）或跟踪号（trackingNo）子串，大小写不敏感 */
  keyword?: string
  /** 创建时间窗下界（含），ISO date-time */
  createdFrom?: string
  /** 创建时间窗上界（含），ISO date-time */
  createdTo?: string
  /** 0 起 */
  page?: number
  /** 1~200 */
  size?: number
}

/**
 * OMS 退件单列表（客户维度服务端分页）：范围由 account 归属客户决定，
 * 筛选/分页参数与契约逐项对齐；只回单头（明细行走 lines 端点）。
 */
export function listOmsReturnOrders(
  client: ApiClient,
  account: string,
  query: OmsReturnOrderListQuery = {},
): Promise<PageDto<OmsReturnOrderDto>> {
  return client.get<PageDto<OmsReturnOrderDto>>('/api/oms/return-orders', { account, ...query })
}

/**
 * 退件单详情回读（客户维度，account 必填）：不存在/他人客户回 404
 * NOT_FOUND「退件单不存在: {id}」不泄露存在性；账号不存在回 404
 * ACCOUNT_NOT_FOUND。
 */
export function getOmsReturnOrder(
  client: ApiClient,
  account: string,
  id: number,
): Promise<OmsReturnOrderDto> {
  return client.get<OmsReturnOrderDto>(`/api/oms/return-orders/${id}`, { account })
}

/** 退件单明细行回读（客户维度，account 必填；行处置留痕以本回读为准） */
export function listOmsReturnLines(
  client: ApiClient,
  account: string,
  id: number,
): Promise<OmsReturnLineDto[]> {
  return client.get<OmsReturnLineDto[]>(`/api/oms/return-orders/${id}/lines`, { account })
}

/**
 * 申请退货出库：account 下发（操作者留痕）；非 FBA 回 400 原文，成功回
 * 置标记后的单头（returnOutboundRequested=true）。
 */
export function requestOmsReturnOutbound(
  client: ApiClient,
  id: number,
  account: string,
): Promise<OmsReturnOrderDto> {
  return client.post<OmsReturnOrderDto>(
    `/api/oms/return-orders/${id}/request-return-outbound`,
    {},
    { account },
  )
}

/**
 * 退件单头 DTO → 页面记录（明细行为空；列表行映射在 api.ts 收口）：
 * 客户/仓库代码由页面以目录回填（ctx），未命中回落数值 ID 呈现；
 * 状态/类型保留后端枚举名原文，页面层做标签映射。
 */
export function omsReturnOrderSummaryToRecord(
  dto: OmsReturnOrderDto,
  ctx: {
    customerCode: string
    warehouseCode: string
  },
): ReturnOrderPageRecord {
  return {
    id: dto.id,
    docNo: dto.docNo,
    type: dto.type as ReturnOrderPageRecord['type'],
    customerCode: ctx.customerCode,
    warehouseCode: ctx.warehouseCode,
    trackingNo: dto.trackingNo,
    removalOrderNo: dto.removalOrderNo,
    fba: dto.fba,
    status: dto.status as ReturnOrderPageRecord['status'],
    arrivalStatus: dto.arrivalStatus as ReturnOrderPageRecord['arrivalStatus'],
    returnOutboundRequested: dto.returnOutboundRequested,
    createdAtIso: dto.createdAt ?? '',
    lines: [],
  }
}

/**
 * 退件单 DTO + 明细行 → 页面记录：单头复用 omsReturnOrderSummaryToRecord，
 * 行 SKU 由页面以产品目录回填，未命中回落数值 ID 呈现。
 */
export function omsReturnOrderToRecord(
  dto: OmsReturnOrderDto,
  lines: OmsReturnLineDto[],
  ctx: {
    customerCode: string
    warehouseCode: string
    skuByProductId?: Map<number, string>
  },
): ReturnOrderPageRecord {
  return {
    ...omsReturnOrderSummaryToRecord(dto, ctx),
    lines: lines.map((l) => ({
      id: l.id,
      productId: l.productId,
      sku: ctx.skuByProductId?.get(l.productId) ?? String(l.productId),
      forecastQty: l.forecastQty,
      countedGoodQty: l.countedGoodQty,
      countedDefectiveQty: l.countedDefectiveQty,
      goodProcessed: l.goodProcessed,
      defectiveProcessed: l.defectiveProcessed,
      defectiveDispositionCode: l.defectiveDispositionCode,
      dispositionDocNo: l.dispositionDocNo,
      dispositionDestination: l.dispositionDestination,
    })),
  }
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

/** 员工状态枚举（契约 OMP EmployeeView.status / 状态筛选 / 启停请求同集） */
export type EmployeeStatus = 'ENABLED' | 'DISABLED'

/** 员工状态呈现标签（real 回读与 mock 本地状态同文：启用 / 停用，不作「禁用」） */
export const EMPLOYEE_STATUS_LABELS: Record<EmployeeStatus, string> = {
  ENABLED: '启用',
  DISABLED: '停用',
}

/** 回读状态标签：契约两值映射中文，未登记值回落原文（不硬套停用冒充已知态） */
export function employeeStatusLabel(status: string): string {
  return EMPLOYEE_STATUS_LABELS[status as EmployeeStatus] ?? status
}

/** 与后端 EmployeeController.EmployeeView 逐字对齐（不回 passwordHash；P0011 字段 v1.0.23） */
export interface EmployeeDto {
  id: number
  account: string
  name: string
  status: EmployeeStatus
  roleId: number | null
  wmsVisibleWarehouseIds: number[]
  ompVisibleWarehouseIds: number[]
  visibleCustomerIds: number[]
  /** 直属上级员工 id（null = 未设上级） */
  superiorEmployeeId: number | null
  superiorAccount: string | null
  superiorName: string | null
  boundCustomerCount: number
  directSubordinateCount: number
  fallbackAdministrator: boolean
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
  status?: EmployeeStatus
  /** true = 仅未设上级员工（P0011 未设上级清单） */
  withoutSuperior?: boolean
  /** 仅该员工的直属下属 */
  superiorEmployeeId?: number
  page?: number
  /** 1~200，非法由后端 400 明示（不静默钳制） */
  size?: number
}

/** 员工列表：服务端分页（page 0 起）+ keyword/status/上级筛选，响应不含 passwordHash */
export function listOmpEmployees(
  client: ApiClient,
  filter: EmployeeListFilter = {},
): Promise<EmployeePageDto> {
  return client.get<EmployeePageDto>('/api/omp/employees', {
    keyword: filter.keyword,
    status: filter.status,
    withoutSuperior: filter.withoutSuperior,
    superiorEmployeeId: filter.superiorEmployeeId,
    page: filter.page,
    size: filter.size,
  })
}

/** 新建员工（契约 v1.0.23 请求含可选 superiorEmployeeId，须同租户启用员工） */
/** 平台角色候选（盘点 A20，契约 OMP v1.0.35）：id+name，real 新建员工当场选角色 */
export interface PlatformRoleOptionDto {
  id: number
  name: string
}

export function listOmpRoles(client: ApiClient): Promise<PlatformRoleOptionDto[]> {
  return client.get<PlatformRoleOptionDto[]>('/api/omp/roles')
}

export function createOmpEmployee(
  client: ApiClient,
  payload: {
    account: string
    name: string
    password: string
    roleId?: number | null
    superiorEmployeeId?: number | null
  },
): Promise<EmployeeDto> {
  return client.post<EmployeeDto>('/api/omp/employees', payload)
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

/**
 * 员工启用/停用：ENABLED 直接启用且不拉回已转交客户；DISABLED 自契约 v1.0.23
 * 起改走 P0011 停用确认逻辑（拦截回 409 EMPLOYEE_DISABLE_BLOCKED 不变更状态）。
 * 页面停用一律走预览两步（disable-preview + disable），本函数只供启用腿。
 */
export function setOmpEmployeeStatus(
  client: ApiClient,
  id: number,
  status: EmployeeStatus,
): Promise<EmployeeDto> {
  return client.post<EmployeeDto>(`/api/omp/employees/${id}/status`, { status })
}

// ---------------------------------------------------------------------------
// OMP 员工责任面（P0011，契约 OMP v1.0.23 新增 11 操作）：上级/兜底、客户
// 绑定、停用预览/确认/紧急停用、真空待办队列。DTO 形状见 responsibility.ts。
// ---------------------------------------------------------------------------

/** 维护员工直属上级：null 清除；非本人/同租户/指派时启用/防环，违规 400 原文 */
export function setOmpEmployeeSuperior(
  client: ApiClient,
  id: number,
  superiorEmployeeId: number | null,
): Promise<EmployeeDto> {
  return client.post<EmployeeDto>(`/api/omp/employees/${id}/superior`, { superiorEmployeeId })
}

/** 读取租户兜底责任管理员（未指定 employeeId=null 显式回读） */
export function getOmpResponsibilityFallback(
  client: ApiClient,
): Promise<ResponsibilityFallbackDto> {
  return client.get<ResponsibilityFallbackDto>('/api/omp/employees/responsibility-fallback')
}

/** 指定/更换租户兜底责任管理员（须同租户启用员工） */
export function setOmpResponsibilityFallback(
  client: ApiClient,
  employeeId: number,
): Promise<ResponsibilityFallbackDto> {
  return client.post<ResponsibilityFallbackDto>('/api/omp/employees/responsibility-fallback', {
    employeeId,
  })
}

/** 读取客户负责员工（未绑定 employeeId=null 显式回读，含可用仓不可见 warnings） */
export function getOmpCustomerResponsibleEmployee(
  client: ApiClient,
  customerId: number,
): Promise<CustomerResponsibleEmployeeDto> {
  return client.get<CustomerResponsibleEmployeeDto>(
    `/api/omp/customers/${customerId}/responsible-employee`,
  )
}

/**
 * 绑定/改绑/解绑客户负责员工：employeeId=null 解绑；管理员任意维护、直属上级
 * 可改绑直属下属名下客户、负责员工本人不得自解绑（403/409 原文透传）。
 */
export function setOmpCustomerResponsibleEmployee(
  client: ApiClient,
  customerId: number,
  employeeId: number | null,
): Promise<CustomerResponsibleEmployeeDto> {
  return client.post<CustomerResponsibleEmployeeDto>(
    `/api/omp/customers/${customerId}/responsible-employee`,
    { employeeId },
  )
}

export interface EmployeeCustomerBindingPageDto {
  items: CustomerResponsibleEmployeeDto[]
  total: number
  page: number
  size: number
}

export interface EmployeeCustomerBindingFilter {
  employeeId?: number
  unboundOnly?: boolean
  page?: number
  /** 1~200，非法由后端 400 明示（不静默钳制） */
  size?: number
}

/**
 * 客户负责员工绑定清单（全客户成行，未绑定显式 employeeId=null）：
 * 契约 OMP v1.0.33 起服务端分页（盘点 A7），响应 {items,total,page,size}
 * 与员工列表同形；employeeId/unboundOnly 互斥同传后端 400。
 */
export function listOmpEmployeeCustomerBindings(
  client: ApiClient,
  filter: EmployeeCustomerBindingFilter = {},
): Promise<EmployeeCustomerBindingPageDto> {
  return client.get<EmployeeCustomerBindingPageDto>('/api/omp/employee-customer-bindings', {
    employeeId: filter.employeeId,
    unboundOnly: filter.unboundOnly,
    page: filter.page,
    size: filter.size,
  })
}

/**
 * 员工候选集（契约 OMP v1.0.33 新增，盘点 A8）：上级/兜底/转交目标/
 * 绑定目标/预警处理人等选择器候选全量下发、不分页，不受员工列表
 * size=200 上限截断；keyword/status 可选收窄，缺省全状态（停用是否
 * 可选由选择器按场景过滤，服务端不预删），id 升序，不含 passwordHash。
 */
export function listOmpEmployeeCandidates(
  client: ApiClient,
  filter: { keyword?: string; status?: EmployeeStatus } = {},
): Promise<EmployeeDto[]> {
  return client.get<EmployeeDto[]>('/api/omp/employees/candidates', {
    keyword: filter.keyword,
    status: filter.status,
  })
}

/**
 * 员工停用预览（只读）：绑定客户+在途数、解析链目标、不可达原因、唯一可见
 * 三维拦截、blockers/warnings/canDisable；可改选祖先/兜底、可预演指定兜底。
 */
export function getOmpEmployeeDisablePreview(
  client: ApiClient,
  id: number,
  options: { transferTargetEmployeeId?: number; fallbackAdministratorId?: number } = {},
): Promise<EmployeeDisablePreviewDto> {
  return client.get<EmployeeDisablePreviewDto>(`/api/omp/employees/${id}/disable-preview`, {
    transferTargetEmployeeId: options.transferTargetEmployeeId,
    fallbackAdministratorId: options.fallbackAdministratorId,
  })
}

/** 确认停用：单事务复检+整批转交+停用；拦截回 409 且不转交不变更状态 */
export function disableOmpEmployee(
  client: ApiClient,
  id: number,
  payload: {
    transferTargetEmployeeId?: number | null
    fallbackAdministratorId?: number | null
  } = {},
): Promise<EmployeeDisableResultDto> {
  return client.post<EmployeeDisableResultDto>(`/api/omp/employees/${id}/disable`, payload)
}

/** 紧急停用：仅最高管理员、reason 必填；仍转交，真空逐项落待办 */
export function emergencyDisableOmpEmployee(
  client: ApiClient,
  id: number,
  payload: {
    reason: string
    transferTargetEmployeeId?: number | null
    fallbackAdministratorId?: number | null
  },
): Promise<EmployeeDisableResultDto> {
  return client.post<EmployeeDisableResultDto>(
    `/api/omp/employees/${id}/emergency-disable`,
    payload,
  )
}

/** 数据范围真空待办队列（非管理员只见自己名下，服务端定界） */
export function listOmpResponsibilityVacuumTodos(
  client: ApiClient,
  filter: { status?: string; employeeId?: number } = {},
): Promise<ResponsibilityVacuumTodoDto[]> {
  return client.get<ResponsibilityVacuumTodoDto[]>('/api/omp/responsibility-vacuum-todos', {
    status: filter.status,
    employeeId: filter.employeeId,
  })
}

/** 出清真空待办（幂等；扩数据范围后标记 RESOLVED） */
export function resolveOmpResponsibilityVacuumTodo(
  client: ApiClient,
  id: number,
  note?: string,
): Promise<ResponsibilityVacuumTodoDto> {
  return client.post<ResponsibilityVacuumTodoDto>(
    `/api/omp/responsibility-vacuum-todos/${id}/resolve`,
    { note: note ?? null },
  )
}

// ---------------------------------------------------------------------------
// OMP 审计日志只读查询（契约 OMP v1.0.12 新增面；TC-WP01-015 / TC-WP09-008；
// v1.0.45 / backend §112 增 category / actorType / keyword 筛选，响应改
// AuditLogView 并带 category，detail 恒脱敏）
// ---------------------------------------------------------------------------

/** 与后端 AuditLogView 逐字对齐（只增不改，本面无写入口；detail 恒脱敏） */
export interface AuditLogDto {
  id: number
  tenantId?: number
  /** EMPLOYEE / OMS_ACCOUNT / SYSTEM */
  actorType: string
  actorAccount: string | null
  /** BATCH / CONFIGURATION / CONNECTION / OPERATION */
  category: AuditLogCategory
  action: string
  targetType: string | null
  targetId: string | null
  detail: string | null
  createdAt?: string
  updatedAt?: string
  createdBy?: string | null
  updatedBy?: string | null
}

export interface AuditLogPageDto {
  items: AuditLogDto[]
  total: number
  page: number
  size: number
}

export interface AuditLogFilter {
  /** BATCH / CONFIGURATION / CONNECTION / OPERATION，非法由后端 400 明示 */
  category?: AuditLogCategory
  /** EMPLOYEE / OMS_ACCOUNT / SYSTEM（等值筛选） */
  actorType?: string
  /** 动作/对象/操作者包含匹配（backend §145 收窄：不含 detail；不分大小写，空白不下发） */
  keyword?: string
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
    category: filter.category,
    actorType: filter.actorType,
    keyword: filter.keyword,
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
// OMP 汇率管理（系统设置 · TC-WP01-014 汇率腿，契约 OMP v1.0.20 新增面；
// backend/README §62）
// - 列表搜索：GET /api/omp/exchange-rates（keyword 按币种代码包含匹配、
//   不分大小写，缺省全量；回数组非分页）。
// - 维护：POST 同路径——权限树「新增/编辑」在服务层同为 upsert 一条口径：
//   同币对已存在即原地更新（id/createdAt 不变、updatedAt 刷新），回保存后视图。
// - 删除：DELETE /{id}——物理删除 + 审计 EXCHANGE_RATE_DELETED 留痕；租户内
//   不存在（含他租户 id）回 404「汇率不存在: {id}」不泄露。
// - 操作日志：GET /operation-logs——固定 targetType=ExchangeRate 的审计分页
//   （形状与 /api/omp/audit-logs 同，复用 AuditLogPageDto）。
// - 定位：汇率仅为 OMP 自维护参考表，不接任何计费路径（计费无跨币种换算，
//   规格 §2.3 / P0008 / D0006）；校验文案以后端原文为准（币种空/汇率空或
//   ≤ 0/同币对均回 400 中文文案）。
// ---------------------------------------------------------------------------

/** 与后端 ExchangeRateController.ExchangeRateView 逐字对齐；updatedAt = 上次更新时间 */
export interface ExchangeRateDto {
  id: number
  fromCurrency: string
  toCurrency: string
  /** BigDecimal（precision 19, scale 8），JSON 数字直传 */
  rate: number
  createdAt?: string
  updatedAt?: string
}

export interface SaveExchangeRateInput {
  fromCurrency: string
  toCurrency: string
  rate: number
}

/** 汇率列表搜索：keyword 缺省/空白即全量（空串由 client 层剔除不下发） */
export function listOmpExchangeRates(
  client: ApiClient,
  keyword?: string,
): Promise<ExchangeRateDto[]> {
  return client.get<ExchangeRateDto[]>('/api/omp/exchange-rates', { keyword })
}

/** 汇率维护（新增/编辑同口径 upsert）：回保存后视图，同币对再维护为原地更新 */
export function saveOmpExchangeRate(
  client: ApiClient,
  input: SaveExchangeRateInput,
): Promise<ExchangeRateDto> {
  return client.post<ExchangeRateDto>('/api/omp/exchange-rates', input)
}

/** 汇率删除：物理删除（审计留痕）；不存在回 404 原文 */
export function deleteOmpExchangeRate(client: ApiClient, id: number): Promise<void> {
  return client.del<void>(`/api/omp/exchange-rates/${id}`)
}

/** 操作日志筛选（targetType 由后端固定为 ExchangeRate，不在前端下发） */
export interface ExchangeRateOperationLogFilter {
  action?: string
  actorAccount?: string
  /** ISO date-time（含时区偏移） */
  from?: string
  to?: string
  page?: number
  /** 1~200，非法由后端 400 明示（不静默钳制） */
  size?: number
}

export function listOmpExchangeRateOperationLogs(
  client: ApiClient,
  filter: ExchangeRateOperationLogFilter = {},
): Promise<AuditLogPageDto> {
  return client.get<AuditLogPageDto>('/api/omp/exchange-rates/operation-logs', {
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
// 处置簇（D0010 定案，backend/README §42；契约 WMS v1.0.15 新增 / v1.0.17 现行）
// - 处置状态配置集：GET/POST /api/wms/disposition-states、PUT /{id}——状态数据化
//   （code 大写蛇形、租户内唯一、建后不可变；落点动作/适用部分/适用面建后
//   不可变；可变字段 = name / billingAction / destinationRequired /
//   sortOrder / enabled）。适用面 scope（v1.0.17，backend/README §56）：
//   RETURN_LINE 退货面 / EXCEPTION_PARCEL 异常件面，两面子集互不串扰；
//   GET 可按 scope 筛选、POST 可指定 scope（缺省 RETURN_LINE）；建态适配
//   校验：RESTORE 仅异常件面、PUTAWAY_POSITIVE 仅退货面、异常件面
//   targetPart 固定 DEFECTIVE，不适配回 400 原文。
//   首访按面懒种子：退货面三内置态 BRAND_NEW 全新入库（PUTAWAY_POSITIVE /
//   GOOD、无计费标识）/ REPAIR_RETURN 返修商家（RETURN_TO_MERCHANT /
//   DEFECTIVE、计费标识 REPAIR_QTY、去向必填）/ DISPOSE 弃置（DISPOSE /
//   DEFECTIVE、计费标识 DISPOSED_QTY、去向必填）；异常件面四内置态
//   EXC_TO_DEFECTIVE 转次品 / EXC_RETURNED 退回 / EXC_DISPOSE 销毁 /
//   EXC_RESTORED 移除异常恢复（均 DEFECTIVE、计费标识为空——与数据化前
//   零计费等价；EXC_RETURNED 去向非必填、填了留痕）。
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
  'PUTAWAY_POSITIVE' | 'PUTAWAY_DEFECTIVE' | 'RETURN_TO_MERCHANT' | 'DISPOSE' | 'RESTORE'

/** 处置状态适用部分（后端 DispositionState.TargetPart 枚举名，建后不可变） */
export type DispositionTargetPart = 'GOOD' | 'DEFECTIVE'

/** 处置状态适用面（后端 DispositionState.Scope 枚举名，建后不可变） */
export type DispositionScope = 'RETURN_LINE' | 'EXCEPTION_PARCEL'

/** 与后端 DispositionState 实体逐字对齐（BaseEntity 字段一并下发） */
export interface DispositionStateDto {
  id: number
  tenantId?: number
  code: string
  name: string
  actionType: DispositionActionType
  targetPart: DispositionTargetPart
  scope: DispositionScope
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
  /** 适用面（缺省 RETURN_LINE，与后端 create 口径一致） */
  scope?: DispositionScope | null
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

/**
 * 处置状态列表：sortOrder 升序（同序按 id）；首访按面懒种子（退货面三态 +
 * 异常件面四态）。scope 给定时按适用面筛选（后端 ?scope= 同口径）。
 */
export function listDispositionStates(
  client: ApiClient,
  scope?: DispositionScope,
): Promise<DispositionStateDto[]> {
  return scope
    ? client.get<DispositionStateDto[]>('/api/wms/disposition-states', { scope })
    : client.get<DispositionStateDto[]>('/api/wms/disposition-states')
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

// ---------------------------------------------------------------------------
// 预警规则与预警消息队列（P0009 入规格 §10.3，backend/README §47；
// 契约 OMP v1.0.16 新增面、v1.0.17 波次落点修订（WAVE_ORDER 消息客户可空，
// backend/README §49），与既有 /api/omp/warnings 事件面并存不互扰）
// - 规则面：GET/POST /api/omp/warning-rules、GET/PUT/DELETE /{id}、
//   POST /{id}/enabled、POST /{id}/test-push。webhook 地址为密钥规格：
//   视图只回 remindTargetMasked（固定 ********）+ 长度 + 是否已设置，
//   明文永不回显（D0011）；更新入参 remindTarget 的三态语义——
//   未提供（null）= 保留原值、空串 = 清空、非空 = 换新；切 SYSTEM_NOTICE
//   时后端自动清空对象。保存校验全明示 400 VALIDATION_FAILED（名称必填、
//   条件集非空不重复、阈值型必填 >0 小时阈值、事件型不得带阈值、
//   WEBHOOK 必须带 https 地址），页面错误区直显原文（不吞、不改写）。
// - 测试推送：WEBHOOK 同步试发、按响应体 errcode 判定，失败原文回传
//   （message 含 errcode/errmsg）；SYSTEM_NOTICE 生成 TEST 测试消息入队，
//   回 warningMessageId；WEBHOOK 地址未填回 400「webhook 地址未填，
//   测试不可用」。
// - 消息面：GET /api/omp/warning-messages（warningType / status /
//   handlerId / warehouseId / customerId / ruleId / docNo / warnedFrom /
//   warnedTo 组合筛选，均可空、离散参数精确匹配、时间窗 [from, to)，
//   按预警时间倒序）、GET /{id}、POST /{id}/handle（处理人 = 当前登录
//   员工，已处理再标记幂等不改写）、POST /{id}/unhandle（回退清空处理痕）。
//   消息必绑单据 + 仓库 + 客户（异常必有落点；仅 TEST 消息可空落点，
//   波次单消息 docType=WAVE_ORDER 绑波次单据 + 所属仓、客户可空——波次
//   跨客户、无单一客户落点，契约 OMP v1.0.17 / 总控裁定 2026-12-08）。
// ---------------------------------------------------------------------------

/** 提醒方式（后端 WarningRule.RemindType 枚举名） */
export type WarningRemindType = 'SYSTEM_NOTICE' | 'WECOM_WEBHOOK'

/** 条件规格：code 取条件全集枚举名；thresholdHours 阈值型必填 >0、事件型必须为空 */
export interface WarningConditionSpecDto {
  code: string
  thresholdHours: number | null
}

/** 与后端 WarningRuleController.WarningRuleView 逐字对齐（地址只出掩码 + 长度） */
export interface WarningRuleViewDto {
  id: number
  name: string
  remindType: WarningRemindType
  remindTargetPresent: boolean
  remindTargetMasked: string | null
  remindTargetLength: number | null
  conditions: WarningConditionSpecDto[]
  enabled: boolean
  lastPushAt: string | null
  createdAt: string
  updatedAt: string
}

/**
 * 规则保存入参（契约 WarningRuleSave）：remindTarget 省略/为 null = 未提供
 * （更新时保留原值、新建时视为未填）；enabled 省略 = 新建默认启用、更新不改。
 */
export interface WarningRuleSavePayload {
  name: string
  remindType: WarningRemindType
  remindTarget?: string | null
  conditions: WarningConditionSpecDto[]
  enabled?: boolean | null
}

/** 测试推送结果（后端 TestPushView）：成败与原文均如实回传，页面不吞不改写 */
export interface WarningTestPushResultDto {
  remindType: WarningRemindType
  success: boolean
  errcode: number | null
  message: string
  warningMessageId: number | null
}

/** 预警消息状态（后端 WarningMessage.Status 枚举名） */
export type WarningMessageStatus = 'PENDING' | 'HANDLED'

/** 群推送留痕状态（后端 WarningMessage.PushStatus 枚举名；系统提示渠道恒 NOT_REQUIRED） */
export type WarningPushStatus = 'NOT_REQUIRED' | 'PENDING' | 'SENDING' | 'SENT' | 'FAILED'

/** 与后端 WarningMessage 实体逐字对齐（契约 WarningMessage schema） */
export interface WarningMessageDto {
  id: number
  tenantId?: number
  ruleId: number
  warningType: string
  docNo: string
  docType: string
  warehouseId: number | null
  customerId: number | null
  summary: string
  warnedAt: string
  status: WarningMessageStatus
  handlerId: number | null
  handlerName: string | null
  handledAt: string | null
  waveAt: string | null
  pickedAt: string | null
  outboundAt: string | null
  onlineAt: string | null
  deliveredAt: string | null
  receivedAt: string | null
  countedAt: string | null
  pushStatus: WarningPushStatus
  pushError: string | null
  pushedAt: string | null
}

/** 消息队列筛选面：各参数可空、空即不筛；时间窗为 [warnedFrom, warnedTo) */
export interface WarningMessageFilter {
  warningType?: string
  status?: WarningMessageStatus
  /** 推送状态筛选（深挖五十八轮：含 SENDING 发送中；后端列表端点暂无此参数，real 模式前端同源过滤） */
  pushStatus?: WarningPushStatus
  handlerId?: number
  warehouseId?: number
  customerId?: number
  ruleId?: number
  docNo?: string
  /** ISO date-time */
  warnedFrom?: string
  /** ISO date-time */
  warnedTo?: string
}

/** 规则列表：按 id 升序；webhook 地址只出掩码 + 长度 */
export function listWarningRules(client: ApiClient): Promise<WarningRuleViewDto[]> {
  return client.get<WarningRuleViewDto[]>('/api/omp/warning-rules')
}

export function getWarningRule(client: ApiClient, id: number): Promise<WarningRuleViewDto> {
  return client.get<WarningRuleViewDto>(`/api/omp/warning-rules/${id}`)
}

/** 新建规则：校验违规回 400 VALIDATION_FAILED 原文（条件全集与校验口径见段首） */
export function createWarningRule(
  client: ApiClient,
  payload: WarningRuleSavePayload,
): Promise<WarningRuleViewDto> {
  return client.post<WarningRuleViewDto>('/api/omp/warning-rules', payload)
}

/** 更新规则：remindTarget 三态语义见段首；校验同新建 */
export function updateWarningRule(
  client: ApiClient,
  id: number,
  payload: WarningRuleSavePayload,
): Promise<WarningRuleViewDto> {
  return client.put<WarningRuleViewDto>(`/api/omp/warning-rules/${id}`, payload)
}

/** 规则启停：停用规则不参与评估命中 */
export function setWarningRuleEnabled(
  client: ApiClient,
  id: number,
  enabled: boolean,
): Promise<WarningRuleViewDto> {
  return client.post<WarningRuleViewDto>(`/api/omp/warning-rules/${id}/enabled`, { enabled })
}

/** 删除规则：已产生消息为历史记录、按 ruleId 保留可筛，不随删 */
export function deleteWarningRule(client: ApiClient, id: number): Promise<void> {
  return client.del<void>(`/api/omp/warning-rules/${id}`)
}

/** 测试推送：结果原文回传（成功/失败均以响应体呈现，地址未填回 400 原文） */
export function testPushWarningRule(
  client: ApiClient,
  id: number,
): Promise<WarningTestPushResultDto> {
  return client.post<WarningTestPushResultDto>(`/api/omp/warning-rules/${id}/test-push`)
}

/** 消息队列：组合筛选（口径见段首），按预警时间倒序 */
export function listWarningMessages(
  client: ApiClient,
  filter: WarningMessageFilter = {},
): Promise<WarningMessageDto[]> {
  return client.get<WarningMessageDto[]>('/api/omp/warning-messages', {
    warningType: filter.warningType,
    status: filter.status,
    handlerId: filter.handlerId,
    warehouseId: filter.warehouseId,
    customerId: filter.customerId,
    ruleId: filter.ruleId,
    docNo: filter.docNo,
    warnedFrom: filter.warnedFrom,
    warnedTo: filter.warnedTo,
  })
}

export function getWarningMessage(client: ApiClient, id: number): Promise<WarningMessageDto> {
  return client.get<WarningMessageDto>(`/api/omp/warning-messages/${id}`)
}

/** 标记已处理：处理人 = 当前登录员工；已处理再标记幂等不改写首次处理痕 */
export function handleWarningMessage(client: ApiClient, id: number): Promise<WarningMessageDto> {
  return client.post<WarningMessageDto>(`/api/omp/warning-messages/${id}/handle`)
}

/** 标记待处理（回退）：清空处理人/处理时间，消息重回待处理队列 */
export function unhandleWarningMessage(client: ApiClient, id: number): Promise<WarningMessageDto> {
  return client.post<WarningMessageDto>(`/api/omp/warning-messages/${id}/unhandle`)
}

// ---------------------------------------------------------------------------
// 主数据 REST 面（主数据簇接线包 2026-12-09；后端 backend/README §42 落地，
// 契约 OMS v1.0.13 / OMP v1.0.13）：产品动作按审计主体拆分——客户侧动作
// （建/改/删/废弃/组合/展开/入库可选）在 OMS 面、审核动作（approve/reject）
// 在 OMP 面；箱型/店铺归 OMS 客户面，来源（平台/ERP）维度归 OMP 面；
// 客户 API Key 查询面只回长度 + 固定掩码；OMP 代管重置 OMS 账号密码走
// 客户行端点（运营方在弹窗内录入新密码一次提交，响应不回密码、页面不留存）。
// DTO 与后端实体/视图逐字对齐，映射到页面 Record 的动作在本段收口。
// ---------------------------------------------------------------------------

/** 与后端 Product 实体逐字对齐（OMS 产品面与 OMP 审核面同形回读） */
export interface OmsProductDto {
  id: number
  customerId: number
  sku: string
  barcode: string | null
  name: string
  lengthCm: number | null
  widthCm: number | null
  heightCm: number | null
  weightKg: number | null
  declaredPrice: number | null
  origin: string | null
  type: string | null
  /** PENDING_REVIEW / APPROVED / REJECTED */
  status: string
  /** NORMAL / COMBO */
  kind: string
  retired: boolean
  newPending: boolean
  reviewReason: string | null
}

export const OMS_PRODUCT_STATUS_FROM_API: Record<string, ProductRecord['status']> = {
  PENDING_REVIEW: '待审核',
  APPROVED: '已审核',
  REJECTED: '已驳回',
}

/** 产品 DTO → 页面记录：状态/驳回原因/废弃/组合标记如实映射，尺寸缺失回 0 呈现由页面兜底 */
export function omsProductFromDto(
  dto: OmsProductDto,
  ctx: { customerCode: string },
): ProductRecord {
  return {
    id: String(dto.id),
    customerCode: ctx.customerCode,
    sku: dto.sku,
    barcode: dto.barcode ?? '',
    name: dto.name,
    lengthCm: dto.lengthCm ?? 0,
    widthCm: dto.widthCm ?? 0,
    heightCm: dto.heightCm ?? 0,
    weightKg: dto.weightKg ?? 0,
    declaredPrice: (dto.declaredPrice ?? 0).toFixed(4),
    origin: dto.origin ?? '',
    type: dto.type ?? '',
    status: OMS_PRODUCT_STATUS_FROM_API[dto.status] ?? '待审核',
    isNewPending: dto.newPending,
    reviewRejectReason: dto.reviewReason ?? undefined,
    retired: dto.retired,
    combo: dto.kind === 'COMBO',
  }
}

export interface OmsProductSavePayload {
  sku: string
  barcode?: string
  name: string
  lengthCm: number
  widthCm: number
  heightCm: number
  weightKg: number
  declaredPrice: number
  origin?: string
  type?: string
}

/** OMS 产品列表（客户维度；回本客户全部产品含驳回/废弃，页面侧筛选） */
export function listOmsProducts(client: ApiClient, customerId: number): Promise<OmsProductDto[]> {
  return client.get<OmsProductDto[]>('/api/oms/products', { customerId })
}

export function createOmsProduct(
  client: ApiClient,
  customerId: number,
  account: string,
  payload: OmsProductSavePayload,
): Promise<OmsProductDto> {
  return client.post<OmsProductDto>('/api/oms/products', payload, { customerId, account })
}

export function updateOmsProduct(
  client: ApiClient,
  id: number,
  customerId: number,
  account: string,
  payload: OmsProductSavePayload,
): Promise<OmsProductDto> {
  return client.put<OmsProductDto>(`/api/oms/products/${id}`, payload, { customerId, account })
}

/** 删除产品：被单据/库存引用回 400 原文（仅可废弃）；未引用物理删除 */
export function deleteOmsProduct(
  client: ApiClient,
  id: number,
  customerId: number,
  account: string,
): Promise<void> {
  return client.del<void>(`/api/oms/products/${id}`, { customerId, account })
}

/** 废弃（停用）/ 恢复产品 */
export function setOmsProductRetired(
  client: ApiClient,
  id: number,
  customerId: number,
  account: string,
  retired: boolean,
): Promise<OmsProductDto> {
  return client.post<OmsProductDto>(
    `/api/oms/products/${id}/retire`,
    { retired },
    {
      customerId,
      account,
    },
  )
}

export interface OmsComboComponentPayload {
  componentProductId: number
  qtyPerCombo: number
}

/** 建组合产品（子件须同客户普通产品、用量为正；组合本体不产生独立库存行） */
export function createOmsComboProduct(
  client: ApiClient,
  customerId: number,
  account: string,
  payload: OmsProductSavePayload & { components: OmsComboComponentPayload[] },
): Promise<OmsProductDto> {
  return client.post<OmsProductDto>('/api/oms/products/combo', payload, { customerId, account })
}

/** 组合展开：qty 件 → 子件产品 id → 所需总量（普通产品恒等展开） */
export function expandOmsProduct(
  client: ApiClient,
  id: number,
  customerId: number,
  qty: number,
): Promise<Record<string, number>> {
  return client.get<Record<string, number>>(`/api/oms/products/${id}/expand`, { customerId, qty })
}

/** 入库可选产品面：仅已审核且未废弃（驳回/待审核/废弃不出现） */
export function listOmsApprovableProducts(
  client: ApiClient,
  customerId: number,
): Promise<OmsProductDto[]> {
  return client.get<OmsProductDto[]>('/api/oms/products/approvable-for-inbound', { customerId })
}

/** OMP 产品审核通过：仅待审核可流转，其余回 409 原文 */
export function approveOmpProduct(client: ApiClient, id: number): Promise<OmsProductDto> {
  return client.post<OmsProductDto>(`/api/omp/products/${id}/approve`)
}

/** OMP 产品审核驳回：原因必填（空回 400 原文），驳回后状态与原因对 OMS 可见 */
export function rejectOmpProduct(
  client: ApiClient,
  id: number,
  reason: string,
): Promise<OmsProductDto> {
  return client.post<OmsProductDto>(`/api/omp/products/${id}/reject`, { reason })
}

/** OMP 代管重置客户 OMS 账号密码：新密码由运营方录入一次提交，响应不回密码 */
export function resetOmpCustomerOmsPassword(
  client: ApiClient,
  customerId: number,
  account: string,
  newPassword: string,
): Promise<void> {
  return client.post<void>(
    `/api/omp/customers/${customerId}/oms-accounts/${account}/reset-password`,
    {
      newPassword,
    },
  )
}

// --- 箱型（OMS 客户面，TC-WP02-008） -----------------------------------------

/** 与后端 BoxType 实体逐字对齐 */
export interface BoxTypeDto {
  id: number
  customerId: number
  barcode: string
  name: string
  lengthCm: number | null
  widthCm: number | null
  heightCm: number | null
  weightKg: number | null
}

export function boxTypeFromDto(dto: BoxTypeDto, ctx: { customerCode: string }): BoxTypeRecord {
  return {
    id: String(dto.id),
    customerCode: ctx.customerCode,
    barcode: dto.barcode,
    name: dto.name,
    lengthCm: dto.lengthCm ?? 0,
    widthCm: dto.widthCm ?? 0,
    heightCm: dto.heightCm ?? 0,
    weightKg: dto.weightKg ?? 0,
  }
}

export interface BoxTypeSavePayload {
  barcode: string
  name: string
  lengthCm: number
  widthCm: number
  heightCm: number
  weightKg: number
}

export function listOmsBoxTypes(client: ApiClient, customerId: number): Promise<BoxTypeDto[]> {
  return client.get<BoxTypeDto[]>('/api/oms/box-types', { customerId })
}

export function createOmsBoxType(
  client: ApiClient,
  customerId: number,
  account: string,
  payload: BoxTypeSavePayload,
): Promise<BoxTypeDto> {
  return client.post<BoxTypeDto>('/api/oms/box-types', payload, { customerId, account })
}

export function updateOmsBoxType(
  client: ApiClient,
  id: number,
  customerId: number,
  account: string,
  payload: BoxTypeSavePayload,
): Promise<BoxTypeDto> {
  return client.put<BoxTypeDto>(`/api/oms/box-types/${id}`, payload, { customerId, account })
}

/** 删除箱型：被入库单引用回 400 拦截原文；不属该客户回 404 */
export function deleteOmsBoxType(
  client: ApiClient,
  id: number,
  customerId: number,
  account: string,
): Promise<void> {
  return client.del<void>(`/api/oms/box-types/${id}`, { customerId, account })
}

// --- 店铺（OMS 客户面）与来源（OMP 面）（TC-WP02-010 / TC-WP01-016） -----------

/** 与后端 OmsStoreController.StoreView 逐字对齐：credentialRef 只出掩码 + 在册标记 */
export interface StoreViewDto {
  id: number
  customerId: number
  sourceCode: string
  shopCode: string
  name: string
  siteRegion: string | null
  authStatus: string
  syncStatus: string
  connectionId: string | null
  credentialRefMasked: string | null
  credentialRefPresent: boolean
  extAttrs: Record<string, string>
  inventorySyncEnabled: boolean
}

export function storeFromDto(dto: StoreViewDto, ctx: { customerCode: string }): StoreRecord {
  return {
    id: String(dto.id),
    customerCode: ctx.customerCode,
    sourceCode: dto.sourceCode,
    shopCode: dto.shopCode,
    name: dto.name,
    siteRegion: dto.siteRegion,
    authStatus: dto.authStatus as StoreRecord['authStatus'],
    syncStatus: dto.syncStatus as StoreRecord['syncStatus'],
    connectionId: dto.connectionId,
    credentialRefMasked: dto.credentialRefMasked,
    credentialRefPresent: dto.credentialRefPresent,
    extAttrs: { ...dto.extAttrs },
    inventorySyncEnabled: dto.inventorySyncEnabled,
  }
}

export function listOmsStores(client: ApiClient, customerId: number): Promise<StoreViewDto[]> {
  return client.get<StoreViewDto[]>('/api/oms/stores', { customerId })
}

export interface OmsStoreCreatePayload {
  customerId: number
  sourceCode: string
  shopCode: string
  name: string
  siteRegion?: string
  connectionId?: string
  credentialRef?: string
  extAttrs?: Record<string, string>
  inventorySyncEnabled: boolean
}

export function createOmsStore(
  client: ApiClient,
  account: string,
  payload: OmsStoreCreatePayload,
): Promise<StoreViewDto> {
  return client.post<StoreViewDto>('/api/oms/stores', payload, { account })
}

export interface OmsStoreUpdatePayload {
  shopCode: string
  name?: string
  siteRegion?: string
  extAttrs?: Record<string, string>
  authStatus?: string
  syncStatus?: string
  credentialRef?: string
}

export function updateOmsStore(
  client: ApiClient,
  id: number,
  customerId: number,
  account: string,
  payload: OmsStoreUpdatePayload,
): Promise<StoreViewDto> {
  return client.put<StoreViewDto>(`/api/oms/stores/${id}`, payload, { customerId, account })
}

/** 与后端 SourcePlatform 实体逐字对齐 */
export interface SourcePlatformDto {
  id: number
  code: string
  name: string
  /** PLATFORM / ERP */
  sourceType: string
  adapterId: string | null
  authorizable: boolean
}

export function sourcePlatformFromDto(dto: SourcePlatformDto): SourcePlatformRecord {
  return {
    id: String(dto.id),
    code: dto.code,
    name: dto.name,
    sourceType: dto.sourceType as SourcePlatformRecord['sourceType'],
    adapterId: dto.adapterId,
    authorizable: dto.authorizable,
  }
}

/** OMP 来源列表：sourceType 必填分面（PLATFORM / ERP 分别读取后合并呈现） */
export function listOmpSourcePlatforms(
  client: ApiClient,
  sourceType: 'PLATFORM' | 'ERP',
): Promise<SourcePlatformDto[]> {
  return client.get<SourcePlatformDto[]>('/api/omp/source-platforms', { sourceType })
}

export interface SourcePlatformCreatePayload {
  code: string
  name: string
  sourceType: 'PLATFORM' | 'ERP'
  adapterId?: string
  authorizable: boolean
}

/** OMP 新建来源：代码租户内唯一，撞码回 409 原文；来源维度无更新/删除端点（服务层仅 create/list） */
export function createOmpSourcePlatform(
  client: ApiClient,
  payload: SourcePlatformCreatePayload,
): Promise<SourcePlatformDto> {
  return client.post<SourcePlatformDto>('/api/omp/source-platforms', payload)
}

// --- 客户 API Key 查询面（TC-WP02-002） ----------------------------------------

/** 与后端 OmsApiKeyController.ApiKeyView 逐字对齐：secret 只回长度 + 固定掩码 */
export interface ApiKeyViewDto {
  id: number
  customerId: number
  appKey: string
  appSecretLength: number
  appSecretMasked: string
  remark: string | null
  createdAt: string
  createdBy: string
}

export function apiKeyFromDto(dto: ApiKeyViewDto, ctx: { customerCode: string }): ApiKeyViewRecord {
  return {
    id: String(dto.id),
    customerCode: ctx.customerCode,
    appKey: dto.appKey,
    appSecretLength: dto.appSecretLength,
    appSecretMasked: dto.appSecretMasked,
    remark: dto.remark ?? '',
    createdAt: dto.createdAt,
    createdBy: dto.createdBy,
  }
}

/** 客户 API Key 查询：客户不存在回 404；响应永不含 secret 原文 */
export function listOmsApiKeys(client: ApiClient, customerId: number): Promise<ApiKeyViewDto[]> {
  return client.get<ApiKeyViewDto[]>('/api/oms/api-keys', { customerId })
}

// --- 费用项 CRUD（OMP 面，契约 FeeItemSave / FeeItemView） ----------------------

/** 与后端 FeeItem 实体逐字对齐（POST/PUT 响应形状：保存后实体，不含 rules） */
export interface FeeItemDto {
  id: number
  name: string
  category: string
  calcVariable: string
  dispositionAction: string | null
  pricingMode: string
  weightUnit: string
  weightBasis: string
  dimDivisor: number | null
  boxWeightLimitLb: number | null
  freeQty: number
  minCharge: number | null
  maxCharge: number | null
  applicableChannels: string[]
  enabled: boolean
}

/**
 * 费用项回读视图（契约 OMP v1.0.18 FeeItemView，GET 单查/列表）：实体全部字段
 * + 审计四字段 + rules（规则/条件/分档，形状与 FeeItemSave.rules 逐字段同源
 * 对称；无规则时为空数组）。条件算子为落库生效值（保存省略时已按 EQ 落库）。
 */
export interface FeeItemViewDto extends FeeItemDto {
  tenantId: number
  createdAt: string
  updatedAt: string
  createdBy: string | null
  updatedBy: string | null
  rules: FeeItemRulePayload[]
}

export interface FeeItemRulePayload {
  conditions: { field: string; operator: string; value: string }[]
  tiers: { rangeFrom: number | null; rangeTo: number | null; unitPrice: number }[]
}

export interface FeeItemSavePayload {
  name: string
  category: string
  calcVariable: string
  pricingMode: string
  weightUnit: string
  weightBasis: string
  dimDivisor?: number | null
  boxWeightLimitLb?: number | null
  freeQty: number
  minCharge?: number | null
  maxCharge?: number | null
  applicableChannels: string[]
  enabled: boolean
  dispositionAction?: string | null
  rules: FeeItemRulePayload[]
}

export const FEE_ITEM_CATEGORY_FROM_API: Record<string, FeeItem['category']> = {
  INBOUND_OPERATION: '入库操作费',
  OUTBOUND_OPERATION: '出库操作费',
  RETURN_OPERATION: '退件操作费',
  VALUE_ADDED: '增值服务',
}

export const FEE_ITEM_CATEGORY_TO_API: Record<FeeItem['category'], string> = {
  入库操作费: 'INBOUND_OPERATION',
  出库操作费: 'OUTBOUND_OPERATION',
  退件操作费: 'RETURN_OPERATION',
  增值服务: 'VALUE_ADDED',
}

const FEE_ITEM_VARIABLE_FROM_API: Record<string, FeeItem['billingVariable']> = {
  QTY: '件数',
  TICKET: '票数',
  TICKET_WEIGHT: '票总重',
  MAX_SKU_WEIGHT: '单SKU重量',
  DISPOSITION_QTY: 'DISPOSITION_QTY',
  BOX_QTY: 'BOX_QTY',
  ELIGIBLE_BOX_QTY: 'ELIGIBLE_BOX_QTY',
  SKU_KIND_COUNT: 'SKU_KIND_COUNT',
  RELABEL_QTY: 'RELABEL_QTY',
  COUNTED_QTY: 'COUNTED_QTY',
  DISPOSED_QTY: 'DISPOSED_QTY',
}

const FEE_ITEM_VARIABLE_TO_API: Record<string, string> = {
  件数: 'QTY',
  票数: 'TICKET',
  票总重: 'TICKET_WEIGHT',
  单SKU重量: 'MAX_SKU_WEIGHT',
}

/**
 * 费用项回读视图 → 页面记录（契约 OMP v1.0.18 起 GET 单查/列表回 FeeItemView）：
 * rules 逐字段映射（条件 field/operator/value、分档 rangeFrom/rangeTo/unitPrice，
 * 顺序即回读序、不重排）；tiers 派生为 rules[0] 的阶梯视图（引擎-facing 不变量，
 * 见 pricing.ts feeItemLadderFromRules）；标量字段（pricingMode/freeQty/
 * dimDivisor/boxWeightLimitLb/minCharge/maxCharge）逐字回环，编辑保存不丢失。
 * 渠道含后端显式值 ALL_CHANNELS 时回页面「全部渠道」哨兵 'ALL'。
 * POST/PUT 响应为保存后实体（无 rules），以同一函数映射时 rules 视为空数组。
 */
export function feeItemFromDto(dto: FeeItemDto & { rules?: FeeItemRulePayload[] }): FeeItem {
  const rules: FeeItemRule[] = (dto.rules ?? []).map((rule) => ({
    conditions: rule.conditions.map((c) => ({
      field: c.field as FeeItemRule['conditions'][number]['field'],
      operator: c.operator as FeeItemRule['conditions'][number]['operator'],
      value: c.value,
    })),
    tiers: rule.tiers.map((t) => ({
      rangeFrom: t.rangeFrom,
      rangeTo: t.rangeTo,
      unitPrice: t.unitPrice,
    })),
  }))
  return {
    id: String(dto.id),
    name: dto.name,
    category: FEE_ITEM_CATEGORY_FROM_API[dto.category] ?? '出库操作费',
    billingVariable: FEE_ITEM_VARIABLE_FROM_API[dto.calcVariable] ?? '件数',
    dispositionAction: dto.dispositionAction,
    pricingMode: dto.pricingMode === 'FLAT_PER_TICKET' ? 'FLAT_PER_TICKET' : 'PER_UNIT',
    rules,
    weightUnit: dto.weightUnit === 'LB' ? 'lb' : 'kg',
    weightBasis: dto.weightBasis === 'MAX_ACTUAL_VOLUMETRIC' ? '实重与体积重取大' : '实重',
    dimDivisor: dto.dimDivisor,
    boxWeightLimitLb: dto.boxWeightLimitLb,
    freeQty: dto.freeQty,
    minCharge: dto.minCharge,
    maxCharge: dto.maxCharge,
    tiers: feeItemLadderFromRules(rules),
    applicableChannels: dto.applicableChannels.includes('ALL_CHANNELS')
      ? 'ALL'
      : [...dto.applicableChannels],
    enabled: dto.enabled,
  }
}

/**
 * 页面费用项 → 保存载荷：rules 按编辑面原样下发（条件三段 field/operator/value
 * 与分档 rangeFrom/rangeTo/unitPrice 逐字段对应后端模型，顺序不变），后端按
 * 整体替换口径落库；pricingMode 与标量字段逐字回环（重量型变量须 FLAT 的
 * 口径由 validateFeeItem 同源拦截、编辑面选变量时自动切换，不在此静默改写）。
 */
export function feeItemToSavePayload(item: FeeItem): FeeItemSavePayload {
  const calcVariable = FEE_ITEM_VARIABLE_TO_API[item.billingVariable] ?? item.billingVariable
  return {
    name: item.name,
    category: FEE_ITEM_CATEGORY_TO_API[item.category],
    calcVariable,
    pricingMode: item.pricingMode,
    weightUnit: item.weightUnit === 'lb' ? 'LB' : 'KG',
    weightBasis: item.weightBasis === '实重与体积重取大' ? 'MAX_ACTUAL_VOLUMETRIC' : 'ACTUAL',
    dimDivisor: item.dimDivisor,
    boxWeightLimitLb: item.boxWeightLimitLb,
    freeQty: item.freeQty,
    minCharge: item.minCharge,
    maxCharge: item.maxCharge,
    applicableChannels:
      item.applicableChannels === 'ALL' ? ['ALL_CHANNELS'] : [...item.applicableChannels],
    enabled: item.enabled,
    dispositionAction: item.dispositionAction,
    rules: item.rules.map((rule) => ({
      conditions: rule.conditions.map((c) => ({
        field: c.field,
        operator: c.operator,
        value: c.value,
      })),
      tiers: rule.tiers.map((t) => ({
        rangeFrom: t.rangeFrom,
        rangeTo: t.rangeTo,
        unitPrice: t.unitPrice,
      })),
    })),
  }
}

// ---------------------------------------------------------------------------
// 统计分析两报表（统计分析两页接线包 2026-12-10；契约 OMP v1.0.21 / OMS
// v1.0.18，后端 backend/README §63，服务 InventoryReportService）
//
// 规格 §12 报表口径（复核 F4）三条的结构性落点：
// - 明细行按 客户 × 仓 × 产品 × 质量 分行（次品单独列行，不得只计入合计）；
// - totals 合计行由后端按明细行逐列相加生成（合计恒等于明细之和），页面
//   只回读呈现、不前端自算；
// - 统计值（期初/期末、库龄段量）为负的行带 anomaly=true + anomalyReasons
//   并汇入 PeriodAnalysis.anomalies 清单（库龄面无 anomalies 清单、标记在
//   行上），数值照实呈现不修正不隐藏。
// OMS 两面客户范围由 account 归属客户在服务端定界（不接受自报 customerId）；
// 子账号逐页服务端权限校验（库存分析须「统计分析/库存流水分析」、库龄分析
// 须「统计分析/库龄分析」节点或子/祖先，否则 403），页面透传原文呈现。
// OMP 两面运营侧可跨客户：customerId / warehouseId / productId 均可选。
// 期间窗口 [from, to]（occurredAt UTC，含两端）必填，to 早于 from 回 400
// 「统计窗口非法：from / to 必填且 to 不得早于 from」；库龄 asOf 缺省当日
// （UTC），库龄 = asOf − 上架日期 + 1。统计与 WMS 流水同表同源，无 T+2 滞后。
// ---------------------------------------------------------------------------

/** 库存质量（后端 Inventory.Quality 枚举名原文，与契约 enum 逐字对齐） */
export type ReportQuality = 'POSITIVE' | 'DEFECTIVE'

/** 与后端 InventoryReportService.PeriodRow 记录逐字对齐（OMS/OMP 同名同形） */
export interface PeriodRowDto {
  customerId: number
  warehouseId: number
  productId: number
  quality: ReportQuality
  openingQty: number
  /** 入库（上架，docType≠RETURN） */
  inboundQty: number
  /** 退件（退件上架，docType=RETURN） */
  returnQty: number
  /** 移库净额（移入 − 移出；跨质量区移库即属性转换） */
  transferQty: number
  /** 出库扣减（负值属正常流量） */
  outboundQty: number
  adjustQty: number
  /** 盘点净额（盘盈 − 盘亏） */
  stocktakeQty: number
  /** 次品销毁/处置出仓（负值） */
  disposalQty: number
  /** 期末 = 期初 + 七类流水之和 */
  closingQty: number
  /** 期初/期末为负 = 数据异常，页面须标记 */
  anomaly: boolean
  anomalyReasons: string[]
}

/** 与后端 PeriodTotals 记录逐字对齐（由明细行逐列相加生成） */
export interface PeriodTotalsDto {
  openingQty: number
  inboundQty: number
  returnQty: number
  transferQty: number
  outboundQty: number
  adjustQty: number
  stocktakeQty: number
  disposalQty: number
  closingQty: number
}

/** 与后端 PeriodAnalysis 记录逐字对齐（anomalies 为 rows 的异常子集） */
export interface PeriodAnalysisDto {
  rows: PeriodRowDto[]
  totals: PeriodTotalsDto
  anomalies: PeriodRowDto[]
  from: string
  to: string
}

/** 与后端 InventoryReportService.AgeRow 记录逐字对齐（OMS/OMP 同名同形） */
export interface AgeRowDto {
  customerId: number
  warehouseId: number
  productId: number
  quality: ReportQuality
  bucket0To30: number
  bucket31To60: number
  bucket61To90: number
  bucket91To180: number
  bucketOver180: number
  totalQty: number
  /** Σ 件数 × 单件重 kg（实测优先，4 位小数） */
  totalWeightKg: number
  /** Σ 件数 × 单件体积 m³（实测尺寸优先，6 位小数） */
  totalVolumeCbm: number
  /** Σ 件数 × 申报价（4 位小数） */
  totalDeclaredAmount: number
  /** 件数加权平均库龄（2 位小数） */
  averageAgeDays: number
  anomaly: boolean
  anomalyReasons: string[]
}

/** 与后端 AgeTotals 记录逐字对齐（平均库龄为合计口径件数加权值） */
export interface AgeTotalsDto {
  bucket0To30: number
  bucket31To60: number
  bucket61To90: number
  bucket91To180: number
  bucketOver180: number
  totalQty: number
  totalWeightKg: number
  totalVolumeCbm: number
  totalDeclaredAmount: number
  averageAgeDays: number
}

/** 与后端 AgeAnalysis 记录逐字对齐 */
export interface AgeAnalysisDto {
  rows: AgeRowDto[]
  totals: AgeTotalsDto
  /** 统计日期（YYYY-MM-DD） */
  asOf: string
}

/** OMS 库存分析查询（客户范围由 account 定界，不带 customerId） */
export interface OmsPeriodAnalysisQuery {
  /** 窗口下界（含），ISO date-time */
  from: string
  /** 窗口上界（含），ISO date-time；早于 from 回 400 */
  to: string
  warehouseId?: number
  productId?: number
}

/** OMP 库存分析查询（运营侧跨客户，筛选均可选） */
export interface OmpPeriodAnalysisQuery extends OmsPeriodAnalysisQuery {
  customerId?: number
}

/** OMS 库龄分析查询（asOf 缺省不下发 = 当日 UTC） */
export interface OmsAgeAnalysisQuery {
  /** 统计日期（YYYY-MM-DD） */
  asOf?: string
  warehouseId?: number
  productId?: number
}

/** OMP 库龄分析查询（运营侧跨客户，筛选均可选） */
export interface OmpAgeAnalysisQuery extends OmsAgeAnalysisQuery {
  customerId?: number
}

/** OMS 库存分析·期间统计（客户维度；无统计菜单的子账号回 403） */
export function getOmsInventoryAnalysis(
  client: ApiClient,
  account: string,
  query: OmsPeriodAnalysisQuery,
): Promise<PeriodAnalysisDto> {
  return client.get<PeriodAnalysisDto>('/api/oms/report/inventory-analysis', {
    account,
    ...query,
  })
}

/** OMS 库龄分析（客户维度；无库龄分析菜单的子账号回 403） */
export function getOmsAgeAnalysis(
  client: ApiClient,
  account: string,
  query: OmsAgeAnalysisQuery = {},
): Promise<AgeAnalysisDto> {
  return client.get<AgeAnalysisDto>('/api/oms/report/age-analysis', { account, ...query })
}

/** OMP 库存分析·期间统计（运营侧跨客户，与 OMS 同名报表同服务同口径） */
export function getOmpInventoryAnalysis(
  client: ApiClient,
  query: OmpPeriodAnalysisQuery,
): Promise<PeriodAnalysisDto> {
  return client.get<PeriodAnalysisDto>('/api/omp/report/inventory-analysis', { ...query })
}

/** OMP 库龄分析（运营侧跨客户，与 OMS 同名报表同服务同口径） */
export function getOmpAgeAnalysis(
  client: ApiClient,
  query: OmpAgeAnalysisQuery = {},
): Promise<AgeAnalysisDto> {
  return client.get<AgeAnalysisDto>('/api/omp/report/age-analysis', { ...query })
}

export function listOmpFeeItems(client: ApiClient): Promise<FeeItemViewDto[]> {
  return client.get<FeeItemViewDto[]>('/api/omp/fee-items')
}

export function getOmpFeeItem(client: ApiClient, id: number): Promise<FeeItemViewDto> {
  return client.get<FeeItemViewDto>(`/api/omp/fee-items/${id}`)
}

export function createOmpFeeItem(
  client: ApiClient,
  payload: FeeItemSavePayload,
): Promise<FeeItemDto> {
  return client.post<FeeItemDto>('/api/omp/fee-items', payload)
}

export function updateOmpFeeItem(
  client: ApiClient,
  id: number,
  payload: FeeItemSavePayload,
): Promise<FeeItemDto> {
  return client.put<FeeItemDto>(`/api/omp/fee-items/${id}`, payload)
}

// ---------------------------------------------------------------------------
// 换标作业记录（TC-WP07-013 落点；契约 WMS v1.0.20 / OMS v1.0.21）：
// 退件二次换标费等条件费用的触发凭证——计费事实自已完成记录的实际换标
// 件数合计回填（无记录/0 件核销完成不计费）。字段与后端 RelabelWorkRecord
// 实体逐项对齐。
// ---------------------------------------------------------------------------

/** 换标作业状态（与 WMS 换标服务页签逐值对齐：待处理/待拣货/处理中/已处理） */
export type RelabelWorkStatus = 'PENDING' | 'TO_PICK' | 'PROCESSING' | 'COMPLETED'

export interface RelabelWorkRecordDto {
  id: number
  /** 任务号（FRST + 8 位流水） */
  docNo: string
  returnOrderId: number
  returnLineId: number
  customerId: number
  warehouseId: number
  productId: number
  /** 换标目标 FNSKU（可空） */
  newFnsku: string | null
  /** 换标目标 FNSKU 条码（可空） */
  newFnskuBarcode: string | null
  /** 计划换标件数 */
  plannedQty: number
  /** 实际换标件数（完成时录入；计费触发量） */
  completedQty: number
  status: RelabelWorkStatus
  createdBy: string | null
  updatedBy: string | null
  createdAt: string
  updatedAt: string
}

export interface CreateRelabelWorkPayload {
  returnOrderId: number
  returnLineId: number
  plannedQty: number
  newFnsku?: string | null
  newFnskuBarcode?: string | null
}

/** WMS 换标作业队列（warehouseId 必填；status 省略 = 全部页签） */
export function listWmsRelabelWorkRecords(
  client: ApiClient,
  query: { warehouseId: number; status?: RelabelWorkStatus },
): Promise<RelabelWorkRecordDto[]> {
  return client.get<RelabelWorkRecordDto[]>('/api/wms/relabel-work-records', { ...query })
}

export function getWmsRelabelWorkRecord(
  client: ApiClient,
  id: number,
): Promise<RelabelWorkRecordDto> {
  return client.get<RelabelWorkRecordDto>(`/api/wms/relabel-work-records/${id}`)
}

/** 按退件单回查换标作业记录 */
export function listWmsRelabelWorkRecordsByReturnOrder(
  client: ApiClient,
  returnOrderId: number,
): Promise<RelabelWorkRecordDto[]> {
  return client.get<RelabelWorkRecordDto[]>(
    `/api/wms/relabel-work-records/by-return-order/${returnOrderId}`,
  )
}

export function createWmsRelabelWorkRecord(
  client: ApiClient,
  payload: CreateRelabelWorkPayload,
): Promise<RelabelWorkRecordDto> {
  return client.post<RelabelWorkRecordDto>('/api/wms/relabel-work-records', payload)
}

/** 确认并开始处理（待处理 → 待拣货） */
export function startWmsRelabelWork(client: ApiClient, id: number): Promise<RelabelWorkRecordDto> {
  return client.post<RelabelWorkRecordDto>(`/api/wms/relabel-work-records/${id}/start`)
}

/** 拣货确认（待拣货 → 处理中） */
export function pickWmsRelabelWork(client: ApiClient, id: number): Promise<RelabelWorkRecordDto> {
  return client.post<RelabelWorkRecordDto>(`/api/wms/relabel-work-records/${id}/pick`)
}

/** 完成换标作业（处理中 → 已处理，录实际换标件数；0 = 核销完成、不构成计费凭证） */
export function completeWmsRelabelWork(
  client: ApiClient,
  id: number,
  completedQty: number,
): Promise<RelabelWorkRecordDto> {
  return client.post<RelabelWorkRecordDto>(`/api/wms/relabel-work-records/${id}/complete`, {
    completedQty,
  })
}

/** OMS 换标作业记录列表（客户维度只读：account 定归属客户） */
export function listOmsRelabelWorkRecords(
  client: ApiClient,
  account: string,
): Promise<RelabelWorkRecordDto[]> {
  return client.get<RelabelWorkRecordDto[]>('/api/oms/relabel-work-records', { account })
}

/** OMS 换标作业记录详情（客户维度只读；他人/不存在回 404） */
export function getOmsRelabelWorkRecord(
  client: ApiClient,
  account: string,
  id: number,
): Promise<RelabelWorkRecordDto> {
  return client.get<RelabelWorkRecordDto>(`/api/oms/relabel-work-records/${id}`, { account })
}

// ---------------------------------------------------------------------------
// 公告模块（P0010 / 规格 §10.4，契约 OMP v1.0.22 发布面 / OMS v1.0.22 展示面；
// backend/README §67）
// - OMP 发布面 6 操作与权限树六节点（详情/搜索/编辑/发布/废弃/新建）一一
//   对应；**无删除操作**（公告不设物理删除、废弃即终态）。编辑仅草稿：
//   已发布回 409「已发布公告不可直接编辑，请废弃后新建: {id}」、已废弃回
//   409 终态原文；发布仅草稿、发布时间 = 发布动作时刻（仅立即发布）。
// - 指定客户目标集在控制器逐个校验存在（不存在回 404「客户不存在: {id}」）；
//   附件为独立子资源（D0014 / 契约 v1.0.26）：草稿 multipart 逐个上传、
//   草稿移除、OMP 追溯下载；保存请求不再携带附件元数据（双写退役）。
// - OMS 展示面 4 操作：公告区列表 / 弹窗待确认集 / 确认回写 / 附件下载
//   （account 定归属客户，ack 按账号维度落痕、幂等；下载每次复检已发布
//   + 受众可见 + READY）；回读视图只出展示字段。
// ---------------------------------------------------------------------------

/** 与契约 OMP AnnouncementAttachment 逐字对齐 */
export interface AnnouncementAttachmentDto {
  id: number
  fileName: string
  extension: string
  contentType: string | null
  sizeBytes: number
  status: AnnouncementAttachmentStatus
  scanStatus: AnnouncementAttachmentScanStatus
  downloadable: boolean
}

/** 与契约 OMS OmsAnnouncementAttachment 逐字对齐（扫描字段不出客户面） */
export interface OmsAnnouncementAttachmentDto {
  id: number
  fileName: string
  extension: string
  contentType: string | null
  sizeBytes: number
  status: 'READY' | 'LEGACY_UNAVAILABLE'
  downloadable: boolean
}

/** 与后端 AnnouncementController.AnnouncementView 逐字对齐 */
export interface AnnouncementDto {
  id: number
  title: string
  contentHtml: string
  pushSystem: string
  audience: string
  targetCustomerIds: number[]
  permanent: boolean
  attachments: AnnouncementAttachmentDto[]
  status: string
  publishedAt: string | null
  createdBy: string
  createdAt: string
  updatedAt: string
}

/** 与后端 AnnouncementController.SaveAnnouncementRequest 逐字对齐 */
export interface SaveAnnouncementPayload {
  title: string
  contentHtml: string
  audience: string
  targetCustomerIds: number[]
  permanent: boolean
}

/** 公告搜索筛选（状态/名称/创建时间窗，与契约参数逐项对齐；时间窗双闭） */
export interface OmpAnnouncementListQuery {
  status?: string
  keyword?: string
  /** ISO date-time */
  createdFrom?: string
  /** ISO date-time */
  createdTo?: string
}

export function listOmpAnnouncements(
  client: ApiClient,
  query: OmpAnnouncementListQuery = {},
): Promise<AnnouncementDto[]> {
  return client.get<AnnouncementDto[]>('/api/omp/announcements', { ...query })
}

export function getOmpAnnouncement(client: ApiClient, id: number): Promise<AnnouncementDto> {
  return client.get<AnnouncementDto>(`/api/omp/announcements/${id}`)
}

export function createOmpAnnouncement(
  client: ApiClient,
  payload: SaveAnnouncementPayload,
): Promise<AnnouncementDto> {
  return client.post<AnnouncementDto>('/api/omp/announcements', payload)
}

export function updateOmpAnnouncement(
  client: ApiClient,
  id: number,
  payload: SaveAnnouncementPayload,
): Promise<AnnouncementDto> {
  return client.put<AnnouncementDto>(`/api/omp/announcements/${id}`, payload)
}

export function publishOmpAnnouncement(client: ApiClient, id: number): Promise<AnnouncementDto> {
  return client.post<AnnouncementDto>(`/api/omp/announcements/${id}/publish`)
}

export function discardOmpAnnouncement(client: ApiClient, id: number): Promise<AnnouncementDto> {
  return client.post<AnnouncementDto>(`/api/omp/announcements/${id}/discard`)
}

/** 草稿附件上传（multipart 单文件 file；进度由 shared XHR 客户端回传） */
export function uploadOmpAnnouncementAttachment(
  client: ApiClient,
  announcementId: number,
  file: AnnouncementAttachmentUploadFile,
  onProgress?: (progress: AnnouncementAttachmentUploadProgress) => void,
): Promise<AnnouncementAttachmentDto> {
  const formData = new FormData()
  formData.append('file', file as unknown as Blob, file.name)
  return client.upload<AnnouncementAttachmentDto>(
    `/api/omp/announcements/${announcementId}/attachments`,
    formData,
    { onProgress },
  )
}

/** 草稿附件移除（回执 status=REMOVED；已发布/已废弃后端回 409） */
export function removeOmpAnnouncementAttachment(
  client: ApiClient,
  announcementId: number,
  attachmentId: number,
): Promise<AnnouncementAttachmentDto> {
  return client.del<AnnouncementAttachmentDto>(
    `/api/omp/announcements/${announcementId}/attachments/${attachmentId}`,
  )
}

/** OMP 追溯下载（草稿/已发布/已废弃均可；二进制经后端鉴权代理） */
export function downloadOmpAnnouncementAttachment(
  client: ApiClient,
  announcementId: number,
  attachmentId: number,
): Promise<AnnouncementAttachmentDownload> {
  return client.download(
    `/api/omp/announcements/${announcementId}/attachments/${attachmentId}/download`,
  )
}

/** 与后端 AttachmentCapacityService.CapacityStatus 逐字对齐（backend §114/§148：usedBytes 共池合计，breakdownBytes 分项下发（深挖四十轮）） */
export interface AttachmentCapacityDto {
  tenantId: number
  usedBytes: number
  /** 深挖四十轮分项（announcement/voucher/ticket，和=usedBytes；旧后端缺失时不呈现） */
  breakdownBytes?: { announcement: number; voucher: number; ticket: number }
  limitBytes: number
  warnBytes: number
  usageRatio: number
  level: AttachmentCapacityLevel
  uploadBlocked: boolean
}

/** 与后端 AttachmentCapacityService.PatrolResult 逐字对齐（backend §114） */
export interface AttachmentCapacityPatrolDto {
  tenantId: number
  usedBytes: number
  limitBytes: number
  usageRatio: number
  level: AttachmentCapacityLevel
  alertRaised: boolean
}

/** 附件卷租户容量水位（权限公告详情 OMP-7.2.1；阈值默认 2GiB/80%；usedBytes 公告+凭证共池） */
export function getOmpAttachmentCapacity(client: ApiClient): Promise<AttachmentCapacityDto> {
  return client.get<AttachmentCapacityDto>('/api/omp/announcements/attachment-capacity')
}

/** 附件卷容量手动巡检（达 80% 落审计告警 24h 去重；权限公告编辑/新建） */
export interface InboundTrialRequestDto {
  customerId: number
  warehouseId: number
  businessDate: string
  actualWeightKg: number
  lengthCm?: number | null
  widthCm?: number | null
  heightCm?: number | null
  qty?: number
  boxWeightsLb?: number[] | null
}

export interface FreightTrialResultDto {
  freightTotal: number
  operationFeeTotal: number
  total: number
  lines: Array<{ label: string; amount: number; note?: string | null }>
  warnings: string[]
  trace: string
}

/** 入库试算（backend §115，契约 OMP v1.0.48）：只算入库操作费，freightTotal 恒 0 */
export function trialOmpFreightInbound(
  client: ApiClient,
  req: InboundTrialRequestDto,
): Promise<FreightTrialResultDto> {
  return client.post<FreightTrialResultDto>('/api/omp/freight/trial-inbound', req)
}

export function patrolOmpAttachmentCapacity(
  client: ApiClient,
): Promise<AttachmentCapacityPatrolDto> {
  return client.post<AttachmentCapacityPatrolDto>(
    '/api/omp/announcements/attachment-capacity/patrol',
    {},
  )
}

/** 与后端 OmsAnnouncementController.OmsAnnouncementView 逐字对齐（只出展示字段） */
export interface OmsAnnouncementDto {
  id: number
  title: string
  contentHtml: string
  permanent: boolean
  attachments: OmsAnnouncementAttachmentDto[]
  publishedAt: string
}

/** 与后端 OmsAnnouncementController.AckView 逐字对齐 */
export interface AnnouncementAckDto {
  announcementId: number
  account: string
  confirmedAt: string
}

/** OMS 公告区列表（account 定归属客户；可见已发布公告，发布时间倒序） */
export function listOmsAnnouncements(
  client: ApiClient,
  account: string,
): Promise<OmsAnnouncementDto[]> {
  return client.get<OmsAnnouncementDto[]>('/api/oms/announcements', { account })
}

/** OMS 弹窗待确认集（可见且本账号尚未确认；确认后不再出现） */
export function listOmsAnnouncementPopupPending(
  client: ApiClient,
  account: string,
): Promise<OmsAnnouncementDto[]> {
  return client.get<OmsAnnouncementDto[]>('/api/oms/announcements/popup-pending', { account })
}

/** OMS 弹窗确认回写（账号维度落痕，重复确认幂等；不可见回 404 不泄露存在性） */
export function ackOmsAnnouncement(
  client: ApiClient,
  account: string,
  id: number,
): Promise<AnnouncementAckDto> {
  return client.post<AnnouncementAckDto>(`/api/oms/announcements/${id}/ack`, undefined, { account })
}

/** OMS 附件下载（account 定归属客户；不可见/存量不可用统一 404） */
export function downloadOmsAnnouncementAttachment(
  client: ApiClient,
  account: string,
  announcementId: number,
  attachmentId: number,
): Promise<AnnouncementAttachmentDownload> {
  return client.download(
    `/api/oms/announcements/${announcementId}/attachments/${attachmentId}/download`,
    { account },
  )
}

/**
 * 公告附件容量汇总（深挖三十九轮，契约 OMP v1.0.64 / OMS v1.0.45，
 * 与工单附件 summary 同形）：count/totalSizeBytes/maxCount/
 * maxFileSizeBytes/remainingCount，前端容量呈现不臆造上限；OMS 定界
 * 同下载（account 归属客户，不可见统一 404 原文透传）。
 */
export interface AnnouncementAttachmentSummary {
  count: number
  totalSizeBytes: number
  maxCount: number
  maxFileSizeBytes: number
  remainingCount: number
}

export function getOmpAnnouncementAttachmentSummary(
  client: ApiClient,
  announcementId: number,
): Promise<AnnouncementAttachmentSummary> {
  return client.get<AnnouncementAttachmentSummary>(
    `/api/omp/announcements/${announcementId}/attachments/summary`,
  )
}

export function getOmsAnnouncementAttachmentSummary(
  client: ApiClient,
  account: string,
  announcementId: number,
): Promise<AnnouncementAttachmentSummary> {
  return client.get<AnnouncementAttachmentSummary>(
    `/api/oms/announcements/${announcementId}/attachments/summary`,
    { account },
  )
}

/** 公告附件容量呈现文案（与工单 summary 同口径：份数/总量/剩余/单文件上限） */
export function announcementAttachmentSummaryText(
  summary: AnnouncementAttachmentSummary,
): string {
  return ticketAttachmentSummaryText(summary)
}

/** mock 公告附件容量汇总（与清单同源计算，上限同 D0014 口径 10 份/10MB） */
export function mockAnnouncementAttachmentSummary(
  attachments: Pick<AnnouncementAttachment, 'sizeBytes'>[],
): AnnouncementAttachmentSummary {
  return {
    count: attachments.length,
    totalSizeBytes: attachments.reduce((sum, a) => sum + a.sizeBytes, 0),
    maxCount: 10,
    maxFileSizeBytes: 10 * 1024 * 1024,
    remainingCount: Math.max(10 - attachments.length, 0),
  }
}

// ---------- DTO → 页面记录映射（映射动作在本层收口，页面不直接消费 DTO） ----------

export function announcementAttachmentFromDto(
  dto: AnnouncementAttachmentDto,
): AnnouncementAttachment {
  return {
    id: dto.id,
    fileName: dto.fileName,
    extension: dto.extension,
    contentType: dto.contentType ?? null,
    sizeBytes: dto.sizeBytes,
    status: dto.status,
    scanStatus: dto.scanStatus ?? null,
    downloadable: dto.downloadable,
  }
}

function omsAnnouncementAttachmentFromDto(
  dto: OmsAnnouncementAttachmentDto,
): AnnouncementAttachment {
  return {
    id: dto.id,
    fileName: dto.fileName,
    extension: dto.extension,
    contentType: dto.contentType ?? null,
    sizeBytes: dto.sizeBytes,
    status: dto.status,
    scanStatus: null,
    downloadable: dto.downloadable,
  }
}

/** OMP 公告 DTO → 页面记录（状态/受众枚举在本层收口为页面联合类型） */
export function announcementFromDto(dto: AnnouncementDto): AnnouncementRecord {
  return {
    id: dto.id,
    title: dto.title,
    contentHtml: dto.contentHtml,
    pushSystem: dto.pushSystem,
    audience: dto.audience === 'SPECIFIC' ? 'SPECIFIC' : 'ALL',
    targetCustomerIds: [...(dto.targetCustomerIds ?? [])],
    permanent: dto.permanent,
    attachments: (dto.attachments ?? []).map(announcementAttachmentFromDto),
    status:
      dto.status === 'PUBLISHED' ? 'PUBLISHED' : dto.status === 'DISCARDED' ? 'DISCARDED' : 'DRAFT',
    publishedAtIso: dto.publishedAt ?? null,
    createdBy: dto.createdBy,
    createdAtIso: dto.createdAt,
    updatedAtIso: dto.updatedAt,
  }
}

/** OMS 公告 DTO → 展示记录（只出展示字段，与 OmsAnnouncementView 同形） */
export function omsAnnouncementFromDto(dto: OmsAnnouncementDto): OmsAnnouncementRecord {
  return {
    id: dto.id,
    title: dto.title,
    contentHtml: dto.contentHtml,
    permanent: dto.permanent,
    attachments: (dto.attachments ?? []).map(omsAnnouncementAttachmentFromDto),
    publishedAtIso: dto.publishedAt,
  }
}

/** 页面保存入参 → 契约载荷（字段逐项直传，校验以后端回执原文为最终判定） */
export function announcementSavePayload(input: AnnouncementSaveInput): SaveAnnouncementPayload {
  return {
    title: input.title,
    contentHtml: input.contentHtml,
    audience: input.audience,
    targetCustomerIds: [...input.targetCustomerIds],
    permanent: input.permanent,
  }
}

// ---------------------------------------------------------------------------
// 外部系统对接管理（对接一期，契约 OMP v1.0.27 新增 19 操作、v1.0.28
// 补订单池运营拒绝、v1.0.32 补预报池 4 操作，权限 OMP-11.7；
// backend/README §78/§79/§86）：连接/配对/订单池/预报池/接口异常/
// 回传消息（异常/消息含 forecastPoolEntryId 预报池落点）。
// DTO 与后端 OmpIntegrationController 视图逐字对齐；secret 明文仅开通/
// 轮换回执形状出现一次，连接列表形状无 secret 字段（永不回显）。
// ---------------------------------------------------------------------------

export interface IntegrationConnectionDto {
  id: number
  customerId: number
  sourceSystemCode: string
  adapterId: string | null
  role: string
  authType: string
  environment: IntegrationEnvironment
  status: IntegrationConnectionStatus
  settlementMode: string
  appKey: string | null
  callbackUrl: string | null
  directRelease: boolean
  warehouseIds: number[]
  capabilityJson: string | null
  approvedBy: string | null
  approvedAt: string | null
  remark: string | null
  createdAt: string
  updatedAt: string
}

export interface IntegrationCredentialDto {
  connection: IntegrationConnectionDto
  appKey: string
  secret: string
  callbackSecret: string
}

export interface IntegrationPairingDto {
  id: number
  connectionId: number
  pairingType: IntegrationPairingType
  externalCode: string
  internalRefId: number | null
  internalCode: string | null
  mappingType: string
  status: IntegrationPairingStatus
}

export interface OrderPoolEntryDto {
  id: number
  docNo: string
  connectionId: number
  customerId: number
  warehouseId: number | null
  externalOrderNo: string
  businessIdentityKey: string
  platformOrderNo: string | null
  /** 平台履约引用（backend §115；ERP 单为 null，旧载荷缺字段防御） */
  platformFulfillmentRef?: string | null
  /** 规则命中留痕五字段（backend §116；未命中 null/false，旧载荷缺字段防御） */
  matchedRuleId?: number | null
  ruleDueAt?: string | null
  ruleAppliedAt?: string | null
  labelType?: string | null
  ruleAutoAudit?: boolean
  storeCode: string | null
  status: OrderPoolStatus
  sourceType: string
  executionType: string
  settlementMode: string
  channelCode: string | null
  outboundDocNo: string | null
  holdReason: string | null
  releasedAt: string | null
  shippedAt: string | null
  createdAt: string
  updatedAt: string
}

export interface OrderPoolLineDto {
  id: number
  externalSku: string
  productId: number | null
  systemSku: string | null
  qty: number
  skuStatus: string
}

export interface ForecastPoolEntryDto {
  id: number
  docNo: string
  forecastType: ForecastType
  connectionId: number
  customerId: number
  warehouseId: number | null
  externalForecastNo: string
  businessIdentityKey: string
  status: ForecastPoolStatus
  sourceType: string
  executionType: string
  settlementMode: string
  trackingNo: string | null
  arrivalType: string | null
  loadingType: string | null
  returnType: string | null
  removalOrderNo: string | null
  fba: boolean
  documentDocNo: string | null
  holdReason: string | null
  releasedAt: string | null
  createdAt: string
  updatedAt: string
}

export interface ForecastPoolLineDto {
  id: number
  externalSku: string
  productId: number | null
  systemSku: string | null
  qty: number
  skuStatus: string
}

export interface IntegrationExceptionDto {
  id: number
  connectionId: number
  poolEntryId: number | null
  forecastPoolEntryId: number | null
  warehouseId: number | null
  type: IntegrationExceptionType
  reason: string
  status: IntegrationExceptionStatus
  ownerAccount: string | null
  resolvedBy: string | null
  resolvedAt: string | null
  resolution: string | null
  createdAt: string
}

export interface IntegrationMessageDto {
  id: number
  direction: IntegrationMessageDirection
  connectionId: number
  messageType: string
  poolEntryId: number | null
  forecastPoolEntryId: number | null
  externalRef: string | null
  status: IntegrationMessageStatus
  outcome: string | null
  attempts: number
  nextRetryAt: string | null
  lastError: string | null
  ownerAccount: string | null
  sentAt: string | null
  createdAt: string
  /** backend §152 认领字段（DTO 下发后透传，未下发缺省 null） */
  claimedBy?: string | null
  claimedAt?: string | null
  leaseUntil?: string | null
}

export function integrationConnectionFromDto(dto: IntegrationConnectionDto): IntegrationConnection {
  return {
    id: dto.id,
    customerId: dto.customerId,
    sourceSystemCode: dto.sourceSystemCode,
    adapterId: dto.adapterId,
    role: dto.role,
    authType: dto.authType,
    environment: dto.environment,
    status: dto.status,
    settlementMode: dto.settlementMode,
    appKey: dto.appKey,
    callbackUrl: dto.callbackUrl,
    directRelease: dto.directRelease,
    warehouseIds: [...(dto.warehouseIds ?? [])],
    capabilityJson: dto.capabilityJson,
    approvedBy: dto.approvedBy,
    approvedAtIso: dto.approvedAt,
    remark: dto.remark,
    createdAtIso: dto.createdAt,
    updatedAtIso: dto.updatedAt,
  }
}

export function integrationCredentialFromDto(
  dto: IntegrationCredentialDto,
): IntegrationCredentialReceipt {
  return {
    connection: integrationConnectionFromDto(dto.connection),
    appKey: dto.appKey,
    secret: dto.secret,
    callbackSecret: dto.callbackSecret,
  }
}

export function orderPoolEntryFromDto(dto: OrderPoolEntryDto): OrderPoolEntry {
  return {
    id: dto.id,
    docNo: dto.docNo,
    connectionId: dto.connectionId,
    customerId: dto.customerId,
    warehouseId: dto.warehouseId,
    externalOrderNo: dto.externalOrderNo,
    businessIdentityKey: dto.businessIdentityKey,
    platformOrderNo: dto.platformOrderNo,
    platformFulfillmentRef: dto.platformFulfillmentRef ?? null,
    matchedRuleId: dto.matchedRuleId ?? null,
    ruleDueAtIso: dto.ruleDueAt ?? null,
    ruleAppliedAtIso: dto.ruleAppliedAt ?? null,
    labelType: dto.labelType ?? null,
    ruleAutoAudit: dto.ruleAutoAudit ?? false,
    storeCode: dto.storeCode,
    status: dto.status,
    sourceType: dto.sourceType,
    executionType: dto.executionType,
    settlementMode: dto.settlementMode,
    channelCode: dto.channelCode,
    outboundDocNo: dto.outboundDocNo,
    holdReason: dto.holdReason,
    releasedAtIso: dto.releasedAt,
    shippedAtIso: dto.shippedAt,
    createdAtIso: dto.createdAt,
    updatedAtIso: dto.updatedAt,
  }
}

export function forecastPoolEntryFromDto(dto: ForecastPoolEntryDto): ForecastPoolEntry {
  return {
    id: dto.id,
    docNo: dto.docNo,
    forecastType: dto.forecastType,
    connectionId: dto.connectionId,
    customerId: dto.customerId,
    warehouseId: dto.warehouseId,
    externalForecastNo: dto.externalForecastNo,
    businessIdentityKey: dto.businessIdentityKey,
    status: dto.status,
    sourceType: dto.sourceType,
    executionType: dto.executionType,
    settlementMode: dto.settlementMode,
    trackingNo: dto.trackingNo,
    arrivalType: dto.arrivalType,
    loadingType: dto.loadingType,
    returnType: dto.returnType,
    removalOrderNo: dto.removalOrderNo,
    fba: dto.fba,
    documentDocNo: dto.documentDocNo,
    holdReason: dto.holdReason,
    releasedAtIso: dto.releasedAt,
    createdAtIso: dto.createdAt,
    updatedAtIso: dto.updatedAt,
  }
}

export function integrationExceptionFromDto(
  dto: IntegrationExceptionDto,
): IntegrationExceptionRecord {
  return {
    id: dto.id,
    connectionId: dto.connectionId,
    poolEntryId: dto.poolEntryId,
    forecastPoolEntryId: dto.forecastPoolEntryId ?? null,
    warehouseId: dto.warehouseId,
    type: dto.type,
    reason: dto.reason,
    status: dto.status,
    ownerAccount: dto.ownerAccount,
    resolvedBy: dto.resolvedBy,
    resolvedAtIso: dto.resolvedAt,
    resolution: dto.resolution,
    createdAtIso: dto.createdAt,
  }
}

export function integrationMessageFromDto(dto: IntegrationMessageDto): IntegrationMessage {
  return {
    id: dto.id,
    direction: dto.direction,
    connectionId: dto.connectionId,
    messageType: dto.messageType,
    poolEntryId: dto.poolEntryId,
    forecastPoolEntryId: dto.forecastPoolEntryId ?? null,
    externalRef: dto.externalRef,
    status: dto.status,
    outcome: dto.outcome,
    attempts: dto.attempts,
    nextRetryAtIso: dto.nextRetryAt,
    lastError: dto.lastError,
    ownerAccount: dto.ownerAccount,
    sentAtIso: dto.sentAt,
    createdAtIso: dto.createdAt,
    claimedBy: dto.claimedBy ?? null,
    claimedAtIso: dto.claimedAt ?? null,
    leaseUntilIso: dto.leaseUntil ?? null,
  }
}

export interface CreateIntegrationConnectionPayload {
  customerId: number
  sourceSystemCode: string
  environment?: IntegrationEnvironment
  warehouseIds: number[]
  directRelease: boolean
  callbackUrl?: string | null
  remark?: string | null
}

export function createOmpIntegrationConnection(
  client: ApiClient,
  payload: CreateIntegrationConnectionPayload,
): Promise<IntegrationConnectionDto> {
  return client.post<IntegrationConnectionDto>('/api/omp/integration/connections', payload)
}

export function listOmpIntegrationConnections(
  client: ApiClient,
): Promise<IntegrationConnectionDto[]> {
  return client.get<IntegrationConnectionDto[]>('/api/omp/integration/connections')
}

/** 运营审核开通：secret 明文仅本响应出现一次 */
export function approveOmpIntegrationConnection(
  client: ApiClient,
  id: number,
): Promise<IntegrationCredentialDto> {
  return client.post<IntegrationCredentialDto>(`/api/omp/integration/connections/${id}/approve`, {})
}

export function rotateOmpIntegrationSecret(
  client: ApiClient,
  id: number,
): Promise<IntegrationCredentialDto> {
  return client.post<IntegrationCredentialDto>(
    `/api/omp/integration/connections/${id}/rotate-secret`,
    {},
  )
}

export function suspendOmpIntegrationConnection(
  client: ApiClient,
  id: number,
): Promise<IntegrationConnectionDto> {
  return client.post<IntegrationConnectionDto>(`/api/omp/integration/connections/${id}/suspend`, {})
}

export function activateOmpIntegrationConnection(
  client: ApiClient,
  id: number,
): Promise<IntegrationConnectionDto> {
  return client.post<IntegrationConnectionDto>(
    `/api/omp/integration/connections/${id}/activate`,
    {},
  )
}

export function disableOmpIntegrationConnection(
  client: ApiClient,
  id: number,
): Promise<IntegrationConnectionDto> {
  return client.post<IntegrationConnectionDto>(`/api/omp/integration/connections/${id}/disable`, {})
}

export function updateOmpIntegrationConnection(
  client: ApiClient,
  id: number,
  payload: { directRelease?: boolean; callbackUrl?: string | null; warehouseIds?: number[] },
): Promise<IntegrationConnectionDto> {
  return client.put<IntegrationConnectionDto>(`/api/omp/integration/connections/${id}`, payload)
}

export function listOmpIntegrationPairings(
  client: ApiClient,
  connectionId: number,
): Promise<IntegrationPairingDto[]> {
  return client.get<IntegrationPairingDto[]>(
    `/api/omp/integration/connections/${connectionId}/pairings`,
  )
}

export function upsertOmpIntegrationPairing(
  client: ApiClient,
  connectionId: number,
  payload: {
    pairingType: IntegrationPairingType
    externalCode: string
    internalRefId?: number | null
    internalCode?: string | null
  },
): Promise<IntegrationPairingDto> {
  return client.put<IntegrationPairingDto>(
    `/api/omp/integration/connections/${connectionId}/pairings`,
    payload,
  )
}

export function listOmpOrderPool(
  client: ApiClient,
  status?: OrderPoolStatus,
): Promise<OrderPoolEntryDto[]> {
  return client.get<OrderPoolEntryDto[]>('/api/omp/integration/order-pool', { status })
}

export function getOmpOrderPoolDetail(
  client: ApiClient,
  id: number,
): Promise<{ entry: OrderPoolEntryDto; lines: OrderPoolLineDto[] }> {
  return client.get<{ entry: OrderPoolEntryDto; lines: OrderPoolLineDto[] }>(
    `/api/omp/integration/order-pool/${id}`,
  )
}

export function releaseOmpOrderPool(client: ApiClient, id: number): Promise<OrderPoolEntryDto> {
  return client.post<OrderPoolEntryDto>(`/api/omp/integration/order-pool/${id}/release`, {})
}

/** 运营拒绝（契约 OMP v1.0.28）：原因必填 ≤512 字，终态不可逆 */
export function rejectOmpOrderPool(
  client: ApiClient,
  id: number,
  reason: string,
): Promise<OrderPoolEntryDto> {
  return client.post<OrderPoolEntryDto>(`/api/omp/integration/order-pool/${id}/reject`, {
    reason,
  })
}

export function listOmpForecastPool(
  client: ApiClient,
  status?: ForecastPoolStatus,
  forecastType?: ForecastType,
): Promise<ForecastPoolEntryDto[]> {
  return client.get<ForecastPoolEntryDto[]>('/api/omp/integration/forecast-pool', {
    status,
    forecastType,
  })
}

export function getOmpForecastPoolDetail(
  client: ApiClient,
  id: number,
): Promise<{ entry: ForecastPoolEntryDto; lines: ForecastPoolLineDto[] }> {
  return client.get<{ entry: ForecastPoolEntryDto; lines: ForecastPoolLineDto[] }>(
    `/api/omp/integration/forecast-pool/${id}`,
  )
}

export function releaseOmpForecastPool(
  client: ApiClient,
  id: number,
): Promise<ForecastPoolEntryDto> {
  return client.post<ForecastPoolEntryDto>(`/api/omp/integration/forecast-pool/${id}/release`, {})
}

/** 预报池运营拒绝（契约 OMP v1.0.32）：原因必填 ≤512 字，终态不可逆 */
export function rejectOmpForecastPool(
  client: ApiClient,
  id: number,
  reason: string,
): Promise<ForecastPoolEntryDto> {
  return client.post<ForecastPoolEntryDto>(`/api/omp/integration/forecast-pool/${id}/reject`, {
    reason,
  })
}

export function listOmpIntegrationExceptions(
  client: ApiClient,
  status?: IntegrationExceptionStatus,
): Promise<IntegrationExceptionDto[]> {
  return client.get<IntegrationExceptionDto[]>('/api/omp/integration/exceptions', { status })
}

export function resolveOmpIntegrationException(
  client: ApiClient,
  id: number,
  resolution?: string | null,
): Promise<IntegrationExceptionDto> {
  return client.post<IntegrationExceptionDto>(`/api/omp/integration/exceptions/${id}/resolve`, {
    resolution: resolution ?? null,
  })
}

export function listOmpIntegrationMessages(client: ApiClient): Promise<IntegrationMessageDto[]> {
  return client.get<IntegrationMessageDto[]>('/api/omp/integration/messages')
}

export function replayOmpIntegrationMessage(
  client: ApiClient,
  id: number,
): Promise<IntegrationMessageDto> {
  return client.post<IntegrationMessageDto>(`/api/omp/integration/messages/${id}/replay`, {})
}

export interface IntegrationBatchResultDto {
  total: number
  succeeded: number
  failed: number
  items: Array<{
    id: number
    success: boolean
    status: string | null
    errorCode: string | null
    message: string | null
  }>
}

/** 订单池批量放行（契约 OMP v1.0.44，backend §111）：逐单独立、逐单结果明示 */
export function batchReleaseOmpOrderPool(
  client: ApiClient,
  ids: number[],
): Promise<IntegrationBatchResultDto> {
  return client.post<IntegrationBatchResultDto>('/api/omp/integration/order-pool/batch-release', {
    ids,
  })
}

/** 接口异常批量确认出清（resolution ≤512 字） */
export function batchResolveOmpIntegrationExceptions(
  client: ApiClient,
  ids: number[],
  resolution?: string | null,
): Promise<IntegrationBatchResultDto> {
  return client.post<IntegrationBatchResultDto>('/api/omp/integration/exceptions/batch-resolve', {
    ids,
    resolution: resolution ?? null,
  })
}

/** 接口消息批量重试重放 */
export function batchReplayOmpIntegrationMessages(
  client: ApiClient,
  ids: number[],
): Promise<IntegrationBatchResultDto> {
  return client.post<IntegrationBatchResultDto>('/api/omp/integration/messages/batch-replay', {
    ids,
  })
}

export function abandonOmpIntegrationMessage(
  client: ApiClient,
  id: number,
): Promise<IntegrationMessageDto> {
  return client.post<IntegrationMessageDto>(`/api/omp/integration/messages/${id}/abandon`, {})
}

/** 手动冲刷回传 + 出库状态同步 */
export function dispatchOmpIntegration(client: ApiClient): Promise<IntegrationDispatchResult> {
  return client.post<IntegrationDispatchResult>('/api/omp/integration/dispatch', {})
}

// ---------------------------------------------------------------------------
// 平台层（D0017 B2，契约 OMP v1.0.37 平台 14 操作，backend/README §92）
// ---------------------------------------------------------------------------

export interface PlatformConnectionDto {
  id: number
  customerId: number
  platformCode: string
  shopCode: string
  shopName: string | null
  storeId: number | null
  integrationConnectionId: number | null
  status: PlatformConnectionStatus
  authMethod?: PlatformAuthMethod
  hasWebhookSecret?: boolean
  scopes: string | null
  tokenExpiresAt: string | null
  refreshExpiresAt: string | null
  authorizedAt: string | null
  orderWatermark: string | null
  lastInventorySyncAt: string | null
  inventorySyncEnabled: boolean
  inventoryMode: PlatformInventoryMode
  syncRatioPercent: number
  fixedQty: number
  thresholdQty: number
  thresholdAction: PlatformThresholdAction
  defaultChannelCode: string | null
  remark: string | null
  createdAt: string
  updatedAt: string
}

export function platformConnectionFromDto(dto: PlatformConnectionDto): PlatformConnection {
  return {
    id: dto.id,
    customerId: dto.customerId,
    platformCode: dto.platformCode,
    shopCode: dto.shopCode,
    shopName: dto.shopName,
    storeId: dto.storeId,
    integrationConnectionId: dto.integrationConnectionId,
    status: dto.status,
    authMethod: dto.authMethod ?? 'OAUTH',
    hasWebhookSecret: dto.hasWebhookSecret ?? false,
    scopes: dto.scopes,
    tokenExpiresAtIso: dto.tokenExpiresAt,
    refreshExpiresAtIso: dto.refreshExpiresAt,
    authorizedAtIso: dto.authorizedAt,
    orderWatermarkIso: dto.orderWatermark,
    lastInventorySyncAtIso: dto.lastInventorySyncAt,
    inventorySyncEnabled: dto.inventorySyncEnabled,
    inventoryMode: dto.inventoryMode,
    syncRatioPercent: dto.syncRatioPercent,
    fixedQty: dto.fixedQty,
    thresholdQty: dto.thresholdQty,
    thresholdAction: dto.thresholdAction,
    defaultChannelCode: dto.defaultChannelCode,
    remark: dto.remark,
    createdAtIso: dto.createdAt,
    updatedAtIso: dto.updatedAt,
  }
}

export interface PlatformAuthorizationStartDto {
  authorizeUrl: string
  state: string
  stateExpiresAt: string
}

export function platformAuthorizationStartFromDto(
  dto: PlatformAuthorizationStartDto,
): PlatformAuthorizationStart {
  return {
    authorizeUrl: dto.authorizeUrl,
    state: dto.state,
    stateExpiresAtIso: dto.stateExpiresAt,
  }
}

export interface PlatformSkuMappingDto {
  id: number
  platformConnectionId: number
  platformSku: string
  platformProductId: string | null
  platformVariantId: string | null
  platformInventoryItemId: string | null
  productId: number | null
  systemSku: string | null
  status: PlatformMappingStatus
}

export function platformSkuMappingFromDto(dto: PlatformSkuMappingDto): PlatformSkuMapping {
  return { ...dto }
}

export interface PlatformLocationMappingDto {
  id: number
  platformConnectionId: number
  platformLocationId: string
  platformLocationCode: string | null
  warehouseId: number
  status: 'ACTIVE' | 'DISABLED'
}

export function platformLocationMappingFromDto(
  dto: PlatformLocationMappingDto,
): PlatformLocationMapping {
  return { ...dto }
}

export interface PlatformSyncRunDto {
  id: number
  platformConnectionId: number
  runType: PlatformSyncRunType
  status: PlatformSyncRunStatus
  watermarkFrom: string | null
  watermarkTo: string | null
  fetched: number
  accepted: number
  duplicates: number
  held: number
  rejected: number
  excluded: number
  errorMessage: string | null
  startedAt: string
  finishedAt: string | null
}

export function platformSyncRunFromDto(dto: PlatformSyncRunDto): PlatformSyncRun {
  return {
    id: dto.id,
    platformConnectionId: dto.platformConnectionId,
    runType: dto.runType,
    status: dto.status,
    watermarkFromIso: dto.watermarkFrom,
    watermarkToIso: dto.watermarkTo,
    fetched: dto.fetched,
    accepted: dto.accepted,
    duplicates: dto.duplicates,
    held: dto.held,
    rejected: dto.rejected,
    excluded: dto.excluded,
    errorMessage: dto.errorMessage,
    startedAtIso: dto.startedAt,
    finishedAtIso: dto.finishedAt,
  }
}

const PLATFORM_BASE = '/api/omp/integration/platform-connections'

export function createOmpPlatformConnection(
  client: ApiClient,
  payload: CreatePlatformConnectionInput,
): Promise<PlatformConnectionDto> {
  return client.post<PlatformConnectionDto>(PLATFORM_BASE, payload)
}

export function listOmpPlatformConnections(client: ApiClient): Promise<PlatformConnectionDto[]> {
  return client.get<PlatformConnectionDto[]>(PLATFORM_BASE)
}

export function getOmpPlatformConnection(
  client: ApiClient,
  id: number,
): Promise<PlatformConnectionDto> {
  return client.get<PlatformConnectionDto>(`${PLATFORM_BASE}/${id}`)
}

/** 发起 OAuth 授权：回跳转 URL（state 明文仅本响应）；未配置凭证后端明示业务错误 */
export function beginOmpPlatformAuthorization(
  client: ApiClient,
  id: number,
): Promise<PlatformAuthorizationStartDto> {
  return client.post<PlatformAuthorizationStartDto>(
    `${PLATFORM_BASE}/${id}/begin-authorization`,
    {},
  )
}

export function disconnectOmpPlatformConnection(
  client: ApiClient,
  id: number,
): Promise<PlatformConnectionDto> {
  return client.post<PlatformConnectionDto>(`${PLATFORM_BASE}/${id}/disconnect`, {})
}

export function updateOmpPlatformSyncSettings(
  client: ApiClient,
  id: number,
  payload: PlatformSyncSettingsInput,
): Promise<PlatformConnectionDto> {
  return client.put<PlatformConnectionDto>(`${PLATFORM_BASE}/${id}/sync-settings`, payload)
}

export function listOmpPlatformSkuMappings(
  client: ApiClient,
  id: number,
): Promise<PlatformSkuMappingDto[]> {
  return client.get<PlatformSkuMappingDto[]>(`${PLATFORM_BASE}/${id}/sku-mappings`)
}

export function upsertOmpPlatformSkuMapping(
  client: ApiClient,
  id: number,
  payload: PlatformSkuMappingInput,
): Promise<PlatformSkuMappingDto> {
  return client.put<PlatformSkuMappingDto>(`${PLATFORM_BASE}/${id}/sku-mappings`, payload)
}

export function listOmpPlatformLocationMappings(
  client: ApiClient,
  id: number,
): Promise<PlatformLocationMappingDto[]> {
  return client.get<PlatformLocationMappingDto[]>(`${PLATFORM_BASE}/${id}/location-mappings`)
}

export function upsertOmpPlatformLocationMapping(
  client: ApiClient,
  id: number,
  payload: PlatformLocationMappingInput,
): Promise<PlatformLocationMappingDto> {
  return client.put<PlatformLocationMappingDto>(`${PLATFORM_BASE}/${id}/location-mappings`, payload)
}

export function pullOmpPlatformOrders(client: ApiClient, id: number): Promise<PlatformSyncRunDto> {
  return client.post<PlatformSyncRunDto>(`${PLATFORM_BASE}/${id}/pull-orders`, {})
}

export function pushOmpPlatformInventory(
  client: ApiClient,
  id: number,
): Promise<PlatformSyncRunDto> {
  return client.post<PlatformSyncRunDto>(`${PLATFORM_BASE}/${id}/push-inventory`, {})
}

export function confirmOmpPlatformShipment(
  client: ApiClient,
  id: number,
  payload: PlatformConfirmShipmentInput,
): Promise<PlatformSyncRunDto> {
  return client.post<PlatformSyncRunDto>(`${PLATFORM_BASE}/${id}/confirm-shipment`, payload)
}

export function listOmpPlatformSyncRuns(
  client: ApiClient,
  id: number,
): Promise<PlatformSyncRunDto[]> {
  return client.get<PlatformSyncRunDto[]>(`${PLATFORM_BASE}/${id}/sync-runs`)
}

export interface PlatformConnectionHealthDto {
  connectionId: number
  customerId: number
  platformCode: string
  shopCode: string
  status: PlatformConnectionStatus
  authMethod: PlatformAuthMethod
  health: PlatformHealth
  tokenExpiresAt: string | null
  refreshExpiresAt: string | null
  secondsToTokenExpiry: number | null
  secondsToRefreshExpiry: number | null
  action: string
}

export function platformConnectionHealthFromDto(
  dto: PlatformConnectionHealthDto,
): PlatformConnectionHealth {
  return {
    connectionId: dto.connectionId,
    customerId: dto.customerId,
    platformCode: dto.platformCode,
    shopCode: dto.shopCode,
    status: dto.status,
    authMethod: dto.authMethod,
    health: dto.health,
    tokenExpiresAtIso: dto.tokenExpiresAt,
    refreshExpiresAtIso: dto.refreshExpiresAt,
    secondsToTokenExpiry: dto.secondsToTokenExpiry,
    secondsToRefreshExpiry: dto.secondsToRefreshExpiry,
    action: dto.action,
  }
}

/** 平台连接健康状态面（backend §110）：逐连接健康态/到期/处置指引，令牌不回显 */
export function listOmpPlatformHealth(client: ApiClient): Promise<PlatformConnectionHealthDto[]> {
  return client.get<PlatformConnectionHealthDto[]>(`${PLATFORM_BASE}/health`)
}

/** 手动健康巡检（backend §110）：临期/过期落异常队列去重，过期置 AUTH_EXPIRED */
export function patrolOmpPlatformHealth(client: ApiClient): Promise<PlatformPatrolResult> {
  return client.post<PlatformPatrolResult>(`${PLATFORM_BASE}/health/patrol`, {})
}

/** custom app token 录入（backend §96）：校验通过即授权，token/secret 永不回显 */
export function connectOmpPlatformCustomToken(
  client: ApiClient,
  id: number,
  payload: PlatformCustomTokenInput,
): Promise<PlatformConnectionDto> {
  return client.post<PlatformConnectionDto>(`${PLATFORM_BASE}/${id}/connect-custom-token`, payload)
}

// ---------------------------------------------------------------------------
// 多仓选仓（D0018 / 规格 §5.9，契约 OMP v1.0.40，backend/README §97）
// ---------------------------------------------------------------------------

const ROUTING_BASE = '/api/omp/warehouse-routing'

export function getOmpWarehouseRoutingConfig(
  client: ApiClient,
  customerId: number,
): Promise<WarehouseRoutingConfig> {
  return client.get<WarehouseRoutingConfig>(`${ROUTING_BASE}/config`, { customerId })
}

export function saveOmpWarehouseRoutingConfig(
  client: ApiClient,
  customerId: number,
  payload: WarehouseRoutingConfigInput,
): Promise<WarehouseRoutingConfig> {
  return client.put<WarehouseRoutingConfig>(`${ROUTING_BASE}/config`, payload, { customerId })
}

export function listOmpCarrierZones(
  client: ApiClient,
  warehouseId: number,
  carrierCode: string,
): Promise<CarrierZoneRule[]> {
  return client.get<CarrierZoneRule[]>(`${ROUTING_BASE}/zones`, { warehouseId, carrierCode })
}

export function upsertOmpCarrierZone(
  client: ApiClient,
  payload: CarrierZoneInput,
): Promise<CarrierZoneRule> {
  return client.post<CarrierZoneRule>(`${ROUTING_BASE}/zones`, payload)
}

export function importOmpCarrierZones(
  client: ApiClient,
  warehouseId: number,
  carrierCode: string,
  rows: CarrierZoneRow[],
): Promise<{ imported: number }> {
  return client.post<{ imported: number }>(`${ROUTING_BASE}/zones/import`, {
    warehouseId,
    carrierCode,
    rows,
  })
}

// --- 平台订单规则（backend §116，契约 OMS v1.0.34，TC-WP10-012） ---------------

export interface PlatformOrderRuleDto {
  id: number
  customerId: number
  name: string
  enabled: boolean
  priority: number
  delayHours: number
  applyScope: OrderRule['applyScope']
  conditions: Partial<RuleConditions> | null
  deliveryMode: 'DROP_SHIPPING'
  warehouseId: number
  channelCode: string
  labelType: OrderRule['labelType']
  autoAudit: boolean
}

export interface PlatformOrderRulePayload {
  customerId: number
  name: string
  enabled?: boolean
  delayHours?: number
  applyScope?: OrderRule['applyScope']
  conditions?: RuleConditions
  deliveryMode?: 'DROP_SHIPPING'
  warehouseId: number
  channelCode: string
  labelType?: OrderRule['labelType']
  autoAudit?: boolean
}

export interface PlatformOrderRuleBatchPayload {
  customerId: number
  ruleIds: number[]
  enabled?: boolean
}

export function platformOrderRuleFromDto(dto: PlatformOrderRuleDto): OrderRule {
  return {
    id: dto.id,
    customerId: dto.customerId,
    name: dto.name,
    enabled: dto.enabled,
    priority: dto.priority,
    delayHours: dto.delayHours,
    applyScope: dto.applyScope,
    conditions: { ...emptyRuleConditions(), ...(dto.conditions ?? {}) },
    deliveryMode: dto.deliveryMode,
    warehouseId: dto.warehouseId,
    channelCode: dto.channelCode,
    labelType: dto.labelType,
    autoAudit: dto.autoAudit,
  }
}

const ORDER_RULES_BASE = '/api/oms/platform-order-rules'

export function listOmsPlatformOrderRules(
  client: ApiClient,
  account: string,
  customerId: number,
): Promise<PlatformOrderRuleDto[]> {
  return client.get<PlatformOrderRuleDto[]>(ORDER_RULES_BASE, { account, customerId })
}

export function createOmsPlatformOrderRule(
  client: ApiClient,
  account: string,
  payload: PlatformOrderRulePayload,
): Promise<PlatformOrderRuleDto> {
  return client.post<PlatformOrderRuleDto>(ORDER_RULES_BASE, payload, { account })
}

export function getOmsPlatformOrderRule(
  client: ApiClient,
  account: string,
  customerId: number,
  id: number,
): Promise<PlatformOrderRuleDto> {
  return client.get<PlatformOrderRuleDto>(`${ORDER_RULES_BASE}/${id}`, { account, customerId })
}

export function updateOmsPlatformOrderRule(
  client: ApiClient,
  account: string,
  id: number,
  payload: PlatformOrderRulePayload,
): Promise<PlatformOrderRuleDto> {
  return client.put<PlatformOrderRuleDto>(`${ORDER_RULES_BASE}/${id}`, payload, { account })
}

export function deleteOmsPlatformOrderRule(
  client: ApiClient,
  account: string,
  customerId: number,
  id: number,
): Promise<null> {
  return client.del<null>(`${ORDER_RULES_BASE}/${id}`, { account, customerId })
}

export function reorderOmsPlatformOrderRules(
  client: ApiClient,
  account: string,
  payload: PlatformOrderRuleBatchPayload,
): Promise<PlatformOrderRuleDto[]> {
  return client.put<PlatformOrderRuleDto[]>(`${ORDER_RULES_BASE}/order`, payload, { account })
}

export function batchStatusOmsPlatformOrderRules(
  client: ApiClient,
  account: string,
  payload: PlatformOrderRuleBatchPayload,
): Promise<PlatformOrderRuleDto[]> {
  return client.post<PlatformOrderRuleDto[]>(`${ORDER_RULES_BASE}/batch-status`, payload, {
    account,
  })
}

export function batchDeleteOmsPlatformOrderRules(
  client: ApiClient,
  account: string,
  payload: PlatformOrderRuleBatchPayload,
): Promise<number> {
  return client.post<number>(`${ORDER_RULES_BASE}/batch-delete`, payload, { account })
}

export interface ApplyDueResultDto {
  applied: number
  autoAuditAttempted: number
  skipped: number
}

export function applyDueOmsPlatformOrderRules(
  client: ApiClient,
  account: string,
  customerId: number,
): Promise<ApplyDueResultDto> {
  return client.post<ApplyDueResultDto>(
    `${ORDER_RULES_BASE}/apply-due`,
    { customerId },
    { account },
  )
}

// ---------------------------------------------------------------------------
// mock-only 页接线（frontend/README §103）：OMP CostReconcile/FreightSetup/
// Roles/Trial、OMS OutboundExceptions 此前 real 呈演示数据，现消费契约
// 既有面；无列表面的对象（分区方案/模板/燃油表）不臆造端点，页面登记。
// ---------------------------------------------------------------------------

/** 与后端 FeeDocument 实体逐字对齐（契约 OMP GET /fee-documents?customerId=） */
export interface OmpFeeDocumentDto {
  id: number
  docNo: string
  sourceType: string
  sourceDocNo: string | null
  customerId: number
  warehouseId: number | null
  totalAmount: number | string | null
  status: string
  supplementary?: boolean
  businessDate: string | null
  costStatus: string
  costTotalAmount: number | string | null
  costNote: string | null
  currency: string | null
  billId?: number | null
  settlementAmount?: number | string | null
  adjusted?: boolean
  lines?: Array<{
    side: string
    feeItemId: number | null
    feeItemName: string
    qty: number
    unitPrice: number | string | null
    amount: number | string | null
    calcTrace: string | null
  }> | null
  createdAt?: string
}

/** 客户费用单列表（成本对账 real 供数；customerId 必填为契约口径） */
export function listOmpFeeDocuments(
  client: ApiClient,
  customerId: number,
): Promise<OmpFeeDocumentDto[]> {
  return client.get<OmpFeeDocumentDto[]>('/api/omp/fee-documents', { customerId })
}

/** 费用单详情（含费用行与成本行双面；深挖三十三轮整面接线） */
export function getOmpFeeDocument(client: ApiClient, id: number): Promise<OmpFeeDocumentDto> {
  return client.get<OmpFeeDocumentDto>(`/api/omp/fee-documents/${id}`)
}

/** 手动调整结果（后端 AdjustmentResult：调整后单据 + 不可重算警告原文） */
export interface OmpFeeDocumentAdjustmentResult {
  document: OmpFeeDocumentDto
  warning: string | null
}

/** 手动调整（增值服务勾选 feeItemId 或人工行 name+amount；调整后不可重新计费） */
export function adjustOmpFeeDocument(
  client: ApiClient,
  id: number,
  body: { feeItemId: number | null; name: string; amount: number },
): Promise<OmpFeeDocumentAdjustmentResult> {
  return client.post<OmpFeeDocumentAdjustmentResult>(
    `/api/omp/fee-documents/${id}/adjustments`,
    body,
  )
}

/** 重新计费任务回执（后端 AsyncTask：失败 failureReason 原文透传） */
export interface OmpRecalculateTaskDto {
  id: number
  type: string
  status: string
  failureReason: string | null
}

/** 重新计费（经任务中心异步执行器，响应为最终任务记录） */
export function recalculateOmpFeeDocument(
  client: ApiClient,
  id: number,
): Promise<OmpRecalculateTaskDto> {
  return client.post<OmpRecalculateTaskDto>(`/api/omp/fee-documents/${id}/recalculate`)
}

/**
 * 费用单 DTO → 前端记录防御映射：双面行逐字保留（应收/成本合计走
 * billing.ts 同源求和）；未计成本 costStatus 原样保留，利润口径
 * 由 profitOf 的 null 守卫，不在此造数。
 */
export function feeDocumentFromDto(
  dto: OmpFeeDocumentDto,
  ctx: { customerCode: string; warehouseCode: string },
): FeeDocumentRecord {
  return {
    id: dto.id,
    docNo: dto.docNo,
    sourceType: dto.sourceType as FeeDocumentRecord['sourceType'],
    sourceDocNo: dto.sourceDocNo ?? '',
    customerCode: ctx.customerCode,
    warehouseCode: ctx.warehouseCode,
    businessDate: dto.businessDate ?? '',
    currency: dto.currency ?? '',
    status: dto.status as FeeDocumentRecord['status'],
    planCode: null,
    settlementAmount:
      dto.settlementAmount === null || dto.settlementAmount === undefined
        ? null
        : moneyString(dto.settlementAmount),
    adjusted: dto.adjusted ?? false,
    costStatus: dto.costStatus as FeeDocumentRecord['costStatus'],
    costTotalAmount:
      dto.costTotalAmount === null || dto.costTotalAmount === undefined
        ? null
        : moneyString(dto.costTotalAmount),
    costNote: dto.costNote,
    billDocNo: null,
    lines: (dto.lines ?? []).map((l) => ({
      side: l.side as FeeDocumentRecord['lines'][number]['side'],
      feeItemId: l.feeItemId === null ? null : String(l.feeItemId),
      feeItemName: l.feeItemName,
      qty: l.qty,
      unitPrice: moneyString(l.unitPrice),
      amount: moneyString(l.amount),
      calcTrace: l.calcTrace,
      adjustment: false,
    })),
    createdAtIso: dto.createdAt ?? '',
  }
}

/** 新建平台角色（契约 OMP POST /roles；权限集随建下发，列表面不出权限集） */
export function createOmpRole(
  client: ApiClient,
  payload: { name: string; ompPermissions: string[]; wmsPermissions: string[] },
): Promise<{ id: number; name: string }> {
  return client.post<{ id: number; name: string }>('/api/omp/roles', payload)
}

/** 费用试算请求（契约 OMP TrialRequest，与实扣同源、单包裹口径） */
export interface FreightTrialRequestDto {
  customerId: number
  warehouseId: number
  channelCode: string
  businessDate: string
  actualWeightKg: number
  lengthCm?: number | null
  widthCm?: number | null
  heightCm?: number | null
  recipientZip?: string | null
  recipientCountry?: string | null
  recipientState?: string | null
  qty?: number
  boxWeightsLb?: number[] | null
}

export function trialOmpFreight(
  client: ApiClient,
  req: FreightTrialRequestDto,
): Promise<FreightTrialResultDto> {
  return client.post<FreightTrialResultDto>('/api/omp/freight/trial', req)
}

/** 与后端 Freight 实体对齐的列表行（契约 OMP GET /freight/freights） */
export interface OmpFreightDto {
  id: number
  name: string
  channelCode: string
  method: string
  unitSystem: string
  divisor?: number
  weightCarry?: boolean
  sourceTemplateId: number | null
  sourceZoneSchemeId: number | null
  volumetricTriggerMode?: string | null
  volumetricVolumeThreshold?: number | string | null
  volumetricMultipleThreshold?: number | string | null
  volumetricActualThreshold?: number | string | null
  carryStep?: number | string | null
  minBillingWeight?: number | string | null
  overageUnitPrice?: number | string | null
  overageMaxWeight?: number | string | null
}

export function listOmpFreights(client: ApiClient): Promise<OmpFreightDto[]> {
  return client.get<OmpFreightDto[]>('/api/omp/freight/freights')
}

/** 附加费回读行（契约 OMP GET /freight/freights/{id}/surcharges，SurchargeView） */
export interface OmpFreightSurchargeDto {
  surcharge: {
    id: number
    freightId: number
    name: string
    category: string
    calcType: string
    amount: number | string | null
    ratePct: number | string | null
    pctBase: string | null
    conditionType: string
    residentialAmount: number | string | null
    commercialAmount: number | string | null
    calcFuel: boolean
    mutexGroup: string | null
    mutexSeq: number | null
    mutexMode: string | null
    rateSource: string | null
    rateTableId: number | null
    discountFactor: number | string | null
    minBillingWeight: number | string | null
    sortOrder: number
    enabled: boolean
  }
  windows: Array<{ fromDate: string | null; toDate: string | null }>
  provinceRates: Array<{ province: string; ratePct: number | string | null }>
}

export function listOmpFreightSurcharges(
  client: ApiClient,
  freightId: number,
): Promise<OmpFreightSurchargeDto[]> {
  return client.get<OmpFreightSurchargeDto[]>(`/api/omp/freight/freights/${freightId}/surcharges`)
}

/** OMS 异常处置：改收件邮编（契约 OMS POST /outbound-orders/{id}/change-zip） */
export function changeOmsOutboundZip(
  client: ApiClient,
  account: string,
  id: number,
  newZip: string,
): Promise<unknown> {
  return client.post<unknown>(`/api/oms/outbound-orders/${id}/change-zip`, {}, { account, newZip })
}

/** OMS 异常处置：改渠道（契约 OMS POST /outbound-orders/{id}/change-channel） */
export function changeOmsOutboundChannel(
  client: ApiClient,
  account: string,
  id: number,
  input: { channelCode: string; channelType: string; labelFileRef?: string },
): Promise<unknown> {
  return client.post<unknown>(
    `/api/oms/outbound-orders/${id}/change-channel`,
    {},
    {
      account,
      channelCode: input.channelCode,
      channelType: input.channelType,
      labelFileRef: input.labelFileRef,
    },
  )
}

/**
 * OMS 发起截单（契约 OMS v1.0.39，backend §145）：本客户仓库处理中订单
 * 落 WMS 截单队列 REQUESTED，他客户 id 404、重复发起/已出库/异常中明示拒绝。
 */
export function requestOmsInterception(
  client: ApiClient,
  account: string,
  id: number,
  reason?: string,
): Promise<unknown> {
  return client.post<unknown>(
    `/api/oms/outbound-orders/${id}/request-interception`,
    {},
    {
      account,
      reason,
    },
  )
}

/** OMS 取消出库单（契约 OMS POST /outbound-orders/{id}/cancel，account 定归属） */
export function cancelOmsOutboundOrder(
  client: ApiClient,
  account: string,
  id: number,
): Promise<unknown> {
  return client.post<unknown>(`/api/oms/outbound-orders/${id}/cancel`, {}, { account })
}

/**
 * 契约缺口三面前端接线（backend §135，OMP v1.0.53 / OMS v1.0.38）：
 * 角色详情回读/更新、分区方案/运费模板/燃油表列表、逐产品全量库存行。
 * 承接 frontend §103 三处登记，mock 本地同语义不变。
 */

/** 平台角色详情（契约 OMP GET /roles/{id}，权限集排序回读供勾选树） */
export interface OmpRoleDetailDto {
  id: number
  name: string
  ompPermissions: string[]
  wmsPermissions: string[]
}

export function getOmpRole(client: ApiClient, id: number): Promise<OmpRoleDetailDto> {
  return client.get<OmpRoleDetailDto>(`/api/omp/roles/${id}`)
}

/** 更新平台角色（契约 OMP POST /roles/{id}；传 null 不改该项，权限集全量替换） */
export function updateOmpRole(
  client: ApiClient,
  id: number,
  payload: {
    name?: string | null
    ompPermissions?: string[] | null
    wmsPermissions?: string[] | null
  },
): Promise<OmpRoleDetailDto> {
  return client.post<OmpRoleDetailDto>(`/api/omp/roles/${id}`, payload)
}

/** 分区方案列表行（契约 OMP GET /freight/zone-schemes，实体直出） */
export interface OmpZoneSchemeDto {
  id: number
  name: string
  country: string | null
}

export function listOmpZoneSchemes(client: ApiClient): Promise<OmpZoneSchemeDto[]> {
  return client.get<OmpZoneSchemeDto[]>('/api/omp/freight/zone-schemes')
}

/** 分区行（契约 OMP GET /freight/zone-schemes/{id}/rows，实体直出） */
export interface OmpZoneRowDto {
  id: number
  schemeId: number
  zoneCode: string
  zipFrom: string | null
  zipTo: string | null
  matchType: string
  matchValues: string | null
}

export function listOmpZoneSchemeRows(
  client: ApiClient,
  schemeId: number,
): Promise<OmpZoneRowDto[]> {
  return client.get<OmpZoneRowDto[]>(`/api/omp/freight/zone-schemes/${schemeId}/rows`)
}

/** 分区行 DTO → 编辑器行（国家取方案口径；清单 matchValues 逗号拆分） */
export function zoneRowFromDto(dto: OmpZoneRowDto, country: string): ZoneRow {
  const matchType = dto.matchType === 'PREFIX' ? '前缀' : dto.matchType === 'LIST' ? '清单' : '区间'
  const row: ZoneRow = {
    zone: dto.zoneCode,
    country,
    zipFrom: dto.zipFrom,
    zipTo: dto.zipTo,
    matchType,
  }
  if (matchType === '清单') {
    row.listValues = (dto.matchValues ?? '')
      .split(',')
      .map((v) => v.trim())
      .filter(Boolean)
  }
  return row
}

/** 运费模板列表行（契约 OMP GET /freight/templates，实体直出；段表走 /{id}/bands 回读） */
export interface OmpFreightTemplateDto {
  id: number
  name: string
  method: string
  unitSystem: string
  divisor: number
  weightCarry?: boolean
  zoneSchemeId: number | null
  volumetricTriggerMode?: string | null
  volumetricVolumeThreshold?: number | string | null
  volumetricMultipleThreshold?: number | string | null
  volumetricActualThreshold?: number | string | null
  carryStep?: number | string | null
  minBillingWeight?: number | string | null
  overageUnitPrice?: number | string | null
  overageMaxWeight?: number | string | null
}

export function listOmpFreightTemplates(client: ApiClient): Promise<OmpFreightTemplateDto[]> {
  return client.get<OmpFreightTemplateDto[]>('/api/omp/freight/templates')
}

/** 燃油费率表列表行（契约 OMP GET /freight/fuel-rate-tables，实体直出） */
export interface OmpFuelRateTableDto {
  id: number
  name: string
  sourceCode: string | null
}

export function listOmpFuelRateTables(client: ApiClient): Promise<OmpFuelRateTableDto[]> {
  return client.get<OmpFuelRateTableDto[]>('/api/omp/freight/fuel-rate-tables')
}

/**
 * 剩余契约面前端接线（backend §136，OMP v1.0.54）：模板段表回读、
 * 燃油费率段回读、附加费按 id 回读/编辑。承接 frontend §104 登记。
 */

/** 段表行（契约 OMP GET /freight/templates/{id}/bands，FreightBand 实体直出） */
export interface OmpFreightBandDto {
  id: number
  ownerType: string
  ownerId: number
  zoneCode: string
  endWeight: number | string
  price: number | string
}

/** 模板段表回读（按分区聚合 Map<zoneCode, FreightBand[]>；不存在/他租户回 400） */
export function getOmpFreightTemplateBands(
  client: ApiClient,
  templateId: number,
): Promise<Record<string, OmpFreightBandDto[]>> {
  return client.get<Record<string, OmpFreightBandDto[]>>(
    `/api/omp/freight/templates/${templateId}/bands`,
  )
}

/** 段表聚合 DTO → 段表行（分区升序、段内结束重量升序；非对象防御为空） */
export function templateBandsFromDto(dto: Record<string, OmpFreightBandDto[]>): BandRow[] {
  if (!dto || typeof dto !== 'object' || Array.isArray(dto)) return []
  return Object.keys(dto)
    .sort()
    .flatMap((zone) =>
      (Array.isArray(dto[zone]) ? dto[zone] : [])
        .map((b) => ({
          zone: b.zoneCode ?? zone,
          endWeight: Number(b.endWeight),
          price: Number(b.price),
        }))
        .sort((a, b) => a.endWeight - b.endWeight),
    )
}

/** 燃油费率段行（契约 OMP GET /freight/fuel-rate-tables/{id}/rows，FuelRateRow 直出） */
export interface OmpFuelRateRowDto {
  id: number
  tableId: number
  periodFrom: string
  periodTo: string
  ratePct: number | string
}

/** 燃油费率段回读（periodFrom 升序；费率表不存在/他租户回 400 明示） */
export function listOmpFuelRateRows(
  client: ApiClient,
  tableId: number,
): Promise<OmpFuelRateRowDto[]> {
  return client.get<OmpFuelRateRowDto[]>(`/api/omp/freight/fuel-rate-tables/${tableId}/rows`)
}

/** 燃油行 DTO → 费率段（起始日升序） */
export function fuelSegmentsFromRows(rows: OmpFuelRateRowDto[]): FuelRateSegment[] {
  return (Array.isArray(rows) ? rows : [])
    .map((r) => ({ from: r.periodFrom, to: r.periodTo, rate: Number(r.ratePct) }))
    .sort((a, b) => a.from.localeCompare(b.from))
}

/** 附加费按 id 回读（本体 + 生效窗口 + 省州费率装配；不存在/他租户回 400） */
export function getOmpSurcharge(client: ApiClient, id: number): Promise<OmpFreightSurchargeDto> {
  return client.get<OmpFreightSurchargeDto>(`/api/omp/freight/surcharges/${id}`)
}

/** 附加费保存载荷（契约 SurchargeSave；编辑时 freightId 须与原挂载一致） */
export interface OmpSurchargeSavePayload {
  freightId: number
  name: string
  category?: string
  calcType?: string
  amount?: number | null
  ratePct?: number | null
  pctBase?: string | null
  conditionType?: string
  residentialAmount?: number | null
  commercialAmount?: number | null
  calcFuel?: boolean
  mutexGroup?: string | null
  mutexSeq?: number | null
  mutexMode?: string | null
  rateSource?: string | null
  rateTableId?: number | null
  discountFactor?: number | null
  minBillingWeight?: number | null
  sortOrder?: number
  enabled?: boolean
  windows?: Array<{ fromDate: string | null; toDate: string | null }>
  provinceRates?: Array<{ province: string; ratePct: number }>
}

/** 附加费编辑表单（全字段；undefined = 未填，保存时收口为 null 不臆造 0） */
export interface OmpSurchargeForm {
  name: string
  category: string
  calcType: string
  amount?: number
  ratePct?: number
  pctBase?: string
  conditionType: string
  residentialAmount?: number
  commercialAmount?: number
  calcFuel: boolean
  mutexGroup: string
  mutexSeq?: number
  mutexMode?: string
  rateSource?: string
  rateTableId?: number
  discountFactor?: number
  minBillingWeight?: number
  sortOrder: number
  enabled: boolean
  windows: Array<{ fromDate: string; toDate: string }>
  provinceRates: Array<{ province: string; ratePct?: number }>
}

/** 附加费回读 DTO → 编辑表单（数字字符串转 number、子行深拷贝） */
export function surchargeFormFromDto(view: OmpFreightSurchargeDto): OmpSurchargeForm {
  const s = view.surcharge
  const num = (v: number | string | null) => (v === null ? undefined : Number(v))
  return {
    name: s.name,
    category: s.category,
    calcType: s.calcType,
    amount: num(s.amount),
    ratePct: num(s.ratePct),
    pctBase: s.pctBase ?? undefined,
    conditionType: s.conditionType,
    residentialAmount: num(s.residentialAmount),
    commercialAmount: num(s.commercialAmount),
    calcFuel: s.calcFuel,
    mutexGroup: s.mutexGroup ?? '',
    mutexSeq: s.mutexSeq ?? undefined,
    mutexMode: s.mutexMode ?? undefined,
    rateSource: s.rateSource ?? undefined,
    rateTableId: s.rateTableId ?? undefined,
    discountFactor: num(s.discountFactor),
    minBillingWeight: num(s.minBillingWeight),
    sortOrder: s.sortOrder,
    enabled: s.enabled,
    windows: view.windows.map((w) => ({ fromDate: w.fromDate ?? '', toDate: w.toDate ?? '' })),
    provinceRates: view.provinceRates.map((r) => ({
      province: r.province,
      ratePct: num(r.ratePct),
    })),
  }
}

/** 编辑表单 → 保存载荷（全字段下发；空互斥组收口 null、空子行剔除） */
export function surchargePayloadFromForm(
  freightId: number,
  form: OmpSurchargeForm,
): OmpSurchargeSavePayload {
  return {
    freightId,
    name: form.name.trim(),
    category: form.category,
    calcType: form.calcType,
    amount: form.amount ?? null,
    ratePct: form.ratePct ?? null,
    pctBase: form.pctBase ?? null,
    conditionType: form.conditionType,
    residentialAmount: form.residentialAmount ?? null,
    commercialAmount: form.commercialAmount ?? null,
    calcFuel: form.calcFuel,
    mutexGroup: form.mutexGroup.trim() || null,
    mutexSeq: form.mutexSeq ?? null,
    mutexMode: form.mutexMode ?? null,
    rateSource: form.rateSource ?? null,
    rateTableId: form.rateTableId ?? null,
    discountFactor: form.discountFactor ?? null,
    minBillingWeight: form.minBillingWeight ?? null,
    sortOrder: form.sortOrder,
    enabled: form.enabled,
    windows: form.windows
      .filter((w) => w.fromDate || w.toDate)
      .map((w) => ({ fromDate: w.fromDate || null, toDate: w.toDate || null })),
    provinceRates: form.provinceRates
      .filter((r) => r.province.trim())
      .map((r) => ({ province: r.province.trim(), ratePct: r.ratePct ?? 0 })),
  }
}

/** 附加费按 id 编辑（原地更新不新建；窗口/省州子行全量替换） */
export function updateOmpSurcharge(
  client: ApiClient,
  id: number,
  payload: OmpSurchargeSavePayload,
): Promise<unknown> {
  return client.post<unknown>(`/api/omp/freight/surcharges/${id}`, payload)
}

/**
 * 逐产品全量库存行（契约 OMS GET /report/stock/products，仓 × 产品粒度：
 * 正品可用/锁定/总、次品分列、在途单列、主库位；account 定界）。
 */
export interface OmsProductStockRowDto {
  warehouseId: number
  productId: number
  sku: string
  productName: string
  availableQty: number
  lockedQty: number
  totalQty: number
  defectiveQty: number
  defectiveAvailableQty: number
  defectiveLockedQty: number
  inTransitQty: number
  locationId: number | null
  locationCode: string | null
}

export function listOmsProductStockRows(
  client: ApiClient,
  account: string,
  warehouseId?: number,
): Promise<OmsProductStockRowDto[]> {
  return client.get<OmsProductStockRowDto[]>('/api/oms/report/stock/products', {
    account,
    warehouseId,
  })
}

// ---------------------------------------------------------------------------
// WMS 工作站页接线一（frontend §107）：到仓扫描/认领创建、上架单/明细/完成行、
// 新品待维护/维护、截单队列/确认/拒绝/回库单、快捷出库。全部为 WMS 契约既有面；
// 页面不消费 DTO，映射在此收口。认领单 WMS 侧无列表端点（只有创建与详情），
// 到仓页 real 只呈现本次会话创建回读，既有认领台账登记待契约补面，不借 OMP 面冒充。
// ---------------------------------------------------------------------------

export interface WmsArrivalScanDto {
  found: boolean
  matchType: string
  inboundOrderId: number | null
  returnOrderId: number | null
  canCreateClaim: boolean
}

export function scanWmsArrival(
  client: ApiClient,
  warehouseId: number,
  barcode: string,
): Promise<WmsArrivalScanDto> {
  return client.post<WmsArrivalScanDto>('/api/wms/arrival-scans', undefined, {
    warehouseId,
    barcode,
  })
}

export interface WmsClaimCreatePayload {
  warehouseId: number
  trackingNo: string
  operationType?: 'DIRECT_CREATE' | 'UNPACK_COUNT'
  customerId?: number
  stagingLocationId?: number
  remark?: string
  imageUrls?: string[]
  expiryDate?: string
}

export function createWmsClaim(
  client: ApiClient,
  payload: WmsClaimCreatePayload,
): Promise<ClaimOrderDto> {
  return client.post<ClaimOrderDto>('/api/wms/claims', payload)
}

/** WMS 认领单列表查询（backend §139，契约 WMS v1.0.28：本仓定界、分页同 OMP 认领读面） */
export interface WmsClaimListQuery {
  warehouseId: number
  status?: string
  /** 单号或跟踪号子串（大小写不敏感） */
  keyword?: string
  /** 0 起 */
  page?: number
  /** 1~200 */
  size?: number
}

export function listWmsClaims(
  client: ApiClient,
  query: WmsClaimListQuery,
): Promise<PageDto<ClaimOrderDto>> {
  return client.get<PageDto<ClaimOrderDto>>('/api/wms/claims', { ...query })
}

export interface WmsPutawayOrderDto {
  id: number
  docNo: string
  inboundOrderId: number
  inboundBoxId: number | null
  topup: boolean
  status: string
}

export interface WmsPutawayLineDto {
  id: number
  putawayOrderId: number
  productId: number
  plannedQty: number
  doneQty: number
  locationId: number | null
  asBox: boolean
  qtyPerBox: number | null
  boxBarcode: string | null
}

export function listWmsPutawayOrders(
  client: ApiClient,
  inboundOrderId: number,
): Promise<WmsPutawayOrderDto[]> {
  return client.get<WmsPutawayOrderDto[]>(
    `/api/wms/inbound-orders/${inboundOrderId}/putaway-orders`,
  )
}

/** 与后端 PutawayService.PutawayOrderListView 逐字对齐（backend §139） */
export interface WmsPutawayOrderListViewDto {
  putawayOrder: WmsPutawayOrderDto
  inboundDocNo: string
  customerId: number
}

/** 按仓上架单列表（经入库单定界当前仓库；status 可选筛选，id 降序） */
export function listWmsPutawayOrdersByWarehouse(
  client: ApiClient,
  warehouseId: number,
  status?: string,
): Promise<WmsPutawayOrderListViewDto[]> {
  return client.get<WmsPutawayOrderListViewDto[]>('/api/wms/putaway-orders', {
    warehouseId,
    status,
  })
}

export function listWmsPutawayLines(
  client: ApiClient,
  putawayOrderId: number,
): Promise<WmsPutawayLineDto[]> {
  return client.get<WmsPutawayLineDto[]>(`/api/wms/putaway-orders/${putawayOrderId}/lines`)
}

export function completeWmsPutawayLine(
  client: ApiClient,
  putawayOrderId: number,
  payload: { lineId: number; locationId: number; qty: number },
): Promise<WmsPutawayLineDto> {
  return client.post<WmsPutawayLineDto>(
    `/api/wms/putaway-orders/${putawayOrderId}/complete-line`,
    payload,
  )
}

const PUTAWAY_STATUS_FROM_API: Record<string, PutawayOrderRecord['status']> = {
  PENDING: 'pending',
  IN_PROGRESS: 'in_progress',
  COMPLETED: 'done',
}

export function putawayOrderFromDto(
  dto: WmsPutawayOrderDto,
  ctx: { inboundOrderCode: string; warehouseCode: string; customerId?: number },
): PutawayOrderRecord {
  return {
    id: dto.id,
    inboundOrderId: dto.inboundOrderId,
    customerId: ctx.customerId,
    code: dto.docNo,
    inboundOrderCode: ctx.inboundOrderCode,
    warehouseCode: ctx.warehouseCode,
    status: PUTAWAY_STATUS_FROM_API[dto.status] ?? 'pending',
    lines: [],
  }
}

export function putawayLineFromDto(
  dto: WmsPutawayLineDto,
  ctx: {
    skuByProductId?: ReadonlyMap<number, string>
    locationCodeById?: ReadonlyMap<number, string>
  } = {},
): PutawayLine {
  return {
    id: dto.id,
    productId: dto.productId,
    locationId: dto.locationId,
    sku: ctx.skuByProductId?.get(dto.productId) ?? `产品ID:${dto.productId}`,
    qty: dto.plannedQty,
    putawayQty: dto.doneQty,
    locationCode:
      dto.locationId === null
        ? ''
        : (ctx.locationCodeById?.get(dto.locationId) ?? `库位ID:${dto.locationId}`),
  }
}

/** 新品待维护回全量 Product 实体（与轻量产品目录不同，含申报尺寸/重量） */
export interface WmsNewProductDto extends Omit<
  OmsProductDto,
  'lengthCm' | 'widthCm' | 'heightCm' | 'weightKg' | 'declaredPrice'
> {
  lengthCm: number | string | null
  widthCm: number | string | null
  heightCm: number | string | null
  weightKg: number | string | null
  declaredPrice: number | string | null
}

export function listWmsPendingNewProducts(
  client: ApiClient,
  warehouseId: number,
): Promise<WmsNewProductDto[]> {
  return client.get<WmsNewProductDto[]>('/api/wms/new-products/pending', { warehouseId })
}

export function maintainWmsNewProduct(
  client: ApiClient,
  productId: number,
  payload: { lengthCm: number; widthCm: number; heightCm: number; weightKg: number },
): Promise<WmsNewProductDto> {
  return client.post<WmsNewProductDto>(`/api/wms/new-products/${productId}/maintain`, payload)
}

export function newProductFromDto(
  dto: WmsNewProductDto,
  ctx: { customerCodeById?: ReadonlyMap<number, string> } = {},
): ProductRecord {
  const num = (v: number | string | null | undefined) =>
    v === null || v === undefined ? 0 : Number(v)
  return {
    id: String(dto.id),
    customerCode: ctx.customerCodeById?.get(dto.customerId) ?? String(dto.customerId),
    sku: dto.sku,
    barcode: dto.barcode ?? '',
    name: dto.name,
    lengthCm: num(dto.lengthCm),
    widthCm: num(dto.widthCm),
    heightCm: num(dto.heightCm),
    weightKg: num(dto.weightKg),
    declaredPrice: num(dto.declaredPrice).toFixed(4),
    origin: dto.origin ?? '',
    type: dto.type ?? '',
    status: OMS_PRODUCT_STATUS_FROM_API[dto.status] ?? '待审核',
    isNewPending: dto.newPending,
    reviewRejectReason: dto.reviewReason ?? undefined,
    retired: dto.retired,
    combo: dto.kind === 'COMBO',
  }
}

export interface WmsInterceptionDto {
  id: number
  docNo?: string
  outboundOrderId: number
  customerId: number
  warehouseId: number
  stage: string
  status: string
  completionMode: string | null
  returnToStockDocNo: string | null
  reason?: string | null
  rejectReason: string | null
  createdAt?: string
}

export interface WmsReturnToStockDto {
  order: {
    id: number
    docNo: string
    interceptionRequestId: number
    interceptionDocNo: string
    outboundOrderId: number
    warehouseId: number
    status: string
  }
  lines: Array<{
    id: number
    returnOrderId: number
    productId: number
    sku: string
    qty: number
    locationId: number
    inventoryId: number
  }>
}

export function listWmsInterceptionQueue(
  client: ApiClient,
  warehouseId: number,
): Promise<WmsInterceptionDto[]> {
  return client.get<WmsInterceptionDto[]>('/api/wms/interceptions/queue', { warehouseId })
}

export function confirmWmsInterception(
  client: ApiClient,
  requestId: number,
): Promise<WmsInterceptionDto> {
  return client.post<WmsInterceptionDto>(`/api/wms/interceptions/${requestId}/confirm`)
}

export function rejectWmsInterception(
  client: ApiClient,
  requestId: number,
  rejectReason: string,
): Promise<WmsInterceptionDto> {
  return client.post<WmsInterceptionDto>(`/api/wms/interceptions/${requestId}/reject`, undefined, {
    rejectReason,
  })
}

export function getWmsReturnToStock(
  client: ApiClient,
  requestId: number,
): Promise<WmsReturnToStockDto> {
  return client.get<WmsReturnToStockDto>(`/api/wms/interceptions/${requestId}/return-to-stock`)
}

export function interceptionFromDto(
  dto: WmsInterceptionDto,
  ctx: {
    outboundCodeById?: ReadonlyMap<number, string>
    customerCodeById?: ReadonlyMap<number, string>
    warehouseCode: string
  },
): InterceptionRequestRecord {
  return {
    id: String(dto.id),
    outboundCode:
      ctx.outboundCodeById?.get(dto.outboundOrderId) ?? `出库单ID:${dto.outboundOrderId}`,
    customerCode: ctx.customerCodeById?.get(dto.customerId) ?? String(dto.customerId),
    warehouseCode: ctx.warehouseCode,
    stage: dto.stage as InterceptionRequestRecord['stage'],
    status: (['REQUESTED', 'COMPLETED', 'REJECTED', 'CANCELLED'].includes(dto.status)
      ? dto.status
      : 'REQUESTED') as InterceptionRequestRecord['status'],
    completionMode:
      dto.completionMode === 'DIRECT_CANCEL' || dto.completionMode === 'RETURN_TO_STOCK'
        ? dto.completionMode
        : null,
    rejectReason: dto.rejectReason,
    returnToStockDocNo: dto.returnToStockDocNo,
    createdAtIso: dto.createdAt ?? '',
  }
}

export function returnToStockFromDto(
  dto: WmsReturnToStockDto,
  ctx: { outboundCode: string; locationCodeById?: ReadonlyMap<number, string> },
): ReturnToStockRecord {
  return {
    code: dto.order.docNo,
    interceptionId: String(dto.order.interceptionRequestId),
    outboundCode: ctx.outboundCode,
    lines: dto.lines.map((l) => ({
      sku: l.sku,
      qty: l.qty,
      locationCode: ctx.locationCodeById?.get(l.locationId) ?? `库位ID:${l.locationId}`,
    })),
    status: 'COMPLETED',
  }
}

export function quickCompleteWmsOutbound(
  client: ApiClient,
  outboundOrderId: number,
): Promise<OutboundOrderDto> {
  return client.post<OutboundOrderDto>(`/api/wms/outbound-orders/${outboundOrderId}/quick-complete`)
}

// ---------------------------------------------------------------------------
// WMS 工作站页接线二（frontend §108）：波次/拣货/复核/称重打包 + OMP 任务中心。
// 契约既有面：wave-rules 新建/生成、waves 详情/拣货清单/完成拣货/标记与解除
// 异常、outbound-orders 确认异常/复核扫码/整单验货/称重/打包/移除包裹、
// omp/tasks 列表/详情。波次台账 §139 起改走真列表面 listWmsWaves（含空
// 波次、orderCount 如实），去出库单派生口径；订单代码仍由出库单列表回填
// （波次列表行不含订单明细，异常标记/拣货订单列消费）。
// ---------------------------------------------------------------------------

/** 与后端 WaveOrder 实体逐字对齐（status：OPEN/PICKING_DONE/COMPLETED/DISSOLVED） */
export interface WmsWaveDto {
  id: number
  tenantId?: number
  docNo: string
  warehouseId: number
  type: string
  ruleName: string | null
  status: string
  createdAt?: string
  updatedAt?: string
}

/** 与后端 WaveRule 实体逐字对齐 */
export interface WmsWaveRuleDto {
  id: number
  tenantId?: number
  name: string
  warehouseId: number
  maxOrdersPerWave: number
  allowPartialWave: boolean
  enabled: boolean
}

export interface CreateWmsWaveRulePayload {
  name: string
  warehouseId: number
  maxOrdersPerWave: number
  allowPartialWave: boolean
}

/** 与后端 WavePickLine 实体逐字对齐（SUMMARY 行 outboundOrderId 为 null） */
export interface WmsPickLineDto {
  id: number
  tenantId?: number
  waveId: number
  viewType: string
  outboundOrderId: number | null
  productId: number
  sku: string
  locationId: number | null
  qty: number
}

/** 新建波次规则：名称/仓库必填，容量与不足量成波开关随建下发 */
export function createWmsWaveRule(
  client: ApiClient,
  payload: CreateWmsWaveRulePayload,
): Promise<WmsWaveRuleDto> {
  return client.post<WmsWaveRuleDto>('/api/wms/wave-rules', payload)
}

/** 按规则生成波次：截单处理中订单硬排除，候选不足等失败回后端明示原文 */
export function generateWmsRuleWave(client: ApiClient, ruleId: number): Promise<WmsWaveDto> {
  return client.post<WmsWaveDto>(`/api/wms/wave-rules/${ruleId}/generate`)
}

/** 波次详情：不存在/跨租户回 404 NOT_FOUND 原文 */
export function getWmsWave(client: ApiClient, id: number): Promise<WmsWaveDto> {
  return client.get<WmsWaveDto>(`/api/wms/waves/${id}`)
}

/** 与后端 WaveService.WaveListView 逐字对齐（backend §139：空波次 orderCount 如实 0） */
export interface WmsWaveListViewDto {
  wave: WmsWaveDto
  orderCount: number
}

/** 波次列表（按仓全量台账含空波次；status 可选筛选，id 降序） */
export function listWmsWaves(
  client: ApiClient,
  warehouseId: number,
  status?: string,
): Promise<WmsWaveListViewDto[]> {
  return client.get<WmsWaveListViewDto[]>('/api/wms/waves', { warehouseId, status })
}

/** 拣货清单：viewType 决定聚合视图（SUMMARY 合并 / PER_ORDER 逐单） */
export function listWmsPickList(
  client: ApiClient,
  waveId: number,
  viewType: 'SUMMARY' | 'PER_ORDER',
): Promise<WmsPickLineDto[]> {
  return client.get<WmsPickLineDto[]>(`/api/wms/waves/${waveId}/pick-list`, { viewType })
}

/** 完成拣货：截单确认中的波次在此被守卫拦截，失败回后端明示原文 */
export function completeWmsPicking(client: ApiClient, waveId: number): Promise<WmsWaveDto> {
  return client.post<WmsWaveDto>(`/api/wms/waves/${waveId}/complete-picking`)
}

/** 波次内标记异常：订单移出波次回待处理（移除异常口径） */
export function markWmsWaveAbnormal(client: ApiClient, orderId: number): Promise<OutboundOrderDto> {
  return client.post<OutboundOrderDto>('/api/wms/waves/mark-abnormal', undefined, { orderId })
}

/** 解除波次异常标记 */
export function removeWmsWaveAbnormal(
  client: ApiClient,
  orderId: number,
): Promise<OutboundOrderDto> {
  return client.post<OutboundOrderDto>('/api/wms/waves/remove-abnormal', undefined, { orderId })
}

/** 确认异常：落 OMS 可见异常单，reason 必填（确认异常口径） */
export function confirmWmsOutboundAbnormal(
  client: ApiClient,
  outboundOrderId: number,
  reason: string,
): Promise<OutboundOrderDto> {
  return client.post<OutboundOrderDto>(
    `/api/wms/outbound-orders/${outboundOrderId}/confirm-abnormal`,
    undefined,
    { reason },
  )
}

/** 复核扫码/手工录入双通道：channel 缺省 SCAN，未命中/截单等回后端明示原文 */
export function reviewScanWmsOutbound(
  client: ApiClient,
  outboundOrderId: number,
  code: string,
  channel: 'SCAN' | 'MANUAL' = 'SCAN',
): Promise<OutboundOrderDto> {
  return client.post<OutboundOrderDto>(`/api/wms/outbound-orders/${outboundOrderId}/review-scan`, {
    code,
    channel,
  })
}

/** 整单复核通过（验货完成，与扫码复核共用同一标记） */
export function inspectWmsOutbound(
  client: ApiClient,
  outboundOrderId: number,
): Promise<OutboundOrderDto> {
  return client.post<OutboundOrderDto>(`/api/wms/outbound-orders/${outboundOrderId}/inspect`)
}

/** 称重：actualWeightKg 值域由后端校验，失败回明示原文 */
export function weighWmsOutbound(
  client: ApiClient,
  outboundOrderId: number,
  actualWeightKg: number,
): Promise<OutboundOrderDto> {
  return client.post<OutboundOrderDto>(`/api/wms/outbound-orders/${outboundOrderId}/weigh`, {
    actualWeightKg,
  })
}

export interface WmsParcelPayload {
  weightKg: number
  lengthCm?: number | null
  widthCm?: number | null
  heightCm?: number | null
  trackingNo?: string | null
}

/** 打包（多包裹）：逐箱重量必填，包裹序号在既有包裹后续排 */
export function packWmsOutbound(
  client: ApiClient,
  outboundOrderId: number,
  parcels: WmsParcelPayload[],
): Promise<OutboundParcelDto[]> {
  return client.post<OutboundParcelDto[]>(
    `/api/wms/outbound-orders/${outboundOrderId}/pack`,
    parcels,
  )
}

/** 移除包裹：已出库包裹等不可移除情形回后端明示原文 */
export function removeWmsParcel(
  client: ApiClient,
  outboundOrderId: number,
  parcelNo: number,
): Promise<OutboundParcelDto> {
  return client.post<OutboundParcelDto>(
    `/api/wms/outbound-orders/${outboundOrderId}/parcels/${parcelNo}/remove`,
  )
}

const WAVE_STATUS_FROM_API: Record<string, WaveRecord['status']> = {
  OPEN: 'picking',
  PICKING_DONE: 'picking_done',
  COMPLETED: 'picking_done',
  DISSOLVED: 'dissolved',
}

/**
 * 波次 DTO → 页面记录：台账走真列表面（§139），orderCount 为服务端波内
 * 订单数（空波次 0）；订单代码由出库单列表回填（列表行不含订单明细）；
 * 后端无拣货员字段，picker 如实 null 不造数。
 */
export function waveFromDto(
  dto: WmsWaveDto,
  ctx: { warehouseCode: string; orderCodes: string[]; orderCount?: number },
): WaveRecord & { id: number } {
  return {
    id: dto.id,
    code: dto.docNo,
    warehouseCode: ctx.warehouseCode,
    ruleName: dto.ruleName,
    orderCodes: [...ctx.orderCodes],
    orderCount: ctx.orderCount,
    status: WAVE_STATUS_FROM_API[dto.status] ?? 'picking',
    picker: null,
  }
}

/**
 * 拣货行 DTO → 页面行：库位代码经目录回填（未命中回落数值 ID）；
 * SUMMARY 行无单订单归属，订单列以波内订单全集呈现（聚合口径）。
 */
export function pickLineFromDto(
  dto: WmsPickLineDto,
  ctx: {
    orderCodeById?: ReadonlyMap<number, string>
    locationCodeById?: ReadonlyMap<number, string>
    waveOrderCodes?: string[]
  },
): PickLine {
  const orderCodes =
    dto.outboundOrderId === null || dto.outboundOrderId === undefined
      ? [...(ctx.waveOrderCodes ?? [])]
      : [ctx.orderCodeById?.get(dto.outboundOrderId) ?? `出库单ID:${dto.outboundOrderId}`]
  return {
    sku: dto.sku,
    locationCode:
      dto.locationId === null || dto.locationId === undefined
        ? ''
        : (ctx.locationCodeById?.get(dto.locationId) ?? `库位ID:${dto.locationId}`),
    qty: dto.qty,
    orderCodes,
  }
}

// ---------------------------------------------------------------------------
// OMP 任务中心（GET /api/omp/tasks、GET /api/omp/tasks/{id}）
// ---------------------------------------------------------------------------

/** 与后端 AsyncTask 实体逐字对齐（fileContent 为 base64 字节，列表行可为 null） */
export interface AsyncTaskDto {
  id: number
  tenantId?: number
  type: string
  status: string
  dataSource: string
  docCount: number
  successCount: number
  failureCount: number
  failureReason: string | null
  fileName: string | null
  fileContent: string | null
  createdAt?: string
  updatedAt?: string
}

/** 任务中心列表：可按 type 过滤（BILL_EXPORT / RECALCULATION） */
export function listOmpTasks(client: ApiClient, type?: string): Promise<AsyncTaskDto[]> {
  return client.get<AsyncTaskDto[]>('/api/omp/tasks', { type })
}

/** 任务详情：失败原因在 failureReason，成功文件字节在 fileContent */
export function getOmpTask(client: ApiClient, id: number): Promise<AsyncTaskDto> {
  return client.get<AsyncTaskDto>(`/api/omp/tasks/${id}`)
}

/** 任务 DTO → 页面记录：未知 type/status 如实回落既有枚举首值不丢行 */
export function asyncTaskFromDto(dto: AsyncTaskDto): AsyncTaskRecord {
  return {
    id: dto.id,
    type: dto.type === 'RECALCULATION' ? 'RECALCULATION' : 'BILL_EXPORT',
    status: dto.status === 'FAILED' ? 'FAILED' : 'SUCCESS',
    dataSource: dto.dataSource,
    docCount: dto.docCount,
    successCount: dto.successCount,
    failureCount: dto.failureCount,
    failureReason: dto.failureReason,
    fileName: dto.fileName,
    fileContent: dto.fileContent,
    createdAtIso: dto.createdAt ?? '',
  }
}

/**
 * 深挖三十四轮（frontend §125 余面 + backend §154，契约 OMP v1.0.59 /
 * OMS v1.0.41 / WMS v1.0.31）：物流商/渠道、定价两页签、运费编辑、
 * OMS 渠道目录、WMS 退件读面五面 real 接线 wrapper 与 DTO 映射。
 * 枚举中文呈现与页面既有 Record 形状对齐，服务端枚举原文只在本层转换。
 */

// --- 物流商 / 物流渠道 -------------------------------------------------------
export interface LogisticsCarrierDto {
  id: number
  code: string
  name: string
  kind: string
  enabled: boolean
}
export interface LogisticsChannelDto {
  id: number
  code: string
  name: string
  carrierCode: string | null
  kind: string
  warehouseCodes: string[]
  freightId: number | null
  enabled: boolean
}
export function carrierFromDto(dto: LogisticsCarrierDto): LogisticsCarrier {
  return {
    id: dto.id,
    code: dto.code,
    name: dto.name,
    kind: dto.kind === 'SYSTEM' ? '系统物流商' : '自定义物流商',
    enabled: dto.enabled,
  }
}
export function channelFromDto(dto: LogisticsChannelDto): LogisticsChannel {
  return {
    id: dto.id,
    code: dto.code,
    name: dto.name,
    carrierCode: dto.carrierCode ?? '',
    kind:
      dto.kind === 'UPLOAD_LABEL'
        ? '上传物流面单'
        : dto.kind === 'NO_LOGISTICS'
          ? '无需物流服务'
          : '物流商渠道',
    warehouseCodes: [...(dto.warehouseCodes ?? [])],
    freightId: dto.freightId === null || dto.freightId === undefined ? null : String(dto.freightId),
    enabled: dto.enabled,
  }
}
export const carrierKindToDto = (kind: LogisticsCarrier['kind']) =>
  kind === '系统物流商' ? 'SYSTEM' : 'CUSTOM'
export const channelKindToDto = (kind: LogisticsChannel['kind']) =>
  kind === '上传物流面单' ? 'UPLOAD_LABEL' : kind === '无需物流服务' ? 'NO_LOGISTICS' : 'CARRIER'

export function listOmpLogisticsCarriers(client: ApiClient): Promise<LogisticsCarrierDto[]> {
  return client.get<LogisticsCarrierDto[]>('/api/omp/logistics/carriers')
}
export function createOmpLogisticsCarrier(
  client: ApiClient,
  payload: { code: string; name: string; kind: string; enabled: boolean },
): Promise<LogisticsCarrierDto> {
  return client.post<LogisticsCarrierDto>('/api/omp/logistics/carriers', payload)
}
export function updateOmpLogisticsCarrier(
  client: ApiClient,
  id: number,
  payload: { name?: string; kind?: string; enabled?: boolean },
): Promise<LogisticsCarrierDto> {
  return client.post<LogisticsCarrierDto>(`/api/omp/logistics/carriers/${id}`, payload)
}
export function listOmpLogisticsChannels(client: ApiClient): Promise<LogisticsChannelDto[]> {
  return client.get<LogisticsChannelDto[]>('/api/omp/logistics/channels')
}
export interface LogisticsChannelSavePayload {
  code?: string
  name?: string
  carrierCode?: string | null
  kind?: string
  warehouseCodes?: string[]
  freightId?: number | null
  clearFreight?: boolean
  enabled?: boolean
}
export function createOmpLogisticsChannel(
  client: ApiClient,
  payload: LogisticsChannelSavePayload & { code: string; name: string },
): Promise<LogisticsChannelDto> {
  return client.post<LogisticsChannelDto>('/api/omp/logistics/channels', payload)
}
export function updateOmpLogisticsChannel(
  client: ApiClient,
  id: number,
  payload: LogisticsChannelSavePayload,
): Promise<LogisticsChannelDto> {
  return client.post<LogisticsChannelDto>(`/api/omp/logistics/channels/${id}`, payload)
}
/** OMS 渠道目录（只下发启用渠道，可按仓库编码收窄） */
export function listOmsLogisticsChannels(
  client: ApiClient,
  warehouseCode?: string,
): Promise<LogisticsChannelDto[]> {
  return client.get<LogisticsChannelDto[]>('/api/oms/logistics/channels', { warehouseCode })
}

// --- 总报价方案本体 / 挂载 ----------------------------------------------------
export interface PricingPlanCreatePayload {
  code: string
  name: string
  type: string
  customerId: number
  warehouseId: number
  currency: string
  validFrom: string
  validTo: string
  fuelPct: number | null
}
export function createOmpPricingPlan(
  client: ApiClient,
  payload: PricingPlanCreatePayload,
): Promise<PricingPlanDto> {
  return client.post<PricingPlanDto>('/api/omp/pricing-plans', payload)
}
export function updateOmpPricingPlan(
  client: ApiClient,
  id: number,
  payload: { name?: string; fuelPct?: number | null; clearFuelPct?: boolean },
): Promise<PricingPlanDto> {
  return client.post<PricingPlanDto>(`/api/omp/pricing-plans/${id}`, payload)
}
export interface PlanFeeItemDto {
  id: number
  planId: number
  feeItemId: number
  adjustmentType: string
  adjustmentValue: number | string | null
  adjustmentInput: string
}
export function listOmpPlanFeeItems(client: ApiClient, id: number): Promise<PlanFeeItemDto[]> {
  return client.get<PlanFeeItemDto[]>(`/api/omp/pricing-plans/${id}/fee-items`)
}
export function attachOmpPlanFeeItem(
  client: ApiClient,
  id: number,
  payload: {
    feeItemId: number
    adjustmentType: string
    adjustmentValue: number | null
    adjustmentInput: string
    confirmed: boolean
  },
): Promise<PlanFeeItemDto> {
  return client.post<PlanFeeItemDto>(`/api/omp/pricing-plans/${id}/fee-items`, payload)
}
export function detachOmpPlanFeeItem(
  client: ApiClient,
  id: number,
  feeItemId: number,
): Promise<PlanFeeItemDto> {
  return client.del<PlanFeeItemDto>(`/api/omp/pricing-plans/${id}/fee-items/${feeItemId}`)
}
export interface PlanFreightDto {
  id: number
  planId: number
  freightId: number
}
export function listOmpPlanFreights(client: ApiClient, id: number): Promise<PlanFreightDto[]> {
  return client.get<PlanFreightDto[]>(`/api/omp/pricing-plans/${id}/freights`)
}
export function attachOmpPlanFreight(
  client: ApiClient,
  id: number,
  freightId: number,
): Promise<PlanFreightDto> {
  return client.post<PlanFreightDto>(`/api/omp/pricing-plans/${id}/freights`, { freightId })
}
export function detachOmpPlanFreight(
  client: ApiClient,
  id: number,
  freightId: number,
): Promise<PlanFreightDto> {
  return client.del<PlanFreightDto>(`/api/omp/pricing-plans/${id}/freights/${freightId}`)
}
export function updateOmpPlanValidity(
  client: ApiClient,
  id: number,
  payload: { validFrom: string; validTo: string; confirmed: boolean },
): Promise<PricingPlanDto> {
  return client.post<PricingPlanDto>(`/api/omp/pricing-plans/${id}/validity`, payload)
}
export function approveOmpPricingPlan(client: ApiClient, id: number): Promise<PricingPlanDto> {
  return client.post<PricingPlanDto>(`/api/omp/pricing-plans/${id}/approve`, {})
}
export function discardOmpPricingPlan(client: ApiClient, id: number): Promise<PricingPlanDto> {
  return client.post<PricingPlanDto>(
    `/api/omp/pricing-plans/${id}/discard`,
    {},
    { confirmed: true },
  )
}
/** 方案 DTO → 页面记录（客户/仓库编码由目录映射，未知回 id 明示不伪造） */
export function pricingPlanFromDto(
  dto: PricingPlanDto,
  customerCode: string,
  warehouseCode: string,
): PricingPlan {
  return {
    id: String(dto.id),
    code: dto.code,
    name: dto.name,
    type: dto.type === 'PAYABLE' ? '应付' : '应收',
    customerCode,
    warehouseCode,
    validFrom: String(dto.validFrom).slice(0, 10),
    validTo: String(dto.validTo).slice(0, 10),
    status:
      dto.status === 'APPROVED'
        ? '已审核'
        : dto.status === 'DISCARDED' || dto.status === 'EXPIRED'
          ? '已废弃'
          : '草稿',
    currency: dto.currency,
    feeItemIds: [],
    freightIds: [],
    fuelPercent: dto.fuelPct === null || dto.fuelPct === undefined ? null : Number(dto.fuelPct),
    adjustments: [],
  }
}

// --- 运费编辑（分区/模板/段表/燃油/物流费本体） --------------------------------
const numOrNull = (v: number | string | null | undefined) =>
  v === null || v === undefined ? null : Number(v)
export const volumetricModeFromDto = (mode: string | null | undefined) =>
  mode === 'VOLUME_THRESHOLD'
    ? ('体积阈值' as const)
    : mode === 'MULTIPLE_THRESHOLD'
      ? ('倍数阈值' as const)
      : mode === 'ACTUAL_WEIGHT_THRESHOLD'
        ? ('实重阈值' as const)
        : ('总是' as const)
export const volumetricModeToDto = (mode: string | null | undefined) =>
  mode === '体积阈值'
    ? 'VOLUME_THRESHOLD'
    : mode === '倍数阈值'
      ? 'MULTIPLE_THRESHOLD'
      : mode === '实重阈值'
        ? 'ACTUAL_WEIGHT_THRESHOLD'
        : 'ALWAYS'

export interface ZoneSchemeSavePayload {
  schemeId?: number | null
  name: string
  country?: string | null
  rows: Array<{
    zoneCode: string
    zipFrom: string | null
    zipTo: string | null
    matchType: string
    listValues?: string[]
  }>
}
export function saveOmpZoneScheme(
  client: ApiClient,
  payload: ZoneSchemeSavePayload,
): Promise<unknown> {
  return client.post<unknown>('/api/omp/freight/zone-schemes', payload)
}
export interface FreightTemplateSavePayload {
  templateId?: number | null
  name: string
  method?: string
  unitSystem?: string
  divisor?: number
  weightCarry?: boolean
  zoneSchemeId?: number | null
  overageUnitPrice?: number | null
  overageMaxWeight?: number | null
  volumetricTriggerMode?: string | null
  volumetricVolumeThreshold?: number | null
  volumetricMultipleThreshold?: number | null
  volumetricActualThreshold?: number | null
  carryStep?: number | null
  minBillingWeight?: number | null
}
export function saveOmpFreightTemplate(
  client: ApiClient,
  payload: FreightTemplateSavePayload,
): Promise<OmpFreightTemplateDto> {
  return client.post<OmpFreightTemplateDto>('/api/omp/freight/templates', payload)
}
export interface BandImportPayload {
  targetUnit: string
  overwriteConfirmed: boolean
  rows: Array<{ rowNo: number; endWeight: number; priceByZone: Record<string, number> }>
}
/** 段表行（分区×结束重量）→ 导入载荷（同结束重量合并 priceByZone，重量升序） */
export function bandImportPayloadFromRows(rows: BandRow[], unit: 'kg' | 'lb'): BandImportPayload {
  const byWeight = new Map<number, Record<string, number>>()
  for (const row of rows) {
    const priceByZone = byWeight.get(row.endWeight) ?? {}
    priceByZone[row.zone] = row.price
    byWeight.set(row.endWeight, priceByZone)
  }
  return {
    targetUnit: unit === 'lb' ? 'LB' : 'KG',
    overwriteConfirmed: true,
    rows: [...byWeight.entries()]
      .sort((a, b) => a[0] - b[0])
      .map(([endWeight, priceByZone], i) => ({ rowNo: i + 1, endWeight, priceByZone })),
  }
}
export function importOmpTemplateBands(
  client: ApiClient,
  templateId: number,
  payload: BandImportPayload,
): Promise<unknown> {
  return client.post<unknown>(`/api/omp/freight/templates/${templateId}/bands/import`, payload)
}
export function createOmpFuelRateTable(
  client: ApiClient,
  payload: { sourceCode: string; name: string },
): Promise<OmpFuelRateTableDto> {
  return client.post<OmpFuelRateTableDto>('/api/omp/freight/fuel-rate-tables', payload)
}
export function appendOmpFuelRateRow(
  client: ApiClient,
  tableId: number,
  payload: { periodFrom: string; periodTo: string | null; ratePct: number },
): Promise<OmpFuelRateRowDto> {
  return client.post<OmpFuelRateRowDto>(
    `/api/omp/freight/fuel-rate-tables/${tableId}/rows`,
    payload,
  )
}
export interface FreightUpdatePayload {
  name?: string
  channelCode?: string
  method?: string
  unitSystem?: string
  divisor?: number
  weightCarry?: boolean
  overageUnitPrice?: number | null
  overageMaxWeight?: number | null
  volumetricTriggerMode?: string | null
  volumetricVolumeThreshold?: number | null
  volumetricMultipleThreshold?: number | null
  volumetricActualThreshold?: number | null
  carryStep?: number | null
  minBillingWeight?: number | null
  clearThresholds?: boolean
}
export function updateOmpFreight(
  client: ApiClient,
  id: number,
  payload: FreightUpdatePayload,
): Promise<OmpFreightDto> {
  return client.post<OmpFreightDto>(`/api/omp/freight/freights/${id}`, payload)
}
export function syncOmpFreightFromTemplate(client: ApiClient, id: number): Promise<unknown> {
  return client.post<unknown>(`/api/omp/freight/freights/${id}/sync-from-template`, {})
}
export interface FreightSyncStatusDto {
  status: string
  summary: string
}
export function getOmpFreightSyncStatus(
  client: ApiClient,
  id: number,
): Promise<FreightSyncStatusDto> {
  return client.get<FreightSyncStatusDto>(`/api/omp/freight/freights/${id}/sync-status`)
}
/** 物流费 DTO → 页面记录（段表/分区参数走子面，列表行不携带置空） */
export function freightFromDto(dto: OmpFreightDto): Freight {
  return {
    id: String(dto.id),
    name: dto.name,
    channelCode: dto.channelCode,
    method:
      dto.method === 'FORMULA' ? '公式型' : dto.method === 'FIRST_CONTINUED' ? '首续重' : '段总价',
    unit: dto.unitSystem === 'LB' ? 'lb' : 'kg',
    divisor: dto.divisor ?? (dto.unitSystem === 'LB' ? 166 : 5000),
    carry: dto.weightCarry ?? false,
    zoneSchemeId: dto.sourceZoneSchemeId ? String(dto.sourceZoneSchemeId) : '',
    templateId: dto.sourceTemplateId ? String(dto.sourceTemplateId) : '',
    bands: [],
    overagePerUnit: numOrNull(dto.overageUnitPrice),
    zoneParams: [],
    fuelRuleId: null,
    surchargeIds: [],
    templateSyncedAt: '',
    enabled: true,
    volumetricTriggerMode: volumetricModeFromDto(dto.volumetricTriggerMode),
    volumetricVolumeThreshold: numOrNull(dto.volumetricVolumeThreshold),
    volumetricMultipleThreshold: numOrNull(dto.volumetricMultipleThreshold),
    volumetricActualThreshold: numOrNull(dto.volumetricActualThreshold),
    carryStep: numOrNull(dto.carryStep),
    minBillingWeight: numOrNull(dto.minBillingWeight),
  }
}

// --- WMS 退件读面 / 动作 -------------------------------------------------------
export interface WmsReturnOrderDto {
  id: number
  docNo: string
  trackingNo: string | null
  customerId: number
  warehouseId: number
  status: string
  arrivalStatus: string
  createdAt?: string | null
  updatedAt?: string | null
}
export interface WmsReturnLineDto {
  id: number
  productId: number
  forecastQty: number
  countedGoodQty: number
  countedDefectiveQty: number
  goodProcessed: boolean
  defectiveProcessed: boolean
  defectiveDispositionCode?: string | null
  dispositionDocNo?: string | null
  dispositionDestination?: string | null
}
export interface WmsReturnOrderPageDto {
  items: WmsReturnOrderDto[]
  total: number
  page: number
  size: number
}
export function listWmsReturnOrders(
  client: ApiClient,
  query: { warehouseId: number; status?: string; keyword?: string; page?: number; size?: number },
): Promise<WmsReturnOrderPageDto> {
  return client.get<WmsReturnOrderPageDto>('/api/wms/return-orders', query)
}
export function getWmsReturnOrder(
  client: ApiClient,
  id: number,
): Promise<{ order: WmsReturnOrderDto; lines: WmsReturnLineDto[] }> {
  return client.get<{ order: WmsReturnOrderDto; lines: WmsReturnLineDto[] }>(
    `/api/wms/return-orders/${id}`,
  )
}
export function registerWmsReturnArrival(
  client: ApiClient,
  id: number,
): Promise<WmsReturnOrderDto> {
  return client.post<WmsReturnOrderDto>(`/api/wms/return-orders/${id}/register-arrival`, {})
}
export function countWmsReturn(
  client: ApiClient,
  id: number,
  payload: { lineId: number; goodQty: number; defectiveQty: number },
): Promise<WmsReturnOrderDto> {
  return client.post<WmsReturnOrderDto>(`/api/wms/return-orders/${id}/count`, payload)
}
export function closeWmsReturnCounting(
  client: ApiClient,
  id: number,
  confirm: boolean,
): Promise<WmsReturnOrderDto> {
  return client.post<WmsReturnOrderDto>(
    `/api/wms/return-orders/${id}/close-counting`,
    {},
    { confirm },
  )
}
export function processWmsReturnGood(
  client: ApiClient,
  id: number,
  payload: { lineId: number; locationId: number },
): Promise<WmsReturnOrderDto> {
  return client.post<WmsReturnOrderDto>(`/api/wms/return-orders/${id}/process-good`, payload)
}
/** 退件 DTO → 页面记录（状态映射：FORECAST预报/RECEIVED+COUNTING已收货/COUNTED已清点/PROCESSED已处置） */
export function returnRecordFromDto(
  dto: WmsReturnOrderDto,
  lines: WmsReturnLineDto[] = [],
  customerCode = '',
  warehouseCode = '',
): ReturnRecord {
  const mappedLines: ReturnLine[] = lines.map((l) => ({
    id: l.id,
    sku: `#${l.productId}`,
    qty: l.forecastQty,
    goodQty: l.countedGoodQty,
    defectiveQty: l.countedDefectiveQty,
    locationCode: '',
    goodProcessed: l.goodProcessed,
    defectiveProcessed: l.defectiveProcessed,
    defectiveDispositionCode: l.defectiveDispositionCode ?? null,
    dispositionDocNo: l.dispositionDocNo ?? null,
    dispositionDestination: l.dispositionDestination ?? null,
  }))
  return {
    id: dto.id,
    code: dto.docNo,
    trackingNo: dto.trackingNo ?? '',
    customerCode,
    warehouseCode,
    status:
      dto.status === 'PROCESSED'
        ? 'disposed'
        : dto.status === 'COUNTED'
          ? 'counted'
          : dto.status === 'RECEIVED' || dto.status === 'COUNTING'
            ? 'received'
            : 'forecast',
    lines: mappedLines.length
      ? mappedLines
      : [{ sku: '—', qty: 0, goodQty: 0, defectiveQty: 0, locationCode: '' }],
    arrivedAtIso: dto.arrivalStatus === 'ARRIVED' ? (dto.updatedAt ?? dto.createdAt ?? null) : null,
  }
}

// --- OMP 全局订单非认领监管（深挖三十五轮，契约 OMP v1.0.60，backend §155）---
// 到货/一件代发/备货中转/退件四类统一行形租户维度分页 + 详情，只读监管；
// 认领页签专面（A25）不变。深挖三十六轮工单实体立项后 kind=TICKET 接入
// （status=工单状态、secondaryStatus=类别、trackingNo=关联单号、
// routingTrace=标题，backend §156），工单页签空态销项。
export type GlobalOrderKind = 'ARRIVAL' | 'OUTBOUND' | 'STOCKING' | 'RETURNS' | 'TICKET'
export interface OmpGlobalOrderDto {
  kind: GlobalOrderKind
  id: number
  docNo: string
  customerId: number
  customerCode: string | null
  warehouseId: number
  warehouseCode: string | null
  status: string
  secondaryStatus: string | null
  trackingNo: string | null
  routingCarrier: string | null
  routingZone: number | null
  routingTrace: string | null
  createdAt?: string | null
  updatedAt?: string | null
}
export interface OmpGlobalOrderListQuery {
  kind: GlobalOrderKind
  /** 该类状态枚举名，非法服务端 400 明示 */
  status?: string
  customerId?: number
  warehouseId?: number
  /** 单号子串（到货/退件含跟踪号） */
  keyword?: string
  page?: number
  size?: number
}
export function listOmpGlobalOrders(
  client: ApiClient,
  query: OmpGlobalOrderListQuery,
): Promise<PageDto<OmpGlobalOrderDto>> {
  return client.get<PageDto<OmpGlobalOrderDto>>('/api/omp/global-orders', { ...query })
}
export function getOmpGlobalOrder(
  client: ApiClient,
  kind: GlobalOrderKind,
  id: number,
): Promise<OmpGlobalOrderDto> {
  return client.get<OmpGlobalOrderDto>(`/api/omp/global-orders/${kind}/${id}`)
}

/** 各类状态枚举 → 中文标签（与后端枚举逐字对齐；未知值原文呈现不伪造） */
export const GLOBAL_ORDER_STATUS_OPTIONS: Record<
  GlobalOrderKind,
  Array<{ value: string; label: string }>
> = {
  ARRIVAL: [
    { value: 'DRAFT', label: '草稿' },
    { value: 'PENDING_REVIEW', label: '待审核' },
    { value: 'REJECTED', label: '已驳回' },
    { value: 'SUBMITTED', label: '已提交（待入库）' },
    { value: 'RECEIVING', label: '收货中' },
    { value: 'RECEIVED', label: '已收货' },
    { value: 'PUTAWAY_IN_PROGRESS', label: '上架中' },
    { value: 'COMPLETED', label: '已完成' },
    { value: 'CANCELLING', label: '取消中' },
    { value: 'CANCELLED', label: '已取消' },
  ],
  OUTBOUND: [
    { value: 'DRAFT', label: '草稿' },
    { value: 'PENDING_SUBMIT', label: '待提交' },
    { value: 'WAREHOUSE_PROCESSING', label: '仓库处理中' },
    { value: 'SHIPPED', label: '已出库' },
    { value: 'ABNORMAL', label: '异常' },
    { value: 'CANCELLED', label: '已取消' },
  ],
  STOCKING: [
    { value: 'DRAFT', label: '草稿' },
    { value: 'PENDING_RECEIPT', label: '待收货' },
    { value: 'PARTIALLY_RECEIVED', label: '部分收货' },
    { value: 'RECEIVED', label: '已收齐' },
    { value: 'PARTIALLY_SHIPPED', label: '部分转运' },
    { value: 'SHIPPED', label: '已出库' },
  ],
  RETURNS: [
    { value: 'FORECAST', label: '预报' },
    { value: 'RECEIVED', label: '已收货' },
    { value: 'COUNTING', label: '清点中' },
    { value: 'COUNTED', label: '已清点' },
    { value: 'PROCESSED', label: '已处置' },
  ],
  TICKET: [
    { value: 'OPEN', label: '待处理' },
    { value: 'IN_PROGRESS', label: '处理中' },
    { value: 'WAITING_CUSTOMER', label: '待客户回复' },
    { value: 'RESOLVED', label: '已解决' },
    { value: 'CLOSED', label: '已关闭' },
    { value: 'CANCELLED', label: '已取消' },
  ],
}
const OUTBOUND_WMS_STATUS_LABELS: Record<string, string> = {
  NOT_SYNCED: '未同步',
  PENDING: '待处理',
  PICKING: '拣货中',
  PENDING_REVIEW: '待复核',
  PENDING_OUTBOUND: '待出库',
  SHIPPED: '已出库',
  ABNORMAL_HOLD: '异常拦截',
}
export function globalOrderStatusLabel(kind: GlobalOrderKind, status: string): string {
  return GLOBAL_ORDER_STATUS_OPTIONS[kind].find((o) => o.value === status)?.label ?? status
}
/** DTO → 页面行：代码目录回填缺失时呈现数值 ID 不伪造；出库双状态标签齐备 */
export function globalOrderRowFromDto(dto: OmpGlobalOrderDto): GlobalOrderRow {
  return {
    kind: dto.kind === 'OUTBOUND' ? 'OUTBOUND' : 'INBOUND',
    id: dto.id,
    code: dto.docNo,
    customerCode: dto.customerCode ?? String(dto.customerId),
    warehouseCode: dto.warehouseCode ?? String(dto.warehouseId),
    statusLabel: globalOrderStatusLabel(dto.kind, dto.status),
    secondaryStatusLabel: dto.secondaryStatus
      ? dto.kind === 'TICKET'
        ? workTicketCategoryLabel(dto.secondaryStatus)
        : (OUTBOUND_WMS_STATUS_LABELS[dto.secondaryStatus] ?? dto.secondaryStatus)
      : null,
    trackingNo: dto.trackingNo,
    createdAtIso: dto.createdAt ?? '',
    routingCarrier: dto.routingCarrier,
    routingZone: dto.routingZone,
    routingTrace: dto.routingTrace,
  }
}

// --- WMS 退件逐行选位（深挖三十五轮，契约 WMS v1.0.32，backend §155）---------
export interface WmsReturnLocationCandidateDto {
  locationId: number
  code: string
  zoneId: number
  zoneCode: string
  zoneType: string
}
export interface WmsReturnLocationCandidatesDto {
  returnOrderId: number
  lineId: number
  part: string
  countedQty: number
  processed: boolean
  warehouseId: number
  candidates: WmsReturnLocationCandidateDto[]
}
export function listWmsReturnLocationCandidates(
  client: ApiClient,
  returnOrderId: number,
  lineId: number,
  part: 'GOOD' | 'DEFECTIVE' = 'GOOD',
): Promise<WmsReturnLocationCandidatesDto> {
  return client.get<WmsReturnLocationCandidatesDto>(
    `/api/wms/return-orders/${returnOrderId}/lines/${lineId}/location-candidates`,
    { part },
  )
}
/** 正品逐行各选一位批量上架（整批原子，任一行不合格整批拒绝） */
export function processWmsReturnGoodLines(
  client: ApiClient,
  returnOrderId: number,
  lines: Array<{ lineId: number; locationId: number }>,
): Promise<WmsReturnOrderDto> {
  return client.post<WmsReturnOrderDto>(
    `/api/wms/return-orders/${returnOrderId}/process-good-lines`,
    {
      lines,
    },
  )
}

// --- 工单三端面（深挖三十六轮，契约 OMP v1.0.61 / OMS v1.0.42 /
// WMS v1.0.33，backend §156）--------------------------------------------
// 工单必绑客户、可绑仓库/关联单号；状态机 OPEN→IN_PROGRESS→
// WAITING_CUSTOMER→IN_PROGRESS→RESOLVED→CLOSED、CANCELLED 运营取消
// 终态；回复自动流转（运营/仓内回复 OPEN→IN_PROGRESS、客户回复
// WAITING_CUSTOMER→IN_PROGRESS）；解决须结论、终态不可回复/分派/流转
// （异常必有落点）。OMS account 定归属不自报 customerId；WMS 只见本仓。
export type WorkTicketStatus =
  'OPEN' | 'IN_PROGRESS' | 'WAITING_CUSTOMER' | 'RESOLVED' | 'CLOSED' | 'CANCELLED'
export type WorkTicketCategory = 'GENERAL' | 'FEE' | 'INVENTORY' | 'LOGISTICS' | 'RETURN' | 'OTHER'
export type WorkTicketPriority = 'LOW' | 'NORMAL' | 'HIGH' | 'URGENT'
export type WorkTicketSource = 'OMS' | 'OMP'
export type WorkTicketAuthorEnd = 'OMS' | 'OMP' | 'WMS'

export const WORK_TICKET_STATUS_OPTIONS: Array<{ value: WorkTicketStatus; label: string }> = [
  { value: 'OPEN', label: '待处理' },
  { value: 'IN_PROGRESS', label: '处理中' },
  { value: 'WAITING_CUSTOMER', label: '待客户回复' },
  { value: 'RESOLVED', label: '已解决' },
  { value: 'CLOSED', label: '已关闭' },
  { value: 'CANCELLED', label: '已取消' },
]
export const WORK_TICKET_CATEGORY_OPTIONS: Array<{ value: WorkTicketCategory; label: string }> = [
  { value: 'GENERAL', label: '综合' },
  { value: 'FEE', label: '费用' },
  { value: 'INVENTORY', label: '库存' },
  { value: 'LOGISTICS', label: '物流' },
  { value: 'RETURN', label: '退件' },
  { value: 'OTHER', label: '其他' },
]
export const WORK_TICKET_PRIORITY_OPTIONS: Array<{ value: WorkTicketPriority; label: string }> = [
  { value: 'LOW', label: '低' },
  { value: 'NORMAL', label: '普通' },
  { value: 'HIGH', label: '高' },
  { value: 'URGENT', label: '紧急' },
]
export function workTicketStatusLabel(status: string): string {
  return WORK_TICKET_STATUS_OPTIONS.find((o) => o.value === status)?.label ?? status
}
export function workTicketCategoryLabel(category: string): string {
  return WORK_TICKET_CATEGORY_OPTIONS.find((o) => o.value === category)?.label ?? category
}
export function workTicketPriorityLabel(priority: string): string {
  return WORK_TICKET_PRIORITY_OPTIONS.find((o) => o.value === priority)?.label ?? priority
}
/** 合法流转（与后端 WorkTicketService.TRANSITIONS 逐字对齐；UI 只呈现合法目标） */
export const WORK_TICKET_TRANSITIONS: Record<WorkTicketStatus, WorkTicketStatus[]> = {
  OPEN: ['IN_PROGRESS', 'WAITING_CUSTOMER', 'CANCELLED'],
  IN_PROGRESS: ['WAITING_CUSTOMER', 'RESOLVED', 'CANCELLED'],
  WAITING_CUSTOMER: ['IN_PROGRESS', 'RESOLVED', 'CANCELLED'],
  RESOLVED: ['CLOSED', 'IN_PROGRESS'],
  CLOSED: [],
  CANCELLED: [],
}
export function isWorkTicketTerminal(status: string): boolean {
  return status === 'CLOSED' || status === 'CANCELLED'
}

export interface WorkTicketDto {
  id: number
  docNo: string
  customerId: number
  warehouseId: number | null
  category: WorkTicketCategory
  priority: WorkTicketPriority
  status: WorkTicketStatus
  source: WorkTicketSource
  title: string
  description: string | null
  relatedDocNo: string | null
  assignee: string | null
  resolution: string | null
  resolvedAt: string | null
  closedAt: string | null
  /** 满意度评价（深挖三十七轮，OMS v1.0.43）：未评为 null，评后定版 */
  satisfactionScore?: number | null
  satisfactionComment?: string | null
  ratedAt?: string | null
  ratedBy?: string | null
  createdAt?: string | null
  updatedAt?: string | null
}
export interface WorkTicketReplyDto {
  id: number
  ticketId: number
  authorEnd: WorkTicketAuthorEnd
  authorAccount: string
  content: string
  createdAt?: string | null
}
export interface WorkTicketDetailDto {
  ticket: WorkTicketDto
  replies: WorkTicketReplyDto[]
}
export interface CreateWorkTicketPayload {
  warehouseId?: number
  category?: WorkTicketCategory
  priority?: WorkTicketPriority
  title: string
  description?: string
  relatedDocNo?: string
}

// OMS：account 定归属客户，他人单 404
export function createOmsTicket(
  client: ApiClient,
  account: string,
  payload: CreateWorkTicketPayload,
): Promise<WorkTicketDto> {
  return client.post<WorkTicketDto>('/api/oms/tickets', payload, { account })
}
export function listOmsTickets(
  client: ApiClient,
  account: string,
  query: { status?: WorkTicketStatus; page?: number; size?: number } = {},
): Promise<PageDto<WorkTicketDto>> {
  return client.get<PageDto<WorkTicketDto>>('/api/oms/tickets', { account, ...query })
}
export function getOmsTicket(
  client: ApiClient,
  account: string,
  id: number,
): Promise<WorkTicketDetailDto> {
  return client.get<WorkTicketDetailDto>(`/api/oms/tickets/${id}`, { account })
}
export function replyOmsTicket(
  client: ApiClient,
  account: string,
  id: number,
  content: string,
): Promise<WorkTicketDto> {
  return client.post<WorkTicketDto>(`/api/oms/tickets/${id}/replies`, { content }, { account })
}
export function closeOmsTicket(
  client: ApiClient,
  account: string,
  id: number,
): Promise<WorkTicketDto> {
  return client.post<WorkTicketDto>(`/api/oms/tickets/${id}/close`, undefined, { account })
}

// OMP：监管筛选 + 代建（须真实客户）/分派/回复/状态
export function listOmpTickets(
  client: ApiClient,
  query: {
    status?: WorkTicketStatus
    customerId?: number
    warehouseId?: number
    keyword?: string
    page?: number
    size?: number
  } = {},
): Promise<PageDto<WorkTicketDto>> {
  return client.get<PageDto<WorkTicketDto>>('/api/omp/tickets', { ...query })
}
export function createOmpTicket(
  client: ApiClient,
  payload: CreateWorkTicketPayload & { customerId: number },
): Promise<WorkTicketDto> {
  return client.post<WorkTicketDto>('/api/omp/tickets', payload)
}
export function getOmpTicket(client: ApiClient, id: number): Promise<WorkTicketDetailDto> {
  return client.get<WorkTicketDetailDto>(`/api/omp/tickets/${id}`)
}
export function assignOmpTicket(
  client: ApiClient,
  id: number,
  assignee: string,
): Promise<WorkTicketDto> {
  return client.post<WorkTicketDto>(`/api/omp/tickets/${id}/assign`, { assignee })
}
export function replyOmpTicket(
  client: ApiClient,
  id: number,
  content: string,
): Promise<WorkTicketDto> {
  return client.post<WorkTicketDto>(`/api/omp/tickets/${id}/replies`, { content })
}
export function transitionOmpTicket(
  client: ApiClient,
  id: number,
  status: WorkTicketStatus,
  resolution?: string,
): Promise<WorkTicketDto> {
  return client.post<WorkTicketDto>(`/api/omp/tickets/${id}/status`, {
    status,
    ...(resolution ? { resolution } : {}),
  })
}

// WMS：只见本仓（warehouseId 必带，他仓 404）
export function listWmsTickets(
  client: ApiClient,
  warehouseId: number,
  query: { status?: WorkTicketStatus; page?: number; size?: number } = {},
): Promise<PageDto<WorkTicketDto>> {
  return client.get<PageDto<WorkTicketDto>>('/api/wms/tickets', { warehouseId, ...query })
}
export function getWmsTicket(
  client: ApiClient,
  warehouseId: number,
  id: number,
): Promise<WorkTicketDetailDto> {
  return client.get<WorkTicketDetailDto>(`/api/wms/tickets/${id}`, { warehouseId })
}
export function replyWmsTicket(
  client: ApiClient,
  warehouseId: number,
  id: number,
  content: string,
): Promise<WorkTicketDto> {
  return client.post<WorkTicketDto>(`/api/wms/tickets/${id}/replies`, { content }, { warehouseId })
}
export function transitionWmsTicket(
  client: ApiClient,
  warehouseId: number,
  id: number,
  status: WorkTicketStatus,
  resolution?: string,
): Promise<WorkTicketDto> {
  return client.post<WorkTicketDto>(
    `/api/wms/tickets/${id}/status`,
    { status, ...(resolution ? { resolution } : {}) },
    { warehouseId },
  )
}


// --- 工单附件 + 满意度（深挖三十七轮，契约 OMP v1.0.62/OMS v1.0.43/WMS v1.0.34）---
// 三端同口径：multipart 单文件 ≤10MB、文件头校验+ClamAV fail-closed、单单最多
// 10 份、终态禁上传；仅 READY 可下载，QUARANTINED 明示不可下；越界/隔离统一
// 404 原文透传。OMS 满意度：RESOLVED/CLOSED 后一次评价 1~5 分定版不可改。

export interface WorkTicketAttachmentDto {
  id: number
  ticketId: number
  fileName: string
  extension: string
  contentType?: string | null
  sizeBytes: number
  status: string
  scanStatus: string
  downloadable: boolean
  uploadedBy?: string | null
  uploadedEnd?: string | null
  createdAt?: string | null
}

export interface WorkTicketAttachment {
  id: number
  ticketId: number
  fileName: string
  extension: string
  contentType: string | null
  sizeBytes: number
  status: string
  scanStatus: string
  downloadable: boolean
  uploadedBy: string | null
  uploadedEnd: string | null
}

export function workTicketAttachmentFromDto(
  dto: WorkTicketAttachmentDto,
): WorkTicketAttachment {
  return {
    id: dto.id,
    ticketId: dto.ticketId,
    fileName: dto.fileName,
    extension: dto.extension,
    contentType: dto.contentType ?? null,
    sizeBytes: dto.sizeBytes,
    status: dto.status,
    scanStatus: dto.scanStatus,
    // 仅 READY 可下载：QUARANTINED 即使 DTO 误报 true 也不放行（同凭证口径）
    downloadable: dto.status === 'READY' && dto.downloadable === true,
    uploadedBy: dto.uploadedBy ?? null,
    uploadedEnd: dto.uploadedEnd ?? null,
  }
}

/** 附件状态中文明示：READY 可下载 / QUARANTINED 隔离不可下载 */
export function workTicketAttachmentStatusLabel(status: string): string {
  if (status === 'READY') return '可下载'
  if (status === 'QUARANTINED') return '已隔离（扫描命中，不可下载）'
  return status
}

async function uploadTicketAttachment(
  client: ApiClient,
  path: string,
  query: Record<string, string | number> | undefined,
  file: AnnouncementAttachmentUploadFile,
  onProgress?: (progress: AnnouncementAttachmentUploadProgress) => void,
): Promise<WorkTicketAttachment> {
  const formData = new FormData()
  formData.append('file', file as unknown as Blob, file.name)
  const dto = await client.upload<WorkTicketAttachmentDto>(path, formData, {
    query,
    onProgress,
  })
  return workTicketAttachmentFromDto(dto)
}

export function uploadOmsTicketAttachment(
  client: ApiClient,
  account: string,
  id: number,
  file: AnnouncementAttachmentUploadFile,
  onProgress?: (progress: AnnouncementAttachmentUploadProgress) => void,
): Promise<WorkTicketAttachment> {
  return uploadTicketAttachment(client, `/api/oms/tickets/${id}/attachments`, { account }, file, onProgress)
}
export async function listOmsTicketAttachments(
  client: ApiClient,
  account: string,
  id: number,
): Promise<WorkTicketAttachment[]> {
  const rows = await client.get<WorkTicketAttachmentDto[]>(`/api/oms/tickets/${id}/attachments`, {
    account,
  })
  return (rows ?? []).map(workTicketAttachmentFromDto)
}
export function downloadOmsTicketAttachment(
  client: ApiClient,
  account: string,
  id: number,
  attachmentId: number,
): Promise<AnnouncementAttachmentDownload> {
  return client.download(`/api/oms/tickets/${id}/attachments/${attachmentId}/download`, {
    account,
  })
}
/** OMS 满意度评价（已解决/已关闭一次 1~5 分定版；未解决/重复评价后端拒绝原文透传） */
export function rateOmsTicket(
  client: ApiClient,
  account: string,
  id: number,
  score: number,
  comment?: string,
): Promise<WorkTicketDto> {
  return client.post<WorkTicketDto>(
    `/api/oms/tickets/${id}/rating`,
    { score, ...(comment ? { comment } : {}) },
    { account },
  )
}

export function uploadOmpTicketAttachment(
  client: ApiClient,
  id: number,
  file: AnnouncementAttachmentUploadFile,
  onProgress?: (progress: AnnouncementAttachmentUploadProgress) => void,
): Promise<WorkTicketAttachment> {
  return uploadTicketAttachment(client, `/api/omp/tickets/${id}/attachments`, undefined, file, onProgress)
}
export async function listOmpTicketAttachments(
  client: ApiClient,
  id: number,
): Promise<WorkTicketAttachment[]> {
  const rows = await client.get<WorkTicketAttachmentDto[]>(`/api/omp/tickets/${id}/attachments`)
  return (rows ?? []).map(workTicketAttachmentFromDto)
}
export function downloadOmpTicketAttachment(
  client: ApiClient,
  id: number,
  attachmentId: number,
): Promise<AnnouncementAttachmentDownload> {
  return client.download(`/api/omp/tickets/${id}/attachments/${attachmentId}/download`)
}

export function uploadWmsTicketAttachment(
  client: ApiClient,
  warehouseId: number,
  id: number,
  file: AnnouncementAttachmentUploadFile,
  onProgress?: (progress: AnnouncementAttachmentUploadProgress) => void,
): Promise<WorkTicketAttachment> {
  return uploadTicketAttachment(
    client,
    `/api/wms/tickets/${id}/attachments`,
    { warehouseId },
    file,
    onProgress,
  )
}
export async function listWmsTicketAttachments(
  client: ApiClient,
  warehouseId: number,
  id: number,
): Promise<WorkTicketAttachment[]> {
  const rows = await client.get<WorkTicketAttachmentDto[]>(`/api/wms/tickets/${id}/attachments`, {
    warehouseId,
  })
  return (rows ?? []).map(workTicketAttachmentFromDto)
}
export function downloadWmsTicketAttachment(
  client: ApiClient,
  warehouseId: number,
  id: number,
  attachmentId: number,
): Promise<AnnouncementAttachmentDownload> {
  return client.download(`/api/wms/tickets/${id}/attachments/${attachmentId}/download`, {
    warehouseId,
  })
}

/**
 * 工单附件容量汇总（深挖三十八轮，契约 OMP v1.0.63/OMS v1.0.44/
 * WMS v1.0.35）：count/totalSizeBytes/maxCount/maxFileSizeBytes/
 * remainingCount，前端容量呈现不臆造上限；定界同清单（OMS 本客户
 * account、WMS 本仓 warehouseId、OMP 监管），越界 404 原文透传。
 */
export interface WorkTicketAttachmentSummary {
  count: number
  totalSizeBytes: number
  maxCount: number
  maxFileSizeBytes: number
  remainingCount: number
}

export function getOmpTicketAttachmentSummary(
  client: ApiClient,
  id: number,
): Promise<WorkTicketAttachmentSummary> {
  return client.get<WorkTicketAttachmentSummary>(`/api/omp/tickets/${id}/attachments/summary`)
}

export function getOmsTicketAttachmentSummary(
  client: ApiClient,
  account: string,
  id: number,
): Promise<WorkTicketAttachmentSummary> {
  return client.get<WorkTicketAttachmentSummary>(`/api/oms/tickets/${id}/attachments/summary`, {
    account,
  })
}

export function getWmsTicketAttachmentSummary(
  client: ApiClient,
  warehouseId: number,
  id: number,
): Promise<WorkTicketAttachmentSummary> {
  return client.get<WorkTicketAttachmentSummary>(`/api/wms/tickets/${id}/attachments/summary`, {
    warehouseId,
  })
}

/** 附件容量呈现文案（份数/总量/剩余/单文件上限，字节原样+KB 换算） */
export function ticketAttachmentSummaryText(summary: WorkTicketAttachmentSummary): string {
  const kb = (bytes: number) =>
    bytes >= 1024 * 1024
      ? `${(bytes / (1024 * 1024)).toFixed(1)}MB`
      : `${(bytes / 1024).toFixed(1)}KB`
  return `已上传 ${summary.count}/${summary.maxCount} 份（共 ${kb(summary.totalSizeBytes)}），还可上传 ${summary.remainingCount} 份，单文件上限 ${kb(summary.maxFileSizeBytes)}`
}

// --- 工单 mock 本地集（与后端同语义：状态机/自动流转/终态守卫）-----------
export interface MockWorkTicket extends WorkTicketDto {
  customerCode: string
  warehouseCode: string | null
  replies: WorkTicketReplyDto[]
}
export const MOCK_WORK_TICKETS: MockWorkTicket[] = [
  {
    id: 9001,
    docNo: 'WO2612260001',
    customerId: 1,
    customerCode: '5PAE001',
    warehouseId: 1,
    warehouseCode: 'MUSEZIYING',
    category: 'FEE',
    priority: 'HIGH',
    status: 'OPEN',
    source: 'OMS',
    title: '出库费用疑问',
    description: '本月出库费较上月偏高，请核对计费口径。',
    relatedDocNo: 'OB2612060001',
    assignee: null,
    resolution: null,
    resolvedAt: null,
    closedAt: null,
    createdAt: '2026-12-26T01:00:00Z',
    updatedAt: '2026-12-26T01:00:00Z',
    replies: [],
  },
  {
    id: 9002,
    docNo: 'WO2612260002',
    customerId: 1,
    customerCode: '5PAE001',
    warehouseId: 1,
    warehouseCode: 'MUSEZIYING',
    category: 'INVENTORY',
    priority: 'NORMAL',
    status: 'WAITING_CUSTOMER',
    source: 'OMS',
    title: '库存数量对不上',
    description: '系统可用库存与实盘差 2 件。',
    relatedDocNo: null,
    assignee: 'ops01',
    resolution: null,
    resolvedAt: null,
    closedAt: null,
    createdAt: '2026-12-25T03:00:00Z',
    updatedAt: '2026-12-25T05:00:00Z',
    replies: [
      {
        id: 9101,
        ticketId: 9002,
        authorEnd: 'OMP',
        authorAccount: 'ops01',
        content: '已安排仓内复盘，请确认 SKU 清单。',
        createdAt: '2026-12-25T05:00:00Z',
      },
    ],
  },
  {
    id: 9003,
    docNo: 'WO2612260003',
    customerId: 2,
    customerCode: '5PAE002',
    warehouseId: null,
    warehouseCode: null,
    category: 'GENERAL',
    priority: 'LOW',
    status: 'RESOLVED',
    source: 'OMP',
    title: '账号权限咨询',
    description: null,
    relatedDocNo: null,
    assignee: 'ops01',
    resolution: '已开通子账号下单权限。',
    resolvedAt: '2026-12-24T08:00:00Z',
    closedAt: null,
    createdAt: '2026-12-24T02:00:00Z',
    updatedAt: '2026-12-24T08:00:00Z',
    replies: [],
  },
]
let mockTicketSeq = 9004
let mockReplySeq = 9102
export function queryMockTickets(
  filter: { status?: string; customerCode?: string; warehouseCode?: string; keyword?: string },
  page: number,
  size: number,
): PageDto<MockWorkTicket> {
  const kw = filter.keyword?.trim().toLowerCase()
  const filtered = MOCK_WORK_TICKETS.filter(
    (t) =>
      (!filter.status || t.status === filter.status) &&
      (!filter.customerCode || t.customerCode === filter.customerCode) &&
      (!filter.warehouseCode || t.warehouseCode === filter.warehouseCode) &&
      (!kw ||
        t.docNo.toLowerCase().includes(kw) ||
        t.title.toLowerCase().includes(kw) ||
        (t.relatedDocNo ?? '').toLowerCase().includes(kw)),
  ).sort((a, b) => b.id - a.id)
  const start = page * size
  return { items: filtered.slice(start, start + size), total: filtered.length, page, size }
}
export function createMockTicket(
  payload: CreateWorkTicketPayload,
  owner: { customerCode: string; warehouseCode: string | null; source: WorkTicketSource },
): MockWorkTicket {
  if (!payload.title.trim()) throw new Error('工单标题不能为空')
  const id = mockTicketSeq++
  const ticket: MockWorkTicket = {
    id,
    docNo: `WO${String(id)}`,
    customerId: 0,
    customerCode: owner.customerCode,
    warehouseId: payload.warehouseId ?? null,
    warehouseCode: owner.warehouseCode,
    category: payload.category ?? 'GENERAL',
    priority: payload.priority ?? 'NORMAL',
    status: 'OPEN',
    source: owner.source,
    title: payload.title.trim(),
    description: payload.description ?? null,
    relatedDocNo: payload.relatedDocNo ?? null,
    assignee: null,
    resolution: null,
    resolvedAt: null,
    closedAt: null,
    createdAt: new Date().toISOString(),
    updatedAt: new Date().toISOString(),
    replies: [],
  }
  MOCK_WORK_TICKETS.unshift(ticket)
  return ticket
}
function requireMockTicket(id: number): MockWorkTicket {
  const ticket = MOCK_WORK_TICKETS.find((t) => t.id === id)
  if (!ticket) throw new Error(`工单不存在：${id}`)
  return ticket
}
export function replyMockTicket(
  id: number,
  end: WorkTicketAuthorEnd,
  account: string,
  content: string,
): MockWorkTicket {
  const ticket = requireMockTicket(id)
  if (!content.trim()) throw new Error('回复内容不能为空')
  if (isWorkTicketTerminal(ticket.status)) throw new Error('工单已终态，不可回复')
  ticket.replies.push({
    id: mockReplySeq++,
    ticketId: id,
    authorEnd: end,
    authorAccount: account,
    content: content.trim(),
    createdAt: new Date().toISOString(),
  })
  if (end === 'OMS' && ticket.status === 'WAITING_CUSTOMER') ticket.status = 'IN_PROGRESS'
  else if (end !== 'OMS' && ticket.status === 'OPEN') ticket.status = 'IN_PROGRESS'
  ticket.updatedAt = new Date().toISOString()
  return ticket
}
export function assignMockTicket(id: number, assignee: string): MockWorkTicket {
  const ticket = requireMockTicket(id)
  if (!assignee.trim()) throw new Error('分派处理人不能为空')
  if (isWorkTicketTerminal(ticket.status)) throw new Error('工单已终态，不可分派')
  ticket.assignee = assignee.trim()
  ticket.updatedAt = new Date().toISOString()
  return ticket
}
export function transitionMockTicket(
  id: number,
  target: WorkTicketStatus,
  resolution?: string,
): MockWorkTicket {
  const ticket = requireMockTicket(id)
  if (!WORK_TICKET_TRANSITIONS[ticket.status].includes(target))
    throw new Error(`工单状态不可由 ${ticket.status} 流转至 ${target}`)
  if (target === 'RESOLVED') {
    if (!resolution?.trim()) throw new Error('解决工单须填写结论（处置必有落点）')
    ticket.resolution = resolution.trim()
    ticket.resolvedAt = new Date().toISOString()
  }
  if (target === 'CLOSED' || target === 'CANCELLED') ticket.closedAt = new Date().toISOString()
  ticket.status = target
  ticket.updatedAt = new Date().toISOString()
  return ticket
}


// --- 工单附件/满意度 mock 本地集（深挖三十七轮，与后端同语义）-----------
export const MOCK_TICKET_ATTACHMENTS: WorkTicketAttachment[] = []
let mockTicketAttachmentSeq = 9700
export function listMockTicketAttachments(ticketId: number): WorkTicketAttachment[] {
  requireMockTicket(ticketId)
  return MOCK_TICKET_ATTACHMENTS.filter((a) => a.ticketId === ticketId)
}

/** mock 附件容量汇总（深挖三十八轮，与后端 summary 同字段同上限口径） */
export function mockTicketAttachmentSummary(ticketId: number): WorkTicketAttachmentSummary {
  const rows = listMockTicketAttachments(ticketId)
  return {
    count: rows.length,
    totalSizeBytes: rows.reduce((sum, a) => sum + a.sizeBytes, 0),
    maxCount: 10,
    maxFileSizeBytes: 10 * 1024 * 1024,
    remainingCount: Math.max(10 - rows.length, 0),
  }
}
export function uploadMockTicketAttachment(
  ticketId: number,
  file: { name: string; size: number; type?: string },
  uploadedEnd: string,
  uploadedBy: string,
): WorkTicketAttachment {
  const ticket = requireMockTicket(ticketId)
  if (isWorkTicketTerminal(ticket.status)) throw new Error('工单已终态，不可上传附件')
  if (!file.name.trim() || file.size <= 0) throw new Error('工单附件文件为空')
  if (file.size > 10 * 1024 * 1024) throw new Error('工单附件超过 10MB 上限')
  if (listMockTicketAttachments(ticketId).length >= 10)
    throw new Error('单工单附件最多 10 份')
  const dot = file.name.lastIndexOf('.')
  const attachment: WorkTicketAttachment = {
    id: ++mockTicketAttachmentSeq,
    ticketId,
    fileName: file.name,
    extension: dot >= 0 ? file.name.slice(dot + 1).toLowerCase() : '',
    contentType: file.type ?? null,
    sizeBytes: file.size,
    status: 'READY',
    scanStatus: 'PASSED',
    downloadable: true,
    uploadedBy,
    uploadedEnd,
  }
  MOCK_TICKET_ATTACHMENTS.push(attachment)
  return attachment
}
/** mock 满意度评价：RESOLVED/CLOSED 后一次 1~5 分定版（同后端守卫） */
export function rateMockTicket(
  id: number,
  account: string,
  score: number,
  comment?: string,
): MockWorkTicket {
  const ticket = requireMockTicket(id)
  if (ticket.status !== 'RESOLVED' && ticket.status !== 'CLOSED')
    throw new Error('工单尚未解决，不可评价')
  if (ticket.satisfactionScore != null) throw new Error('工单已评价，评分定版不可改')
  if (!Number.isInteger(score) || score < 1 || score > 5)
    throw new Error('满意度评分须为 1~5 分')
  ticket.satisfactionScore = score
  ticket.satisfactionComment = comment?.trim() || null
  ticket.ratedAt = new Date().toISOString()
  ticket.ratedBy = account
  ticket.updatedAt = ticket.ratedAt
  return ticket
}

// --- 次品逐行批量处置（深挖三十六轮，契约 WMS v1.0.33，backend §156）---
// 整批原子预检（行存在/未处置/无待审批销毁/处置状态适用/去向必填/
// 次品区库位可选/行不重复），任一行不合格整批拒绝无半批中间态。
export interface WmsDefectiveLinePayload {
  lineId: number
  dispositionCode: string
  locationId?: number
  destination?: string
}
export function processWmsReturnDefectiveLines(
  client: ApiClient,
  returnOrderId: number,
  lines: WmsDefectiveLinePayload[],
): Promise<WmsReturnOrderDto> {
  return client.post<WmsReturnOrderDto>(
    `/api/wms/return-orders/${returnOrderId}/process-defective-lines`,
    {
      lines,
    },
  )
}
