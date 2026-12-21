import { describe, expect, it, vi } from 'vitest'
import {
  createApiClient,
  createLocalPdaDeviceStore,
  disableOmpPdaDevice,
  enableOmpPdaDevice,
  encodeQrMatrix,
  issueOmpPdaBindToken,
  listOmpPdaDevices,
  listPdaDevicesLocal,
  qrFormatBits,
  type FetchFn,
} from '../index'

/**
 * OMP PDA 设备管理页前端接线（backend §128，契约 OMP v1.0.52）：
 * 签发一次性绑定令牌（明文仅回一次、24h 过期）/ 设备列表（仓库/启停
 * 筛选、分页、不回凭证哈希）/ 停用启用。mock 本地引擎同语义；
 * 二维码 byte 模式 EC-M 自写编码（无第三方依赖，令牌明文兜底呈现）。
 */

function okResponse(data: unknown): Response {
  return new Response(JSON.stringify({ code: '0', message: 'ok', data }), {
    status: 200,
    headers: { 'Content-Type': 'application/json' },
  })
}

const DEVICE_DTO = {
  id: 7001,
  warehouseId: 11,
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
}

describe('PDA 设备：mock 本地引擎同语义', () => {
  it('种子设备列表筛选/分页；停用启用落状态、未知 id 明示', () => {
    const store = createLocalPdaDeviceStore()
    const all = listPdaDevicesLocal(store, {}, 0, 50)
    expect(all.total).toBeGreaterThanOrEqual(3)
    expect(all.items[0]).not.toHaveProperty('credentialHash')

    const wh1 = listPdaDevicesLocal(store, { warehouseId: 1 }, 0, 50)
    expect(wh1.items.every((d) => d.warehouseId === 1)).toBe(true)
    const disabled = listPdaDevicesLocal(store, { enabled: false }, 0, 50)
    expect(disabled.items.every((d) => !d.enabled)).toBe(true)

    const target = all.items.find((d) => d.enabled)!
    const off = store.setEnabled(target.id, false)
    expect(off.enabled).toBe(false)
    expect(listPdaDevicesLocal(store, { enabled: false }, 0, 50).items.some((d) => d.id === target.id)).toBe(true)
    expect(store.setEnabled(target.id, true).enabled).toBe(true)
    expect(() => store.setEnabled(999999, false)).toThrow('设备不存在')
  })

  it('签发令牌明文一次形态（43 字符 base64url）+ 24h 过期；未知仓库明示', () => {
    const store = createLocalPdaDeviceStore()
    const before = Date.now()
    const result = store.issueBindToken(1)
    expect(result.warehouseId).toBe(1)
    expect(result.bindToken).toMatch(/^[A-Za-z0-9_-]{43}$/)
    const ttlMs = new Date(result.expiresAt).getTime() - before
    expect(ttlMs).toBeGreaterThan(23.9 * 3600_000)
    expect(ttlMs).toBeLessThan(24.1 * 3600_000)
    expect(store.issueBindToken(1).bindToken).not.toBe(result.bindToken)
    expect(() => store.issueBindToken(999999)).toThrow('仓库不存在')
  })
})

describe('PDA 设备：real 端点逐字', () => {
  it('签发/列表/停用/启用 URL 与载荷逐字，DTO 防御映射不带哈希', async () => {
    const calls: { url: string; init?: RequestInit }[] = []
    const fetchFn: FetchFn = vi.fn(async (url: string, init?: RequestInit) => {
      calls.push({ url, init })
      if (url.includes('/bind-tokens')) {
        return okResponse({ bindToken: 'tok-abc', warehouseId: 11, expiresAt: '2026-12-22T01:00:00Z' })
      }
      if (url.includes('/disable')) return okResponse({ ...DEVICE_DTO, enabled: false })
      if (url.includes('/enable')) return okResponse(DEVICE_DTO)
      return okResponse({ items: [DEVICE_DTO], total: 1, page: 0, size: 20 })
    }) as never
    const client = createApiClient({ tenantId: 1, fetchFn })

    const issued = await issueOmpPdaBindToken(client, 11)
    expect(issued).toEqual({ bindToken: 'tok-abc', warehouseId: 11, expiresAt: '2026-12-22T01:00:00Z' })
    expect(calls[0].url).toContain('/api/omp/pda/bind-tokens')
    expect(JSON.parse(String(calls[0].init?.body))).toEqual({ warehouseId: 11 })

    const page = await listOmpPdaDevices(client, { warehouseId: 11, enabled: true }, 0, 20)
    expect(page.total).toBe(1)
    expect(page.items[0].deviceSerial).toBe('UROVO-2026-001')
    expect(page.items[0]).not.toHaveProperty('credentialHash')
    expect(calls[1].url).toContain('/api/omp/pda/devices?')
    expect(calls[1].url).toContain('warehouseId=11')
    expect(calls[1].url).toContain('enabled=true')
    expect(calls[1].url).toContain('page=0')
    expect(calls[1].url).toContain('size=20')

    expect((await disableOmpPdaDevice(client, 7001)).enabled).toBe(false)
    expect(calls[2].url).toContain('/api/omp/pda/devices/7001/disable')
    expect((await enableOmpPdaDevice(client, 7001)).enabled).toBe(true)
    expect(calls[3].url).toContain('/api/omp/pda/devices/7001/enable')
  })
})

describe('二维码编码（byte 模式 EC-M）', () => {
  it('格式信息 BCH 已知向量：M/mask0 = 101010000010010', () => {
    expect(qrFormatBits(0).toString(2).padStart(15, '0')).toBe('101010000010010')
  })

  it('43 字符令牌落 V4（33×33），定位/时序/暗模块结构正确', () => {
    const matrix = encodeQrMatrix('A'.repeat(43))
    expect(matrix.length).toBe(33)
    expect(matrix.every((row) => row.length === 33)).toBe(true)
    // 左上定位图案外框与中心
    expect(matrix[0].slice(0, 7)).toEqual([true, true, true, true, true, true, true])
    expect(matrix[1][1]).toBe(false)
    expect(matrix[3][3]).toBe(true)
    expect(matrix[0][32]).toBe(true)
    expect(matrix[32][0]).toBe(true)
    // 时序图案交替
    expect(matrix[6][8]).toBe(true)
    expect(matrix[6][9]).toBe(false)
    expect(matrix[8][6]).toBe(true)
    // 暗模块 (4V+9, 8) = (25, 8)
    expect(matrix[25][8]).toBe(true)
  })

  it('短文本落 V1、超容量明示拒绝', () => {
    expect(encodeQrMatrix('HELLO').length).toBe(21)
    expect(() => encodeQrMatrix('A'.repeat(214))).toThrow('超出二维码容量')
  })
})
