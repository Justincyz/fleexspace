import { describe, expect, it, vi } from 'vitest'
import {
  fuelSegmentsFromRows,
  getApiClient,
  getOmpFreightTemplateBands,
  getOmpSurcharge,
  listOmpFuelRateRows,
  templateBandsFromDto,
  updateOmpSurcharge,
} from '../index'

/**
 * 剩余契约面前端接线（backend §136，OMP v1.0.54）：模板段表回读、
 * 燃油费率段回读、附加费按 id 回读/编辑端点逐字与 DTO 防御映射。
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

describe('剩余契约面 real 端点', () => {
  it('模板段表/燃油段/附加费回读编辑逐字路径', async () => {
    const calls: Array<{ url: string; method: string; body?: string }> = []
    stubFetch({}, calls)
    try {
      const client = getApiClient()
      await getOmpFreightTemplateBands(client, 9)
      await listOmpFuelRateRows(client, 1)
      await getOmpSurcharge(client, 42)
      await updateOmpSurcharge(client, 42, {
        freightId: 5,
        name: '住宅附加费',
        minBillingWeight: 40,
        windows: [{ fromDate: '2026-11-01', toDate: '2026-12-31' }],
        provinceRates: [{ province: 'CA', ratePct: 2.5 }],
      })
      expect(calls.map((c) => `${c.method} ${c.url}`)).toEqual([
        'GET /api/omp/freight/templates/9/bands',
        'GET /api/omp/freight/fuel-rate-tables/1/rows',
        'GET /api/omp/freight/surcharges/42',
        'POST /api/omp/freight/surcharges/42',
      ])
      expect(JSON.parse(calls[3].body ?? '{}')).toEqual({
        freightId: 5,
        name: '住宅附加费',
        minBillingWeight: 40,
        windows: [{ fromDate: '2026-11-01', toDate: '2026-12-31' }],
        provinceRates: [{ province: 'CA', ratePct: 2.5 }],
      })
    } finally {
      vi.unstubAllGlobals()
    }
  })

  it('段表 DTO 按分区聚合展开排序、燃油行映射费率段', () => {
    expect(
      templateBandsFromDto({
        Z3: [
          {
            id: 3,
            ownerType: 'TEMPLATE',
            ownerId: 9,
            zoneCode: 'Z3',
            endWeight: '1',
            price: '7.5',
          },
        ],
        Z2: [
          { id: 2, ownerType: 'TEMPLATE', ownerId: 9, zoneCode: 'Z2', endWeight: 1, price: 5.9455 },
          {
            id: 1,
            ownerType: 'TEMPLATE',
            ownerId: 9,
            zoneCode: 'Z2',
            endWeight: 0.5,
            price: 4.1745,
          },
        ],
      }),
    ).toEqual([
      { zone: 'Z2', endWeight: 0.5, price: 4.1745 },
      { zone: 'Z2', endWeight: 1, price: 5.9455 },
      { zone: 'Z3', endWeight: 1, price: 7.5 },
    ])
    // 防御：非对象/空集不冒充演示段
    expect(templateBandsFromDto([] as never)).toEqual([])
    expect(
      fuelSegmentsFromRows([
        { id: 2, tableId: 1, periodFrom: '2026-12-01', periodTo: '2026-12-31', ratePct: '36.25' },
        { id: 1, tableId: 1, periodFrom: '2026-11-01', periodTo: '2026-11-30', ratePct: 35 },
      ]),
    ).toEqual([
      { from: '2026-11-01', to: '2026-11-30', rate: 35 },
      { from: '2026-12-01', to: '2026-12-31', rate: 36.25 },
    ])
  })
})
