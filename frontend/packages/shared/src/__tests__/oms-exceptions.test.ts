import { describe, expect, it, vi } from 'vitest'
import {
  createApiClient,
  getOmsExceptionParcelDetail,
  listOmsDispositionStates,
  listOmsExceptionParcels,
  omsExceptionDetailToRecord,
  type ExceptionParcelActionDto,
  type ExceptionParcelDto,
  type FetchFn,
  type OmsDispositionStateDto,
  type OmsExceptionParcelDetailDto,
} from '../api'
import {
  exceptionParcelQueueRowOf,
  getOmsExceptionParcelLocal,
  listOmsExceptionParcelsLocal,
  MOCK_EXCEPTION_PARCELS,
} from '../inbound'

/**
 * OMS 异常件只读面单测（OMS 异常件只读页接线包 2026-12-10，契约 OMS v1.0.16，
 * 后端 §60）：real 列表/详情端点参数逐字（account 定范围、不带 customerId）、
 * 详情映射（落点编码直传、次品库位覆盖、留痕直挂）；mock 本地规则与后端
 * ExceptionParcelQueryService.pageForCustomer 逐项同语义——客户定界（他人
 * 件/无主件不出现）、status/type/仓库筛选、创建时间窗双闭、降序分页、
 * 详情定界未命中 null（404 不泄露存在性同语义）。
 * 状态名解析接线包（2026-12-10，契约 OMS v1.0.17，后端 §61）追加：处置状态
 * 配置只读面端点逐字（scope 入 query、六字段子集形状）。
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

describe('OMS 异常件只读面 · real 端点（契约 v1.0.16）', () => {
  it('列表：路径与筛选/分页参数逐字对齐，account 定范围不带 customerId', async () => {
    const pageDto = { items: [], total: 0, page: 1, size: 10 }
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok(pageDto)))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    const result = await listOmsExceptionParcels(client, 'devcust', {
      status: 'PENDING',
      type: 'DAMAGED',
      warehouseId: 21,
      createdFrom: '2026-12-09T00:00:00.000Z',
      createdTo: '2026-12-09T23:59:59.999Z',
      page: 1,
      size: 10,
    })
    expect(result).toEqual(pageDto)
    const url = fetchFn.mock.calls[0]![0]
    expect(url).toBe(
      'http://api.test/api/oms/exception-parcels?account=devcust&status=PENDING&type=DAMAGED' +
        '&warehouseId=21&createdFrom=2026-12-09T00%3A00%3A00.000Z&createdTo=2026-12-09T23%3A59%3A59.999Z&page=1&size=10',
    )
    expect(url).not.toContain('customerId')
    await listOmsExceptionParcels(client, 'devcust')
    expect(fetchFn.mock.calls[1]![0]).toBe(
      'http://api.test/api/oms/exception-parcels?account=devcust',
    )
  })

  it('详情：路径逐字对齐；映射落点编码直传、次品库位覆盖、留痕按序直挂', async () => {
    const parcel: ExceptionParcelDto = {
      id: 31,
      docNo: 'EX2612100031',
      warehouseId: 21,
      customerId: 11,
      trackingNo: 'TRK-31',
      productId: 41,
      qty: 2,
      type: 'DAMAGED',
      sourceDocNo: 'IB2612090007',
      locationId: 51,
      status: 'CLOSED',
      dispositionCode: 'EXC_TO_DEFECTIVE',
      dispositionDestination: null,
      defectiveLocationId: 52,
      convertedClaimDocNo: null,
      remark: '外箱破损',
      closedAt: '2026-12-10T02:00:00Z',
      createdAt: '2026-12-09T03:00:00Z',
    }
    const actions: ExceptionParcelActionDto[] = [
      {
        id: 61,
        parcelId: 31,
        action: 'REGISTER',
        fromStatus: null,
        toStatus: 'PENDING',
        detail: '落点 DEVWH01-KW01，件数 2',
        remark: null,
        createdBy: '仓库操作员A',
        createdAt: '2026-12-09T03:00:00Z',
      },
      {
        id: 62,
        parcelId: 31,
        action: 'CONFIRM_DISPOSITION',
        fromStatus: 'PENDING',
        toStatus: 'CLOSED',
        detail: 'dispositionCode=EXC_TO_DEFECTIVE',
        remark: null,
        createdBy: '仓库主管B',
        createdAt: '2026-12-10T02:00:00Z',
      },
    ]
    const detailDto: OmsExceptionParcelDetailDto = {
      parcel,
      locationCode: 'DEVWH01-KW02',
      defectiveLocationCode: 'DEVWH01-KW09',
      actions,
    }
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok(detailDto)))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    const result = await getOmsExceptionParcelDetail(client, 'devcust', 31)
    expect(result).toEqual(detailDto)
    expect(fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/oms/exception-parcels/31?account=devcust',
    )

    const record = omsExceptionDetailToRecord(detailDto, {
      warehouseCode: 'DEVWH01',
      customerCodeById: new Map([[11, '5PAE001']]),
      skuByProductId: new Map([[41, 'DEV-SKU-001']]),
      // 目录回填故意给不同值：断言详情直传编码优先、不被目录覆盖
      locationCodeById: new Map([
        [51, 'DIR-CODE-51'],
        [52, 'DIR-CODE-52'],
      ]),
    })
    expect(record).toMatchObject({
      id: '31',
      docNo: 'EX2612100031',
      warehouseCode: 'DEVWH01',
      customerCode: '5PAE001',
      sku: 'DEV-SKU-001',
      locationCode: 'DEVWH01-KW02',
      defectiveLocationCode: 'DEVWH01-KW09',
      status: 'CLOSED',
      dispositionCode: 'EXC_TO_DEFECTIVE',
      registeredAtIso: '2026-12-09T03:00:00Z',
      closedAtIso: '2026-12-10T02:00:00Z',
    })
    expect(record.actions.map((a) => a.action)).toEqual(['REGISTER', 'CONFIRM_DISPOSITION'])
    expect(record.actions[1]).toMatchObject({ createdBy: '仓库主管B', toStatus: 'CLOSED' })
  })

  it('处置状态只读面：路径逐字、scope 入 query、缺省不带参数（契约 v1.0.17）', async () => {
    const statesDto: OmsDispositionStateDto[] = [
      {
        code: 'EXC_RETURNED',
        name: '退回',
        scope: 'EXCEPTION_PARCEL',
        actionType: 'RETURN_TO_MERCHANT',
        enabled: true,
        sortOrder: 12,
      },
      {
        code: 'EXC_HOLD',
        name: '暂存待确认',
        scope: 'EXCEPTION_PARCEL',
        actionType: 'PUTAWAY_DEFECTIVE',
        enabled: false,
        sortOrder: 15,
      },
    ]
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok(statesDto)))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    const scoped = await listOmsDispositionStates(client, 'EXCEPTION_PARCEL')
    expect(scoped).toEqual(statesDto)
    expect(fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/oms/disposition-states?scope=EXCEPTION_PARCEL',
    )
    expect(fetchFn.mock.calls[0]![1]?.method).toBe('GET')
    await listOmsDispositionStates(client)
    expect(fetchFn.mock.calls[1]![0]).toBe('http://api.test/api/oms/disposition-states')
    // 客户可见子集六字段：运营侧字段不入 DTO 形状
    expect(Object.keys(scoped[0]!).sort()).toEqual(
      ['actionType', 'code', 'enabled', 'name', 'scope', 'sortOrder'].sort(),
    )
  })
})

describe('OMS 异常件只读面 · mock 本地规则（与后端 pageForCustomer 同语义）', () => {
  it('客户定界：本客户 3 件降序呈现，无主件与他客户件不出现', () => {
    const page = listOmsExceptionParcelsLocal(MOCK_EXCEPTION_PARCELS, {
      customerCode: '5PAE001',
    })
    expect(page.total).toBe(3)
    expect(page.items.map((r) => r.docNo)).toEqual(['EX2612070001', 'EX2612070003', 'EX2612070004'])
    // 无主件 EX2612070002（customerCode 为 null）不对任何客户可见
    expect(page.items.some((r) => r.docNo === 'EX2612070002')).toBe(false)
    const other = listOmsExceptionParcelsLocal(MOCK_EXCEPTION_PARCELS, {
      customerCode: '5PAE002',
    })
    expect(other.total).toBe(0)
    expect(other.items).toEqual([])
  })

  it('队列行形状：source/queue 恒定、落点恒呈现、关闭去向直传', () => {
    const closed = MOCK_EXCEPTION_PARCELS.find((p) => p.docNo === 'EX2612070004')!
    const row = exceptionParcelQueueRowOf(closed)
    expect(row).toMatchObject({
      key: 'SITE_PARCEL:mock-ex-4',
      source: 'SITE_PARCEL',
      queue: 'WMS_EXCEPTION',
      customerCode: '5PAE001',
      locationCode: 'MUSEKW01',
      dispositionCode: 'EXC_RETURNED',
      refDocNo: 'IB2612060005',
    })
  })

  it('筛选逐项：status / type / 仓库等值，组合命中', () => {
    const byStatus = listOmsExceptionParcelsLocal(MOCK_EXCEPTION_PARCELS, {
      customerCode: '5PAE001',
      status: 'DESTRUCTION_PENDING',
    })
    expect(byStatus.items.map((r) => r.docNo)).toEqual(['EX2612070003'])
    const byType = listOmsExceptionParcelsLocal(MOCK_EXCEPTION_PARCELS, {
      customerCode: '5PAE001',
      type: 'SHORTAGE',
    })
    expect(byType.items.map((r) => r.docNo)).toEqual(['EX2612070004'])
    const byWarehouse = listOmsExceptionParcelsLocal(MOCK_EXCEPTION_PARCELS, {
      customerCode: '5PAE001',
      warehouseCode: 'OTHERWH',
    })
    expect(byWarehouse.total).toBe(0)
    const combo = listOmsExceptionParcelsLocal(MOCK_EXCEPTION_PARCELS, {
      customerCode: '5PAE001',
      status: 'PENDING',
      type: 'DAMAGED',
      warehouseCode: 'MUSEZIYING',
    })
    expect(combo.items.map((r) => r.docNo)).toEqual(['EX2612070001'])
  })

  it('创建时间窗双闭：边界时刻命中、窗外不命中', () => {
    const onBoundary = listOmsExceptionParcelsLocal(MOCK_EXCEPTION_PARCELS, {
      customerCode: '5PAE001',
      createdFrom: '2026-12-06T03:20:00Z',
      createdTo: '2026-12-06T03:20:00Z',
    })
    expect(onBoundary.items.map((r) => r.docNo)).toEqual(['EX2612070001'])
    const future = listOmsExceptionParcelsLocal(MOCK_EXCEPTION_PARCELS, {
      customerCode: '5PAE001',
      createdFrom: '2027-01-01T00:00:00Z',
    })
    expect(future.total).toBe(0)
  })

  it('分页：size=2 两页合集与全量一致、total 恒为定界后总数', () => {
    const p0 = listOmsExceptionParcelsLocal(MOCK_EXCEPTION_PARCELS, {
      customerCode: '5PAE001',
      page: 0,
      size: 2,
    })
    const p1 = listOmsExceptionParcelsLocal(MOCK_EXCEPTION_PARCELS, {
      customerCode: '5PAE001',
      page: 1,
      size: 2,
    })
    expect(p0.items.map((r) => r.docNo)).toEqual(['EX2612070001', 'EX2612070003'])
    expect(p1.items.map((r) => r.docNo)).toEqual(['EX2612070004'])
    expect(p0.total).toBe(3)
    expect(p1.total).toBe(3)
  })

  it('详情定界：本客户命中；他人件/无主件/不存在一律 null（404 同语义）', () => {
    expect(getOmsExceptionParcelLocal(MOCK_EXCEPTION_PARCELS, '5PAE001', 'mock-ex-1')?.docNo).toBe(
      'EX2612070001',
    )
    expect(getOmsExceptionParcelLocal(MOCK_EXCEPTION_PARCELS, '5PAE002', 'mock-ex-1')).toBeNull()
    // 无主件 mock-ex-2 对任何客户不可见
    expect(getOmsExceptionParcelLocal(MOCK_EXCEPTION_PARCELS, '5PAE001', 'mock-ex-2')).toBeNull()
    expect(getOmsExceptionParcelLocal(MOCK_EXCEPTION_PARCELS, '5PAE001', 'mock-ex-99')).toBeNull()
  })
})
