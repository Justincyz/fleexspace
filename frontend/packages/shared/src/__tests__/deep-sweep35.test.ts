import { describe, expect, it, vi } from 'vitest'
import {
  getApiClient,
  getOmpGlobalOrder,
  globalOrderRowFromDto,
  globalOrderStatusLabel,
  listOmpGlobalOrders,
  listWmsReturnLocationCandidates,
  processWmsReturnGoodLines,
  returnRecordFromDto,
} from '../index'

/**
 * 深挖三十五轮·shared（§126 接续 + backend §155）：全局订单四页签
 * （OMP v1.0.60）与退件逐行选位（WMS v1.0.32）端点逐字路径/载荷、
 * DTO 映射与状态标签。先红后绿。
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

describe('deep-sweep35 全局订单/退件选位端点', () => {
  it('全局订单列表/详情逐字路径与筛选参数', async () => {
    const calls: Array<{ url: string; method: string; body?: string }> = []
    stubFetch({ items: [], total: 0, page: 0, size: 10 }, calls)
    try {
      const client = getApiClient()
      await listOmpGlobalOrders(client, {
        kind: 'OUTBOUND',
        status: 'WAREHOUSE_PROCESSING',
        customerId: 11,
        warehouseId: 22,
        keyword: 'OB1',
        page: 0,
        size: 10,
      })
      await getOmpGlobalOrder(client, 'RETURNS', 77)
    } finally {
      vi.unstubAllGlobals()
    }
    expect(calls[0].url).toContain('/api/omp/global-orders?')
    expect(calls[0].url).toContain('kind=OUTBOUND')
    expect(calls[0].url).toContain('status=WAREHOUSE_PROCESSING')
    expect(calls[0].url).toContain('customerId=11')
    expect(calls[0].url).toContain('warehouseId=22')
    expect(calls[0].url).toContain('keyword=OB1')
    expect(calls[1].url).toContain('/api/omp/global-orders/RETURNS/77')
  })

  it('全局订单 DTO 映射：双状态/跟踪号/选仓留痕/代码回填缺失不伪造', () => {
    const row = globalOrderRowFromDto({
      kind: 'OUTBOUND',
      id: 5,
      docNo: 'OB5',
      customerId: 11,
      customerCode: '5PAE001',
      warehouseId: 22,
      warehouseCode: null,
      status: 'WAREHOUSE_PROCESSING',
      secondaryStatus: 'PICKING',
      trackingNo: null,
      routingCarrier: 'USPS',
      routingZone: 3,
      routingTrace: 'zone 更小',
      createdAt: '2026-12-26T00:00:00Z',
      updatedAt: '2026-12-26T01:00:00Z',
    })
    expect(row.id).toBe(5)
    expect(row.code).toBe('OB5')
    expect(row.customerCode).toBe('5PAE001')
    expect(row.warehouseCode).toBe('22')
    expect(row.statusLabel).toBe('仓库处理中')
    expect(row.secondaryStatusLabel).toBe('拣货中')
    expect(row.routingCarrier).toBe('USPS')
    expect(row.routingZone).toBe(3)
    expect(globalOrderStatusLabel('ARRIVAL', 'PENDING_REVIEW')).toBe('待审核')
    expect(globalOrderStatusLabel('STOCKING', 'PARTIALLY_RECEIVED')).toBe('部分收货')
    expect(globalOrderStatusLabel('RETURNS', 'COUNTED')).toBe('已清点')
    expect(globalOrderStatusLabel('ARRIVAL', 'UNKNOWN_X')).toBe('UNKNOWN_X')
  })

  it('退件逐行候选/批量上架逐字路径与载荷', async () => {
    const calls: Array<{ url: string; method: string; body?: string }> = []
    stubFetch(
      {
        returnOrderId: 9,
        lineId: 3,
        part: 'GOOD',
        countedQty: 2,
        processed: false,
        warehouseId: 22,
        candidates: [],
      },
      calls,
    )
    try {
      const client = getApiClient()
      const res = await listWmsReturnLocationCandidates(client, 9, 3, 'GOOD')
      expect(res.candidates).toEqual([])
      await processWmsReturnGoodLines(client, 9, [
        { lineId: 3, locationId: 101 },
        { lineId: 4, locationId: 102 },
      ])
    } finally {
      vi.unstubAllGlobals()
    }
    expect(calls[0].url).toContain('/api/wms/return-orders/9/lines/3/location-candidates')
    expect(calls[0].url).toContain('part=GOOD')
    expect(calls[1].url).toContain('/api/wms/return-orders/9/process-good-lines')
    expect(calls[1].method).toBe('POST')
    expect(JSON.parse(calls[1].body ?? '{}')).toEqual({
      lines: [
        { lineId: 3, locationId: 101 },
        { lineId: 4, locationId: 102 },
      ],
    })
  })

  it('退件 DTO 映射带正品已处置标记（逐行选位只列未处置正品行）', () => {
    const rec = returnRecordFromDto(
      {
        id: 9,
        docNo: 'RT9',
        trackingNo: 'T9',
        customerId: 11,
        warehouseId: 22,
        status: 'COUNTED',
        arrivalStatus: 'ARRIVED',
      },
      [
        {
          id: 3,
          productId: 1,
          forecastQty: 2,
          countedGoodQty: 2,
          countedDefectiveQty: 0,
          goodProcessed: true,
          defectiveProcessed: false,
        },
        {
          id: 4,
          productId: 2,
          forecastQty: 1,
          countedGoodQty: 1,
          countedDefectiveQty: 0,
          goodProcessed: false,
          defectiveProcessed: false,
        },
      ],
    )
    expect(rec.lines[0].goodProcessed).toBe(true)
    expect(rec.lines[1].goodProcessed).toBe(false)
  })
})
