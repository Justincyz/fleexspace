import { describe, expect, it, vi } from 'vitest'
import {
  ApiError,
  boxFrameFromDto,
  boxInventoryFromDto,
  claimExpiryRunLocal,
  completeCancelLocal,
  completeCancelOmpInboundOrder,
  convertBoxInventoryLocal,
  convertWmsBoxInventory,
  createApiClient,
  getOmpStockSummary,
  getWmsBoxFrame,
  getWmsInboundSettings,
  getWmsStockSummary,
  listWmsBoxInventory,
  MOCK_BOX_INVENTORY,
  MOCK_CLAIMS,
  MOCK_OPS_EXPIRED_CLAIM,
  MOCK_OPS_INBOUND_ORDERS,
  MOCK_STOCK,
  runOmpClaimExpiry,
  selectBoxFrameLocal,
  setWmsOverReceipt,
  stockSummaryFromDto,
  stockSummaryFromStockRecord,
  wmsBoxInventoryRows,
  type BoxInventoryDto,
  type FetchFn,
  type StockSummaryDto,
} from '../index'

/**
 * 库存分质量对齐 + WP-04 新端点接线包（契约 OMP v1.0.8 / WMS v1.0.11，
 * 后端 backend/README §33.2 / §34）：客户端路径/参数与契约对齐、错误原文
 * 透传、DTO → 页面记录映射、分质量派生口径、箱库存转换/选箱引导/
 * 完成取消/认领到期本地规则与服务层逐条同源。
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

const SUMMARY_DTO: StockSummaryDto = {
  total: 13,
  available: 10,
  locked: 3,
  inTransit: 2,
  positiveTotal: 10,
  positiveAvailable: 7,
  positiveLocked: 3,
  defectiveTotal: 3,
  defectiveAvailable: 3,
  defectiveLocked: 0,
}

describe('库存汇总客户端（分质量十字段）', () => {
  it('WMS/OMP 路径与三参对齐契约，DTO 映射保十字段与分项和', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok(SUMMARY_DTO)))
    const client = createApiClient({ fetchFn })
    const query = { customerId: 11, warehouseId: 21, productId: 31 }
    const wms = await getWmsStockSummary(client, query)
    expect(wms).toEqual(SUMMARY_DTO)
    expect(String(fetchFn.mock.calls[0]?.[0])).toContain(
      '/api/wms/inventory/stock?customerId=11&warehouseId=21&productId=31',
    )
    const omp = await getOmpStockSummary(client, query)
    expect(omp).toEqual(SUMMARY_DTO)
    expect(String(fetchFn.mock.calls[1]?.[0])).toContain('/api/omp/inventory/stock?')
    const record = stockSummaryFromDto(wms, {
      customerCode: '5PAE001',
      sku: 'MUSETESTSKU01',
      warehouseCode: 'MUSEZIYING',
    })
    expect(record.positiveAvailable).toBe(7)
    expect(record.positiveTotal + record.defectiveTotal).toBe(record.total)
    expect(record.positiveAvailable + record.defectiveAvailable).toBe(record.available)
  })

  it('mock 派生：正品口径取 availableQty/lockedQty，次品可用 = 次品总量、锁定 0', () => {
    const rec = MOCK_STOCK[0]
    if (!rec) throw new Error('seed missing')
    const summary = stockSummaryFromStockRecord(rec)
    expect(summary.positiveAvailable).toBe(rec.availableQty)
    expect(summary.positiveLocked).toBe(rec.lockedQty)
    expect(summary.defectiveAvailable).toBe(rec.defectiveQty)
    expect(summary.defectiveLocked).toBe(0)
    expect(summary.total).toBe(rec.availableQty + rec.lockedQty + rec.defectiveQty)
    expect(summary.inTransit).toBe(0)
  })
})

describe('入库设置（超收开关）', () => {
  it('读默认关、写回实体，路径与请求体对齐契约', async () => {
    const fetchFn = vi.fn<FetchFn>(async (input, init) => {
      if (init?.method === 'POST') {
        return jsonResponse(ok({ id: 5, warehouseId: 21, allowOverReceipt: true }))
      }
      return jsonResponse(ok({ warehouseId: 21, allowOverReceipt: false }))
    })
    const client = createApiClient({ fetchFn })
    const view = await getWmsInboundSettings(client, 21)
    expect(view).toEqual({ warehouseId: 21, allowOverReceipt: false })
    expect(String(fetchFn.mock.calls[0]?.[0])).toContain('/api/wms/inbound-settings?warehouseId=21')
    const saved = await setWmsOverReceipt(client, 21, true)
    expect(saved.allowOverReceipt).toBe(true)
    const post = fetchFn.mock.calls[1]
    expect(String(post?.[0])).toContain('/api/wms/inbound-settings/over-receipt')
    expect(JSON.parse(String(post?.[1]?.body))).toEqual({ warehouseId: 21, allowOverReceipt: true })
  })
})

describe('箱库存（查询/转换）', () => {
  const BOX_DTO: BoxInventoryDto = {
    id: 1,
    customerId: 11,
    warehouseId: 21,
    productId: 31,
    locationId: 101,
    batchNo: '2026-12-04',
    boxBarcode: 'MUSEBOX-261204-01',
    qtyBoxes: 2,
    qtyPerBox: 6,
    status: 'IN_STOCK',
  }

  it('列表路径与三参对齐；映射回填目录、未命中回落数值 ID', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok([BOX_DTO])))
    const client = createApiClient({ fetchFn })
    const dtos = await listWmsBoxInventory(client, {
      customerId: 11,
      warehouseId: 21,
      productId: 31,
    })
    expect(String(fetchFn.mock.calls[0]?.[0])).toContain(
      '/api/wms/inventory/boxes?customerId=11&warehouseId=21&productId=31',
    )
    const record = boxInventoryFromDto(dtos[0] as BoxInventoryDto, {
      warehouseCode: 'MUSEZIYING',
      customerCodeById: new Map([[11, '5PAE001']]),
      skuByProductId: new Map([[31, 'MUSETESTSKU01']]),
      locationCodeById: new Map([[101, 'MUSEKW01']]),
    })
    expect(record.customerCode).toBe('5PAE001')
    expect(record.sku).toBe('MUSETESTSKU01')
    expect(record.locationCode).toBe('MUSEKW01')
    const bare = boxInventoryFromDto(dtos[0] as BoxInventoryDto, { warehouseCode: 'MUSEZIYING' })
    expect(bare.customerCode).toBe('11')
    expect(bare.sku).toBe('31')
  })

  it('转换越界 400 原文透传（VALIDATION_FAILED + 服务层文案）', async () => {
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse(
        { code: 'VALIDATION_FAILED', message: '拆箱数量必须在 1..2 之间: 3', data: null },
        400,
      ),
    )
    const client = createApiClient({ fetchFn })
    const error = await convertWmsBoxInventory(client, 1, 3).catch((e: unknown) => e)
    expect(error).toBeInstanceOf(ApiError)
    expect((error as ApiError).code).toBe('VALIDATION_FAILED')
    expect((error as ApiError).message).toBe('拆箱数量必须在 1..2 之间: 3')
  })

  it('mock 样例保形：列表只回尚有箱数行（DEPLETED 行过滤）', () => {
    const rows = wmsBoxInventoryRows(MOCK_BOX_INVENTORY, {
      customerCode: '5PAE001',
      warehouseCode: 'MUSEZIYING',
    })
    expect(rows.map((r) => r.id)).toEqual([1, 2])
    const bySku = wmsBoxInventoryRows(MOCK_BOX_INVENTORY, {
      customerCode: '5PAE001',
      warehouseCode: 'MUSEZIYING',
      sku: 'MUSETESTSKU01',
    })
    expect(bySku.map((r) => r.id)).toEqual([1])
  })

  it('本地转换规则与服务层同源：扣减/归零落 DEPLETED/越界与不存在文案', () => {
    const rows = MOCK_BOX_INVENTORY.map((r) => ({ ...r }))
    const partial = convertBoxInventoryLocal(rows, 1, 1)
    expect(partial.ok).toBe(true)
    expect(partial.row?.qtyBoxes).toBe(1)
    expect(partial.convertedQty).toBe(6)
    const drained = convertBoxInventoryLocal(rows, 2, 3)
    expect(drained.row?.qtyBoxes).toBe(0)
    expect(drained.row?.status).toBe('DEPLETED')
    expect(drained.convertedQty).toBe(6)
    const over = convertBoxInventoryLocal(rows, 1, 3)
    expect(over.ok).toBe(false)
    expect(over.message).toBe('拆箱数量必须在 1..2 之间: 3')
    const missing = convertBoxInventoryLocal(rows, 999, 1)
    expect(missing.ok).toBe(false)
    expect(missing.message).toBe('箱库存不存在: 999')
  })
})

describe('选箱引导（三态）', () => {
  it('客户端路径对齐、DTO 映射保三字段', async () => {
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse(ok({ kind: 'BOX_FRAME', boxInventoryIds: [1, 2], productLocationIds: [] })),
    )
    const client = createApiClient({ fetchFn })
    const dto = await getWmsBoxFrame(client, { customerId: 11, warehouseId: 21, productId: 31 })
    expect(String(fetchFn.mock.calls[0]?.[0])).toContain('/api/wms/transshipment/box-frame?')
    const guide = boxFrameFromDto(dto)
    expect(guide).toEqual({
      kind: 'BOX_FRAME',
      boxInventoryIds: [1, 2],
      productLocationIds: [],
      productLocationCodes: [],
    })
  })

  it('本地规则三态：有箱 BOX_FRAME / 无箱有散件 LOOSE / 皆无 NONE', () => {
    const boxes = wmsBoxInventoryRows(MOCK_BOX_INVENTORY, {
      customerCode: '5PAE001',
      warehouseCode: 'MUSEZIYING',
      sku: 'MUSETESTSKU01',
    })
    const withBoxes = selectBoxFrameLocal({ boxes, stock: null })
    expect(withBoxes.kind).toBe('BOX_FRAME')
    expect(withBoxes.boxInventoryIds).toEqual([1])
    const stockRec = MOCK_STOCK[0]
    if (!stockRec) throw new Error('seed missing')
    const loose = selectBoxFrameLocal({
      boxes: [],
      stock: stockSummaryFromStockRecord(stockRec),
      stockLocationCode: stockRec.locationCode,
      stockLocationId: 101,
    })
    expect(loose.kind).toBe('LOOSE_PRODUCT_GUIDANCE')
    expect(loose.productLocationCodes).toEqual(['MUSEKW01'])
    const empty = selectBoxFrameLocal({
      boxes: [],
      stock: { ...stockSummaryFromStockRecord(stockRec), positiveAvailable: 0 },
    })
    expect(empty.kind).toBe('NONE')
    expect(empty.boxInventoryIds).toEqual([])
    expect(empty.productLocationIds).toEqual([])
  })
})

describe('OMP 运维处置（完成取消 / 认领到期触发）', () => {
  it('完成取消客户端路径对齐；409 原文透传', async () => {
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse(
        {
          code: 'ILLEGAL_STATE_TRANSITION',
          message: '入库单处于「已完成」状态，不可完成取消',
          data: null,
        },
        409,
      ),
    )
    const client = createApiClient({ fetchFn })
    const error = await completeCancelOmpInboundOrder(client, 42).catch((e: unknown) => e)
    expect(String(fetchFn.mock.calls[0]?.[0])).toContain(
      '/api/omp/inbound-orders/42/complete-cancel',
    )
    expect(error).toBeInstanceOf(ApiError)
    expect((error as ApiError).code).toBe('ILLEGAL_STATE_TRANSITION')
    expect((error as ApiError).message).toBe('入库单处于「已完成」状态，不可完成取消')
  })

  it('认领到期触发客户端路径对齐、回 expiredCount', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok({ expiredCount: 2 })))
    const client = createApiClient({ fetchFn })
    const result = await runOmpClaimExpiry(client)
    expect(result.expiredCount).toBe(2)
    expect(String(fetchFn.mock.calls[0]?.[0])).toContain('/api/omp/ops/claim-expiry/run')
  })

  it('本地完成取消规则：CANCELLING → CANCELLED；非 CANCELLING 同源文案拦截', () => {
    const order = MOCK_OPS_INBOUND_ORDERS[0]
    if (!order) throw new Error('seed missing')
    const done = completeCancelLocal(order)
    expect(done.ok).toBe(true)
    expect(done.order?.status).toBe('cancelled')
    const again = completeCancelLocal(done.order as typeof order)
    expect(again.ok).toBe(false)
    expect(again.message).toBe('入库单处于「已取消」状态，不可完成取消')
  })

  it('本地认领到期规则：仅已过失效日的待认领单计数，重复触发不重计', () => {
    const claims = [...MOCK_CLAIMS, MOCK_OPS_EXPIRED_CLAIM]
    const nowIso = '2026-12-08T03:00:00Z'
    const first = claimExpiryRunLocal(claims, new Set(), nowIso, 'America/Los_Angeles')
    expect(first).toEqual(['IC2611280ZZ'])
    const second = claimExpiryRunLocal(claims, new Set(first), nowIso, 'America/Los_Angeles')
    expect(second).toEqual([])
  })
})
