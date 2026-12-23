import { describe, expect, it, vi } from 'vitest'
import {
  completeWmsPutawayLine,
  confirmWmsInterception,
  createWmsClaim,
  getApiClient,
  getWmsReturnToStock,
  interceptionFromDto,
  listWmsInterceptionQueue,
  listWmsPendingNewProducts,
  listWmsPutawayLines,
  listWmsPutawayOrders,
  maintainWmsNewProduct,
  newProductFromDto,
  putawayLineFromDto,
  putawayOrderFromDto,
  quickCompleteWmsOutbound,
  rejectWmsInterception,
  returnToStockFromDto,
  scanWmsArrival,
} from '../index'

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

describe('WMS 工作站页接线一 real 端点', () => {
  it('到仓/上架/新品/截单/快捷出库逐字路径与载荷', async () => {
    const calls: Array<{ url: string; method: string; body?: string }> = []
    stubFetch({}, calls)
    try {
      const client = getApiClient()
      await scanWmsArrival(client, 21, 'TRK 1')
      await createWmsClaim(client, {
        warehouseId: 21,
        trackingNo: 'TRK1',
        operationType: 'UNPACK_COUNT',
        customerId: 11,
        stagingLocationId: 31,
        remark: '无预报',
        imageUrls: [],
      })
      await listWmsPutawayOrders(client, 41)
      await listWmsPutawayLines(client, 51)
      await completeWmsPutawayLine(client, 51, { lineId: 61, locationId: 31, qty: 2 })
      await listWmsPendingNewProducts(client, 21)
      await maintainWmsNewProduct(client, 71, {
        lengthCm: 10,
        widthCm: 8,
        heightCm: 5,
        weightKg: 0.5,
      })
      await listWmsInterceptionQueue(client, 21)
      await confirmWmsInterception(client, 81)
      await rejectWmsInterception(client, 82, '客户改主意')
      await getWmsReturnToStock(client, 81)
      await quickCompleteWmsOutbound(client, 91)
      expect(calls.map((c) => `${c.method} ${c.url}`)).toEqual([
        'POST /api/wms/arrival-scans?warehouseId=21&barcode=TRK+1',
        'POST /api/wms/claims',
        'GET /api/wms/inbound-orders/41/putaway-orders',
        'GET /api/wms/putaway-orders/51/lines',
        'POST /api/wms/putaway-orders/51/complete-line',
        'GET /api/wms/new-products/pending?warehouseId=21',
        'POST /api/wms/new-products/71/maintain',
        'GET /api/wms/interceptions/queue?warehouseId=21',
        'POST /api/wms/interceptions/81/confirm',
        'POST /api/wms/interceptions/82/reject?rejectReason=%E5%AE%A2%E6%88%B7%E6%94%B9%E4%B8%BB%E6%84%8F',
        'GET /api/wms/interceptions/81/return-to-stock',
        'POST /api/wms/outbound-orders/91/quick-complete',
      ])
      expect(JSON.parse(calls[1].body ?? '{}')).toMatchObject({
        warehouseId: 21,
        operationType: 'UNPACK_COUNT',
        stagingLocationId: 31,
      })
      expect(JSON.parse(calls[4].body ?? '{}')).toEqual({ lineId: 61, locationId: 31, qty: 2 })
    } finally {
      vi.unstubAllGlobals()
    }
  })

  it('DTO 防御映射保留服务端 id 与目录回填', () => {
    expect(
      putawayOrderFromDto(
        {
          id: 51,
          docNo: 'PA1',
          inboundOrderId: 41,
          inboundBoxId: null,
          topup: false,
          status: 'IN_PROGRESS',
        },
        { inboundOrderCode: 'IB1', warehouseCode: 'WH1' },
      ),
    ).toMatchObject({ id: 51, code: 'PA1', inboundOrderCode: 'IB1', status: 'in_progress' })
    expect(
      putawayLineFromDto(
        {
          id: 61,
          putawayOrderId: 51,
          productId: 71,
          plannedQty: 5,
          doneQty: 2,
          locationId: 31,
          asBox: false,
          qtyPerBox: null,
          boxBarcode: null,
        },
        { skuByProductId: new Map([[71, 'SKU1']]), locationCodeById: new Map([[31, 'A01']]) },
      ),
    ).toMatchObject({
      id: 61,
      productId: 71,
      sku: 'SKU1',
      qty: 5,
      putawayQty: 2,
      locationCode: 'A01',
    })
    expect(
      newProductFromDto(
        {
          id: 71,
          customerId: 11,
          sku: 'SKU1',
          barcode: null,
          name: '产品',
          lengthCm: '10.00',
          widthCm: 8,
          heightCm: null,
          weightKg: '0.500',
          status: 'APPROVED',
          kind: 'NORMAL',
          retired: false,
          newPending: true,
        },
        { customerCodeById: new Map([[11, 'C1']]) },
      ),
    ).toMatchObject({ id: '71', customerCode: 'C1', lengthCm: 10, heightCm: 0, isNewPending: true })
    const req = interceptionFromDto(
      {
        id: 81,
        docNo: 'ICPT1',
        outboundOrderId: 91,
        customerId: 11,
        warehouseId: 21,
        stage: 'PICKED',
        status: 'REQUESTED',
        completionMode: null,
        returnToStockDocNo: null,
        reason: '截单',
        rejectReason: null,
        createdAt: '2026-12-22T01:00:00Z',
      },
      {
        outboundCodeById: new Map([[91, 'OB1']]),
        customerCodeById: new Map([[11, 'C1']]),
        warehouseCode: 'WH1',
      },
    )
    expect(req).toMatchObject({
      id: '81',
      outboundCode: 'OB1',
      customerCode: 'C1',
      stage: 'PICKED',
    })
    expect(
      returnToStockFromDto(
        {
          order: {
            id: 101,
            docNo: 'RTS1',
            interceptionRequestId: 81,
            interceptionDocNo: 'ICPT1',
            outboundOrderId: 91,
            warehouseId: 21,
            status: 'COMPLETED',
          },
          lines: [
            {
              id: 111,
              returnOrderId: 101,
              productId: 71,
              sku: 'SKU1',
              qty: 2,
              locationId: 31,
              inventoryId: 121,
            },
          ],
        },
        { outboundCode: 'OB1', locationCodeById: new Map([[31, 'A01']]) },
      ),
    ).toMatchObject({ code: 'RTS1', lines: [{ sku: 'SKU1', qty: 2, locationCode: 'A01' }] })
  })
})
