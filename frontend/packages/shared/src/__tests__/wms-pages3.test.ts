import { describe, expect, it, vi } from 'vitest'
import {
  getApiClient,
  listWmsClaims,
  listWmsPutawayOrdersByWarehouse,
  listWmsWaves,
  putawayOrderFromDto,
  waveFromDto,
} from '../index'

function stubFetch(data: unknown, calls: Array<{ url: string; method: string }>) {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      calls.push({ url, method: init?.method ?? 'GET' })
      return new Response(JSON.stringify({ code: '0', message: 'ok', data }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      })
    }),
  )
}

describe('WMS 四页真列表接线 real 端点（backend §139 / WMS v1.0.28）', () => {
  it('波次/认领/上架真列表逐字路径与查询', async () => {
    const calls: Array<{ url: string; method: string }> = []
    stubFetch([], calls)
    try {
      const client = getApiClient()
      await listWmsWaves(client, 21)
      await listWmsWaves(client, 21, 'OPEN')
      await listWmsClaims(client, {
        warehouseId: 21,
        status: 'PENDING_CLAIM',
        keyword: 'TRK',
        page: 0,
        size: 50,
      })
      await listWmsPutawayOrdersByWarehouse(client, 21)
      await listWmsPutawayOrdersByWarehouse(client, 21, 'PENDING')
      expect(calls.map((c) => `${c.method} ${c.url}`)).toEqual([
        'GET /api/wms/waves?warehouseId=21',
        'GET /api/wms/waves?warehouseId=21&status=OPEN',
        'GET /api/wms/claims?warehouseId=21&status=PENDING_CLAIM&keyword=TRK&page=0&size=50',
        'GET /api/wms/putaway-orders?warehouseId=21',
        'GET /api/wms/putaway-orders?warehouseId=21&status=PENDING',
      ])
    } finally {
      vi.unstubAllGlobals()
    }
  })

  it('空波次 orderCount 如实 0、上架行回填入库单号与客户', () => {
    const empty = waveFromDto(
      {
        id: 63,
        docNo: 'WV-EMPTY',
        warehouseId: 21,
        type: 'MANUAL',
        ruleName: null,
        status: 'OPEN',
      },
      { warehouseCode: 'WH1', orderCodes: [], orderCount: 0 },
    )
    expect(empty).toMatchObject({
      id: 63,
      code: 'WV-EMPTY',
      orderCodes: [],
      orderCount: 0,
      picker: null,
    })
    const putaway = putawayOrderFromDto(
      {
        id: 51,
        docNo: 'PA1',
        inboundOrderId: 41,
        inboundBoxId: null,
        topup: false,
        status: 'PENDING',
      },
      { inboundOrderCode: 'IB1', warehouseCode: 'WH1', customerId: 11 },
    )
    expect(putaway).toMatchObject({ id: 51, inboundOrderCode: 'IB1', customerId: 11 })
  })
})
