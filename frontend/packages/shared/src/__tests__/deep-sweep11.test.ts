import { describe, expect, it, vi } from 'vitest'
import {
  claimOmsClaim,
  createLocationLocal,
  createOmpWarehouseZone,
  createOmpZoneLocation,
  createZoneLocal,
  deleteLocationLocal,
  deleteOmpLocation,
  deleteOmpZone,
  deleteZoneLocal,
  getApiClient,
  listOmsClaims,
  MOCK_LOCATIONS,
  MOCK_ZONES,
} from '../index'

/**
 * 深挖十一轮·前端：①仓库库区/库位写面（契约 OMP 既有
 * POST/DELETE zones/locations 面此前未消费，页面只读回读）；
 * ②OMS 认领页 real 接线端点（此前纯 mock 假成功）；
 * ③mock 本地库区/库位写引擎同语义（重码拦截、系统对象保护）。
 */
describe('库区/库位写面 real 端点', () => {
  it('create/delete zone/location 逐字路径与载荷', async () => {
    const calls: Array<{ url: string; method: string; body?: string }> = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        calls.push({ url, method: init?.method ?? 'GET', body: init?.body as string })
        return new Response(JSON.stringify({ code: '0', message: 'ok', data: { id: 9 } }), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }),
    )
    try {
      const client = getApiClient()
      await createOmpWarehouseZone(client, 31, { code: 'AQ09', type: 'POSITIVE' })
      await createOmpZoneLocation(client, 7, { code: 'KW09', systemVirtual: false })
      await deleteOmpZone(client, 7)
      await deleteOmpLocation(client, 9)
      expect(calls.map((c) => `${c.method} ${c.url}`)).toEqual([
        'POST /api/omp/warehouses/31/zones',
        'POST /api/omp/zones/7/locations',
        'DELETE /api/omp/zones/7',
        'DELETE /api/omp/locations/9',
      ])
      expect(JSON.parse(calls[0].body ?? '{}')).toEqual({ code: 'AQ09', type: 'POSITIVE' })
      expect(JSON.parse(calls[1].body ?? '{}')).toEqual({ code: 'KW09', systemVirtual: false })
    } finally {
      vi.unstubAllGlobals()
    }
  })

  it('OMS 认领列表/认领逐字路径与查询参数', async () => {
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        calls.push(`${init?.method ?? 'GET'} ${url}`)
        return new Response(JSON.stringify({ code: '0', message: 'ok', data: [] }), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }),
    )
    try {
      const client = getApiClient()
      await listOmsClaims(client, 11)
      await claimOmsClaim(client, 5, 11, 'devcust')
      expect(calls).toEqual([
        'GET /api/oms/inbound-orders/claims?customerId=11',
        'POST /api/oms/inbound-orders/claims/5/claim?customerId=11&account=devcust',
      ])
    } finally {
      vi.unstubAllGlobals()
    }
  })
})

describe('mock 本地库区/库位写引擎', () => {
  it('新建落表、重码拦截、系统对象不可删、删除落表', () => {
    const zones = MOCK_ZONES.map((z) => ({ ...z }))
    const locations = MOCK_LOCATIONS.map((l) => ({ ...l }))
    const created = createZoneLocal(zones, 'MUSEZIYING', 'AQ11', '正品区')
    expect(created.ok).toBe(true)
    expect(zones.some((z) => z.code === 'AQ11')).toBe(true)
    expect(createZoneLocal(zones, 'MUSEZIYING', 'AQ11', '次品区').ok).toBe(false)
    expect(createZoneLocal(zones, 'MUSEZIYING', '  ', '正品区').ok).toBe(false)

    const loc = createLocationLocal(locations, 'MUSEZIYING', 'AQ11', 'KW11')
    expect(loc.ok).toBe(true)
    expect(createLocationLocal(locations, 'MUSEZIYING', 'AQ11', 'KW11').ok).toBe(false)

    const systemZone = zones.find((z) => z.system)
    expect(deleteZoneLocal(zones, systemZone?.id ?? '').ok).toBe(false)
    const systemLoc = locations.find((l) => l.system)
    expect(deleteLocationLocal(locations, systemLoc?.id ?? '').ok).toBe(false)

    expect(deleteLocationLocal(locations, loc.value?.id ?? '').ok).toBe(true)
    expect(locations.some((l) => l.code === 'KW11')).toBe(false)
    expect(deleteZoneLocal(zones, created.value?.id ?? '').ok).toBe(true)
    expect(zones.some((z) => z.code === 'AQ11')).toBe(false)
  })
})
