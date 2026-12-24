import { describe, expect, it, vi } from 'vitest'
import { getApiClient, interceptionFromDto, listWmsTransfers } from '../index'

/**
 * 移库列表 + 截单 CANCELLED（backend §142 / 契约 WMS v1.0.29）：
 * GET /api/wms/inventory/transfers?warehouseId=&status= 按仓列表找回在途单；
 * 截单单新终态 CANCELLED 映射不得回落 REQUESTED（否则已收口单重入队列）。
 */
describe('移库列表与截单 CANCELLED（backend §142）', () => {
  it('移库列表逐字路径与 status 查询', async () => {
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
      await listWmsTransfers(client, 21)
      await listWmsTransfers(client, 21, 'IN_TRANSIT')
      expect(calls).toEqual([
        'GET /api/wms/inventory/transfers?warehouseId=21',
        'GET /api/wms/inventory/transfers?warehouseId=21&status=IN_TRANSIT',
      ])
    } finally {
      vi.unstubAllGlobals()
    }
  })

  it('截单 CANCELLED 终态如实映射、不回落 REQUESTED', () => {
    const rec = interceptionFromDto(
      {
        id: 91,
        docNo: 'ICPT-CXL',
        outboundOrderId: 71,
        customerId: 11,
        warehouseId: 21,
        stage: 'IN_WAVE',
        status: 'CANCELLED',
        completionMode: null,
        rejectReason: null,
        returnToStockDocNo: null,
        createdAt: '2026-12-23T10:00:00',
      } as never,
      { warehouseCode: 'DEVWH01' },
    )
    expect(rec.status).toBe('CANCELLED')
  })
})
