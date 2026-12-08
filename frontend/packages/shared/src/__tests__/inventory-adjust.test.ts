import { describe, expect, it, vi } from 'vitest'
import {
  createApiClient,
  getWmsStocktakeDetail,
  listWmsInventoryAdjustments,
  omsOutboundDetailToRecord,
  outboundOrderFromDto,
  stocktakeDetailFromDto,
  submitWmsInventoryAdjustment,
  wmsOutboundDetailToRow,
  wmsQueueRowFromDto,
  type FetchFn,
  type OutboundOrderDto,
  type StocktakeDetailDto,
} from '../api'
import {
  adjustInventoryLocal,
  MOCK_ADJUSTABLE_ROWS,
  MOCK_STOCKTAKES,
  stocktakeDetailLocal,
  type AdjustableInventoryRow,
} from '../inbound'

/**
 * waveCode 销项 + 库存调整/盘点详情接线包 · shared 层单测：
 * - waveCode（后端 backend/README §37.3）：视图行级回填为准，订单实体
 *   的 waveId 数值不再冒充代码；无视图调用方（列表/建单响应）为 null。
 * - 库存调整 / 盘点详情（后端 §36，契约 WMS v1.0.13）：端点路径/参数、
 *   盘点详情目录回填映射、mock 本地规则与服务层守卫逐条同源。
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

const ORDER_DTO: OutboundOrderDto = {
  id: 9,
  docNo: 'OBS2612070001',
  customerId: 11,
  warehouseId: 21,
  channelCode: 'ch-chenshi-usps',
  channelType: 'WAREHOUSE_LABEL',
  recipientName: 'John Smith',
  recipientCountry: 'US',
  recipientState: 'CA',
  recipientCity: 'Los Angeles',
  recipientAddress: '1234 Main Street',
  recipientZip: '90210',
  addressType: 'RESIDENTIAL',
  currency: 'USD',
  omsStatus: 'WAREHOUSE_PROCESSING',
  wmsStatus: 'PICKING',
  interceptionStatus: 'NONE',
  reviewed: false,
  actualWeightKg: null,
  labelFileRef: null,
  waveId: 3,
  createdAt: '2026-12-07T01:00:00',
}

describe('waveCode 销项：视图行级回填为准，不再 String(waveId)', () => {
  it('实体映射：waveId 有值但无视图回填时 waveCode 为 null（不冒充数值）', () => {
    const record = outboundOrderFromDto(ORDER_DTO, {
      customerCode: '5PAE001',
      warehouseCode: 'MUSEZIYING',
    })
    expect(record.waveCode).toBeNull()
    const withView = outboundOrderFromDto(ORDER_DTO, {
      customerCode: '5PAE001',
      warehouseCode: 'MUSEZIYING',
      waveCode: 'WAV00000003',
    })
    expect(withView.waveCode).toBe('WAV00000003')
  })

  it('WMS 队列行：waveCode 透传；未入波次为 null', () => {
    const row = wmsQueueRowFromDto(
      { order: ORDER_DTO, customerDisabled: false, disabledNotice: null, waveCode: 'WAV00000003' },
      { warehouseCode: 'MUSEZIYING' },
    )
    expect(row.waveCode).toBe('WAV00000003')
    const noWave = wmsQueueRowFromDto(
      { order: ORDER_DTO, customerDisabled: false, disabledNotice: null, waveCode: null },
      { warehouseCode: 'MUSEZIYING' },
    )
    expect(noWave.waveCode).toBeNull()
  })

  it('OMS 详情 / WMS 详情：waveCode 透传到 Record', () => {
    const oms = omsOutboundDetailToRecord(
      { order: ORDER_DTO, lines: [], parcels: [], exceptions: [], waveCode: 'WAV00000003' },
      { customerCode: '5PAE001', warehouseCode: 'MUSEZIYING' },
    )
    expect(oms.waveCode).toBe('WAV00000003')
    const wms = wmsOutboundDetailToRow(
      {
        order: ORDER_DTO,
        customerDisabled: false,
        disabledNotice: null,
        lines: [],
        parcels: [],
        waveCode: null,
      },
      { warehouseCode: 'MUSEZIYING' },
    )
    expect(wms.waveCode).toBeNull()
  })
})

describe('库存调整 / 盘点详情端点路径与参数（契约 WMS v1.0.13）', () => {
  it('调整提交：POST /api/wms/inventory/adjustments，请求体逐字下发', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok({ id: 5, qtyTotal: 9 })))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await submitWmsInventoryAdjustment(client, { inventoryId: 5, delta: 2, docNo: 'ADJ-T-1' })
    const [url, init] = fetchFn.mock.calls[0]!
    expect(url).toBe('http://api.test/api/wms/inventory/adjustments')
    expect(init?.method).toBe('POST')
    expect(JSON.parse(String(init?.body))).toEqual({ inventoryId: 5, delta: 2, docNo: 'ADJ-T-1' })
  })

  it('调整记录列表：warehouseId 必填 + productId/docNo/分页可选', async () => {
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse(ok({ items: [], total: 0, page: 0, size: 50 })),
    )
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await listWmsInventoryAdjustments(client, { warehouseId: 21 })
    expect(fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/wms/inventory/adjustments?warehouseId=21',
    )
    await listWmsInventoryAdjustments(client, {
      warehouseId: 21,
      productId: 31,
      docNo: 'ADJ-T-1',
      page: 0,
      size: 50,
    })
    expect(fetchFn.mock.calls[1]![0]).toBe(
      'http://api.test/api/wms/inventory/adjustments?warehouseId=21&productId=31&docNo=ADJ-T-1&page=0&size=50',
    )
  })

  it('盘点单详情：GET /api/wms/inventory/stocktakes/{id}', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok({ order: {}, lines: [] })))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await getWmsStocktakeDetail(client, 42)
    expect(fetchFn.mock.calls[0]![0]).toBe('http://api.test/api/wms/inventory/stocktakes/42')
  })
})

const STOCKTAKE_DTO: StocktakeDetailDto = {
  order: {
    id: 42,
    scopeType: 'PRODUCT',
    customerId: 11,
    warehouseId: 21,
    productId: 31,
    locationId: null,
    status: 'COMPLETED',
    createdAt: '2026-12-07T01:00:00',
  },
  lines: [
    { id: 1, stocktakeId: 42, inventoryId: 5, bookQty: 8, countedQty: 7, diffQty: -1 },
    { id: 2, stocktakeId: 42, inventoryId: 6, bookQty: 3, countedQty: null, diffQty: null },
  ],
}

describe('盘点详情 DTO → Record 映射', () => {
  it('单头目录回填（客户 / SKU），行级留痕逐字透传（含未提交 null）', () => {
    const record = stocktakeDetailFromDto(STOCKTAKE_DTO, {
      customerCodeById: new Map([[11, '5PAE001']]),
      warehouseCode: 'MUSEZIYING',
      skuByProductId: new Map([[31, 'MUSETESTSKU01']]),
    })
    expect(record.customerCode).toBe('5PAE001')
    expect(record.sku).toBe('MUSETESTSKU01')
    expect(record.locationCode).toBeNull()
    expect(record.status).toBe('COMPLETED')
    expect(record.lines).toEqual([
      { id: 1, stocktakeId: 42, inventoryId: 5, bookQty: 8, countedQty: 7, diffQty: -1 },
      { id: 2, stocktakeId: 42, inventoryId: 6, bookQty: 3, countedQty: null, diffQty: null },
    ])
  })

  it('目录未命中如实回落数值 ID，不臆造代码', () => {
    const record = stocktakeDetailFromDto(STOCKTAKE_DTO, { warehouseCode: 'MUSEZIYING' })
    expect(record.customerCode).toBe('11')
    expect(record.sku).toBe('31')
  })
})

describe('库存调整本地规则（与 InventoryService.adjust 逐条同源）', () => {
  const rows = (): AdjustableInventoryRow[] => MOCK_ADJUSTABLE_ROWS.map((r) => ({ ...r }))
  const ctx = { operator: '仓库主管', nowMs: 1765000000000, nextRecordId: 9002 }

  it('守卫①：delta = 0 → 调整量不可为 0（先于行查找）', () => {
    const res = adjustInventoryLocal(rows(), { inventoryId: 999, delta: 0 }, ctx)
    expect(res.ok).toBe(false)
    expect(res.code).toBe('VALIDATION_FAILED')
    expect(res.message).toBe('调整量不可为 0')
  })

  it('守卫②：行不存在 → NOT_FOUND 库存行不存在', () => {
    const res = adjustInventoryLocal(rows(), { inventoryId: 999, delta: 1 }, ctx)
    expect(res.ok).toBe(false)
    expect(res.code).toBe('NOT_FOUND')
    expect(res.message).toBe('库存行不存在: 999')
  })

  it('守卫③：无流水幽灵行 → 仅可调整产生过流水的库存', () => {
    const res = adjustInventoryLocal(rows(), { inventoryId: 3, delta: 1 }, ctx)
    expect(res.ok).toBe(false)
    expect(res.code).toBe('VALIDATION_FAILED')
    expect(res.message).toBe('仅可调整产生过流水的库存（inventory=3）')
  })

  it('守卫④：负调整击穿可用 → 调整后可用库存为负（带数值原文）', () => {
    const res = adjustInventoryLocal(rows(), { inventoryId: 1, delta: -99 }, ctx)
    expect(res.ok).toBe(false)
    expect(res.code).toBe('VALIDATION_FAILED')
    expect(res.message).toBe('调整后可用库存为负（available=7, delta=-99）')
  })

  it('正向：总量/可用同步增、锁定不动，落 ADJUST 流水；docNo 省略按服务端规则生成', () => {
    const res = adjustInventoryLocal(rows(), { inventoryId: 1, delta: 2 }, ctx)
    expect(res.ok).toBe(true)
    expect(res.row).toMatchObject({ qtyTotal: 9, qtyAvailable: 9, qtyLocked: 0 })
    expect(res.record).toMatchObject({
      type: 'ADJUST',
      docNo: 'ADJ-1-1765000000000',
      deltaTotal: 2,
      deltaAvailable: 2,
      deltaLocked: 0,
      afterTotal: 9,
      afterAvailable: 9,
      operator: '仓库主管',
    })
  })

  it('负向：带 docNo 原样落账，可用同步减', () => {
    const res = adjustInventoryLocal(rows(), { inventoryId: 2, delta: -1, docNo: 'ADJ-M-9' }, ctx)
    expect(res.ok).toBe(true)
    expect(res.row).toMatchObject({ qtyTotal: 0, qtyAvailable: 0 })
    expect(res.record?.docNo).toBe('ADJ-M-9')
  })
})

describe('盘点单本地查询（mock）', () => {
  it('命中回样例单（含进行中单实盘/差异为 null）；未命中回 null', () => {
    const done = stocktakeDetailLocal(MOCK_STOCKTAKES, 1)
    expect(done?.status).toBe('COMPLETED')
    expect(done?.lines[0]).toMatchObject({ bookQty: 8, countedQty: 7, diffQty: -1 })
    const doing = stocktakeDetailLocal(MOCK_STOCKTAKES, 2)
    expect(doing?.lines[0]?.countedQty).toBeNull()
    expect(stocktakeDetailLocal(MOCK_STOCKTAKES, 999)).toBeNull()
  })
})
