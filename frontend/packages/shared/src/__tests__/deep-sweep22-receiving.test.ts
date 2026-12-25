import { describe, expect, it, vi } from 'vitest'
import {
  createApiClient,
  finishWmsInboundReceiving,
  inboundDetailToOrder,
  inboundLineFromDto,
  inboundOrderFromDto,
  receiveWmsInboundOrder,
  type FetchFn,
  type InboundOrderDto,
} from '../index'

/**
 * 深挖二十二轮·WMS 收货 real 整包接线（契约 WMS v1.0.30）：
 * POST /api/wms/inbound-orders/receive {orderId, lines:[{lineId,qty}],
 * confirmOverReceipt}（qty 为增量）；POST /api/wms/inbound-orders/{id}/
 * finish-receiving 无 body。行 id/productId 与单头 blockedReason 透传映射。
 */

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

function ok<T>(data: T) {
  return { code: '0', message: 'ok', data }
}

const ORDER_DTO: InboundOrderDto = {
  id: 41,
  tenantId: 7,
  docNo: 'IB2612070021',
  customerId: 11,
  warehouseId: 21,
  arrivalType: 'EXPRESS_PARCEL',
  loadingType: null,
  trackingNo: 'MUSETEST-TRK-101',
  stagingLocationId: null,
  expectedArrivalDate: null,
  status: 'RECEIVING',
  hasAbnormal: false,
  blockedReason: '产品 MUSETESTSKU61 未完成新品维护，收货阻塞（待 WMS 新品维护）',
  createdAt: '2026-12-07T01:00:00',
}

describe('深挖二十二轮·收货写端点（WMS v1.0.30）', () => {
  it('receive：路径/方法/请求体逐字（qty 为增量、confirmOverReceipt 下发）', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok(ORDER_DTO)))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    const saved = await receiveWmsInboundOrder(client, {
      orderId: 41,
      lines: [
        { lineId: 71, qty: 3 },
        { lineId: 72, qty: 1 },
      ],
      confirmOverReceipt: true,
    })
    expect(saved.docNo).toBe('IB2612070021')
    expect(fetchFn.mock.calls).toHaveLength(1)
    const [url, init] = fetchFn.mock.calls[0]!
    expect(String(url)).toBe('http://api.test/api/wms/inbound-orders/receive')
    expect(init?.method).toBe('POST')
    expect(JSON.parse(String(init?.body))).toEqual({
      orderId: 41,
      lines: [
        { lineId: 71, qty: 3 },
        { lineId: 72, qty: 1 },
      ],
      confirmOverReceipt: true,
    })
  })

  it('finish-receiving：路径逐字、无业务 body（客户端边界统一 {}）', async () => {
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse(ok({ ...ORDER_DTO, status: 'RECEIVED', blockedReason: null })),
    )
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    const saved = await finishWmsInboundReceiving(client, 41)
    expect(saved.status).toBe('RECEIVED')
    expect(fetchFn.mock.calls).toHaveLength(1)
    const [url, init] = fetchFn.mock.calls[0]!
    expect(String(url)).toBe('http://api.test/api/wms/inbound-orders/41/finish-receiving')
    expect(init?.method).toBe('POST')
    expect(init?.body).toBe('{}')
  })

  it('行映射透传 id/productId；单头映射 blockedReason 原文', () => {
    const line = inboundLineFromDto(
      { id: 71, inboundOrderId: 41, productId: 61, forecastQty: 10, receivedQty: 7, putawayQty: 0 },
      new Map([[61, 'MUSETESTSKU61']]),
    )
    expect(line).toEqual({
      id: 71,
      productId: 61,
      sku: 'MUSETESTSKU61',
      forecastQty: 10,
      receivedQty: 7,
      putawayQty: 0,
    })
    const record = inboundOrderFromDto(ORDER_DTO, { warehouseCode: 'MUSEZIYING' })
    expect(record.blockedReason).toBe(
      '产品 MUSETESTSKU61 未完成新品维护，收货阻塞（待 WMS 新品维护）',
    )
    const detail = inboundDetailToOrder(
      {
        order: ORDER_DTO,
        lines: [
          {
            id: 71,
            inboundOrderId: 41,
            productId: 61,
            forecastQty: 10,
            receivedQty: 7,
            putawayQty: 0,
          },
        ],
        discrepancies: [],
      },
      { warehouseCode: 'MUSEZIYING', skuByProductId: new Map([[61, 'MUSETESTSKU61']]) },
    )
    expect(detail.lines[0]?.id).toBe(71)
    expect(detail.lines[0]?.productId).toBe(61)
    expect(detail.blockedReason).toBe(ORDER_DTO.blockedReason)
  })
})
