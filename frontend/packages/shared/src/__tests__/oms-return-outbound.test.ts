import { describe, expect, it, vi } from 'vitest'
import {
  createApiClient,
  getOmsReturnOrder,
  listOmsReturnLines,
  listOmsReturnOrders,
  omsReturnOrderSummaryToRecord,
  omsReturnOrderToRecord,
  requestOmsReturnOutbound,
  type FetchFn,
  type OmsReturnLineDto,
  type OmsReturnOrderDto,
} from '../api'
import {
  getOmsReturnOrderLocal,
  listOmsReturnOrdersLocal,
  MOCK_OMS_RETURN_ORDERS,
  pageOmsReturnOrdersLocal,
  requestOmsReturnOutboundLocal,
} from '../inbound'
import {
  dispositionStateNameOf,
  MOCK_DISPOSITION_STATES,
  MOCK_OMS_RETURN_DISPOSITION_STATES,
} from '../disposition'

/**
 * OMS 退货出库面单测（OMS 退货出库页接线包 2026-12-10；退货出库页 real
 * 列表接线小包同日续，契约 OMS v1.0.20，后端 OmsReturnController /
 * ReturnService / ReturnQueryService）：
 * - real 四端点路径/参数逐字（列表客户维度分页、详情/明细行/申请退货
 *   出库 account 下发——详情/lines 自 v1.0.19 定界收口起必填）；
 * - DTO → 页面记录映射（单头映射 lines 空集、详情映射字段逐项、SKU
 *   目录回填与未命中回落）；
 * - mock 本地规则与后端逐条同源——客户定界、列表筛选/分页与
 *   ReturnQueryService.pageForCustomer 同语义、申请与
 *   ReturnService.requestReturnOutboundForCustomer 同源（定界先于 FBA
 *   守卫原文、无状态守卫仅置标记）；
 * - 退货面 OMS 本地配置集构成（内置三态六字段投影 + 演示自定义态，
 *   本体种子不含演示条）与名称解析同路径。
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

const ORDER_DTO: OmsReturnOrderDto = {
  id: 501,
  tenantId: 1,
  docNo: 'RT2612080501',
  type: 'BUYER',
  customerId: 11,
  warehouseId: 21,
  trackingNo: 'MUSETEST-RTN-FBA-001',
  removalOrderNo: null,
  fba: true,
  status: 'COUNTED',
  arrivalStatus: 'ARRIVED',
  returnOutboundRequested: false,
  createdAt: '2026-12-08T02:00:00Z',
  updatedAt: '2026-12-08T03:00:00Z',
}

const LINE_DTOS: OmsReturnLineDto[] = [
  {
    id: 5011,
    returnOrderId: 501,
    productId: 31,
    forecastQty: 3,
    countedGoodQty: 2,
    countedDefectiveQty: 1,
    goodProcessed: false,
    defectiveProcessed: true,
    defectiveDispositionCode: 'REPAIR_RETURN',
    dispositionDocNo: 'RPR00000501',
    dispositionDestination: '商家售后仓（本地演示）',
  },
  {
    id: 5012,
    returnOrderId: 501,
    productId: 99,
    forecastQty: 1,
    countedGoodQty: 0,
    countedDefectiveQty: 0,
    goodProcessed: false,
    defectiveProcessed: false,
    defectiveDispositionCode: null,
    dispositionDocNo: null,
    dispositionDestination: null,
  },
]

describe('OMS 退货出库 · real 端点（契约 v1.0.20）', () => {
  it('列表：路径 + account 定范围 + 全筛选/分页参数逐字', async () => {
    const page = { items: [ORDER_DTO], total: 1, page: 1, size: 10 }
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok(page)))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await expect(
      listOmsReturnOrders(client, 'devcust', {
        status: 'COUNTED',
        requested: false,
        warehouseId: 21,
        keyword: 'rtn-fba',
        createdFrom: '2026-12-08T00:00:00.000Z',
        createdTo: '2026-12-08T23:59:59.999Z',
        page: 1,
        size: 10,
      }),
    ).resolves.toEqual(page)
    const url = new URL(fetchFn.mock.calls[0]![0])
    expect(url.pathname).toBe('/api/oms/return-orders')
    expect(url.searchParams.get('account')).toBe('devcust')
    expect(url.searchParams.get('status')).toBe('COUNTED')
    expect(url.searchParams.get('requested')).toBe('false')
    expect(url.searchParams.get('warehouseId')).toBe('21')
    expect(url.searchParams.get('keyword')).toBe('rtn-fba')
    expect(url.searchParams.get('createdFrom')).toBe('2026-12-08T00:00:00.000Z')
    expect(url.searchParams.get('createdTo')).toBe('2026-12-08T23:59:59.999Z')
    expect(url.searchParams.get('page')).toBe('1')
    expect(url.searchParams.get('size')).toBe('10')
    expect(url.searchParams.get('customerId')).toBeNull()
  })

  it('列表：缺省查询只下发 account（筛选/分页参数不下发）', async () => {
    const page = { items: [], total: 0, page: 0, size: 20 }
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok(page)))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await expect(listOmsReturnOrders(client, 'devcust')).resolves.toEqual(page)
    expect(fetchFn.mock.calls[0]![0]).toBe('http://api.test/api/oms/return-orders?account=devcust')
  })

  it('详情/明细行：路径 + account 必填下发逐字（定界收口）', async () => {
    const fetchFn = vi
      .fn<FetchFn>()
      .mockResolvedValueOnce(jsonResponse(ok(ORDER_DTO)))
      .mockResolvedValueOnce(jsonResponse(ok(LINE_DTOS)))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await expect(getOmsReturnOrder(client, 'devcust', 501)).resolves.toEqual(ORDER_DTO)
    await expect(listOmsReturnLines(client, 'devcust', 501)).resolves.toEqual(LINE_DTOS)
    expect(fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/oms/return-orders/501?account=devcust',
    )
    expect(fetchFn.mock.calls[1]![0]).toBe(
      'http://api.test/api/oms/return-orders/501/lines?account=devcust',
    )
  })

  it('申请退货出库：路径 + account 下发逐字、空体 POST', async () => {
    const requested = { ...ORDER_DTO, returnOutboundRequested: true }
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok(requested)))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await expect(requestOmsReturnOutbound(client, 501, 'devcust')).resolves.toEqual(requested)
    expect(fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/oms/return-orders/501/request-return-outbound?account=devcust',
    )
    expect(fetchFn.mock.calls[0]![1]?.method).toBe('POST')
  })

  it('单头映射：列表行 DTO → 页面记录（lines 空集、字段逐项）', () => {
    const record = omsReturnOrderSummaryToRecord(ORDER_DTO, {
      customerCode: '5PAE001',
      warehouseCode: 'MUSEZIYING',
    })
    expect(record).toEqual({
      id: 501,
      docNo: 'RT2612080501',
      type: 'BUYER',
      customerCode: '5PAE001',
      warehouseCode: 'MUSEZIYING',
      trackingNo: 'MUSETEST-RTN-FBA-001',
      removalOrderNo: null,
      fba: true,
      status: 'COUNTED',
      arrivalStatus: 'ARRIVED',
      returnOutboundRequested: false,
      createdAtIso: '2026-12-08T02:00:00Z',
      lines: [],
    })
  })

  it('映射：DTO → 页面记录字段逐项、SKU 回填与未命中回落数值 ID', () => {
    const record = omsReturnOrderToRecord(ORDER_DTO, LINE_DTOS, {
      customerCode: '5PAE001',
      warehouseCode: 'MUSEZIYING',
      skuByProductId: new Map([[31, 'MUSETESTSKU01']]),
    })
    expect(record).toEqual({
      id: 501,
      docNo: 'RT2612080501',
      type: 'BUYER',
      customerCode: '5PAE001',
      warehouseCode: 'MUSEZIYING',
      trackingNo: 'MUSETEST-RTN-FBA-001',
      removalOrderNo: null,
      fba: true,
      status: 'COUNTED',
      arrivalStatus: 'ARRIVED',
      returnOutboundRequested: false,
      createdAtIso: '2026-12-08T02:00:00Z',
      lines: [
        {
          id: 5011,
          productId: 31,
          sku: 'MUSETESTSKU01',
          forecastQty: 3,
          countedGoodQty: 2,
          countedDefectiveQty: 1,
          goodProcessed: false,
          defectiveProcessed: true,
          defectiveDispositionCode: 'REPAIR_RETURN',
          dispositionDocNo: 'RPR00000501',
          dispositionDestination: '商家售后仓（本地演示）',
        },
        {
          id: 5012,
          productId: 99,
          sku: '99',
          forecastQty: 1,
          countedGoodQty: 0,
          countedDefectiveQty: 0,
          goodProcessed: false,
          defectiveProcessed: false,
          defectiveDispositionCode: null,
          dispositionDocNo: null,
          dispositionDestination: null,
        },
      ],
    })
  })
})

describe('OMS 退货出库 · mock 本地规则（与 ReturnService 同源）', () => {
  it('列表：客户定界（他客户单不出现）+ id 降序', () => {
    const rows = listOmsReturnOrdersLocal(MOCK_OMS_RETURN_ORDERS, { customerCode: '5PAE001' })
    expect(rows.map((r) => r.id)).toEqual([504, 503, 502, 501])
    const other = listOmsReturnOrdersLocal(MOCK_OMS_RETURN_ORDERS, { customerCode: '5PAE002' })
    expect(other.map((r) => r.id)).toEqual([505])
  })

  it('列表筛选：状态 / 申请状态 / 关键词逐项', () => {
    expect(
      listOmsReturnOrdersLocal(MOCK_OMS_RETURN_ORDERS, {
        customerCode: '5PAE001',
        status: 'COUNTED',
      }).map((r) => r.id),
    ).toEqual([501])
    expect(
      listOmsReturnOrdersLocal(MOCK_OMS_RETURN_ORDERS, {
        customerCode: '5PAE001',
        requested: true,
      }).map((r) => r.id),
    ).toEqual([502])
    expect(
      listOmsReturnOrdersLocal(MOCK_OMS_RETURN_ORDERS, {
        customerCode: '5PAE001',
        requested: false,
      }).map((r) => r.id),
    ).toEqual([504, 503, 501])
    expect(
      listOmsReturnOrdersLocal(MOCK_OMS_RETURN_ORDERS, {
        customerCode: '5PAE001',
        keyword: 'rtn-fba-004',
      }).map((r) => r.id),
    ).toEqual([504])
    expect(
      listOmsReturnOrdersLocal(MOCK_OMS_RETURN_ORDERS, {
        customerCode: '5PAE001',
        keyword: 'RT2612080502',
      }).map((r) => r.id),
    ).toEqual([502])
  })

  it('列表分页：仓库/时间窗筛选与服务端同语义 + 分页切片回 {items,total,page,size}', () => {
    // 仓库筛选（种子全单同仓 MUSEZIYING；异仓 0 条）
    expect(
      pageOmsReturnOrdersLocal(MOCK_OMS_RETURN_ORDERS, {
        customerCode: '5PAE001',
        warehouseCode: 'MUSEZIYING',
      }).total,
    ).toBe(4)
    expect(
      pageOmsReturnOrdersLocal(MOCK_OMS_RETURN_ORDERS, {
        customerCode: '5PAE001',
        warehouseCode: 'OTHERWH',
      }).total,
    ).toBe(0)
    // 时间窗双闭：2026-12-08 当日窗命中 501（02:00Z）一单
    const day = pageOmsReturnOrdersLocal(MOCK_OMS_RETURN_ORDERS, {
      customerCode: '5PAE001',
      createdFrom: '2026-12-08T00:00:00.000Z',
      createdTo: '2026-12-08T23:59:59.999Z',
    })
    expect(day.items.map((r) => r.id)).toEqual([501])
    // 窗下界恰等于创建时间（双闭含界）仍命中
    expect(
      pageOmsReturnOrdersLocal(MOCK_OMS_RETURN_ORDERS, {
        customerCode: '5PAE001',
        createdFrom: '2026-12-08T02:00:00.000Z',
        createdTo: '2026-12-08T02:00:00.000Z',
      }).items.map((r) => r.id),
    ).toEqual([501])
    // 分页：size=2 两页合集 = 全量降序、total 恒 4、page/size 回显
    const p0 = pageOmsReturnOrdersLocal(MOCK_OMS_RETURN_ORDERS, {
      customerCode: '5PAE001',
      page: 0,
      size: 2,
    })
    const p1 = pageOmsReturnOrdersLocal(MOCK_OMS_RETURN_ORDERS, {
      customerCode: '5PAE001',
      page: 1,
      size: 2,
    })
    expect(p0.items.map((r) => r.id)).toEqual([504, 503])
    expect(p1.items.map((r) => r.id)).toEqual([502, 501])
    expect(p0.total).toBe(4)
    expect(p1.total).toBe(4)
    expect(p0.page).toBe(0)
    expect(p0.size).toBe(2)
    // 缺省分页：page 0 / size 20
    const def = pageOmsReturnOrdersLocal(MOCK_OMS_RETURN_ORDERS, { customerCode: '5PAE001' })
    expect(def.page).toBe(0)
    expect(def.size).toBe(20)
    expect(def.items.length).toBe(4)
  })

  it('详情定界：他人/不存在回 null（同 404 不泄露语义）', () => {
    expect(getOmsReturnOrderLocal(MOCK_OMS_RETURN_ORDERS, '5PAE001', 501)?.docNo).toBe(
      'RT2612080501',
    )
    expect(getOmsReturnOrderLocal(MOCK_OMS_RETURN_ORDERS, '5PAE001', 505)).toBeNull()
    expect(getOmsReturnOrderLocal(MOCK_OMS_RETURN_ORDERS, '5PAE001', 999)).toBeNull()
  })

  it('申请：FBA 成功仅置标记（新对象、原集不变）；未到仓单无状态守卫同可申请', () => {
    const before = MOCK_OMS_RETURN_ORDERS.find((o) => o.id === 501)!
    const result = requestOmsReturnOutboundLocal(MOCK_OMS_RETURN_ORDERS, '5PAE001', 501)
    expect(result.ok).toBe(true)
    expect(result.order?.returnOutboundRequested).toBe(true)
    expect(result.order).not.toBe(before)
    expect(before.returnOutboundRequested).toBe(false)
    const forecast = requestOmsReturnOutboundLocal(MOCK_OMS_RETURN_ORDERS, '5PAE001', 504)
    expect(forecast.ok).toBe(true)
    expect(forecast.order?.status).toBe('FORECAST')
  })

  it('申请：非 FBA 回后端原文；定界未命中回不存在原文', () => {
    const nonFba = requestOmsReturnOutboundLocal(MOCK_OMS_RETURN_ORDERS, '5PAE001', 503)
    expect(nonFba).toEqual({
      ok: false,
      code: 'VALIDATION_FAILED',
      message: '退货出库仅适用于 FBA 退件',
      order: null,
    })
    const missing = requestOmsReturnOutboundLocal(MOCK_OMS_RETURN_ORDERS, '5PAE001', 505)
    expect(missing).toEqual({
      ok: false,
      code: 'NOT_FOUND',
      message: '退件单不存在: 505',
      order: null,
    })
  })

  it('申请：已申请再申请同为置真（与服务端幂等同口径）', () => {
    const again = requestOmsReturnOutboundLocal(MOCK_OMS_RETURN_ORDERS, '5PAE001', 502)
    expect(again.ok).toBe(true)
    expect(again.order?.returnOutboundRequested).toBe(true)
  })
})

describe('退货面 OMS 本地配置集（名称解析供数）', () => {
  it('构成：内置三态六字段投影 + 演示自定义态；本体种子不含演示条', () => {
    expect(MOCK_OMS_RETURN_DISPOSITION_STATES.map((s) => s.code)).toEqual([
      'BRAND_NEW',
      'REPAIR_RETURN',
      'DISPOSE',
      'RTN_VENDOR_RECHECK',
    ])
    for (const s of MOCK_OMS_RETURN_DISPOSITION_STATES) {
      expect(Object.keys(s).sort()).toEqual(
        ['actionType', 'code', 'enabled', 'name', 'scope', 'sortOrder'].sort(),
      )
      expect(s.scope).toBe('RETURN_LINE')
    }
    expect(MOCK_DISPOSITION_STATES.some((s) => s.code === 'RTN_VENDOR_RECHECK')).toBe(false)
  })

  it('名称解析：内置态/自定义态同路径，未登记回 null（页面回落原文）', () => {
    expect(dispositionStateNameOf(MOCK_OMS_RETURN_DISPOSITION_STATES, 'REPAIR_RETURN')).toBe(
      '返修商家',
    )
    expect(dispositionStateNameOf(MOCK_OMS_RETURN_DISPOSITION_STATES, 'RTN_VENDOR_RECHECK')).toBe(
      '寄回供方复检',
    )
    expect(dispositionStateNameOf(MOCK_OMS_RETURN_DISPOSITION_STATES, 'UNKNOWN_CODE')).toBeNull()
  })
})
