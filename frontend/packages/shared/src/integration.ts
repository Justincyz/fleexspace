/**
 * 外部系统对接管理共享口径（对接一期，2026-12-13 Justin 批准五项推荐
 * 默认；决策 D0015 / 补丁 P0015 / 架构设计 §4.1 运维面）：OMP 对接
 * 管理面——连接登记待审核、运营审核开通签发凭证（secret 明文仅回执
 * 一次、列表永不回显）、暂停/恢复/停用/轮换、仓库范围配对、订单池
 * （待放行/挂起待审/放行受阻可放行可运营拒绝，拒绝原因必填留痕
 * holdReason「运营拒绝: …」、与摄入侧校验拒绝同字段不同前缀可区分，
 * 终态不可逆）、预报池（盘点 A2：入库/退件预报同池、类型定界，
 * 待放行/挂起待审/放行受阻可放行可运营拒绝，拒绝口径同订单池，
 * 放行回填核心单据号 documentDocNo）、接口异常队列、回传消息记录
 * （死信重放/放弃；异常/消息双落点 poolEntryId/forecastPoolEntryId
 * 分开不混义）。
 * 字段/枚举/权限挂点对齐契约 OMP v1.0.32（24 操作，权限 OMP-11.7
 * 接口推送记录）与 backend/README §78/§79/§86。mock 本地引擎与
 * 后端服务同语义（状态流转与校验文案同口径）；mock 签发的凭证为本地
 * 演示值，不落列表状态、关闭回执后不可再查看（与 real 同形）。
 */

export type IntegrationConnectionStatus = 'PENDING_REVIEW' | 'ACTIVE' | 'SUSPENDED' | 'DISABLED'
export type IntegrationEnvironment = 'PRODUCTION' | 'SANDBOX'
export type IntegrationPairingType = 'WAREHOUSE' | 'CHANNEL' | 'SKU'
export type IntegrationPairingStatus = 'ACTIVE' | 'PENDING_REVIEW' | 'DISABLED'
export type OrderPoolStatus =
  | 'PENDING_RELEASE'
  | 'HELD_SKU_REVIEW'
  | 'RELEASE_HELD'
  | 'RELEASED'
  | 'SHIPPED'
  | 'REJECTED'
  | 'CANCELLED'
export type ForecastType = 'INBOUND' | 'RETURN'
export type ForecastPoolStatus =
  'PENDING_RELEASE' | 'HELD_SKU_REVIEW' | 'RELEASE_HELD' | 'RELEASED' | 'REJECTED' | 'CANCELLED'
export type IntegrationExceptionType =
  | 'VALIDATION_FAILED'
  | 'SKU_PENDING_REVIEW'
  | 'IDENTITY_CONFLICT'
  | 'PAIRING_MISSING'
  | 'RELEASE_BLOCKED'
  | 'DEAD_LETTER'
  | 'CALLBACK_FAILED'
  | 'UNMAPPED_STATUS'
export type IntegrationExceptionStatus = 'OPEN' | 'RESOLVED'
export type IntegrationMessageDirection = 'INBOUND' | 'OUTBOUND'
export type IntegrationMessageStatus =
  | 'RECEIVED'
  | 'PROCESSED'
  | 'PENDING'
  | 'SENDING'
  | 'SENT'
  | 'WAITING_ENDPOINT'
  | 'DEAD_LETTER'
  | 'ABANDONED'

export interface IntegrationConnection {
  id: number
  customerId: number
  sourceSystemCode: string
  adapterId: string | null
  role: string
  authType: string
  environment: IntegrationEnvironment
  status: IntegrationConnectionStatus
  settlementMode: string
  /** 开通后签发的 AppKey（非密钥，可回显）；secret 永不出现在列表形状中 */
  appKey: string | null
  callbackUrl: string | null
  directRelease: boolean
  warehouseIds: number[]
  capabilityJson: string | null
  approvedBy: string | null
  approvedAtIso: string | null
  remark: string | null
  createdAtIso: string
  updatedAtIso: string
}

/** 开通/轮换回执：secret 与 callbackSecret 明文仅此形状出现一次 */
export interface IntegrationCredentialReceipt {
  connection: IntegrationConnection
  appKey: string
  secret: string
  callbackSecret: string
}

export interface IntegrationPairing {
  id: number
  connectionId: number
  pairingType: IntegrationPairingType
  externalCode: string
  internalRefId: number | null
  internalCode: string | null
  mappingType: string
  status: IntegrationPairingStatus
}

export interface OrderPoolEntry {
  id: number
  docNo: string
  connectionId: number
  customerId: number
  warehouseId: number | null
  externalOrderNo: string
  businessIdentityKey: string
  platformOrderNo: string | null
  /** 平台履约引用（backend §115 摄入持久化；ERP 单为 null） */
  platformFulfillmentRef: string | null
  /** 规则命中留痕（backend §116；未命中 null/false） */
  matchedRuleId: number | null
  ruleDueAtIso: string | null
  ruleAppliedAtIso: string | null
  labelType: string | null
  ruleAutoAudit: boolean
  storeCode: string | null
  status: OrderPoolStatus
  sourceType: string
  executionType: string
  settlementMode: string
  channelCode: string | null
  outboundDocNo: string | null
  holdReason: string | null
  releasedAtIso: string | null
  shippedAtIso: string | null
  createdAtIso: string
  updatedAtIso: string
}

export interface OrderPoolLine {
  id: number
  externalSku: string
  productId: number | null
  systemSku: string | null
  qty: number
  skuStatus: string
}

export interface ForecastPoolEntry {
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
  /** 入库预报专属：到仓方式（退件预报恒空） */
  arrivalType: string | null
  /** 入库预报专属：装柜方式（退件预报恒空） */
  loadingType: string | null
  /** 退件预报专属：退件类型 BUYER/PLATFORM（入库预报恒空） */
  returnType: string | null
  /** 退件预报专属：平台移除单号 */
  removalOrderNo: string | null
  /** 退件预报专属：FBA 标记 */
  fba: boolean
  /** 放行后关联核心单据号（入库单/退件单，forecastType 定界） */
  documentDocNo: string | null
  holdReason: string | null
  releasedAtIso: string | null
  createdAtIso: string
  updatedAtIso: string
}

export interface ForecastPoolLine {
  id: number
  externalSku: string
  productId: number | null
  systemSku: string | null
  qty: number
  skuStatus: string
}

export interface IntegrationExceptionRecord {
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
  resolvedAtIso: string | null
  resolution: string | null
  createdAtIso: string
}

export interface IntegrationMessage {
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
  nextRetryAtIso: string | null
  lastError: string | null
  ownerAccount: string | null
  sentAtIso: string | null
  createdAtIso: string
  /** 深挖三十二轮（backend §152 SENDING 认领）：认领人/时刻/租约到期，
   * 非 SENDING 为 null；后端 DTO 未下发时前端回落 null 明示「—」 */
  claimedBy: string | null
  claimedAtIso: string | null
  leaseUntilIso: string | null
}

export interface IntegrationDispatchResult {
  sent: number
  retried: number
  deadLettered: number
  waiting: number
}

export const INTEGRATION_CONNECTION_STATUS_LABELS: Record<IntegrationConnectionStatus, string> = {
  PENDING_REVIEW: '待审核',
  ACTIVE: '已开通',
  SUSPENDED: '已暂停',
  DISABLED: '已停用',
}

export const INTEGRATION_ENVIRONMENT_LABELS: Record<IntegrationEnvironment, string> = {
  PRODUCTION: '生产',
  SANDBOX: '沙盒',
}

export const INTEGRATION_PAIRING_TYPE_LABELS: Record<IntegrationPairingType, string> = {
  WAREHOUSE: '仓库',
  CHANNEL: '渠道',
  SKU: 'SKU',
}

export const INTEGRATION_PAIRING_STATUS_LABELS: Record<IntegrationPairingStatus, string> = {
  ACTIVE: '生效',
  PENDING_REVIEW: '待审核',
  DISABLED: '已停用',
}

export const ORDER_POOL_STATUS_LABELS: Record<OrderPoolStatus, string> = {
  PENDING_RELEASE: '待放行',
  HELD_SKU_REVIEW: '挂起待审',
  RELEASE_HELD: '放行受阻',
  RELEASED: '已放行',
  SHIPPED: '已发货',
  REJECTED: '已拒绝',
  CANCELLED: '已取消',
}

export const FORECAST_TYPE_LABELS: Record<ForecastType, string> = {
  INBOUND: '入库预报',
  RETURN: '退件预报',
}

export const FORECAST_POOL_STATUS_LABELS: Record<ForecastPoolStatus, string> = {
  PENDING_RELEASE: '待放行',
  HELD_SKU_REVIEW: '挂起待审',
  RELEASE_HELD: '放行受阻',
  RELEASED: '已放行',
  REJECTED: '已拒绝',
  CANCELLED: '已取消',
}

export const INTEGRATION_EXCEPTION_TYPE_LABELS: Record<IntegrationExceptionType, string> = {
  VALIDATION_FAILED: '校验失败',
  SKU_PENDING_REVIEW: 'SKU 待审核',
  IDENTITY_CONFLICT: '身份键冲突',
  PAIRING_MISSING: '配对缺失',
  RELEASE_BLOCKED: '放行受阻',
  DEAD_LETTER: '死信',
  CALLBACK_FAILED: '回调失败',
  UNMAPPED_STATUS: '状态未映射',
}

export const INTEGRATION_EXCEPTION_STATUS_LABELS: Record<IntegrationExceptionStatus, string> = {
  OPEN: '待处理',
  RESOLVED: '已出清',
}

export const INTEGRATION_MESSAGE_DIRECTION_LABELS: Record<IntegrationMessageDirection, string> = {
  INBOUND: '入站',
  OUTBOUND: '出站回传',
}

export const INTEGRATION_MESSAGE_STATUS_LABELS: Record<IntegrationMessageStatus, string> = {
  RECEIVED: '已接收',
  PROCESSED: '已处理',
  PENDING: '待发送',
  SENDING: '发送中',
  SENT: '已送达',
  WAITING_ENDPOINT: '等待回调地址',
  DEAD_LETTER: '死信',
  ABANDONED: '已放弃',
}

/** 运营可拒绝状态（契约 OMP v1.0.28）：待放行/挂起待审/放行受阻 */
export const ORDER_POOL_REJECTABLE_STATUSES: readonly OrderPoolStatus[] = [
  'PENDING_RELEASE',
  'HELD_SKU_REVIEW',
  'RELEASE_HELD',
]

export function isOrderPoolRejectable(status: OrderPoolStatus): boolean {
  return ORDER_POOL_REJECTABLE_STATUSES.includes(status)
}

/**
 * 拒绝分类呈现：运营拒绝 holdReason 带「运营拒绝: 」前缀（后端 §79
 * 留痕口径），摄入侧校验拒绝同字段无前缀——据此区分，不另造字段。
 * 非已拒绝单返回 null。
 */
export function orderPoolRejectKindLabel(
  entry: Pick<OrderPoolEntry, 'status' | 'holdReason'>,
): '运营拒绝' | '摄入拒绝' | null {
  if (entry.status !== 'REJECTED') return null
  return entry.holdReason?.startsWith('运营拒绝: ') ? '运营拒绝' : '摄入拒绝'
}

/** 运营可拒绝状态（契约 OMP v1.0.32）：待放行/挂起待审/放行受阻 */
export const FORECAST_POOL_REJECTABLE_STATUSES: readonly ForecastPoolStatus[] = [
  'PENDING_RELEASE',
  'HELD_SKU_REVIEW',
  'RELEASE_HELD',
]

export function isForecastPoolRejectable(status: ForecastPoolStatus): boolean {
  return FORECAST_POOL_REJECTABLE_STATUSES.includes(status)
}

/** 拒绝分类呈现：口径同订单池（运营拒绝带「运营拒绝: 」前缀） */
export function forecastPoolRejectKindLabel(
  entry: Pick<ForecastPoolEntry, 'status' | 'holdReason'>,
): '运营拒绝' | '摄入拒绝' | null {
  if (entry.status !== 'REJECTED') return null
  return entry.holdReason?.startsWith('运营拒绝: ') ? '运营拒绝' : '摄入拒绝'
}

/** 未登记枚举值回落原文，不硬套标签（与员工状态口径一致） */
export function integrationLabel<T extends string>(
  labels: Record<T, string>,
  value: string,
): string {
  return (labels as Record<string, string>)[value] ?? value
}

// ---------------------------------------------------------------------------
// mock 本地状态与引擎（与后端 IntegrationConnectionService / OrderPoolService /
// IntegrationSupportService / IntegrationOutboxService 同语义）
// ---------------------------------------------------------------------------

export interface IntegrationMockState {
  connections: IntegrationConnection[]
  pairings: IntegrationPairing[]
  pool: OrderPoolEntry[]
  poolLines: Record<number, OrderPoolLine[]>
  forecastPool: ForecastPoolEntry[]
  forecastPoolLines: Record<number, ForecastPoolLine[]>
  exceptions: IntegrationExceptionRecord[]
  messages: IntegrationMessage[]
  nextId: number
}

/** mock 建连接表单的客户/仓库目录（id 与种子连接引用一致） */
export const MOCK_INTEGRATION_CUSTOMERS = [
  { id: 1, code: '5PAE001', name: 'MUSETEST客户' },
  { id: 2, code: '5PAE002', name: 'MUSETEST-EUR客户' },
  { id: 3, code: '5PAE003', name: 'MUSETEST-JDT客户' },
]
export const MOCK_INTEGRATION_WAREHOUSES = [
  { id: 1, code: 'MUSEZIYING', name: 'MUSETEST自营仓' },
  { id: 2, code: 'DEVWH01', name: '开发演示仓' },
]

const T0 = '2026-12-13T02:00:00.000Z'

function seedState(): IntegrationMockState {
  return {
    connections: [
      {
        id: 1,
        customerId: 1,
        sourceSystemCode: 'LINGXING-ERP',
        adapterId: 'erp-push-inbound',
        role: 'SOURCE',
        authType: 'ISSUED_KEY',
        environment: 'PRODUCTION',
        status: 'ACTIVE',
        settlementMode: 'PLATFORM_SETTLEMENT',
        appKey: 'ak_mock_lingxing_001',
        callbackUrl: 'https://erp.example.com/callback',
        directRelease: false,
        warehouseIds: [1],
        capabilityJson: null,
        approvedBy: 'admin',
        approvedAtIso: T0,
        remark: '领星 ERP 推单',
        createdAtIso: T0,
        updatedAtIso: T0,
      },
      {
        id: 2,
        customerId: 2,
        sourceSystemCode: 'DIANXIAOMI',
        adapterId: 'erp-push-inbound',
        role: 'SOURCE',
        authType: 'ISSUED_KEY',
        environment: 'SANDBOX',
        status: 'PENDING_REVIEW',
        settlementMode: 'PLATFORM_SETTLEMENT',
        appKey: null,
        callbackUrl: null,
        directRelease: true,
        warehouseIds: [1, 2],
        capabilityJson: null,
        approvedBy: null,
        approvedAtIso: null,
        remark: null,
        createdAtIso: T0,
        updatedAtIso: T0,
      },
      {
        id: 3,
        customerId: 1,
        sourceSystemCode: 'MABANG',
        adapterId: 'erp-push-inbound',
        role: 'SOURCE',
        authType: 'ISSUED_KEY',
        environment: 'PRODUCTION',
        status: 'SUSPENDED',
        settlementMode: 'PLATFORM_SETTLEMENT',
        appKey: 'ak_mock_mabang_003',
        callbackUrl: null,
        directRelease: false,
        warehouseIds: [2],
        capabilityJson: null,
        approvedBy: 'admin',
        approvedAtIso: T0,
        remark: '暂停中：对方联调',
        createdAtIso: T0,
        updatedAtIso: T0,
      },
    ],
    pairings: [
      {
        id: 1,
        connectionId: 1,
        pairingType: 'WAREHOUSE',
        externalCode: 'LX-WH-LA',
        internalRefId: 1,
        internalCode: 'MUSEZIYING',
        mappingType: 'MANUAL',
        status: 'ACTIVE',
      },
      {
        id: 2,
        connectionId: 1,
        pairingType: 'SKU',
        externalCode: 'LX-SKU-NEW',
        internalRefId: null,
        internalCode: 'MUSETEST-NEW-SKU',
        mappingType: 'AUTO_CREATED',
        status: 'PENDING_REVIEW',
      },
    ],
    pool: [
      {
        id: 1,
        docNo: 'POOL202612130001',
        connectionId: 1,
        customerId: 1,
        warehouseId: 1,
        externalOrderNo: 'LX-ORDER-1001',
        businessIdentityKey: 'AMAZON:111-0000001',
        platformOrderNo: '111-0000001',
        platformFulfillmentRef: null,
        matchedRuleId: null,
        ruleDueAtIso: null,
        ruleAppliedAtIso: null,
        labelType: null,
        ruleAutoAudit: false,
        storeCode: 'STORE-US',
        status: 'PENDING_RELEASE',
        sourceType: 'ERP_PUSH',
        executionType: 'OWN_WMS',
        settlementMode: 'PLATFORM_SETTLEMENT',
        channelCode: 'UPS-GROUND',
        outboundDocNo: null,
        holdReason: null,
        releasedAtIso: null,
        shippedAtIso: null,
        createdAtIso: T0,
        updatedAtIso: T0,
      },
      {
        id: 2,
        docNo: 'POOL202612130002',
        connectionId: 1,
        customerId: 1,
        warehouseId: 1,
        externalOrderNo: 'LX-ORDER-1002',
        businessIdentityKey: 'AMAZON:111-0000002',
        platformOrderNo: '111-0000002',
        platformFulfillmentRef: null,
        matchedRuleId: null,
        ruleDueAtIso: null,
        ruleAppliedAtIso: null,
        labelType: null,
        ruleAutoAudit: false,
        storeCode: 'STORE-US',
        status: 'HELD_SKU_REVIEW',
        sourceType: 'ERP_PUSH',
        executionType: 'OWN_WMS',
        settlementMode: 'PLATFORM_SETTLEMENT',
        channelCode: 'UPS-GROUND',
        outboundDocNo: null,
        holdReason: '未知 SKU 自动建档待审核：LX-SKU-NEW',
        releasedAtIso: null,
        shippedAtIso: null,
        createdAtIso: T0,
        updatedAtIso: T0,
      },
      {
        id: 3,
        docNo: 'POOL202612130003',
        connectionId: 1,
        customerId: 1,
        warehouseId: 1,
        externalOrderNo: 'LX-ORDER-1003',
        businessIdentityKey: 'AMAZON:111-0000003',
        platformOrderNo: '111-0000003',
        platformFulfillmentRef: null,
        matchedRuleId: null,
        ruleDueAtIso: null,
        ruleAppliedAtIso: null,
        labelType: null,
        ruleAutoAudit: false,
        storeCode: 'STORE-US',
        status: 'RELEASE_HELD',
        sourceType: 'ERP_PUSH',
        executionType: 'OWN_WMS',
        settlementMode: 'PLATFORM_SETTLEMENT',
        channelCode: 'UPS-GROUND',
        outboundDocNo: null,
        holdReason: '可下单金额不足（余额+授信未覆盖试算）',
        releasedAtIso: null,
        shippedAtIso: null,
        createdAtIso: T0,
        updatedAtIso: T0,
      },
      {
        id: 4,
        docNo: 'POOL202612130004',
        connectionId: 1,
        customerId: 1,
        warehouseId: 1,
        externalOrderNo: 'LX-ORDER-1004',
        businessIdentityKey: 'AMAZON:111-0000004',
        platformOrderNo: '111-0000004',
        platformFulfillmentRef: null,
        matchedRuleId: null,
        ruleDueAtIso: null,
        ruleAppliedAtIso: null,
        labelType: null,
        ruleAutoAudit: false,
        storeCode: 'STORE-US',
        status: 'RELEASED',
        sourceType: 'ERP_PUSH',
        executionType: 'OWN_WMS',
        settlementMode: 'PLATFORM_SETTLEMENT',
        channelCode: 'UPS-GROUND',
        outboundDocNo: 'OB202612130004',
        holdReason: null,
        releasedAtIso: T0,
        shippedAtIso: null,
        createdAtIso: T0,
        updatedAtIso: T0,
      },
      {
        // 摄入侧校验拒绝种子：holdReason 无「运营拒绝: 」前缀，呈现区分用
        id: 5,
        docNo: 'POOL202612130005',
        connectionId: 1,
        customerId: 1,
        warehouseId: null,
        externalOrderNo: 'LX-ORDER-1005',
        businessIdentityKey: 'AMAZON:111-0000005',
        platformOrderNo: '111-0000005',
        platformFulfillmentRef: null,
        matchedRuleId: null,
        ruleDueAtIso: null,
        ruleAppliedAtIso: null,
        labelType: null,
        ruleAutoAudit: false,
        storeCode: 'STORE-US',
        status: 'REJECTED',
        sourceType: 'ERP_PUSH',
        executionType: 'OWN_WMS',
        settlementMode: 'PLATFORM_SETTLEMENT',
        channelCode: 'UPS-GROUND',
        outboundDocNo: null,
        holdReason: '仓库配对缺失：LX-WH-XX 未配对',
        releasedAtIso: null,
        shippedAtIso: null,
        createdAtIso: T0,
        updatedAtIso: T0,
      },
      {
        // 平台店铺单种子：履约引用摄入持久化呈现（backend §115）
        id: 6,
        docNo: 'POOL202612130006',
        connectionId: 1,
        customerId: 1,
        warehouseId: 1,
        externalOrderNo: 'SHOPIFY-1006',
        businessIdentityKey: 'SHOPIFY:demo.myshopify.com:1006',
        platformOrderNo: '1006',
        platformFulfillmentRef: 'gid://shopify/FulfillmentOrder/1006',
        matchedRuleId: 1,
        ruleDueAtIso: null,
        ruleAppliedAtIso: '2026-12-18T10:00:00Z',
        labelType: 'PLATFORM_LABEL',
        ruleAutoAudit: true,
        storeCode: 'demo.myshopify.com',
        status: 'PENDING_RELEASE',
        sourceType: 'CHANNEL_STORE',
        executionType: 'OWN_WMS',
        settlementMode: 'PLATFORM_SETTLEMENT',
        channelCode: null,
        outboundDocNo: null,
        holdReason: null,
        releasedAtIso: null,
        shippedAtIso: null,
        createdAtIso: T0,
        updatedAtIso: T0,
      },
    ],
    poolLines: {
      1: [
        {
          id: 1,
          externalSku: 'LX-SKU-001',
          productId: 11,
          systemSku: 'MUSETEST-SKU-001',
          qty: 2,
          skuStatus: 'RESOLVED',
        },
      ],
      2: [
        {
          id: 2,
          externalSku: 'LX-SKU-NEW',
          productId: null,
          systemSku: 'MUSETEST-NEW-SKU',
          qty: 1,
          skuStatus: 'PENDING_REVIEW',
        },
      ],
      3: [
        {
          id: 3,
          externalSku: 'LX-SKU-001',
          productId: 11,
          systemSku: 'MUSETEST-SKU-001',
          qty: 5,
          skuStatus: 'RESOLVED',
        },
      ],
      4: [
        {
          id: 4,
          externalSku: 'LX-SKU-001',
          productId: 11,
          systemSku: 'MUSETEST-SKU-001',
          qty: 1,
          skuStatus: 'RESOLVED',
        },
      ],
      5: [
        {
          id: 5,
          externalSku: 'LX-SKU-001',
          productId: 11,
          systemSku: 'MUSETEST-SKU-001',
          qty: 1,
          skuStatus: 'RESOLVED',
        },
      ],
    },
    forecastPool: [
      {
        id: 1,
        docNo: 'FPOOL202612140001',
        forecastType: 'INBOUND',
        connectionId: 1,
        customerId: 1,
        warehouseId: 1,
        externalForecastNo: 'LX-INBOUND-2001',
        businessIdentityKey: 'INBOUND:LX-INBOUND-2001',
        status: 'PENDING_RELEASE',
        sourceType: 'ERP_CONNECTION',
        executionType: 'SELF_OPERATED_WAREHOUSE',
        settlementMode: 'PLATFORM_SETTLED',
        trackingNo: '1Z999AA10123456784',
        arrivalType: 'EXPRESS',
        loadingType: 'LOOSE',
        returnType: null,
        removalOrderNo: null,
        fba: false,
        documentDocNo: null,
        holdReason: null,
        releasedAtIso: null,
        createdAtIso: T0,
        updatedAtIso: T0,
      },
      {
        id: 2,
        docNo: 'FPOOL202612140002',
        forecastType: 'INBOUND',
        connectionId: 1,
        customerId: 1,
        warehouseId: 1,
        externalForecastNo: 'LX-INBOUND-2002',
        businessIdentityKey: 'INBOUND:LX-INBOUND-2002',
        status: 'HELD_SKU_REVIEW',
        sourceType: 'ERP_CONNECTION',
        executionType: 'SELF_OPERATED_WAREHOUSE',
        settlementMode: 'PLATFORM_SETTLED',
        trackingNo: '1Z999AA10123456785',
        arrivalType: 'EXPRESS',
        loadingType: null,
        returnType: null,
        removalOrderNo: null,
        fba: false,
        documentDocNo: null,
        holdReason: '未知 SKU 自动建档待审核：LX-SKU-NEW',
        releasedAtIso: null,
        createdAtIso: T0,
        updatedAtIso: T0,
      },
      {
        id: 3,
        docNo: 'FPOOL202612140003',
        forecastType: 'RETURN',
        connectionId: 1,
        customerId: 1,
        warehouseId: 1,
        externalForecastNo: 'LX-RETURN-3001',
        businessIdentityKey: 'RETURN:LX-RETURN-3001',
        status: 'PENDING_RELEASE',
        sourceType: 'ERP_CONNECTION',
        executionType: 'SELF_OPERATED_WAREHOUSE',
        settlementMode: 'PLATFORM_SETTLED',
        trackingNo: '9400111899562123456781',
        arrivalType: null,
        loadingType: null,
        returnType: 'BUYER',
        removalOrderNo: null,
        fba: false,
        documentDocNo: null,
        holdReason: null,
        releasedAtIso: null,
        createdAtIso: T0,
        updatedAtIso: T0,
      },
      {
        id: 4,
        docNo: 'FPOOL202612140004',
        forecastType: 'INBOUND',
        connectionId: 1,
        customerId: 1,
        warehouseId: 1,
        externalForecastNo: 'LX-INBOUND-2004',
        businessIdentityKey: 'INBOUND:LX-INBOUND-2004',
        status: 'RELEASED',
        sourceType: 'ERP_CONNECTION',
        executionType: 'SELF_OPERATED_WAREHOUSE',
        settlementMode: 'PLATFORM_SETTLED',
        trackingNo: '1Z999AA10123456786',
        arrivalType: 'TRUCK',
        loadingType: 'PALLET',
        returnType: null,
        removalOrderNo: null,
        fba: false,
        documentDocNo: 'IB202612140004',
        holdReason: null,
        releasedAtIso: T0,
        createdAtIso: T0,
        updatedAtIso: T0,
      },
      {
        // 摄入侧校验拒绝种子：holdReason 无「运营拒绝: 」前缀，呈现区分用
        id: 5,
        docNo: 'FPOOL202612140005',
        forecastType: 'RETURN',
        connectionId: 1,
        customerId: 1,
        warehouseId: null,
        externalForecastNo: 'LX-RETURN-3005',
        businessIdentityKey: 'RETURN:LX-RETURN-3005',
        status: 'REJECTED',
        sourceType: 'ERP_CONNECTION',
        executionType: 'SELF_OPERATED_WAREHOUSE',
        settlementMode: 'PLATFORM_SETTLED',
        trackingNo: null,
        arrivalType: null,
        loadingType: null,
        returnType: 'PLATFORM',
        removalOrderNo: 'RM-9005',
        fba: true,
        documentDocNo: null,
        holdReason: '仓库配对缺失：LX-WH-XX 未配对',
        releasedAtIso: null,
        createdAtIso: T0,
        updatedAtIso: T0,
      },
    ],
    forecastPoolLines: {
      1: [
        {
          id: 1,
          externalSku: 'LX-SKU-001',
          productId: 11,
          systemSku: 'MUSETEST-SKU-001',
          qty: 10,
          skuStatus: 'KNOWN',
        },
      ],
      2: [
        {
          id: 2,
          externalSku: 'LX-SKU-NEW',
          productId: null,
          systemSku: 'MUSETEST-NEW-SKU',
          qty: 3,
          skuStatus: 'AUTO_CREATED_PENDING_REVIEW',
        },
      ],
      3: [
        {
          id: 3,
          externalSku: 'LX-SKU-001',
          productId: 11,
          systemSku: 'MUSETEST-SKU-001',
          qty: 1,
          skuStatus: 'KNOWN',
        },
      ],
      4: [
        {
          id: 4,
          externalSku: 'LX-SKU-001',
          productId: 11,
          systemSku: 'MUSETEST-SKU-001',
          qty: 20,
          skuStatus: 'KNOWN',
        },
      ],
      5: [
        {
          id: 5,
          externalSku: 'LX-SKU-001',
          productId: 11,
          systemSku: 'MUSETEST-SKU-001',
          qty: 1,
          skuStatus: 'KNOWN',
        },
      ],
    },
    exceptions: [
      {
        id: 1,
        connectionId: 1,
        poolEntryId: 2,
        forecastPoolEntryId: null,
        warehouseId: 1,
        type: 'SKU_PENDING_REVIEW',
        reason: '未知 SKU 自动建档待审核：LX-SKU-NEW，整单挂起',
        status: 'OPEN',
        ownerAccount: 'admin',
        resolvedBy: null,
        resolvedAtIso: null,
        resolution: null,
        createdAtIso: T0,
      },
      {
        id: 2,
        connectionId: 1,
        poolEntryId: 3,
        forecastPoolEntryId: null,
        warehouseId: 1,
        type: 'RELEASE_BLOCKED',
        reason: '放行受阻：可下单金额不足',
        status: 'OPEN',
        ownerAccount: 'admin',
        resolvedBy: null,
        resolvedAtIso: null,
        resolution: null,
        createdAtIso: T0,
      },
      {
        id: 3,
        connectionId: 3,
        poolEntryId: null,
        forecastPoolEntryId: null,
        warehouseId: 2,
        type: 'CALLBACK_FAILED',
        reason: '回调端点未配置，消息等待配置',
        status: 'RESOLVED',
        ownerAccount: 'admin',
        resolvedBy: 'admin',
        resolvedAtIso: T0,
        resolution: '已通知对方补回调地址',
        createdAtIso: T0,
      },
      {
        id: 4,
        connectionId: 1,
        poolEntryId: null,
        forecastPoolEntryId: 2,
        warehouseId: 1,
        type: 'SKU_PENDING_REVIEW',
        reason: '未知 SKU 自动建档待审核：LX-SKU-NEW，预报整单挂起',
        status: 'OPEN',
        ownerAccount: 'admin',
        resolvedBy: null,
        resolvedAtIso: null,
        resolution: null,
        createdAtIso: T0,
      },
    ],
    messages: [
      {
        id: 1,
        direction: 'INBOUND',
        connectionId: 1,
        messageType: 'ORDER_PUSH',
        poolEntryId: 1,
        forecastPoolEntryId: null,
        externalRef: 'LX-ORDER-1001',
        status: 'PROCESSED',
        outcome: 'ACCEPTED',
        attempts: 0,
        nextRetryAtIso: null,
        lastError: null,
        ownerAccount: null,
        sentAtIso: null,
        createdAtIso: T0,
        claimedBy: null,
        claimedAtIso: null,
        leaseUntilIso: null,
      },
      {
        id: 2,
        direction: 'OUTBOUND',
        connectionId: 1,
        messageType: 'ORDER_RELEASED',
        poolEntryId: 4,
        forecastPoolEntryId: null,
        externalRef: 'LX-ORDER-1004',
        status: 'SENT',
        outcome: null,
        attempts: 1,
        nextRetryAtIso: null,
        lastError: null,
        ownerAccount: null,
        sentAtIso: T0,
        createdAtIso: T0,
        claimedBy: null,
        claimedAtIso: null,
        leaseUntilIso: null,
      },
      {
        id: 3,
        direction: 'OUTBOUND',
        connectionId: 3,
        messageType: 'ORDER_SHIPPED',
        poolEntryId: null,
        forecastPoolEntryId: null,
        externalRef: 'MB-ORDER-2001',
        status: 'WAITING_ENDPOINT',
        outcome: null,
        attempts: 0,
        nextRetryAtIso: null,
        lastError: '回调端点未配置',
        ownerAccount: 'admin',
        sentAtIso: null,
        createdAtIso: T0,
        claimedBy: null,
        claimedAtIso: null,
        leaseUntilIso: null,
      },
      {
        id: 4,
        direction: 'OUTBOUND',
        connectionId: 1,
        messageType: 'ORDER_SHIPPED',
        poolEntryId: 4,
        forecastPoolEntryId: null,
        externalRef: 'LX-ORDER-1004',
        status: 'DEAD_LETTER',
        outcome: null,
        attempts: 8,
        nextRetryAtIso: null,
        lastError: '对方回调返回 500（重试上限）',
        ownerAccount: 'admin',
        sentAtIso: null,
        createdAtIso: T0,
        claimedBy: null,
        claimedAtIso: null,
        leaseUntilIso: null,
      },
      {
        // 深挖三十三轮：SENDING 认领种子（backend §153 三字段，mock 认领列可见）
        id: 5,
        direction: 'OUTBOUND',
        connectionId: 1,
        messageType: 'ORDER_SHIPPED',
        poolEntryId: 4,
        forecastPoolEntryId: null,
        externalRef: 'LX-ORDER-1005',
        status: 'SENDING',
        outcome: null,
        attempts: 2,
        nextRetryAtIso: null,
        lastError: null,
        ownerAccount: null,
        sentAtIso: null,
        createdAtIso: T0,
        claimedBy: 'dispatcher-1',
        claimedAtIso: T0,
        leaseUntilIso: '2999-01-01T00:00:00.000Z',
      },
    ],
    nextId: 100,
  }
}

let mockState: IntegrationMockState = seedState()

/** 测试重置（页面 mock 状态跨挂载共享，测试间隔离用） */
export function resetIntegrationMockState(): void {
  mockState = seedState()
}

export function integrationMockState(): IntegrationMockState {
  return mockState
}

function nowIso(): string {
  return new Date().toISOString()
}

function findConnection(id: number): IntegrationConnection {
  const conn = mockState.connections.find((c) => c.id === id)
  if (!conn) throw new Error(`对接连接不存在: ${id}`)
  return conn
}

export interface CreateIntegrationConnectionInput {
  customerId: number
  sourceSystemCode: string
  environment?: IntegrationEnvironment
  warehouseIds: number[]
  directRelease: boolean
  callbackUrl?: string | null
  remark?: string | null
}

/** 登记连接（待审核，不发凭证）；校验文案与后端同口径 */
export function createIntegrationConnectionLocal(
  input: CreateIntegrationConnectionInput,
): IntegrationConnection {
  if (!input.customerId || !input.sourceSystemCode?.trim()) {
    throw new Error('客户与来源系统编码不能为空')
  }
  if (!MOCK_INTEGRATION_CUSTOMERS.some((c) => c.id === input.customerId)) {
    throw new Error(`客户不存在: ${input.customerId}`)
  }
  const env = input.environment ?? 'PRODUCTION'
  const code = input.sourceSystemCode.trim()
  if (
    mockState.connections.some(
      (c) =>
        c.customerId === input.customerId && c.sourceSystemCode === code && c.environment === env,
    )
  ) {
    throw new Error(`该客户在此来源系统下已有连接（同环境）: ${code}`)
  }
  if (!input.warehouseIds?.length) {
    throw new Error('连接必须声明仓库范围（至少一个仓库）')
  }
  for (const wid of input.warehouseIds) {
    if (!MOCK_INTEGRATION_WAREHOUSES.some((w) => w.id === wid)) {
      throw new Error(`仓库不存在: ${wid}`)
    }
  }
  const conn: IntegrationConnection = {
    id: mockState.nextId++,
    customerId: input.customerId,
    sourceSystemCode: code,
    adapterId: 'erp-push-inbound',
    role: 'SOURCE',
    authType: 'ISSUED_KEY',
    environment: env,
    status: 'PENDING_REVIEW',
    settlementMode: 'PLATFORM_SETTLEMENT',
    appKey: null,
    callbackUrl: input.callbackUrl?.trim() || null,
    directRelease: input.directRelease,
    warehouseIds: [...input.warehouseIds],
    capabilityJson: null,
    approvedBy: null,
    approvedAtIso: null,
    remark: input.remark ?? null,
    createdAtIso: nowIso(),
    updatedAtIso: nowIso(),
  }
  mockState.connections = [conn, ...mockState.connections]
  return conn
}

function mockSecret(prefix: string): string {
  return `${prefix}_mock_${Math.random().toString(36).slice(2, 10)}${Date.now().toString(36)}`
}

/** 运营审核开通：签发凭证，明文仅回执一次（不写入连接状态） */
export function approveIntegrationConnectionLocal(
  id: number,
  operator: string,
): IntegrationCredentialReceipt {
  const conn = findConnection(id)
  if (conn.status !== 'PENDING_REVIEW') {
    throw new Error(`只有待审核连接可开通，当前状态: ${conn.status}`)
  }
  conn.appKey = mockSecret('ak')
  conn.status = 'ACTIVE'
  conn.approvedBy = operator
  conn.approvedAtIso = nowIso()
  conn.updatedAtIso = nowIso()
  return {
    connection: conn,
    appKey: conn.appKey,
    secret: mockSecret('sk'),
    callbackSecret: mockSecret('cb'),
  }
}

/** 轮换凭证：旧 secret 立即失效，明文仅回执一次 */
export function rotateIntegrationSecretLocal(id: number): IntegrationCredentialReceipt {
  const conn = findConnection(id)
  if (conn.status === 'PENDING_REVIEW' || conn.status === 'DISABLED') {
    throw new Error(`当前状态不可轮换凭证: ${conn.status}`)
  }
  conn.updatedAtIso = nowIso()
  return {
    connection: conn,
    appKey: conn.appKey ?? '',
    secret: mockSecret('sk'),
    callbackSecret: mockSecret('cb'),
  }
}

const CONNECTION_TRANSITIONS: Record<IntegrationConnectionStatus, IntegrationConnectionStatus[]> = {
  PENDING_REVIEW: ['DISABLED'],
  ACTIVE: ['SUSPENDED', 'DISABLED'],
  SUSPENDED: ['ACTIVE', 'DISABLED'],
  DISABLED: [],
}

export function changeIntegrationConnectionStatusLocal(
  id: number,
  target: IntegrationConnectionStatus,
): IntegrationConnection {
  const conn = findConnection(id)
  if (!CONNECTION_TRANSITIONS[conn.status].includes(target)) {
    throw new Error(`连接状态不可由 ${conn.status} 转为 ${target}`)
  }
  conn.status = target
  conn.updatedAtIso = nowIso()
  return conn
}

export function updateIntegrationConnectionLocal(
  id: number,
  input: { directRelease?: boolean; callbackUrl?: string | null; warehouseIds?: number[] },
): IntegrationConnection {
  const conn = findConnection(id)
  if (input.directRelease !== undefined) conn.directRelease = input.directRelease
  if (input.callbackUrl !== undefined) conn.callbackUrl = input.callbackUrl?.trim() || null
  if (input.warehouseIds !== undefined) {
    if (!input.warehouseIds.length) throw new Error('仓库范围不能为空')
    for (const wid of input.warehouseIds) {
      if (!MOCK_INTEGRATION_WAREHOUSES.some((w) => w.id === wid)) {
        throw new Error(`仓库不存在: ${wid}`)
      }
    }
    conn.warehouseIds = [...input.warehouseIds]
  }
  conn.updatedAtIso = nowIso()
  return conn
}

export function listIntegrationPairingsLocal(connectionId: number): IntegrationPairing[] {
  return mockState.pairings.filter((p) => p.connectionId === connectionId)
}

export function upsertIntegrationPairingLocal(
  connectionId: number,
  input: {
    pairingType: IntegrationPairingType
    externalCode: string
    internalRefId?: number | null
    internalCode?: string | null
  },
): IntegrationPairing {
  findConnection(connectionId)
  if (!input.externalCode?.trim()) throw new Error('配对外部编码不能为空')
  const externalCode = input.externalCode.trim()
  const existing = mockState.pairings.find(
    (p) =>
      p.connectionId === connectionId &&
      p.pairingType === input.pairingType &&
      p.externalCode === externalCode,
  )
  if (existing) {
    existing.internalRefId = input.internalRefId ?? null
    existing.internalCode = input.internalCode ?? null
    return existing
  }
  const pairing: IntegrationPairing = {
    id: mockState.nextId++,
    connectionId,
    pairingType: input.pairingType,
    externalCode,
    internalRefId: input.internalRefId ?? null,
    internalCode: input.internalCode ?? null,
    mappingType: 'MANUAL',
    status: 'ACTIVE',
  }
  mockState.pairings = [...mockState.pairings, pairing]
  return pairing
}

export function listOrderPoolLocal(status?: OrderPoolStatus): OrderPoolEntry[] {
  return status ? mockState.pool.filter((e) => e.status === status) : [...mockState.pool]
}

export function orderPoolDetailLocal(id: number): {
  entry: OrderPoolEntry
  lines: OrderPoolLine[]
} {
  const entry = mockState.pool.find((e) => e.id === id)
  if (!entry) throw new Error(`订单池单据不存在: ${id}`)
  return { entry, lines: mockState.poolLines[id] ?? [] }
}

/**
 * 放行转出库（mock）：SKU 待审行未解除时整单保持挂起并明示原因
 * （与后端放行复检同语义：不绕审核）；其余待放行/受阻单放行成功
 * 并回填出库单号。已放行/已发货/已拒绝/已取消不可重复放行。
 */
export function releaseOrderPoolLocal(id: number): OrderPoolEntry {
  const { entry, lines } = orderPoolDetailLocal(id)
  // 已放行/已发货重复放行幂等返回原单（后端同语义）
  if (entry.status === 'RELEASED' || entry.status === 'SHIPPED') return entry
  if (entry.status === 'REJECTED' || entry.status === 'CANCELLED') {
    throw new Error(`当前状态不可放行: ${entry.status}`)
  }
  const blocked = lines.filter((l) => l.skuStatus === 'PENDING_REVIEW')
  if (entry.status === 'HELD_SKU_REVIEW' || blocked.length) {
    entry.status = 'HELD_SKU_REVIEW'
    const reason = blocked.map((l) => `${l.externalSku} 产品未审核通过或已废弃`).join('；')
    entry.holdReason = `SKU 待审核挂起: ${reason}`
    entry.updatedAtIso = nowIso()
    throw new Error(`SKU 待审核挂起，不可放行: ${reason}`)
  }
  entry.status = 'RELEASED'
  entry.outboundDocNo = entry.outboundDocNo ?? `OB${entry.docNo.slice(4)}`
  entry.holdReason = null
  entry.releasedAtIso = nowIso()
  entry.updatedAtIso = nowIso()
  return entry
}

/**
 * 运营拒绝（mock，契约 OMP v1.0.28 / backend/README §79 同语义）：
 * 待放行/挂起待审/放行受阻可拒绝，原因必填 ≤512 字，留痕
 * holdReason「运营拒绝: …」；名下 OPEN 接口异常随单出清；回传标准
 * 事件 ORDER_REJECTED 入 outbox（未配回调地址停等待，不伪造送达）。
 * 已放行/已出库/已拒绝/已取消拒绝同文报错，REJECTED 终态不可逆。
 * 放行受阻已建出库草稿的连带取消为后端内部动作，mock 无草稿实体
 * 不模拟（池单呈现口径一致：拒绝后出库单号保留原值供追溯）。
 */
export function rejectOrderPoolLocal(id: number, reason: string, operator: string): OrderPoolEntry {
  if (!reason?.trim()) throw new Error('拒绝原因不能为空')
  const trimmed = reason.trim()
  if (trimmed.length > 512) throw new Error('拒绝原因不能超过 512 字')
  const { entry } = orderPoolDetailLocal(id)
  if (!isOrderPoolRejectable(entry.status)) {
    throw new Error(
      `当前状态不可拒绝: ${entry.status}（已放行/已出库请走截单，已拒绝/已取消为终态不可逆）`,
    )
  }
  entry.status = 'REJECTED'
  entry.holdReason = `运营拒绝: ${trimmed}`
  entry.updatedAtIso = nowIso()
  for (const record of mockState.exceptions) {
    if (record.poolEntryId === id && record.status === 'OPEN') {
      record.status = 'RESOLVED'
      record.resolvedBy = operator
      record.resolvedAtIso = nowIso()
      record.resolution = `订单池运营拒绝出清: ${trimmed}`
    }
  }
  const conn = mockState.connections.find((c) => c.id === entry.connectionId)
  mockState.messages = [
    ...mockState.messages,
    {
      id: mockState.nextId++,
      direction: 'OUTBOUND',
      connectionId: entry.connectionId,
      messageType: 'ORDER_REJECTED',
      poolEntryId: entry.id,
      forecastPoolEntryId: null,
      externalRef: entry.externalOrderNo,
      status: conn?.callbackUrl ? 'PENDING' : 'WAITING_ENDPOINT',
      outcome: null,
      attempts: 0,
      nextRetryAtIso: nowIso(),
      lastError: conn?.callbackUrl ? null : '回调端点未配置',
      ownerAccount: conn?.approvedBy ?? operator,
      sentAtIso: null,
      createdAtIso: nowIso(),
      claimedBy: null,
      claimedAtIso: null,
      leaseUntilIso: null,
    },
  ]
  return entry
}

export function listForecastPoolLocal(
  status?: ForecastPoolStatus,
  forecastType?: ForecastType,
): ForecastPoolEntry[] {
  return mockState.forecastPool.filter(
    (e) => (!status || e.status === status) && (!forecastType || e.forecastType === forecastType),
  )
}

export function forecastPoolDetailLocal(id: number): {
  entry: ForecastPoolEntry
  lines: ForecastPoolLine[]
} {
  const entry = mockState.forecastPool.find((e) => e.id === id)
  if (!entry) throw new Error(`预报池单据不存在: ${id}`)
  return { entry, lines: mockState.forecastPoolLines[id] ?? [] }
}

/**
 * 放行转核心单据（mock）：SKU 待审行未解除时整单保持挂起并明示原因
 * （与后端放行复检同语义：不绕审核）；其余待放行/受阻单放行成功
 * 并回填核心单据号（入库 IB / 退件 RT 前缀演示号）。已放行重复
 * 放行幂等返回原单；已拒绝/已取消不可放行。
 */
export function releaseForecastPoolLocal(id: number): ForecastPoolEntry {
  const { entry, lines } = forecastPoolDetailLocal(id)
  if (entry.status === 'RELEASED') return entry
  if (entry.status === 'REJECTED' || entry.status === 'CANCELLED') {
    throw new Error(`当前状态不可放行: ${entry.status}`)
  }
  const blocked = lines.filter((l) => l.skuStatus !== 'KNOWN')
  if (entry.status === 'HELD_SKU_REVIEW' || blocked.length) {
    entry.status = 'HELD_SKU_REVIEW'
    const reason = blocked.map((l) => `${l.externalSku} 产品未审核通过或已废弃`).join('；')
    entry.holdReason = `SKU 待审核挂起: ${reason}`
    entry.updatedAtIso = nowIso()
    throw new Error(`SKU 待审核挂起，不可放行: ${reason}`)
  }
  entry.status = 'RELEASED'
  entry.documentDocNo =
    entry.documentDocNo ??
    `${entry.forecastType === 'INBOUND' ? 'IB' : 'RT'}${entry.docNo.slice(5)}`
  entry.holdReason = null
  entry.releasedAtIso = nowIso()
  entry.updatedAtIso = nowIso()
  return entry
}

/**
 * 运营拒绝预报（mock，契约 OMP v1.0.32 / backend/README §86 同语义）：
 * 待放行/挂起待审/放行受阻可拒绝，原因必填 ≤512 字，留痕
 * holdReason「运营拒绝: …」；名下 OPEN 接口异常随单出清；回传标准
 * 事件 FORECAST_REJECTED 入 outbox（未配回调地址停等待，不伪造
 * 送达）。已放行/已拒绝/已取消拒绝同文报错，REJECTED 终态不可逆。
 * 放行受阻已建入库草稿的连带取消为后端内部动作，mock 无草稿实体
 * 不模拟（池单呈现口径一致：拒绝后核心单据号保留原值供追溯）。
 */
export function rejectForecastPoolLocal(
  id: number,
  reason: string,
  operator: string,
): ForecastPoolEntry {
  if (!reason?.trim()) throw new Error('拒绝原因不能为空')
  const trimmed = reason.trim()
  if (trimmed.length > 512) throw new Error('拒绝原因不能超过 512 字')
  const { entry } = forecastPoolDetailLocal(id)
  if (!isForecastPoolRejectable(entry.status)) {
    throw new Error(
      `当前状态不可拒绝: ${entry.status}（已放行请走取消，已拒绝/已取消为终态不可逆）`,
    )
  }
  entry.status = 'REJECTED'
  entry.holdReason = `运营拒绝: ${trimmed}`
  entry.updatedAtIso = nowIso()
  for (const record of mockState.exceptions) {
    if (record.forecastPoolEntryId === id && record.status === 'OPEN') {
      record.status = 'RESOLVED'
      record.resolvedBy = operator
      record.resolvedAtIso = nowIso()
      record.resolution = `预报池运营拒绝出清: ${trimmed}`
    }
  }
  const conn = mockState.connections.find((c) => c.id === entry.connectionId)
  mockState.messages = [
    ...mockState.messages,
    {
      id: mockState.nextId++,
      direction: 'OUTBOUND',
      connectionId: entry.connectionId,
      messageType: 'FORECAST_REJECTED',
      poolEntryId: null,
      forecastPoolEntryId: entry.id,
      externalRef: entry.externalForecastNo,
      status: conn?.callbackUrl ? 'PENDING' : 'WAITING_ENDPOINT',
      outcome: null,
      attempts: 0,
      nextRetryAtIso: nowIso(),
      lastError: conn?.callbackUrl ? null : '回调端点未配置',
      ownerAccount: conn?.approvedBy ?? operator,
      sentAtIso: null,
      createdAtIso: nowIso(),
      claimedBy: null,
      claimedAtIso: null,
      leaseUntilIso: null,
    },
  ]
  return entry
}

export function listIntegrationExceptionsLocal(
  status?: IntegrationExceptionStatus,
): IntegrationExceptionRecord[] {
  return status
    ? mockState.exceptions.filter((e) => e.status === status)
    : [...mockState.exceptions]
}

export function resolveIntegrationExceptionLocal(
  id: number,
  resolution: string | null,
  operator: string,
): IntegrationExceptionRecord {
  const record = mockState.exceptions.find((e) => e.id === id)
  if (!record) throw new Error(`接口异常不存在: ${id}`)
  if (record.status === 'RESOLVED') throw new Error('接口异常已出清，不可重复出清')
  record.status = 'RESOLVED'
  record.resolvedBy = operator
  record.resolvedAtIso = nowIso()
  record.resolution = resolution
  return record
}

export function listIntegrationMessagesLocal(): IntegrationMessage[] {
  return [...mockState.messages]
}

/**
 * 深挖三十三轮（backend §153 认领三字段下发）：认领列呈现判定——
 * 非 SENDING 无认领；SENDING 且认领人缺失为未下发（不伪造）；
 * 租约已过为待回收（围栏回写/重认领前明示，不冒充仍在发送）；
 * 租约缺失不伪造过期。nowMs 由页面传入便于测试。
 */
export type IntegrationClaimState = 'NONE' | 'CLAIMED' | 'LEASE_EXPIRED' | 'UNREPORTED'

export function integrationClaimState(
  row: Pick<IntegrationMessage, 'status' | 'claimedBy' | 'leaseUntilIso'>,
  nowMs: number,
): IntegrationClaimState {
  if (row.status !== 'SENDING') return 'NONE'
  if (!row.claimedBy) return 'UNREPORTED'
  if (row.leaseUntilIso && Date.parse(row.leaseUntilIso) <= nowMs) return 'LEASE_EXPIRED'
  return 'CLAIMED'
}

/** 死信/失败重放：回待发送并清退避；已送达/入站不可重放 */
export function replayIntegrationMessageLocal(id: number): IntegrationMessage {
  const message = mockState.messages.find((m) => m.id === id)
  if (!message) throw new Error(`接口消息不存在: ${id}`)
  if (message.direction !== 'OUTBOUND' || message.status === 'SENT') {
    throw new Error(`仅未发送成功的出站消息可重放，当前状态: ${message.status}`)
  }
  message.status = 'PENDING'
  message.attempts = 0
  message.nextRetryAtIso = nowIso()
  return message
}

/** 确认放弃（死信出清，留痕不删行）；已发送不可放弃（后端同文） */
export function abandonIntegrationMessageLocal(id: number): IntegrationMessage {
  const message = mockState.messages.find((m) => m.id === id)
  if (!message) throw new Error(`接口消息不存在: ${id}`)
  if (message.status === 'SENT') throw new Error('已发送消息不可放弃')
  if (message.status === 'ABANDONED') throw new Error('消息已放弃，不可重复放弃')
  message.status = 'ABANDONED'
  message.nextRetryAtIso = null
  return message
}

/** 手动冲刷（mock）：待发送且已配回调地址的计送达，无端点计等待 */
export function dispatchIntegrationLocal(): IntegrationDispatchResult {
  let sent = 0
  let waiting = 0
  for (const message of mockState.messages) {
    if (message.direction !== 'OUTBOUND') continue
    if (message.status === 'PENDING') {
      const conn = mockState.connections.find((c) => c.id === message.connectionId)
      if (conn?.callbackUrl) {
        message.status = 'SENT'
        message.sentAtIso = nowIso()
        message.attempts += 1
        sent += 1
      } else {
        message.status = 'WAITING_ENDPOINT'
        waiting += 1
      }
    } else if (message.status === 'WAITING_ENDPOINT') {
      waiting += 1
    }
  }
  return { sent, retried: 0, deadLettered: 0, waiting }
}

/**
 * 批量操作（backend §111，契约 OMP v1.0.44）：订单池批量放行 /
 * 接口异常批量出清 / 消息批量重放。逐单独立执行、逐单结果明示，
 * 部分失败不回滚已成功单、不中断后续单；ids 非空、上限 200、
 * 逐个正数校验、重复 id 去重保序（total 为去重后数）。批量拒绝
 * 待 B12 拍板，本面不含。mock 与后端 runBatch 同语义。
 */
export interface IntegrationBatchItemResult {
  id: number
  success: boolean
  status: string | null
  errorCode: string | null
  message: string | null
}

export interface IntegrationBatchResult {
  total: number
  succeeded: number
  failed: number
  items: IntegrationBatchItemResult[]
}

function validateBatchIds(ids: number[]): number[] {
  if (!ids?.length) throw new Error('ids 不能为空')
  if (ids.length > 200) throw new Error('单批最多 200 条')
  for (const id of ids) {
    if (!Number.isInteger(id) || id <= 0) throw new Error('id 必须为正数')
  }
  return [...new Set(ids)]
}

function runBatchLocal(ids: number[], action: (id: number) => string): IntegrationBatchResult {
  const items: IntegrationBatchItemResult[] = []
  let succeeded = 0
  for (const id of validateBatchIds(ids)) {
    try {
      items.push({ id, success: true, status: action(id), errorCode: null, message: null })
      succeeded++
    } catch (error) {
      items.push({
        id,
        success: false,
        status: null,
        errorCode: 'BATCH_ITEM_FAILED',
        message: error instanceof Error ? error.message : String(error),
      })
    }
  }
  return { total: items.length, succeeded, failed: items.length - succeeded, items }
}

export function batchReleaseOrderPoolLocal(ids: number[]): IntegrationBatchResult {
  return runBatchLocal(ids, (id) => releaseOrderPoolLocal(id).status)
}

export function batchResolveIntegrationExceptionsLocal(
  ids: number[],
  resolution: string | null,
  operator: string,
): IntegrationBatchResult {
  if (resolution != null && resolution.length > 512) {
    throw new Error('出清说明不能超过 512 字')
  }
  return runBatchLocal(
    ids,
    (id) => resolveIntegrationExceptionLocal(id, resolution, operator).status,
  )
}

export function batchReplayIntegrationMessagesLocal(ids: number[]): IntegrationBatchResult {
  return runBatchLocal(ids, (id) => replayIntegrationMessageLocal(id).status)
}
