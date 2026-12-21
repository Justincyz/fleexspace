/**
 * OMP PDA 设备管理（backend §128，契约 OMP v1.0.52）：绑定令牌签发
 * （明文仅回一次供生成二维码、24h 一次性、库内只存哈希）、设备列表
 * （仓库/启停筛选、分页、永不回凭证哈希）、停用/启用（停用即全扫码
 * 端点 403）。mock 本地引擎同语义；设备删除不做（停用代删除）。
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

/** mock 仓库目录（id 与 MOCK_WAREHOUSES 顺序对应：1 自营 / 2 代理 / 3 欧洲） */
export const MOCK_PDA_WAREHOUSE_IDS = [1, 2, 3]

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

export interface LocalPdaDeviceStore {
  devices: PdaDeviceRecord[]
  issueBindToken(warehouseId: number): PdaBindTokenResult
  setEnabled(id: number, enabled: boolean): PdaDeviceRecord
}

/** mock 本地引擎：签发 43 字符 base64url 明文（同后端 32 字节形态）+ 24h 过期 */
export function createLocalPdaDeviceStore(): LocalPdaDeviceStore {
  const devices = structuredClone(MOCK_PDA_DEVICES)
  return {
    devices,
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
      return {
        bindToken,
        warehouseId,
        expiresAt: new Date(Date.now() + 24 * 3600_000).toISOString(),
      }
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
