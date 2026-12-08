import { describe, expect, it, vi } from 'vitest'
import {
  ApiError,
  createApiClient,
  createOmsTransshipmentOrder,
  createTransshipmentLocal,
  getOmsTransshipmentOrderDetail,
  getWmsTransshipmentOrderDetail,
  listOmsTransshipmentOrders,
  listWmsTransshipmentOrders,
  MOCK_TRANSSHIPMENT_ORDERS,
  receiveTransshipmentBoxesLocal,
  receiveWmsTransshipmentBoxes,
  shipTransshipmentLineLocal,
  shipWmsTransshipmentLine,
  transshipmentAllReceived,
  transshipmentBoxProgress,
  transshipmentOrderFromDto,
  transshipmentViewToRecord,
  type FetchFn,
  type TransshipmentOrderDto,
  type TransshipmentViewDto,
} from '../index'

/**
 * 转运单接线（契约 OMS v1.0.8 / WMS v1.0.9，后端 backend/README §30.3）：
 * 客户端路径/参数/请求体与契约对齐、409 原文透传、DTO → 页面记录映射
 * （逐箱/计费留痕/全程留痕）、mock 本地规则与 TransshipmentService 逐条同源
 * （建单三守卫、逐箱收货、★未收齐关单拦截 + SHIP_BLOCKED 留痕、部分转运）。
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

const ORDER_DTO: TransshipmentOrderDto = {
  id: 101,
  tenantId: 7,
  docNo: 'TOO2612070001',
  customerId: 11,
  warehouseId: 21,
  destinationType: 'FBA',
  attachmentCount: 1,
  status: 'PARTIALLY_RECEIVED',
  createdAt: '2026-12-07T02:00:00Z',
}

const VIEW_DTO: TransshipmentViewDto = {
  order: ORDER_DTO,
  lines: [
    {
      line: {
        id: 1001,
        transshipmentOrderId: 101,
        productId: 61,
        sku: 'MUSETESTSKU01',
        boxCount: 2,
        receivedBoxCount: 1,
        relabelQty: 0,
        status: 'RECEIVING',
        feeTraceNote: null,
      },
      boxes: [
        {
          id: 5001,
          transshipmentLineId: 1001,
          boxNo: 1,
          boxWeightKg: 1.814,
          received: true,
          shipped: false,
        },
        {
          id: 5002,
          transshipmentLineId: 1001,
          boxNo: 2,
          boxWeightKg: '27.216',
          received: false,
          shipped: false,
        },
      ],
    },
  ],
  traces: [
    {
      id: 9001,
      transshipmentOrderId: 101,
      action: 'SHIP_BLOCKED',
      fromStatus: 'PARTIALLY_RECEIVED',
      toStatus: 'PARTIALLY_RECEIVED',
      remark: '未收齐禁止出库关单：行 MUSETESTSKU01 已收 1/2 箱',
      createdBy: 'wms-operator',
      createdAt: '2026-12-07T03:30:00Z',
    },
  ],
}

describe('转运单端点组客户端（契约 OMS v1.0.8 / WMS v1.0.9）', () => {
  it('OMS 列表/建单/详情：account 参数与 status 筛选、建单请求体形状', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok([])))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await listOmsTransshipmentOrders(client, 'musetest', 'RECEIVED')
    expect(fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/oms/transshipment-orders?account=musetest&status=RECEIVED',
    )
    await listOmsTransshipmentOrders(client, 'musetest')
    expect(fetchFn.mock.calls[1]![0]).toBe(
      'http://api.test/api/oms/transshipment-orders?account=musetest',
    )
    await createOmsTransshipmentOrder(client, 'musetest', {
      customerId: 11,
      warehouseId: 21,
      destinationType: 'FBA',
      attachmentCount: 1,
      lines: [{ productId: 61, boxWeightsKg: [1.814, 27.216] }],
    })
    expect(fetchFn.mock.calls[2]![0]).toBe(
      'http://api.test/api/oms/transshipment-orders?account=musetest',
    )
    expect(JSON.parse(fetchFn.mock.calls[2]![1]?.body as string)).toEqual({
      customerId: 11,
      warehouseId: 21,
      destinationType: 'FBA',
      attachmentCount: 1,
      lines: [{ productId: 61, boxWeightsKg: [1.814, 27.216] }],
    })
    await getOmsTransshipmentOrderDetail(client, 'musetest', 101)
    expect(fetchFn.mock.calls[3]![0]).toBe(
      'http://api.test/api/oms/transshipment-orders/101?account=musetest',
    )
  })

  it('WMS 列表/详情/收货/出库：warehouseId 参数、逐箱收货与换标件数请求体', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok({ id: 101 })))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await listWmsTransshipmentOrders(client, 21, 'PENDING_RECEIPT')
    expect(fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/wms/transshipment-orders?warehouseId=21&status=PENDING_RECEIPT',
    )
    await getWmsTransshipmentOrderDetail(client, 101, 21)
    expect(fetchFn.mock.calls[1]![0]).toBe(
      'http://api.test/api/wms/transshipment-orders/101?warehouseId=21',
    )
    await receiveWmsTransshipmentBoxes(client, 101, 1001, 1)
    expect(fetchFn.mock.calls[2]![0]).toBe(
      'http://api.test/api/wms/transshipment-orders/101/lines/1001/receive-boxes',
    )
    expect(JSON.parse(fetchFn.mock.calls[2]![1]?.body as string)).toEqual({ boxCount: 1 })
    await shipWmsTransshipmentLine(client, 101, 1001, 4)
    expect(fetchFn.mock.calls[3]![0]).toBe(
      'http://api.test/api/wms/transshipment-orders/101/lines/1001/ship-line',
    )
    expect(JSON.parse(fetchFn.mock.calls[3]![1]?.body as string)).toEqual({ relabelQty: 4 })
  })

  it('未收齐出库 409：错误码 ILLEGAL_STATE_TRANSITION 与服务层原文文案透传', async () => {
    const message =
      '未收齐禁止出库关单：尚有箱未到仓（行 MUSETESTSKU01 已收 1/2 箱），未收箱保留收货入口'
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse({ code: 'ILLEGAL_STATE_TRANSITION', message, data: null }, 409),
    )
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    const error = await shipWmsTransshipmentLine(client, 101, 1001, 0).catch((e: unknown) => e)
    expect(error).toBeInstanceOf(ApiError)
    expect((error as ApiError).code).toBe('ILLEGAL_STATE_TRANSITION')
    expect((error as ApiError).status).toBe(409)
    expect((error as ApiError).message).toBe(message)
  })
})

describe('转运 DTO → 页面记录映射', () => {
  it('单头映射：客户代码经目录回填，未命中如实呈现数值 ID', () => {
    const directory = new Map([[11, '5PAE001']])
    const hit = transshipmentOrderFromDto(ORDER_DTO, {
      warehouseCode: 'MUSEZIYING',
      customerCodeById: directory,
    })
    expect(hit.code).toBe('TOO2612070001')
    expect(hit.customerCode).toBe('5PAE001')
    expect(hit.status).toBe('PARTIALLY_RECEIVED')
    expect(hit.lines).toEqual([])
    expect(hit.traces).toEqual([])
    const miss = transshipmentOrderFromDto(ORDER_DTO, { warehouseCode: 'MUSEZIYING' })
    expect(miss.customerCode).toBe('11')
  })

  it('详情映射：逐箱重量（字符串小数转数值）、行状态与 SHIP_BLOCKED 留痕齐全', () => {
    const record = transshipmentViewToRecord(VIEW_DTO, {
      warehouseCode: 'MUSEZIYING',
      customerCode: '5PAE001',
    })
    expect(record.lines).toHaveLength(1)
    expect(record.lines[0]!.boxes).toEqual([
      { boxNo: 1, weightKg: 1.814, received: true, shipped: false },
      { boxNo: 2, weightKg: 27.216, received: false, shipped: false },
    ])
    expect(record.lines[0]!.feeTraceNote).toBeNull()
    expect(record.traces[0]).toMatchObject({
      action: 'SHIP_BLOCKED',
      remark: '未收齐禁止出库关单：行 MUSETESTSKU01 已收 1/2 箱',
      createdBy: 'wms-operator',
    })
    expect(transshipmentAllReceived(record)).toBe(false)
    expect(transshipmentBoxProgress(record)).toEqual({ received: 1, total: 2 })
  })
})

const CREATE_CTX = {
  id: 201,
  code: 'TOO2612080001',
  operator: 'musetest',
  atIso: '2026-12-08T01:00:00Z',
  firstLineId: 2001,
}
const BASE_INPUT = {
  customerId: 11,
  customerCode: '5PAE001',
  warehouseId: 21,
  warehouseCode: 'MUSEZIYING',
  attachmentCount: 0,
  lines: [{ productId: 61, sku: 'MUSETESTSKU01', boxWeightsKg: [1.814, 27.216] }],
}

describe('转运 mock 本地规则（与 TransshipmentService 同源）', () => {
  it('建单守卫：目的地缺失 / FBA 无附件 / 无行 / 行无箱，文案与后端逐字一致', () => {
    expect(
      createTransshipmentLocal({ ...BASE_INPUT, destinationType: null }, CREATE_CTX).message,
    ).toBe('目的地类型（destinationType）必填：FBA / OTHER')
    expect(
      createTransshipmentLocal({ ...BASE_INPUT, destinationType: 'FBA' }, CREATE_CTX).message,
    ).toBe('转运目的地为 FBA 时必须先上传附件（装箱单/标签），无附件不可建单')
    expect(
      createTransshipmentLocal({ ...BASE_INPUT, destinationType: 'OTHER', lines: [] }, CREATE_CTX)
        .message,
    ).toBe('转运单至少需要一行')
    expect(
      createTransshipmentLocal(
        {
          ...BASE_INPUT,
          destinationType: 'OTHER',
          lines: [{ productId: 61, sku: 'MUSETESTSKU01', boxWeightsKg: [] }],
        },
        CREATE_CTX,
      ).message,
    ).toBe('转运行至少一箱')
  })

  it('建单成功：PENDING_RECEIPT + 逐箱建行 + CREATE 留痕', () => {
    const res = createTransshipmentLocal(
      { ...BASE_INPUT, destinationType: 'FBA', attachmentCount: 1 },
      CREATE_CTX,
    )
    expect(res.ok).toBe(true)
    expect(res.order!.status).toBe('PENDING_RECEIPT')
    expect(res.order!.lines[0]).toMatchObject({ boxCount: 2, receivedBoxCount: 0 })
    expect(res.order!.lines[0]!.boxes.map((b) => b.weightKg)).toEqual([1.814, 27.216])
    expect(res.order!.traces.map((t) => t.action)).toEqual(['CREATE'])
  })

  it('逐箱收货：0 箱与超待收拦截；部分收 PARTIALLY_RECEIVED、收齐 RECEIVED', () => {
    const created = createTransshipmentLocal(
      { ...BASE_INPUT, destinationType: 'OTHER' },
      CREATE_CTX,
    ).order!
    const lineId = created.lines[0]!.id
    const ctx = { operator: 'wms-operator', atIso: '2026-12-08T02:00:00Z' }
    expect(receiveTransshipmentBoxesLocal(created, lineId, 0, ctx).message).toBe(
      '收货箱数至少为 1，不可提交 0 箱收货',
    )
    expect(receiveTransshipmentBoxesLocal(created, lineId, 3, ctx).message).toBe(
      '待收箱仅 2 箱，不可收 3 箱',
    )
    const partial = receiveTransshipmentBoxesLocal(created, lineId, 1, ctx)
    expect(partial.ok).toBe(true)
    expect(partial.order!.status).toBe('PARTIALLY_RECEIVED')
    expect(partial.order!.lines[0]!.status).toBe('RECEIVING')
    const full = receiveTransshipmentBoxesLocal(partial.order!, lineId, 1, ctx)
    expect(full.order!.status).toBe('RECEIVED')
    expect(full.order!.lines[0]!.status).toBe('RECEIVED')
    expect(full.order!.traces.map((t) => t.action)).toEqual(['CREATE', 'RECEIVE', 'RECEIVE'])
  })

  it('★未收齐出库：原文拦截 + SHIP_BLOCKED 留痕落账且状态不变；补收后可出库', () => {
    const seed = MOCK_TRANSSHIPMENT_ORDERS[0]!
    const ctx = { operator: 'wms-operator', atIso: '2026-12-08T03:00:00Z' }
    const blocked = shipTransshipmentLineLocal(seed, 1001, 0, ctx)
    expect(blocked.ok).toBe(false)
    expect(blocked.message).toBe(
      '未收齐禁止出库关单：尚有箱未到仓（行 MUSETESTSKU01 已收 1/2 箱），未收箱保留收货入口',
    )
    expect(blocked.order!.status).toBe('PARTIALLY_RECEIVED')
    expect(blocked.order!.traces.at(-1)).toMatchObject({
      action: 'SHIP_BLOCKED',
      remark: '未收齐禁止出库关单：行 MUSETESTSKU01 已收 1/2 箱',
    })
    const received = receiveTransshipmentBoxesLocal(blocked.order!, 1001, 1, ctx).order!
    const shipped = shipTransshipmentLineLocal(received, 1001, 4, ctx)
    expect(shipped.ok).toBe(true)
    expect(shipped.order!.status).toBe('SHIPPED')
    expect(shipped.order!.lines[0]!.feeTraceNote).toBe(
      '箱重(kg)=1.814,27.216; 散箱出库=2箱; 实际换标件数=4',
    )
    expect(shipTransshipmentLineLocal(shipped.order!, 1001, 0, ctx).message).toBe('本行已出库')
  })

  it('部分转运：一行出库后 PARTIALLY_SHIPPED、已出库阶段不可再收货', () => {
    const seed = MOCK_TRANSSHIPMENT_ORDERS[1]!
    const ctx = { operator: 'wms-operator', atIso: '2026-12-08T04:00:00Z' }
    const partial = shipTransshipmentLineLocal(seed, 1002, 0, ctx)
    expect(partial.ok).toBe(true)
    expect(partial.order!.status).toBe('PARTIALLY_SHIPPED')
    expect(partial.order!.lines[0]!.feeTraceNote).toBe('箱重(kg)=3.5; 散箱出库=1箱; 实际换标件数=0')
    expect(receiveTransshipmentBoxesLocal(partial.order!, 1003, 1, ctx).message).toBe(
      '转运单已进入出库阶段，不可再收货: PARTIALLY_SHIPPED',
    )
    const done = shipTransshipmentLineLocal(partial.order!, 1003, 2, ctx)
    expect(done.order!.status).toBe('SHIPPED')
  })
})
