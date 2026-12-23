import { describe, expect, it, vi } from 'vitest'
import {
  boxFrameFromDto,
  createApiClient,
  exceptionParcelFromDto,
  exceptionQueueItemFromDto,
  listOmpInboundOrders,
  listOmpProducts,
  listOmpWarehouses,
  listWmsLocations,
  listWmsLocationStock,
  listWmsProducts,
  listWmsStockTransactions,
  locationCodeDirectory,
  locationStockFromDto,
  productSkuDirectory,
  stockTransactionFromDto,
  type ExceptionParcelDto,
  type ExceptionParcelQueueItemDto,
  type FetchFn,
  type LocationDirectoryEntryDto,
  type LocationStockDto,
  type ProductDirectoryEntryDto,
  type StockTransactionDto,
} from '../api'

/**
 * 目录端点接线包 · shared 层单测（契约 OMP v1.0.9 / WMS v1.0.12，
 * 后端 backend/README §35）：目录 / 列表端点路径与参数、目录构建、
 * DTO → Record 映射的目录回填口径（命中回代码、未命中如实回落数值 ID；
 * 库位目录含系统虚拟库位，Virtual_Location 可回显代码）。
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

const PRODUCT_ENTRIES: ProductDirectoryEntryDto[] = [
  {
    id: 61,
    customerId: 11,
    sku: 'MUSETESTSKU61',
    barcode: '690000000061',
    name: '测试产品61',
    status: 'APPROVED',
    kind: 'NORMAL',
    retired: false,
    newPending: false,
    lengthCm: 10,
    widthCm: 8,
    heightCm: 5,
    weightKg: 0.5,
  },
  {
    id: 62,
    customerId: 11,
    sku: 'MUSETESTSKU62',
    barcode: null,
    name: '测试产品62',
    status: 'APPROVED',
    kind: 'NORMAL',
    retired: false,
    newPending: true,
    lengthCm: null,
    widthCm: null,
    heightCm: null,
    weightKg: null,
  },
]

const LOCATION_ENTRIES: LocationDirectoryEntryDto[] = [
  {
    id: 301,
    code: 'MUSEKW01',
    zoneId: 1,
    zoneCode: 'MUSEAQ01',
    zoneType: 'POSITIVE',
    warehouseId: 21,
    enabled: true,
    systemVirtual: false,
  },
  {
    id: 302,
    code: 'MUSEKW02',
    zoneId: 2,
    zoneCode: 'MUSEAQ02',
    zoneType: 'DEFECTIVE',
    warehouseId: 21,
    enabled: true,
    systemVirtual: false,
  },
  {
    id: 999,
    code: 'Virtual_Location',
    zoneId: 3,
    zoneCode: 'VIRTUAL',
    zoneType: 'POSITIVE',
    warehouseId: 21,
    enabled: true,
    systemVirtual: true,
  },
]

describe('目录 / 列表端点路径与参数（契约 OMP v1.0.9 / WMS v1.0.12）', () => {
  it('产品目录：OMP 租户维度（customerId 可选）、WMS 按仓（warehouseId 必填）', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok([])))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await listOmpProducts(client)
    expect(fetchFn.mock.calls[0]![0]).toBe('http://api.test/api/omp/products')
    await listOmpProducts(client, 11)
    expect(fetchFn.mock.calls[1]![0]).toBe('http://api.test/api/omp/products?customerId=11')
    await listWmsProducts(client, 21)
    expect(fetchFn.mock.calls[2]![0]).toBe('http://api.test/api/wms/products?warehouseId=21')
    await listWmsProducts(client, 21, 11)
    expect(fetchFn.mock.calls[3]![0]).toBe(
      'http://api.test/api/wms/products?warehouseId=21&customerId=11',
    )
  })

  it('库位目录与仓库列表：路径与必填参数', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok([])))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await listWmsLocations(client, 21)
    expect(fetchFn.mock.calls[0]![0]).toBe('http://api.test/api/wms/locations?warehouseId=21')
    await listOmpWarehouses(client)
    expect(fetchFn.mock.calls[1]![0]).toBe('http://api.test/api/omp/warehouses')
  })

  it('OMP 入库单列表：status 筛选 + 分页参数下发、无筛选时只带分页', async () => {
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse(ok({ items: [], total: 0, page: 0, size: 50 })),
    )
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await listOmpInboundOrders(client, { status: 'CANCELLING', page: 0, size: 50 })
    expect(fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/omp/inbound-orders?status=CANCELLING&page=0&size=50',
    )
    await listOmpInboundOrders(client)
    expect(fetchFn.mock.calls[1]![0]).toBe('http://api.test/api/omp/inbound-orders')
  })

  it('库位库存 / 库存流水列表：warehouseId 必填 + 可选筛选与分页', async () => {
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse(ok({ items: [], total: 0, page: 0, size: 50 })),
    )
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await listWmsLocationStock(client, { warehouseId: 21, productId: 61, page: 0, size: 50 })
    expect(fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/wms/inventory/location-stock?warehouseId=21&productId=61&page=0&size=50',
    )
    await listWmsStockTransactions(client, { warehouseId: 21, docNo: 'IB2612070021', type: 'LOCK' })
    expect(fetchFn.mock.calls[1]![0]).toBe(
      'http://api.test/api/wms/inventory/transactions?warehouseId=21&docNo=IB2612070021&type=LOCK',
    )
  })
})

describe('目录构建与 DTO → Record 回填映射', () => {
  it('productSkuDirectory / locationCodeDirectory：id → 代码（含虚拟库位）', () => {
    expect(productSkuDirectory(PRODUCT_ENTRIES).get(61)).toBe('MUSETESTSKU61')
    const locations = locationCodeDirectory(LOCATION_ENTRIES)
    expect(locations.get(301)).toBe('MUSEKW01')
    expect(locations.get(999)).toBe('Virtual_Location')
  })

  it('locationStockFromDto：客户 / SKU / 库位 / 库区经目录回填，未命中回落数值', () => {
    const dto: LocationStockDto = {
      id: 5,
      customerId: 11,
      warehouseId: 21,
      productId: 61,
      locationId: 999,
      batchNo: '2026-12-04',
      expiryDate: null,
      quality: 'POSITIVE',
      qtyTotal: 8,
      qtyAvailable: 8,
      qtyLocked: 0,
      qtyInTransit: 0,
    }
    const locationById = new Map(LOCATION_ENTRIES.map((e) => [e.id, e] as const))
    const hit = locationStockFromDto(dto, {
      customerCodeById: new Map([[11, '5PAE001']]),
      skuByProductId: productSkuDirectory(PRODUCT_ENTRIES),
      locationById,
    })
    expect(hit.customerCode).toBe('5PAE001')
    expect(hit.sku).toBe('MUSETESTSKU61')
    // 系统虚拟库位在目录内：回显代码而非数值 ID
    expect(hit.locationCode).toBe('Virtual_Location')
    expect(hit.zoneCode).toBe('VIRTUAL')
    expect(hit.qtyTotal).toBe(8)

    const miss = locationStockFromDto({ ...dto, productId: 77, locationId: 555 }, {})
    expect(miss.sku).toBe('77')
    expect(miss.locationCode).toBe('555')
    expect(miss.zoneCode).toBe('')
    expect(miss.zoneType).toBeNull()
  })

  it('stockTransactionFromDto：变动 / 变动后三量与单据字段直传，SKU 回填', () => {
    const dto: StockTransactionDto = {
      id: 9,
      inventoryId: 5,
      customerId: 11,
      warehouseId: 21,
      productId: 62,
      type: 'LOCK',
      docType: 'OUTBOUND_ORDER',
      docNo: 'OB2612070001',
      deltaTotal: 0,
      deltaAvailable: -4,
      deltaLocked: 4,
      beforeTotal: 10,
      beforeAvailable: 10,
      beforeLocked: 0,
      afterTotal: 10,
      afterAvailable: 6,
      afterLocked: 4,
      operator: 'wms-operator',
      remark: null,
      occurredAt: '2026-12-07T03:00:00Z',
      warehouseLocalTime: '2026-12-06T19:00:00',
    }
    const record = stockTransactionFromDto(dto, {
      skuByProductId: productSkuDirectory(PRODUCT_ENTRIES),
    })
    expect(record.sku).toBe('MUSETESTSKU62')
    expect(record.deltaLocked).toBe(4)
    expect(record.afterAvailable).toBe(6)
    expect(record.docNo).toBe('OB2612070001')
    expect(record.warehouseLocalTime).toBe('2026-12-06T19:00:00')
  })

  it('exceptionQueueItemFromDto：SKU 经产品目录回填，未命中回落数值', () => {
    const dto: ExceptionParcelQueueItemDto = {
      source: 'SITE_PARCEL',
      sourceId: 31,
      docNo: 'EX2612070001',
      type: 'DAMAGED',
      status: 'PENDING',
      queue: 'WMS_EXCEPTION',
      warehouseId: 21,
      customerId: 11,
      trackingNo: null,
      productId: 61,
      qty: 2,
      locationId: 301,
      locationCode: 'MUSEKW01',
      refDocNo: null,
      registeredAt: '2026-12-07T03:20:00Z',
      dispositionCode: null,
    }
    const hit = exceptionQueueItemFromDto(dto, {
      warehouseCode: 'MUSEZIYING',
      skuByProductId: productSkuDirectory(PRODUCT_ENTRIES),
    })
    expect(hit.sku).toBe('MUSETESTSKU61')
    const miss = exceptionQueueItemFromDto(dto, { warehouseCode: 'MUSEZIYING' })
    expect(miss.sku).toBe('61')
  })

  it('exceptionParcelFromDto：落点经库位目录回填（含虚拟库位）、次品库位同法、队列行带入优先', () => {
    const dto: ExceptionParcelDto = {
      id: 31,
      docNo: 'EX2612070001',
      warehouseId: 21,
      customerId: 11,
      trackingNo: null,
      productId: 61,
      qty: 2,
      type: 'DAMAGED',
      sourceDocNo: null,
      locationId: 999,
      status: 'CLOSED',
      dispositionCode: 'EXC_TO_DEFECTIVE',
      dispositionDestination: null,
      defectiveLocationId: 302,
      convertedClaimDocNo: null,
      remark: null,
      closedAt: null,
    }
    const record = exceptionParcelFromDto(dto, {
      warehouseCode: 'MUSEZIYING',
      skuByProductId: productSkuDirectory(PRODUCT_ENTRIES),
      locationCodeById: locationCodeDirectory(LOCATION_ENTRIES),
    })
    expect(record.sku).toBe('MUSETESTSKU61')
    expect(record.locationCode).toBe('Virtual_Location')
    expect(record.defectiveLocationCode).toBe('MUSEKW02')
    // 队列行带入的 locationCode 优先于目录
    const fromRow = exceptionParcelFromDto(dto, {
      warehouseCode: 'MUSEZIYING',
      locationCodeById: locationCodeDirectory(LOCATION_ENTRIES),
      locationCode: 'MUSEKW01',
    })
    expect(fromRow.locationCode).toBe('MUSEKW01')
    // 无目录时回落 ID: 前缀（不臆造编码）
    const bare = exceptionParcelFromDto(dto, { warehouseCode: 'MUSEZIYING' })
    expect(bare.locationCode).toBe('ID:999')
    expect(bare.defectiveLocationCode).toBe('ID:302')
  })

  it('boxFrameFromDto：散件库位经库位目录回填代码，未命中留空由页面回落 #id', () => {
    const hit = boxFrameFromDto(
      { kind: 'LOOSE_PRODUCT_GUIDANCE', boxInventoryIds: [], productLocationIds: [301, 555] },
      locationCodeDirectory(LOCATION_ENTRIES),
    )
    expect(hit.productLocationCodes).toEqual(['MUSEKW01'])
    expect(hit.productLocationIds).toEqual([301, 555])
    const bare = boxFrameFromDto({
      kind: 'BOX_FRAME',
      boxInventoryIds: [1],
      productLocationIds: [],
    })
    expect(bare.productLocationCodes).toEqual([])
  })
})
