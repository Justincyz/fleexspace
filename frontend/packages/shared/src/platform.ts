/**
 * 平台层模型与 mock 引擎（D0017 B2，契约 OMP v1.0.37 平台 14 操作，
 * backend/README §92）：平台连接六态、SKU/位置映射、同步运行记录。
 * real 走 api.ts 平台端点；mock 本地状态同语义同文案（登记待授权→
 * 发起授权 AUTHORIZING 回跳转 URL→解绑清令牌终态、映射 upsert、
 * 手动拉单/库存回写/发货确认落同步记录、库存未启用 SKIPPED 明示）。
 * 令牌永不进入本模型（后端不回显，前端无令牌字段）。
 */

export type PlatformConnectionStatus =
  'PENDING_AUTHORIZATION' | 'AUTHORIZING' | 'AUTHORIZED' | 'AUTH_EXPIRED' | 'SUSPENDED' | 'DISABLED'
export type PlatformInventoryMode = 'RATIO' | 'FIXED'
export type PlatformThresholdAction = 'SKIP' | 'SYNC_SYSTEM' | 'SYNC_FIXED'
export type PlatformMappingStatus = 'ACTIVE' | 'PENDING_REVIEW' | 'DISABLED'
export type PlatformSyncRunType =
  'ORDER_PULL' | 'INVENTORY_PUSH' | 'FULFILLMENT_CONFIRM' | 'WEBHOOK'
export type PlatformSyncRunStatus = 'RUNNING' | 'SUCCEEDED' | 'PARTIAL' | 'FAILED' | 'SKIPPED'
/** 接入方式（backend §96）：OAuth 跳转授权 / 客户 custom app token 录入，二选一同状态机 */
export type PlatformAuthMethod = 'OAUTH' | 'CUSTOM_TOKEN'

export const PLATFORM_AUTH_METHOD_LABELS: Record<PlatformAuthMethod, string> = {
  OAUTH: 'OAuth 授权',
  CUSTOM_TOKEN: 'Custom app token',
}

/** Justin 2026-12-15 排期：shopify → tiktok → ebay → amazon → walmart → temu → shopline */
export const PLATFORM_CODES = [
  'shopify',
  'tiktok_shop',
  'ebay',
  'amazon',
  'walmart',
  'temu',
  'shopline',
] as const
export const PLATFORM_CODE_LABELS: Record<string, string> = {
  shopify: 'Shopify',
  tiktok_shop: 'TikTok Shop',
  ebay: 'eBay',
  amazon: 'Amazon',
  walmart: 'Walmart',
  temu: 'Temu',
  shopline: 'Shopline',
}

/** 平台登记档案（backend §92/§96/§98-§103）：shopCode 口径 + custom token 支持矩阵 */
export interface PlatformRegistrationProfile {
  shopCodeLabel: string
  shopCodeHint: string
  customTokenSupported: boolean
  tokenLabel: string | null
  tokenHint: string | null
}
export const PLATFORM_REGISTRATION_PROFILES: Record<string, PlatformRegistrationProfile> = {
  shopify: { shopCodeLabel: '店铺域名', shopCodeHint: '如 demo.myshopify.com', customTokenSupported: true, tokenLabel: 'Admin API access token', tokenHint: '客户在自己 Shopify 店铺建 custom app 后交付；录入先回读 shop 核对域名，通过即授权，加密存储永不回显' },
  tiktok_shop: { shopCodeLabel: 'TikTok shop id', shopCodeHint: 'TikTok Shop 店铺 id', customTokenSupported: false, tokenLabel: null, tokenHint: null },
  ebay: { shopCodeLabel: 'eBay 卖家用户名', shopCodeHint: 'eBay 卖家账号用户名', customTokenSupported: false, tokenLabel: null, tokenHint: null },
  amazon: { shopCodeLabel: 'sellingPartnerId', shopCodeHint: 'Amazon 卖家 id（sellingPartnerId）', customTokenSupported: false, tokenLabel: null, tokenHint: null },
  walmart: { shopCodeLabel: 'partnerId', shopCodeHint: 'Walmart 卖家 partnerId', customTokenSupported: true, tokenLabel: '卖家凭证 clientId:clientSecret', tokenHint: '格式 clientId:clientSecret（冒号分隔）；卖家在 Seller Center API Key Management 取得，录入以换令牌成功校验，加密存储永不回显' },
  temu: { shopCodeLabel: 'mallId', shopCodeHint: 'Temu 店铺 mallId', customTokenSupported: true, tokenLabel: '卖家授权 access_token', tokenHint: '卖家手动授权交付的 access_token；录入探活校验，加密存储永不回显' },
  shopline: { shopCodeLabel: '店铺域名', shopCodeHint: 'Shopline 店铺域名', customTokenSupported: true, tokenLabel: 'Private app token', tokenHint: '店铺后台取得的 private app token；录入回读店铺档案核对域名防串店，加密存储永不回显' },
}
export function platformRegistrationProfile(code: string): PlatformRegistrationProfile {
  return PLATFORM_REGISTRATION_PROFILES[code] ?? { shopCodeLabel: '店铺标识', shopCodeHint: '', customTokenSupported: false, tokenLabel: null, tokenHint: null }
}

export const PLATFORM_CONNECTION_STATUS_LABELS: Record<PlatformConnectionStatus, string> = {
  PENDING_AUTHORIZATION: '待授权',
  AUTHORIZING: '授权中',
  AUTHORIZED: '已授权',
  AUTH_EXPIRED: '授权过期',
  SUSPENDED: '已暂停',
  DISABLED: '已解绑',
}
export const PLATFORM_INVENTORY_MODE_LABELS: Record<PlatformInventoryMode, string> = {
  RATIO: '按比例',
  FIXED: '固定量',
}
export const PLATFORM_THRESHOLD_ACTION_LABELS: Record<PlatformThresholdAction, string> = {
  SKIP: '不回写',
  SYNC_SYSTEM: '回写系统量',
  SYNC_FIXED: '回写固定量',
}
export const PLATFORM_MAPPING_STATUS_LABELS: Record<PlatformMappingStatus, string> = {
  ACTIVE: '生效',
  PENDING_REVIEW: '待审核',
  DISABLED: '已停用',
}
export const PLATFORM_SYNC_RUN_TYPE_LABELS: Record<PlatformSyncRunType, string> = {
  ORDER_PULL: '拉单',
  INVENTORY_PUSH: '库存回写',
  FULFILLMENT_CONFIRM: '发货确认',
  WEBHOOK: 'Webhook',
}
export const PLATFORM_SYNC_RUN_STATUS_LABELS: Record<PlatformSyncRunStatus, string> = {
  RUNNING: '运行中',
  SUCCEEDED: '成功',
  PARTIAL: '部分成功',
  FAILED: '失败',
  SKIPPED: '已跳过',
}

export interface PlatformConnection {
  id: number
  customerId: number
  platformCode: string
  shopCode: string
  shopName: string | null
  storeId: number | null
  integrationConnectionId: number | null
  status: PlatformConnectionStatus
  authMethod: PlatformAuthMethod
  hasWebhookSecret: boolean
  scopes: string | null
  tokenExpiresAtIso: string | null
  refreshExpiresAtIso: string | null
  authorizedAtIso: string | null
  orderWatermarkIso: string | null
  lastInventorySyncAtIso: string | null
  inventorySyncEnabled: boolean
  inventoryMode: PlatformInventoryMode
  syncRatioPercent: number
  fixedQty: number
  thresholdQty: number
  thresholdAction: PlatformThresholdAction
  defaultChannelCode: string | null
  remark: string | null
  createdAtIso: string
  updatedAtIso: string
}

export interface PlatformAuthorizationStart {
  authorizeUrl: string
  state: string
  stateExpiresAtIso: string
}

export interface PlatformSkuMapping {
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

export interface PlatformLocationMapping {
  id: number
  platformConnectionId: number
  platformLocationId: string
  platformLocationCode: string | null
  warehouseId: number
  status: 'ACTIVE' | 'DISABLED'
}

export interface PlatformSyncRun {
  id: number
  platformConnectionId: number
  runType: PlatformSyncRunType
  status: PlatformSyncRunStatus
  watermarkFromIso: string | null
  watermarkToIso: string | null
  fetched: number
  accepted: number
  duplicates: number
  held: number
  rejected: number
  excluded: number
  errorMessage: string | null
  startedAtIso: string
  finishedAtIso: string | null
}

export interface CreatePlatformConnectionInput {
  customerId: number
  platformCode: string
  shopCode: string
  shopName?: string | null
  storeId?: number | null
  warehouseIds: number[]
  directRelease: boolean
  defaultChannelCode?: string | null
  remark?: string | null
}

export interface PlatformSyncSettingsInput {
  inventorySyncEnabled?: boolean | null
  inventoryMode?: PlatformInventoryMode | null
  syncRatioPercent?: number | null
  fixedQty?: number | null
  thresholdQty?: number | null
  thresholdAction?: PlatformThresholdAction | null
  defaultChannelCode?: string | null
}

export interface PlatformSkuMappingInput {
  platformSku: string
  platformProductId?: string | null
  platformVariantId?: string | null
  platformInventoryItemId?: string | null
  productId?: number | null
}

export interface PlatformLocationMappingInput {
  platformLocationId: string
  platformLocationCode?: string | null
  warehouseId: number
}

export interface PlatformConfirmShipmentInput {
  platformOrderId: string
  platformFulfillmentRef?: string | null
  carrierName?: string | null
  trackingNo: string
  notifyCustomer: boolean
}

// ---------------------------------------------------------------------------
// mock 引擎（种子：一已授权 Shopify 店 + 一待授权 TikTok 店）
// ---------------------------------------------------------------------------

interface PlatformMockState {
  connections: PlatformConnection[]
  skuMappings: PlatformSkuMapping[]
  locationMappings: PlatformLocationMapping[]
  syncRuns: PlatformSyncRun[]
  healthExceptionMarkers: string[]
  nextId: number
}

const T0 = '2026-12-15T02:00:00.000Z'

function seedState(): PlatformMockState {
  return {
    connections: [
      {
        id: 1,
        customerId: 1,
        platformCode: 'shopify',
        shopCode: 'demo.myshopify.com',
        shopName: 'Demo Store',
        storeId: null,
        integrationConnectionId: 101,
        status: 'AUTHORIZED',
        authMethod: 'OAUTH',
        hasWebhookSecret: false,
        scopes: 'read_orders,write_fulfillments,write_inventory',
        tokenExpiresAtIso: '2026-12-16T02:00:00.000Z',
        refreshExpiresAtIso: '2027-03-15T02:00:00.000Z',
        authorizedAtIso: T0,
        orderWatermarkIso: T0,
        lastInventorySyncAtIso: null,
        inventorySyncEnabled: false,
        inventoryMode: 'RATIO',
        syncRatioPercent: 100,
        fixedQty: 0,
        thresholdQty: 0,
        thresholdAction: 'SKIP',
        defaultChannelCode: null,
        remark: null,
        createdAtIso: T0,
        updatedAtIso: T0,
      },
      {
        id: 2,
        customerId: 2,
        platformCode: 'tiktok_shop',
        shopCode: 'tiktok-demo-shop',
        shopName: null,
        storeId: null,
        integrationConnectionId: 102,
        status: 'PENDING_AUTHORIZATION',
        authMethod: 'OAUTH',
        hasWebhookSecret: false,
        scopes: null,
        tokenExpiresAtIso: null,
        refreshExpiresAtIso: null,
        authorizedAtIso: null,
        orderWatermarkIso: null,
        lastInventorySyncAtIso: null,
        inventorySyncEnabled: false,
        inventoryMode: 'RATIO',
        syncRatioPercent: 100,
        fixedQty: 0,
        thresholdQty: 0,
        thresholdAction: 'SKIP',
        defaultChannelCode: null,
        remark: null,
        createdAtIso: T0,
        updatedAtIso: T0,
      },
    ],
    skuMappings: [
      {
        id: 1,
        platformConnectionId: 1,
        platformSku: 'SHOP-SKU-001',
        platformProductId: 'gid://shopify/Product/1',
        platformVariantId: 'gid://shopify/ProductVariant/1',
        platformInventoryItemId: 'gid://shopify/InventoryItem/1',
        productId: 1,
        systemSku: 'MUSETEST-SKU-001',
        status: 'ACTIVE',
      },
    ],
    locationMappings: [
      {
        id: 1,
        platformConnectionId: 1,
        platformLocationId: 'gid://shopify/Location/1',
        platformLocationCode: 'MUSEZIYING',
        warehouseId: 1,
        status: 'ACTIVE',
      },
    ],
    syncRuns: [
      {
        id: 1,
        platformConnectionId: 1,
        runType: 'ORDER_PULL',
        status: 'SUCCEEDED',
        watermarkFromIso: null,
        watermarkToIso: T0,
        fetched: 3,
        accepted: 2,
        duplicates: 0,
        held: 0,
        rejected: 0,
        excluded: 1,
        errorMessage: null,
        startedAtIso: T0,
        finishedAtIso: T0,
      },
    ],
    healthExceptionMarkers: [],
    nextId: 100,
  }
}

let mockState = seedState()

export function resetPlatformMockState(): void {
  mockState = seedState()
}

export function platformMockState(): PlatformMockState {
  return mockState
}

function nowIso(): string {
  return new Date().toISOString()
}

function requireConnection(id: number): PlatformConnection {
  const conn = mockState.connections.find((c) => c.id === id)
  if (!conn) throw new Error(`平台连接不存在: ${id}`)
  return conn
}

export function listPlatformConnectionsLocal(): PlatformConnection[] {
  return mockState.connections.map((c) => ({ ...c }))
}

export function createPlatformConnectionLocal(
  input: CreatePlatformConnectionInput,
): PlatformConnection {
  if (!input.customerId || !input.platformCode?.trim() || !input.shopCode?.trim()) {
    throw new Error('客户、平台编码与店铺标识不能为空')
  }
  const platform = input.platformCode.trim().toLowerCase()
  const shop = input.shopCode.trim().toLowerCase()
  if (
    mockState.connections.some(
      (c) =>
        c.customerId === input.customerId && c.platformCode === platform && c.shopCode === shop,
    )
  ) {
    throw new Error(`该客户在此平台下已有此店铺连接: ${shop}`)
  }
  const conn: PlatformConnection = {
    id: mockState.nextId++,
    customerId: input.customerId,
    platformCode: platform,
    shopCode: shop,
    shopName: input.shopName?.trim() || null,
    storeId: input.storeId ?? null,
    integrationConnectionId: mockState.nextId++,
    status: 'PENDING_AUTHORIZATION',
    authMethod: 'OAUTH',
    hasWebhookSecret: false,
    scopes: null,
    tokenExpiresAtIso: null,
    refreshExpiresAtIso: null,
    authorizedAtIso: null,
    orderWatermarkIso: null,
    lastInventorySyncAtIso: null,
    inventorySyncEnabled: false,
    inventoryMode: 'RATIO',
    syncRatioPercent: 100,
    fixedQty: 0,
    thresholdQty: 0,
    thresholdAction: 'SKIP',
    defaultChannelCode: input.defaultChannelCode?.trim() || null,
    remark: input.remark?.trim() || null,
    createdAtIso: nowIso(),
    updatedAtIso: nowIso(),
  }
  mockState.connections = [conn, ...mockState.connections]
  return { ...conn }
}

export function beginPlatformAuthorizationLocal(id: number): PlatformAuthorizationStart {
  const conn = requireConnection(id)
  if (conn.authMethod === 'CUSTOM_TOKEN' && conn.status === 'AUTHORIZED') {
    throw new Error('已以 custom app token 接入，不可再走 OAuth 发起；换 token 请重新录入')
  }
  if (conn.status === 'DISABLED') {
    throw new Error('已解绑连接不可再授权，须重新登记')
  }
  const state = `mock-state-${mockState.nextId++}`
  conn.status = 'AUTHORIZING'
  conn.updatedAtIso = nowIso()
  const expires = new Date(Date.now() + 15 * 60 * 1000).toISOString()
  return {
    authorizeUrl: `https://${conn.shopCode}/admin/oauth/authorize?state=${state}`,
    state,
    stateExpiresAtIso: expires,
  }
}

export interface PlatformCustomTokenInput {
  accessToken: string
  webhookSecret?: string | null
}

/**
 * custom app token 录入（backend §96）：mock 以 token 形态校验模拟 shop 回读——
 * 空 token 明示、含 invalid 视为校验失败拒绝且不改状态；通过即 AUTHORIZED，
 * token/secret 不进入模型（永不回显），只落 authMethod/hasWebhookSecret。
 */
export function connectPlatformCustomTokenLocal(
  id: number,
  input: PlatformCustomTokenInput,
): PlatformConnection {
  const conn = requireConnection(id)
  if (conn.status === 'DISABLED') {
    throw new Error('已解绑连接不可再授权，须重新登记')
  }
  if (!platformRegistrationProfile(conn.platformCode).customTokenSupported) {
    throw new Error(`${PLATFORM_CODE_LABELS[conn.platformCode] ?? conn.platformCode} 不支持录入 token，请走 OAuth 授权`)
  }
  if (conn.platformCode === 'walmart' && !/^[^:\s]+:[^:\s]+$/.test(input.accessToken?.trim() ?? '')) {
    throw new Error('Walmart 卖家凭证格式须为 clientId:clientSecret')
  }
  if (!input.accessToken?.trim()) throw new Error('access token 不能为空')
  if (input.accessToken.trim().toLowerCase().includes('invalid')) {
    throw new Error('token 校验失败：shop 回读未通过，拒绝录入（token 不落库）')
  }
  conn.authMethod = 'CUSTOM_TOKEN'
  conn.hasWebhookSecret = Boolean(input.webhookSecret?.trim())
  conn.status = 'AUTHORIZED'
  conn.scopes = conn.scopes ?? 'read_orders,write_fulfillments,write_inventory'
  conn.tokenExpiresAtIso = null
  conn.refreshExpiresAtIso = null
  conn.authorizedAtIso = nowIso()
  conn.orderWatermarkIso =
    conn.orderWatermarkIso ?? new Date(Date.now() - 5 * 86400000).toISOString()
  conn.updatedAtIso = nowIso()
  return { ...conn }
}

export function disconnectPlatformConnectionLocal(id: number): PlatformConnection {
  const conn = requireConnection(id)
  conn.status = 'DISABLED'
  conn.hasWebhookSecret = false
  conn.scopes = null
  conn.tokenExpiresAtIso = null
  conn.refreshExpiresAtIso = null
  conn.updatedAtIso = nowIso()
  return { ...conn }
}

export function changePlatformSyncSettingsLocal(
  id: number,
  input: PlatformSyncSettingsInput,
): PlatformConnection {
  const conn = requireConnection(id)
  if (
    input.syncRatioPercent != null &&
    (input.syncRatioPercent < 0 || input.syncRatioPercent > 1000)
  ) {
    throw new Error('同步比例须在 0–1000% 之间')
  }
  if (input.inventorySyncEnabled != null) conn.inventorySyncEnabled = input.inventorySyncEnabled
  if (input.inventoryMode != null) conn.inventoryMode = input.inventoryMode
  if (input.syncRatioPercent != null) conn.syncRatioPercent = input.syncRatioPercent
  if (input.fixedQty != null) conn.fixedQty = input.fixedQty
  if (input.thresholdQty != null) conn.thresholdQty = input.thresholdQty
  if (input.thresholdAction != null) conn.thresholdAction = input.thresholdAction
  if (input.defaultChannelCode !== undefined) {
    conn.defaultChannelCode = input.defaultChannelCode?.trim() || null
  }
  conn.updatedAtIso = nowIso()
  return { ...conn }
}

export function listPlatformSkuMappingsLocal(connectionId: number): PlatformSkuMapping[] {
  requireConnection(connectionId)
  return mockState.skuMappings
    .filter((m) => m.platformConnectionId === connectionId)
    .map((m) => ({ ...m }))
}

export function upsertPlatformSkuMappingLocal(
  connectionId: number,
  input: PlatformSkuMappingInput,
): PlatformSkuMapping {
  requireConnection(connectionId)
  if (!input.platformSku?.trim()) throw new Error('平台 SKU 不能为空')
  const sku = input.platformSku.trim()
  const existing = mockState.skuMappings.find(
    (m) => m.platformConnectionId === connectionId && m.platformSku === sku,
  )
  if (existing) {
    existing.platformProductId = input.platformProductId?.trim() || null
    existing.platformVariantId = input.platformVariantId?.trim() || null
    existing.platformInventoryItemId = input.platformInventoryItemId?.trim() || null
    existing.productId = input.productId ?? null
    existing.systemSku = input.productId ? existing.systemSku : null
    existing.status = input.productId ? 'ACTIVE' : 'PENDING_REVIEW'
    return { ...existing }
  }
  const mapping: PlatformSkuMapping = {
    id: mockState.nextId++,
    platformConnectionId: connectionId,
    platformSku: sku,
    platformProductId: input.platformProductId?.trim() || null,
    platformVariantId: input.platformVariantId?.trim() || null,
    platformInventoryItemId: input.platformInventoryItemId?.trim() || null,
    productId: input.productId ?? null,
    systemSku: null,
    status: input.productId ? 'ACTIVE' : 'PENDING_REVIEW',
  }
  mockState.skuMappings = [...mockState.skuMappings, mapping]
  return { ...mapping }
}

export function listPlatformLocationMappingsLocal(connectionId: number): PlatformLocationMapping[] {
  requireConnection(connectionId)
  return mockState.locationMappings
    .filter((m) => m.platformConnectionId === connectionId)
    .map((m) => ({ ...m }))
}

export function upsertPlatformLocationMappingLocal(
  connectionId: number,
  input: PlatformLocationMappingInput,
): PlatformLocationMapping {
  requireConnection(connectionId)
  if (!input.platformLocationId?.trim() || !input.warehouseId) {
    throw new Error('平台位置标识与系统仓不能为空')
  }
  const locationId = input.platformLocationId.trim()
  const existing = mockState.locationMappings.find(
    (m) => m.platformConnectionId === connectionId && m.platformLocationId === locationId,
  )
  if (existing) {
    existing.platformLocationCode = input.platformLocationCode?.trim() || null
    existing.warehouseId = input.warehouseId
    existing.status = 'ACTIVE'
    return { ...existing }
  }
  const mapping: PlatformLocationMapping = {
    id: mockState.nextId++,
    platformConnectionId: connectionId,
    platformLocationId: locationId,
    platformLocationCode: input.platformLocationCode?.trim() || null,
    warehouseId: input.warehouseId,
    status: 'ACTIVE',
  }
  mockState.locationMappings = [...mockState.locationMappings, mapping]
  return { ...mapping }
}

function recordRun(
  conn: PlatformConnection,
  runType: PlatformSyncRunType,
  status: PlatformSyncRunStatus,
  errorMessage: string | null = null,
): PlatformSyncRun {
  const run: PlatformSyncRun = {
    id: mockState.nextId++,
    platformConnectionId: conn.id,
    runType,
    status,
    watermarkFromIso: conn.orderWatermarkIso,
    watermarkToIso: runType === 'ORDER_PULL' && status === 'SUCCEEDED' ? nowIso() : null,
    fetched: 0,
    accepted: 0,
    duplicates: 0,
    held: 0,
    rejected: 0,
    excluded: 0,
    errorMessage,
    startedAtIso: nowIso(),
    finishedAtIso: nowIso(),
  }
  if (run.watermarkToIso) conn.orderWatermarkIso = run.watermarkToIso
  if (runType === 'INVENTORY_PUSH' && status === 'SUCCEEDED') {
    conn.lastInventorySyncAtIso = nowIso()
  }
  mockState.syncRuns = [run, ...mockState.syncRuns]
  return { ...run }
}

function requireAuthorized(conn: PlatformConnection): void {
  if (conn.status !== 'AUTHORIZED') {
    throw new Error(`平台连接未授权（当前状态 ${conn.status}），请先完成授权`)
  }
}

export function pullPlatformOrdersLocal(id: number): PlatformSyncRun {
  const conn = requireConnection(id)
  requireAuthorized(conn)
  return recordRun(conn, 'ORDER_PULL', 'SUCCEEDED')
}

export function pushPlatformInventoryLocal(id: number): PlatformSyncRun {
  const conn = requireConnection(id)
  requireAuthorized(conn)
  if (!conn.inventorySyncEnabled) {
    return recordRun(conn, 'INVENTORY_PUSH', 'SKIPPED', '库存同步未启用')
  }
  return recordRun(conn, 'INVENTORY_PUSH', 'SUCCEEDED')
}

export function confirmPlatformShipmentLocal(
  id: number,
  input: PlatformConfirmShipmentInput,
): PlatformSyncRun {
  const conn = requireConnection(id)
  requireAuthorized(conn)
  if (!input.platformOrderId?.trim() || !input.trackingNo?.trim()) {
    throw new Error('平台订单号与跟踪号不能为空')
  }
  const run = recordRun(conn, 'FULFILLMENT_CONFIRM', 'SUCCEEDED')
  run.accepted = 1
  const stored = mockState.syncRuns.find((r) => r.id === run.id)
  if (stored) stored.accepted = 1
  return run
}

export function listPlatformSyncRunsLocal(connectionId: number): PlatformSyncRun[] {
  requireConnection(connectionId)
  return mockState.syncRuns
    .filter((r) => r.platformConnectionId === connectionId)
    .map((r) => ({ ...r }))
}

// ---------------------------------------------------------------------------
// 平台连接健康（backend §110，契约 OMP v1.0.43）：健康态只以本地令牌
// 到期事实派生（不臆造平台探活）；custom token 无 refresh 不过期恒
// HEALTHY_NO_EXPIRY 不误报；临期窗口 access 1 天 / refresh 7 天同后端
// 默认。巡检临期/过期落异常（mock 以标记集去重同后端 marker 口径）、
// 过期置 AUTH_EXPIRED 停新同步。
// ---------------------------------------------------------------------------

export type PlatformHealth =
  | 'HEALTHY'
  | 'HEALTHY_NO_EXPIRY'
  | 'TOKEN_EXPIRING_SOON'
  | 'TOKEN_EXPIRED'
  | 'REFRESH_EXPIRING_SOON'
  | 'REFRESH_EXPIRED'
  | 'PENDING_AUTHORIZATION'
  | 'AUTHORIZING'
  | 'AUTH_EXPIRED'
  | 'SUSPENDED'
  | 'DISABLED'

export const PLATFORM_HEALTH_LABELS: Record<PlatformHealth, string> = {
  HEALTHY: '健康',
  HEALTHY_NO_EXPIRY: '健康（无到期）',
  TOKEN_EXPIRING_SOON: '令牌临期',
  TOKEN_EXPIRED: '令牌已过期',
  REFRESH_EXPIRING_SOON: 'refresh 临期',
  REFRESH_EXPIRED: 'refresh 已过期',
  PENDING_AUTHORIZATION: '待授权',
  AUTHORIZING: '授权中',
  AUTH_EXPIRED: '授权过期',
  SUSPENDED: '已暂停',
  DISABLED: '已解绑',
}

export const PLATFORM_HEALTH_TAG_TYPES: Record<
  PlatformHealth,
  'success' | 'warning' | 'danger' | 'info'
> = {
  HEALTHY: 'success',
  HEALTHY_NO_EXPIRY: 'success',
  TOKEN_EXPIRING_SOON: 'warning',
  TOKEN_EXPIRED: 'danger',
  REFRESH_EXPIRING_SOON: 'warning',
  REFRESH_EXPIRED: 'danger',
  PENDING_AUTHORIZATION: 'info',
  AUTHORIZING: 'info',
  AUTH_EXPIRED: 'danger',
  SUSPENDED: 'warning',
  DISABLED: 'info',
}

export interface PlatformConnectionHealth {
  connectionId: number
  customerId: number
  platformCode: string
  shopCode: string
  status: PlatformConnectionStatus
  authMethod: PlatformAuthMethod
  health: PlatformHealth
  tokenExpiresAtIso: string | null
  refreshExpiresAtIso: string | null
  secondsToTokenExpiry: number | null
  secondsToRefreshExpiry: number | null
  action: string
}

export interface PlatformPatrolResult {
  scanned: number
  expiringSoon: number
  expired: number
  exceptionsRaised: number
  markedAuthExpired: number
}

const TOKEN_WARN_AHEAD_MS = 1 * 86400000
const REFRESH_WARN_AHEAD_MS = 7 * 86400000

function platformHealthAction(health: PlatformHealth): string {
  switch (health) {
    case 'HEALTHY':
    case 'HEALTHY_NO_EXPIRY':
      return '无'
    case 'TOKEN_EXPIRING_SOON':
      return '令牌临期，同步时将自动刷新；留意刷新失败异常'
    case 'REFRESH_EXPIRING_SOON':
      return 'refresh 令牌临期，尽快重新授权以免同步中断'
    case 'TOKEN_EXPIRED':
    case 'REFRESH_EXPIRED':
    case 'AUTH_EXPIRED':
      return '重新授权（或重新录入 token）后恢复同步'
    case 'PENDING_AUTHORIZATION':
      return '发起授权或录入 token'
    case 'AUTHORIZING':
      return '等待授权回调，超时请重新发起'
    case 'SUSPENDED':
      return '运营恢复同步'
    case 'DISABLED':
      return '已解绑，如需恢复重新登记'
  }
}

function classifyPlatformHealth(conn: PlatformConnection, nowMs: number): PlatformHealth {
  if (conn.status !== 'AUTHORIZED') return conn.status
  if (
    conn.authMethod === 'CUSTOM_TOKEN' ||
    (conn.tokenExpiresAtIso == null && conn.refreshExpiresAtIso == null)
  ) {
    return 'HEALTHY_NO_EXPIRY'
  }
  const tokenAt = conn.tokenExpiresAtIso ? Date.parse(conn.tokenExpiresAtIso) : null
  const refreshAt = conn.refreshExpiresAtIso ? Date.parse(conn.refreshExpiresAtIso) : null
  if (refreshAt != null && refreshAt <= nowMs) return 'REFRESH_EXPIRED'
  // mock 无 refresh 令牌存在性字段：refreshExpiresAtIso 有值即视为持有 refresh（同后端 cipher 非空口径）
  if (tokenAt != null && tokenAt <= nowMs && refreshAt == null) return 'TOKEN_EXPIRED'
  if (refreshAt != null && refreshAt < nowMs + REFRESH_WARN_AHEAD_MS) {
    return 'REFRESH_EXPIRING_SOON'
  }
  if (tokenAt != null && tokenAt < nowMs + TOKEN_WARN_AHEAD_MS) return 'TOKEN_EXPIRING_SOON'
  return 'HEALTHY'
}

function secondsToExpiry(iso: string | null, nowMs: number): number | null {
  return iso == null ? null : Math.floor((Date.parse(iso) - nowMs) / 1000)
}

export function listPlatformHealthLocal(now: Date = new Date()): PlatformConnectionHealth[] {
  const nowMs = now.getTime()
  return mockState.connections.map((conn) => {
    const health = classifyPlatformHealth(conn, nowMs)
    return {
      connectionId: conn.id,
      customerId: conn.customerId,
      platformCode: conn.platformCode,
      shopCode: conn.shopCode,
      status: conn.status,
      authMethod: conn.authMethod,
      health,
      tokenExpiresAtIso: conn.tokenExpiresAtIso,
      refreshExpiresAtIso: conn.refreshExpiresAtIso,
      secondsToTokenExpiry: secondsToExpiry(conn.tokenExpiresAtIso, nowMs),
      secondsToRefreshExpiry: secondsToExpiry(conn.refreshExpiresAtIso, nowMs),
      action: platformHealthAction(health),
    }
  })
}

/** 手动巡检（mock）：临期/过期落异常标记去重，过期置 AUTH_EXPIRED；计数同后端 PatrolResult */
export function patrolPlatformHealthLocal(now: Date = new Date()): PlatformPatrolResult {
  const nowMs = now.getTime()
  const result: PlatformPatrolResult = {
    scanned: 0,
    expiringSoon: 0,
    expired: 0,
    exceptionsRaised: 0,
    markedAuthExpired: 0,
  }
  for (const conn of mockState.connections) {
    result.scanned++
    const health = classifyPlatformHealth(conn, nowMs)
    if (health === 'TOKEN_EXPIRING_SOON' || health === 'REFRESH_EXPIRING_SOON') {
      result.expiringSoon++
      if (raiseHealthOnce(conn, health)) result.exceptionsRaised++
    } else if (health === 'TOKEN_EXPIRED' || health === 'REFRESH_EXPIRED') {
      result.expired++
      if (raiseHealthOnce(conn, health)) result.exceptionsRaised++
      conn.status = 'AUTH_EXPIRED'
      conn.updatedAtIso = nowIso()
      result.markedAuthExpired++
    }
  }
  return result
}

function raiseHealthOnce(conn: PlatformConnection, health: PlatformHealth): boolean {
  const marker = `[platform-health:${health}:${conn.id}]`
  if (mockState.healthExceptionMarkers.includes(marker)) return false
  mockState.healthExceptionMarkers.push(marker)
  return true
}

/** 到期倒计时文案（剩余秒数派生；null 无到期事实呈现 —） */
export function platformExpiryCountdownLabel(seconds: number | null): string {
  if (seconds == null) return '—'
  if (seconds <= 0) return '已过期'
  const days = Math.floor(seconds / 86400)
  const hours = Math.floor((seconds % 86400) / 3600)
  const minutes = Math.floor((seconds % 3600) / 60)
  if (days > 0) return `剩 ${days} 天 ${hours} 小时`
  if (hours > 0) return `剩 ${hours} 小时 ${minutes} 分`
  return `剩 ${Math.max(minutes, 1)} 分`
}
