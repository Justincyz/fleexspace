/**
 * OMP PDA 设备管理（backend §128，契约 OMP v1.0.52）：绑定令牌签发
 * （明文仅回一次供生成二维码、24h 一次性、库内只存哈希）、设备列表
 * （仓库/启停筛选、分页、永不回凭证哈希）、停用/启用（停用即全扫码
 * 端点 403）。mock 本地引擎同语义；设备删除不做（停用代删除）。
 * 深挖三十八轮（backend §158，契约 OMP v1.0.63）：绑定令牌列表/撤销
 * （默认 ACTIVE、status 回查、只下发元数据不回显明文/哈希、撤销即
 * 失效/已撤销幂等/已消费已过期明示拒绝）；权限节点 OMP-7.12
 * PDA设备管理（二级+6 按钮，角色树勾选呈现见 masterdata）。
 */

export interface PdaDeviceRecord {
  id: number
  warehouseId: number
  deviceSerial: string
  vendor: string | null
  model: string | null
  appVersion: string | null
  enabled: boolean
  lastHeartbeatAt: string | null
  batteryPercent: number | null
  pendingSyncCount: number | null
  createdAt: string | null
  updatedAt: string | null
}

export interface PdaDevicePage {
  items: PdaDeviceRecord[]
  total: number
  page: number
  size: number
}

export interface PdaBindTokenResult {
  /** 明文仅此一次回显（生成二维码），关闭弹窗后不可再查 */
  bindToken: string
  warehouseId: number
  expiresAt: string
}

export interface PdaDeviceFilter {
  warehouseId?: number
  enabled?: boolean
}

/** 绑定令牌派生状态（backend §158：消费 > 撤销 > 未过期 ACTIVE > EXPIRED） */
export type PdaBindTokenStatus = 'ACTIVE' | 'CONSUMED' | 'REVOKED' | 'EXPIRED'

/** 绑定令牌元数据（列表/撤销回读；永不含明文/哈希） */
export interface PdaBindTokenMeta {
  id: number
  warehouseId: number
  status: PdaBindTokenStatus
  expiresAt: string
  consumedAt: string | null
  consumedDeviceId: number | null
  revokedAt: string | null
  revokedBy: string | null
  issuedBy: string | null
  createdAt: string | null
}

export interface PdaBindTokenPage {
  items: PdaBindTokenMeta[]
  total: number
  page: number
  size: number
}

export interface PdaBindTokenFilter {
  warehouseId?: number
  status?: PdaBindTokenStatus
}

/** 绑定令牌过期件清理结果（与后端 BindTokenCleanupResult 逐字对齐） */
export interface PdaBindTokenCleanupResult {
  dryRun: boolean
  retentionDays: number
  candidates: number
  deleted: number
}

/** 清理保留天数校验（backend §161：0~36500 整数，0=终态即清，默认 30） */
export function assertPdaBindTokenRetentionDays(retentionDays: number): void {
  if (!Number.isInteger(retentionDays) || retentionDays < 0 || retentionDays > 36500) {
    throw new Error('绑定令牌清理保留天数须为 0~36500 的整数')
  }
}

export function pdaBindTokenStatusLabel(status: string): string {
  if (status === 'ACTIVE') return '有效'
  if (status === 'CONSUMED') return '已消费'
  if (status === 'REVOKED') return '已撤销'
  if (status === 'EXPIRED') return '已过期'
  return status
}

/**
 * mock 仓库目录（深挖三十轮：id 显式带在种子仓记录上，不再靠
 * MOCK_WAREHOUSES 对象顺序 i+1 硬编码——目录增删/重排不串仓）。
 * code/name 与 mock.ts MOCK_WAREHOUSES 三仓同源（pda 不 import
 * mock 避 api→pda→mock→api 环，改名须两处同步）。
 */
export interface MockPdaWarehouse {
  id: number
  code: string
  name: string
}

export const MOCK_PDA_WAREHOUSES: MockPdaWarehouse[] = [
  { id: 1, code: 'MUSEZIYING', name: 'MUSETEST自营仓' },
  { id: 2, code: 'MUSEDAILI', name: 'MUSETEST代理仓' },
  { id: 3, code: 'MUSEEU01', name: 'MUSETEST欧洲仓' },
]

/** 兼容别名：由种子仓记录派生，不再手写顺序数组 */
export const MOCK_PDA_WAREHOUSE_IDS = MOCK_PDA_WAREHOUSES.map((w) => w.id)

const MOCK_PDA_DEVICES: PdaDeviceRecord[] = [
  {
    id: 7001,
    warehouseId: 1,
    deviceSerial: 'UROVO-2026-001',
    vendor: 'UROVO',
    model: 'DT50',
    appVersion: '1.0.0',
    enabled: true,
    lastHeartbeatAt: '2026-12-21T01:00:00Z',
    batteryPercent: 86,
    pendingSyncCount: 0,
    createdAt: '2026-12-20T10:00:00Z',
    updatedAt: '2026-12-21T01:00:00Z',
  },
  {
    id: 7002,
    warehouseId: 1,
    deviceSerial: 'NEWLAND-2026-002',
    vendor: 'NEWLAND',
    model: 'N7',
    appVersion: '1.0.0',
    enabled: true,
    lastHeartbeatAt: '2026-12-21T00:30:00Z',
    batteryPercent: 54,
    pendingSyncCount: 3,
    createdAt: '2026-12-20T10:05:00Z',
    updatedAt: '2026-12-21T00:30:00Z',
  },
  {
    id: 7003,
    warehouseId: 3,
    deviceSerial: 'ZEBRA-2026-003',
    vendor: 'ZEBRA',
    model: 'TC21',
    appVersion: '0.9.0',
    enabled: false,
    lastHeartbeatAt: null,
    batteryPercent: null,
    pendingSyncCount: null,
    createdAt: '2026-12-19T09:00:00Z',
    updatedAt: '2026-12-20T09:00:00Z',
  },
]

/** 签发令牌登记（深挖三十轮）：只存哈希+仓库+过期+已用，明文永不入表 */
export interface PdaBindTokenRecord {
  id: number
  tokenHash: string
  warehouseId: number
  expiresAt: string
  usedAt: string | null
  consumedDeviceId: number | null
  revokedAt: string | null
  revokedBy: string | null
  issuedBy: string | null
  createdAt: string
}

export interface LocalPdaDeviceStore {
  devices: PdaDeviceRecord[]
  bindTokens: PdaBindTokenRecord[]
  issueBindToken(warehouseId: number): PdaBindTokenResult
  /** 一次性消费（设备绑定时）：查无/已用/过期分别明示拦截，成功落 usedAt */
  consumeBindToken(bindToken: string): { warehouseId: number }
  setEnabled(id: number, enabled: boolean): PdaDeviceRecord
}

/**
 * mock 令牌哈希（cyrb53 双路，非密码学——仅保证登记表不存明文；
 * real 服务端库内哈希口径不受影响）。
 */
function hashBindToken(bindToken: string): string {
  let h1 = 0xdeadbeef
  let h2 = 0x41c6ce57
  for (let i = 0; i < bindToken.length; i += 1) {
    const ch = bindToken.charCodeAt(i)
    h1 = Math.imul(h1 ^ ch, 2654435761)
    h2 = Math.imul(h2 ^ ch, 1597334677)
  }
  h1 = Math.imul(h1 ^ (h1 >>> 16), 2246822507) ^ Math.imul(h2 ^ (h2 >>> 13), 3266489909)
  h2 = Math.imul(h2 ^ (h2 >>> 16), 2246822507) ^ Math.imul(h1 ^ (h1 >>> 13), 3266489909)
  return `${(h2 >>> 0).toString(16).padStart(8, '0')}${(h1 >>> 0).toString(16).padStart(8, '0')}`
}

/** mock 本地引擎：签发 43 字符 base64url 明文（同后端 32 字节形态）+ 24h 过期 */
export function createLocalPdaDeviceStore(): LocalPdaDeviceStore {
  const devices = structuredClone(MOCK_PDA_DEVICES)
  // mock 种子令牌（深挖三十八轮）：只存哈希占位+元数据，明文永不入表；
  // 一有效一已撤销供列表/状态过滤演示，过期回查由派生状态呈现
  const bindTokens: PdaBindTokenRecord[] = [
    {
      id: 8001,
      tokenHash: 'mock-seed-hash-8001',
      warehouseId: 1,
      expiresAt: new Date(Date.now() + 12 * 3600_000).toISOString(),
      usedAt: null,
      consumedDeviceId: null,
      revokedAt: null,
      revokedBy: null,
      issuedBy: 'ops01',
      createdAt: new Date(Date.now() - 12 * 3600_000).toISOString(),
    },
    {
      id: 8002,
      tokenHash: 'mock-seed-hash-8002',
      warehouseId: 3,
      expiresAt: new Date(Date.now() + 6 * 3600_000).toISOString(),
      usedAt: null,
      consumedDeviceId: null,
      revokedAt: new Date(Date.now() - 3600_000).toISOString(),
      revokedBy: 'ops01',
      issuedBy: 'ops01',
      createdAt: new Date(Date.now() - 18 * 3600_000).toISOString(),
    },
  ]
  let tokenSeq = 8002
  return {
    devices,
    bindTokens,
    issueBindToken(warehouseId) {
      if (!MOCK_PDA_WAREHOUSE_IDS.includes(warehouseId)) {
        throw new Error(`仓库不存在: ${warehouseId}`)
      }
      const bytes = new Uint8Array(32)
      crypto.getRandomValues(bytes)
      const bindToken = btoa(String.fromCharCode(...bytes))
        .replace(/\+/g, '-')
        .replace(/\//g, '_')
        .replace(/=+$/, '')
      const expiresAt = new Date(Date.now() + 24 * 3600_000).toISOString()
      bindTokens.push({
        id: ++tokenSeq,
        tokenHash: hashBindToken(bindToken),
        warehouseId,
        expiresAt,
        usedAt: null,
        consumedDeviceId: null,
        revokedAt: null,
        revokedBy: null,
        issuedBy: 'ops01',
        createdAt: new Date().toISOString(),
      })
      return { bindToken, warehouseId, expiresAt }
    },
    consumeBindToken(bindToken) {
      const record = bindTokens.find((t) => t.tokenHash === hashBindToken(bindToken))
      if (!record) throw new Error('绑定令牌不存在')
      if (record.revokedAt) throw new Error('绑定令牌已撤销')
      if (record.usedAt) throw new Error('绑定令牌已使用')
      if (Date.parse(record.expiresAt) <= Date.now()) throw new Error('绑定令牌已过期')
      record.usedAt = new Date().toISOString()
      return { warehouseId: record.warehouseId }
    },
    setEnabled(id, enabled) {
      const device = devices.find((d) => d.id === id)
      if (!device) throw new Error(`设备不存在: ${id}`)
      device.enabled = enabled
      device.updatedAt = new Date().toISOString()
      return device
    },
  }
}

/** mock 列表：筛选 + 分页（page 0 起、size 1~200 钳制、id 降序，同后端） */
export function listPdaDevicesLocal(
  store: LocalPdaDeviceStore,
  filter: PdaDeviceFilter,
  page: number,
  size: number,
): PdaDevicePage {
  const p = Math.max(page, 0)
  const s = Math.min(Math.max(size, 1), 200)
  const filtered = store.devices
    .filter((d) => filter.warehouseId === undefined || d.warehouseId === filter.warehouseId)
    .filter((d) => filter.enabled === undefined || d.enabled === filter.enabled)
    .sort((a, b) => b.id - a.id)
  return { items: filtered.slice(p * s, p * s + s), total: filtered.length, page: p, size: s }
}

function bindTokenMeta(record: PdaBindTokenRecord, now: number): PdaBindTokenMeta {
  const status: PdaBindTokenStatus = record.usedAt
    ? 'CONSUMED'
    : record.revokedAt
      ? 'REVOKED'
      : Date.parse(record.expiresAt) > now
        ? 'ACTIVE'
        : 'EXPIRED'
  return {
    id: record.id,
    warehouseId: record.warehouseId,
    status,
    expiresAt: record.expiresAt,
    consumedAt: record.usedAt,
    consumedDeviceId: record.consumedDeviceId,
    revokedAt: record.revokedAt,
    revokedBy: record.revokedBy,
    issuedBy: record.issuedBy,
    createdAt: record.createdAt,
  }
}

/**
 * mock 绑定令牌列表（深挖三十八轮，同后端）：默认只列 ACTIVE，
 * status 可回查 CONSUMED/REVOKED/EXPIRED，warehouseId 可选，
 * 分页 page 0 起 size 1~200 钳制、id 降序；只回元数据。
 */
export function listBindTokensLocal(
  store: LocalPdaDeviceStore,
  filter: PdaBindTokenFilter,
  page: number,
  size: number,
): PdaBindTokenPage {
  const p = Math.max(page, 0)
  const s = Math.min(Math.max(size, 1), 200)
  const now = Date.now()
  const wanted = filter.status ?? 'ACTIVE'
  const filtered = store.bindTokens
    .map((t) => bindTokenMeta(t, now))
    .filter((t) => filter.warehouseId === undefined || t.warehouseId === filter.warehouseId)
    .filter((t) => t.status === wanted)
    .sort((a, b) => b.id - a.id)
  return { items: filtered.slice(p * s, p * s + s), total: filtered.length, page: p, size: s }
}

/**
 * mock 撤销绑定令牌（同后端）：撤销即失效、已撤销幂等回 REVOKED、
 * 已消费/已过期明示拒绝、不存在明示。
 */
export function revokeBindTokenLocal(
  store: LocalPdaDeviceStore,
  id: number,
  operator: string,
): PdaBindTokenMeta {
  const record = store.bindTokens.find((t) => t.id === id)
  if (!record) throw new Error(`绑定令牌不存在: ${id}`)
  if (record.usedAt) throw new Error('绑定令牌已消费，不可撤销')
  if (!record.revokedAt) {
    if (Date.parse(record.expiresAt) <= Date.now()) throw new Error('绑定令牌已过期，不可撤销')
    record.revokedAt = new Date().toISOString()
    record.revokedBy = operator
  }
  return bindTokenMeta(record, Date.now())
}

/**
 * mock 绑定令牌过期件清理（深挖四十一轮，同后端 §161）：只删终态
 * （已消费/已撤销/已过期）且终态时刻严格早于保留期 cutoff 者，
 * 活跃令牌永不删；dryRun 只报候选不删。
 */
export function cleanupBindTokensLocal(
  store: LocalPdaDeviceStore,
  retentionDays: number,
  dryRun: boolean,
  nowMs: number = Date.now(),
): PdaBindTokenCleanupResult {
  assertPdaBindTokenRetentionDays(retentionDays)
  const cutoff = nowMs - retentionDays * 86_400_000
  const isCandidate = (t: PdaBindTokenRecord) =>
    (t.usedAt !== null && Date.parse(t.usedAt) < cutoff) ||
    (t.revokedAt !== null && Date.parse(t.revokedAt) < cutoff) ||
    (t.usedAt === null && t.revokedAt === null && Date.parse(t.expiresAt) < cutoff)
  const candidates = store.bindTokens.filter(isCandidate)
  if (!dryRun) {
    const ids = new Set(candidates.map((t) => t.id))
    for (let i = store.bindTokens.length - 1; i >= 0; i -= 1) {
      if (ids.has(store.bindTokens[i].id)) store.bindTokens.splice(i, 1)
    }
  }
  return {
    dryRun,
    retentionDays,
    candidates: candidates.length,
    deleted: dryRun ? 0 : candidates.length,
  }
}

/**
 * mock PDA 设备仓单例（深挖三十轮，仿 §119 凭证仓范式）：停用/启用
 * 与签发登记离页再进不回种子。OMP 单端消费；三端独立 SPA，单例
 * 跨不了端（mock 限制，real 口径不受影响）。reset 供测试隔离。
 */
let sharedPdaDeviceStore: LocalPdaDeviceStore | null = null

export function sharedLocalPdaDeviceStore(): LocalPdaDeviceStore {
  sharedPdaDeviceStore ??= createLocalPdaDeviceStore()
  return sharedPdaDeviceStore
}

export function resetSharedLocalPdaDeviceStore(): void {
  sharedPdaDeviceStore = null
}
