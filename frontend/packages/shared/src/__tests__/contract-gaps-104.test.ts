import { describe, expect, it, vi } from 'vitest'
import {
  getApiClient,
  getOmpRole,
  listOmpFreightTemplates,
  listOmpFuelRateTables,
  listOmpZoneSchemeRows,
  listOmpZoneSchemes,
  listOmsProductStockRows,
  updateOmpRole,
  zoneRowFromDto,
} from '../index'

/**
 * 契约缺口三面前端接线（backend §135，OMP v1.0.53 / OMS v1.0.38）：
 * 角色详情回读/更新、分区方案/模板/燃油表列表、逐产品全量库存行
 * 端点逐字路径与分区行 DTO 防御映射。
 */
function stubFetch(data: unknown, calls: Array<{ url: string; method: string; body?: string }>) {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      calls.push({ url, method: init?.method ?? 'GET', body: init?.body as string })
      return new Response(JSON.stringify({ code: '0', message: 'ok', data }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      })
    }),
  )
}

describe('契约缺口三面 real 端点', () => {
  it('角色详情/更新与运费三列表逐字路径', async () => {
    const calls: Array<{ url: string; method: string; body?: string }> = []
    stubFetch([], calls)
    try {
      const client = getApiClient()
      await getOmpRole(client, 3)
      await updateOmpRole(client, 3, { ompPermissions: ['OMP-1'], wmsPermissions: [] })
      await listOmpZoneSchemes(client)
      await listOmpZoneSchemeRows(client, 7)
      await listOmpFreightTemplates(client)
      await listOmpFuelRateTables(client)
      expect(calls.map((c) => `${c.method} ${c.url}`)).toEqual([
        'GET /api/omp/roles/3',
        'POST /api/omp/roles/3',
        'GET /api/omp/freight/zone-schemes',
        'GET /api/omp/freight/zone-schemes/7/rows',
        'GET /api/omp/freight/templates',
        'GET /api/omp/freight/fuel-rate-tables',
      ])
      expect(JSON.parse(calls[1].body ?? '{}')).toEqual({
        ompPermissions: ['OMP-1'],
        wmsPermissions: [],
      })
    } finally {
      vi.unstubAllGlobals()
    }
  })

  it('逐产品库存行 account 定界、warehouseId 可选下发', async () => {
    const calls: Array<{ url: string; method: string }> = []
    stubFetch([], calls)
    try {
      const client = getApiClient()
      await listOmsProductStockRows(client, 'devcust')
      await listOmsProductStockRows(client, 'devcust', 21)
      expect(calls.map((c) => c.url)).toEqual([
        '/api/oms/report/stock/products?account=devcust',
        '/api/oms/report/stock/products?account=devcust&warehouseId=21',
      ])
    } finally {
      vi.unstubAllGlobals()
    }
  })

  it('分区行 DTO 防御映射：三匹配方式与清单拆分', () => {
    expect(
      zoneRowFromDto(
        { id: 1, schemeId: 7, zoneCode: 'Z2', zipFrom: '90000', zipTo: '96199', matchType: 'RANGE', matchValues: null },
        'US',
      ),
    ).toEqual({ zone: 'Z2', country: 'US', zipFrom: '90000', zipTo: '96199', matchType: '区间' })
    expect(
      zoneRowFromDto(
        { id: 2, schemeId: 7, zoneCode: 'Z3', zipFrom: '902', zipTo: null, matchType: 'PREFIX', matchValues: null },
        'US',
      ).matchType,
    ).toBe('前缀')
    const list = zoneRowFromDto(
      { id: 3, schemeId: 7, zoneCode: 'Z4', zipFrom: null, zipTo: null, matchType: 'LIST', matchValues: '10001,10002' },
      'US',
    )
    expect(list.matchType).toBe('清单')
    expect(list.listValues).toEqual(['10001', '10002'])
  })
})
