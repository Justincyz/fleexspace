/**
 * 真实 API 客户端层（联调轮 · 前端接真实 REST 的统一边界）。
 *
 * 口径来源（不自创）：
 * - 契约：contracts/omp.openapi.yaml v1.0.4、oms v1.0.2、wms v1.0.3——路径、参数名、响应结构以契约为准；
 * - 统一响应：ApiResponse{code, message, data}，code === "0" 为成功，否则 code 为错误码枚举名
 *   （如 ORDERABLE_INSUFFICIENT / ORDER_LIMIT_EXCEEDED），message 为后端明示文案原文；
 * - 鉴权骨架期口径（WP-10 装配定）：每请求必带 X-Tenant-Id 头；OMS 写操作另带 account 查询参数
 *   （服务端据此校验账号↔客户归属与权限）。正式 token 鉴权为后续安全轮事项，不在本层。
 * - DTO 字段与后端实体逐字对齐（WarningEvent / Customer / OutboundOrder / WmsOrderView /
 *   SubmitResult / SelectableProduct），映射到页面既有 Record 形状的动作在本文件收口，
 *   页面不直接消费 DTO。
 *
 * 模式开关：VITE_API_MODE = mock（默认）| real；VITE_API_BASE 为后端基地址；
 * VITE_TENANT_ID 骨架期固定租户（平台单运营方，D0009 定位；默认 1）；
 * VITE_CUSTOMER_ID / VITE_WAREHOUSE_ID 为联调期数值 ID 上下文（真实登录接入后由会话提供）。
 * 单测默认 mock 模式：未显式 configureApi 的页面行为与 Mock 种子完全一致。
 */

import type { CustomerRecord, CustomerStatus } from './masterdata'
import type { WarningMessageRecord } from './billing'
import type { InboundOrderRecord } from './inbound'
import type {
  AddressType,
  ChannelTypeCode,
  OmsOutboundStatus,
  OutboundLineRecord,
  OutboundOrderRecord,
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

export type FetchFn = (input: string, init?: RequestInit) => Promise<Response>

export interface ApiClient {
  get<T>(path: string, query?: Record<string, QueryValue>): Promise<T>
  post<T>(path: string, body?: unknown, query?: Record<string, QueryValue>): Promise<T>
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
  // fetch 在调用时点解析（测试以 stubGlobal 注入、浏览器用原生 fetch），不在构造时捕获
  const fetchFn: FetchFn = options.fetchFn ?? ((input, init) => globalThis.fetch(input, init))

  async function request<T>(
    method: 'GET' | 'POST',
    path: string,
    body?: unknown,
    query?: Record<string, QueryValue>,
  ): Promise<T> {
    let response: Response
    try {
      response = await fetchFn(buildUrl(baseUrl, path, query), {
        method,
        headers: {
          'X-Tenant-Id': tenantId,
          ...(method === 'POST' ? { 'Content-Type': 'application/json' } : {}),
        },
        ...(method === 'POST' ? { body: JSON.stringify(body ?? {}) } : {}),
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
  }
}

/** 按当前配置（模式/基地址/租户）现取客户端；页面统一入口。 */
export function getApiClient(): ApiClient {
  return createApiClient()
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
    waveCode: dto.waveId !== null && dto.waveId !== undefined ? String(dto.waveId) : null,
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

/** 与后端 WmsOrderView 记录逐字对齐 */
export interface WmsQueueRowDto {
  order: OutboundOrderDto
  customerDisabled: boolean
  disabledNotice: string | null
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
  }
}
