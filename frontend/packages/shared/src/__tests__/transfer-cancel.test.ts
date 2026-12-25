import { describe, expect, it, vi } from 'vitest'
import { cancelWmsTransfer, getApiClient, listWmsTransfers } from '../index'

/**
 * 移库取消接线（backend §143 / 契约 WMS v1.0.30）：POST /{id}/cancel
 * 在途量全量退回源行、终态 CANCELLED；列表 status 扩 CANCELLED、
 * olderThanHours 在途滞留筛选走服务端查询。
 */
describe('移库取消与滞留筛选（backend §143）', () => {
  it('取消端点逐字路径；列表 CANCELLED/olderThanHours 查询', async () => {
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
      await cancelWmsTransfer(client, 55)
      await listWmsTransfers(client, 21, 'CANCELLED')
      await listWmsTransfers(client, 21, 'IN_TRANSIT', 24)
      await listWmsTransfers(client, 21, undefined, 0)
      expect(calls).toEqual([
        'POST /api/wms/inventory/transfers/55/cancel',
        'GET /api/wms/inventory/transfers?warehouseId=21&status=CANCELLED',
        'GET /api/wms/inventory/transfers?warehouseId=21&status=IN_TRANSIT&olderThanHours=24',
        'GET /api/wms/inventory/transfers?warehouseId=21&olderThanHours=0',
      ])
    } finally {
      vi.unstubAllGlobals()
    }
  })
})
