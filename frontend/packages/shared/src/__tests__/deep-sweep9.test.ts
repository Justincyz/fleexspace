import { describe, expect, it, vi } from 'vitest'
import {
  createOmpWarehouse,
  getApiClient,
  listOmpWarehouseZones,
  listOmpZoneLocations,
  pageErrorText,
  updateOmpWarehouse,
  warehouseRecordFromDto,
} from '../index'

/**
 * 深挖九轮·前端：①错误呈现收口扩到 mock/服务层结果对象
 * {ok:false, code, message}（此前 pageErrorText 只认 Error 实例，
 * 44 处手写 `[code] message` 绕过收口，FORBIDDEN 不明示无权限）；
 * ②仓库页 real 接线端点（契约 OMP 既有 warehouses/zones/locations 面）。
 */
describe('pageErrorText 结果对象收口', () => {
  it('FORBIDDEN 结果对象明示无权限并保留错误码原文', () => {
    expect(pageErrorText({ ok: false, code: 'FORBIDDEN', message: '无此操作权限' })).toBe(
      '无权限：[FORBIDDEN] 无此操作权限',
    )
  })

  it('普通结果对象保留 [code] 前缀，status 403 同样明示', () => {
    expect(pageErrorText({ ok: false, code: 'VALIDATION_FAILED', message: '名称不能为空' })).toBe(
      '[VALIDATION_FAILED] 名称不能为空',
    )
    expect(pageErrorText({ status: 403, message: 'denied' })).toBe('无权限：denied')
  })

  it('NETWORK_ERROR 结果对象明示网络类别；无 code 只有 message 原样', () => {
    expect(pageErrorText({ code: 'NETWORK_ERROR', message: 'fetch failed' })).toBe(
      '网络连接失败：[NETWORK_ERROR] fetch failed',
    )
    expect(pageErrorText({ message: '纯文案' })).toBe('纯文案')
  })
})

describe('仓库 real 端点', () => {
  it('create/update/zones/locations 逐字路径与载荷', async () => {
    const calls: Array<{ url: string; init?: RequestInit }> = []
    const fetchMock = vi.fn(async (url: string, init?: RequestInit) => {
      calls.push({ url, init })
      return new Response(
        JSON.stringify({
          code: '0',
          message: 'ok',
          data: url.includes('/zones') || url.includes('/locations') ? [] : { id: 31 },
        }),
        { status: 200, headers: { 'Content-Type': 'application/json' } },
      )
    })
    vi.stubGlobal('fetch', fetchMock)
    try {
      const client = getApiClient()
      await createOmpWarehouse(client, {
        code: 'MUSEWH09',
        name: '九轮仓',
        currency: 'USD',
        timezone: 'America/New_York',
        address: 'NY',
      })
      await updateOmpWarehouse(client, 31, { name: '九轮仓改', enabled: false })
      await listOmpWarehouseZones(client, 31)
      await listOmpZoneLocations(client, 7)
    } finally {
      vi.unstubAllGlobals()
    }
    expect(calls.map((c) => `${c.init?.method ?? 'GET'} ${c.url}`)).toEqual([
      'POST /api/omp/warehouses',
      'PUT /api/omp/warehouses/31',
      'GET /api/omp/warehouses/31/zones',
      'GET /api/omp/zones/7/locations',
    ])
    expect(JSON.parse(String(calls[0].init?.body))).toEqual({
      code: 'MUSEWH09',
      name: '九轮仓',
      currency: 'USD',
      timezone: 'America/New_York',
      address: 'NY',
    })
    expect(JSON.parse(String(calls[1].init?.body))).toEqual({ name: '九轮仓改', enabled: false })
  })

  it('warehouseRecordFromDto 类型/时区/空地址防御映射', () => {
    expect(
      warehouseRecordFromDto({
        id: 31,
        code: 'MUSEWH09',
        name: '九轮仓',
        type: 'SELF_OPERATED',
        currency: 'EUR',
        timezone: 'Europe/Berlin',
        address: null,
        enabled: false,
      }),
    ).toEqual({
      id: 31,
      code: 'MUSEWH09',
      name: '九轮仓',
      type: '自营仓',
      currency: 'EUR',
      timeZone: 'Europe/Berlin',
      address: '',
      enabled: false,
    })
  })
})
