import { describe, expect, it, vi } from 'vitest'
import {
  cancelWmsStocktake,
  createApiClient,
  listWmsStocktakes,
  startWmsStocktake,
  submitWmsStocktake,
  type FetchFn,
} from '../api'
import {
  cancelStocktakeLocal,
  listStocktakesLocal,
  MOCK_ADJUSTABLE_ROWS,
  MOCK_STOCKTAKES,
  startStocktakeLocal,
  submitStocktakeLocal,
  type AdjustableInventoryRow,
  type StocktakeDetailRecord,
} from '../inbound'

/**
 * 盘点链前端接线包 · shared 层单测（契约 WMS v1.0.17，后端
 * InventoryService.startStocktake / submitStocktake / cancelStocktake）：
 * - 发起 / 提交 / 取消三端点路径与载荷逐字；
 * - 本地规则与服务层逐条同源：发起三守卫（缺范围键 / 范围内无库存 /
 *   与进行中盘点交叠）、提交全行实盘必填、D0002 盘亏超可用量原文、
 *   提交即落账（行量 ±差异、状态 COMPLETED）、非进行中提交 / 取消 409 文案。
 * StockView real 列表接线小包增（契约 WMS v1.0.19）：列表端点参数逐字 +
 * 本地列表规则与后端列表端点同语义（仓库维度 / 筛选 / 时间窗双闭 /
 * id 降序分页 / 单头形状）。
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

describe('盘点发起 / 提交 / 取消 API 函数', () => {
  it('发起：POST /api/wms/inventory/stocktakes，载荷逐字下发', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok({ id: 9 })))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await startWmsStocktake(client, {
      customerId: 11,
      warehouseId: 21,
      scopeType: 'PRODUCT',
      productId: 31,
      locationId: null,
    })
    const [url, init] = fetchFn.mock.calls[0]!
    expect(url).toBe('http://api.test/api/wms/inventory/stocktakes')
    expect(init?.method).toBe('POST')
    expect(JSON.parse(String(init?.body))).toEqual({
      customerId: 11,
      warehouseId: 21,
      scopeType: 'PRODUCT',
      productId: 31,
      locationId: null,
    })
  })

  it('提交：POST /{id}/submit，inventoryId → 实盘数映射逐字下发', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok({ id: 9 })))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await submitWmsStocktake(client, 9, { 5: 7, 6: 3 })
    const [url, init] = fetchFn.mock.calls[0]!
    expect(url).toBe('http://api.test/api/wms/inventory/stocktakes/9/submit')
    expect(init?.method).toBe('POST')
    expect(JSON.parse(String(init?.body))).toEqual({ '5': 7, '6': 3 })
  })

  it('取消：POST /{id}/cancel，无业务载荷（客户端空对象口径，与 logout 等同源）', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok({ id: 9 })))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await cancelWmsStocktake(client, 9)
    const [url, init] = fetchFn.mock.calls[0]!
    expect(url).toBe('http://api.test/api/wms/inventory/stocktakes/9/cancel')
    expect(init?.method).toBe('POST')
    expect(init?.body).toBe('{}')
  })

  it('列表：GET /api/wms/inventory/stocktakes，筛选与分页参数逐字下发（契约 v1.0.19）', async () => {
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse(ok({ items: [], total: 0, page: 1, size: 10 })),
    )
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await listWmsStocktakes(client, {
      warehouseId: 21,
      status: 'IN_PROGRESS',
      scopeType: 'PRODUCT',
      customerId: 11,
      from: '2026-12-08T00:00:00.000Z',
      to: '2026-12-08T23:59:59.999Z',
      page: 1,
      size: 10,
    })
    const [url, init] = fetchFn.mock.calls[0]!
    expect(init?.method).toBe('GET')
    const parsed = new URL(String(url))
    expect(parsed.pathname).toBe('/api/wms/inventory/stocktakes')
    expect(parsed.searchParams.get('warehouseId')).toBe('21')
    expect(parsed.searchParams.get('status')).toBe('IN_PROGRESS')
    expect(parsed.searchParams.get('scopeType')).toBe('PRODUCT')
    expect(parsed.searchParams.get('customerId')).toBe('11')
    expect(parsed.searchParams.get('from')).toBe('2026-12-08T00:00:00.000Z')
    expect(parsed.searchParams.get('to')).toBe('2026-12-08T23:59:59.999Z')
    expect(parsed.searchParams.get('page')).toBe('1')
    expect(parsed.searchParams.get('size')).toBe('10')
  })

  it('列表：可选筛选缺省不下发（仅 warehouseId + 分页）', async () => {
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse(ok({ items: [], total: 0, page: 0, size: 10 })),
    )
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await listWmsStocktakes(client, { warehouseId: 21, page: 0, size: 10 })
    const [url] = fetchFn.mock.calls[0]!
    const parsed = new URL(String(url))
    expect(parsed.searchParams.get('warehouseId')).toBe('21')
    expect(parsed.searchParams.has('status')).toBe(false)
    expect(parsed.searchParams.has('scopeType')).toBe(false)
    expect(parsed.searchParams.has('customerId')).toBe(false)
    expect(parsed.searchParams.has('from')).toBe(false)
    expect(parsed.searchParams.has('to')).toBe(false)
  })
})

const rows = (): AdjustableInventoryRow[] => MOCK_ADJUSTABLE_ROWS.map((r) => ({ ...r }))
const stocktakes = (): StocktakeDetailRecord[] =>
  MOCK_STOCKTAKES.map((s) => ({ ...s, lines: s.lines.map((l) => ({ ...l })) }))
const startCtx = {
  nextId: 3,
  nextLineId: 4,
  customerCode: '5PAE001',
  warehouseCode: 'MUSEZIYING',
  sku: 'MUSETESTSKU01',
  locationCode: 'MUSEKW01',
  nowIso: '2026-12-09T01:00:00Z',
}

describe('盘点发起本地规则（与 InventoryService.startStocktake 逐条同源）', () => {
  it('按产品缺 productId / 按库位缺 locationId：范围键守卫原文', () => {
    const noProduct = startStocktakeLocal(
      rows(),
      stocktakes(),
      { customerId: 11, warehouseId: 21, scopeType: 'PRODUCT' },
      startCtx,
    )
    expect(noProduct).toMatchObject({
      ok: false,
      code: 'VALIDATION_FAILED',
      message: '按产品盘点必须给 productId',
    })
    const noLocation = startStocktakeLocal(
      rows(),
      stocktakes(),
      { customerId: 11, warehouseId: 21, scopeType: 'LOCATION' },
      startCtx,
    )
    expect(noLocation).toMatchObject({
      ok: false,
      code: 'VALIDATION_FAILED',
      message: '按库位盘点必须给 locationId',
    })
  })

  it('范围内无库存：守卫原文', () => {
    const res = startStocktakeLocal(
      rows(),
      stocktakes(),
      { customerId: 11, warehouseId: 21, scopeType: 'PRODUCT', productId: 999 },
      startCtx,
    )
    expect(res).toMatchObject({
      ok: false,
      code: 'VALIDATION_FAILED',
      message: '盘点范围内无库存',
    })
  })

  it('与进行中盘点交叠：守卫原文（样例 #2 进行中冻结库存行 1）', () => {
    const res = startStocktakeLocal(
      rows(),
      stocktakes(),
      { customerId: 11, warehouseId: 21, scopeType: 'LOCATION', locationId: 101 },
      startCtx,
    )
    expect(res).toMatchObject({
      ok: false,
      code: 'VALIDATION_FAILED',
      message: '范围内已有进行中的盘点（inventory=1）',
    })
  })

  it('发起成功：IN_PROGRESS + 账面快照（按产品 31 → 行 1/2，总量 7/1）', () => {
    const res = startStocktakeLocal(
      rows(),
      stocktakes().filter((s) => s.id !== 2),
      { customerId: 11, warehouseId: 21, scopeType: 'PRODUCT', productId: 31 },
      startCtx,
    )
    expect(res.ok).toBe(true)
    expect(res.order).toMatchObject({
      id: 3,
      scopeType: 'PRODUCT',
      status: 'IN_PROGRESS',
      productId: 31,
      sku: 'MUSETESTSKU01',
      locationId: null,
    })
    expect(res.order?.lines).toEqual([
      { id: 4, stocktakeId: 3, inventoryId: 1, bookQty: 7, countedQty: null, diffQty: null },
      { id: 5, stocktakeId: 3, inventoryId: 2, bookQty: 1, countedQty: null, diffQty: null },
    ])
  })
})

/** 构造一张进行中盘点单：行 1 账面 10（可用 6 / 锁定 4）、行 2 账面 3（可用 3） */
function inProgressOrder(): { order: StocktakeDetailRecord; rowSet: AdjustableInventoryRow[] } {
  const rowSet: AdjustableInventoryRow[] = [
    {
      id: 1,
      customerId: 11,
      customerCode: '5PAE001',
      warehouseId: 21,
      productId: 31,
      sku: 'MUSETESTSKU01',
      locationId: 101,
      locationCode: 'MUSEKW01',
      batchNo: '2026-12-04',
      quality: 'POSITIVE',
      qtyTotal: 10,
      qtyAvailable: 6,
      qtyLocked: 4,
      hasTransactions: true,
    },
    {
      id: 2,
      customerId: 11,
      customerCode: '5PAE001',
      warehouseId: 21,
      productId: 31,
      sku: 'MUSETESTSKU01',
      locationId: 102,
      locationCode: 'MUSEKW02',
      batchNo: '2026-12-04',
      quality: 'POSITIVE',
      qtyTotal: 3,
      qtyAvailable: 3,
      qtyLocked: 0,
      hasTransactions: true,
    },
  ]
  const order: StocktakeDetailRecord = {
    id: 9,
    scopeType: 'PRODUCT',
    status: 'IN_PROGRESS',
    customerId: 11,
    customerCode: '5PAE001',
    warehouseId: 21,
    warehouseCode: 'MUSEZIYING',
    productId: 31,
    sku: 'MUSETESTSKU01',
    locationId: null,
    locationCode: null,
    createdAtIso: '2026-12-09T01:00:00Z',
    lines: [
      { id: 1, stocktakeId: 9, inventoryId: 1, bookQty: 10, countedQty: null, diffQty: null },
      { id: 2, stocktakeId: 9, inventoryId: 2, bookQty: 3, countedQty: null, diffQty: null },
    ],
  }
  return { order, rowSet }
}

describe('盘点提交本地规则（与 InventoryService.submitStocktake 逐条同源）', () => {
  it('缺实盘数 / 实盘为负：守卫原文（全行必填）', () => {
    const { order, rowSet } = inProgressOrder()
    const missing = submitStocktakeLocal(rowSet, order, { 1: 9 })
    expect(missing).toMatchObject({
      ok: false,
      code: 'VALIDATION_FAILED',
      message: '缺合法实盘数（inventory=2）',
    })
    const negative = submitStocktakeLocal(rowSet, order, { 1: 9, 2: -1 })
    expect(negative).toMatchObject({
      ok: false,
      code: 'VALIDATION_FAILED',
      message: '缺合法实盘数（inventory=2）',
    })
  })

  it('D0002：盘亏超过可用量（账面 10 / 可用 6，实盘 3 → 盘亏 7）回原文且不落账', () => {
    const { order, rowSet } = inProgressOrder()
    const res = submitStocktakeLocal(rowSet, order, { 1: 3, 2: 3 })
    expect(res).toMatchObject({
      ok: false,
      code: 'VALIDATION_FAILED',
      message: '盘亏超过可用库存（部分被锁定占用），请先处理锁定单据（inventory=1）',
    })
    expect(res.order).toBeUndefined()
    expect(res.rows).toBeUndefined()
  })

  it('提交成功：差异即时落账（盘亏 −2 / 盘盈 +1），行量同步、锁定不动，状态 COMPLETED', () => {
    const { order, rowSet } = inProgressOrder()
    const res = submitStocktakeLocal(rowSet, order, { 1: 8, 2: 4 })
    expect(res.ok).toBe(true)
    expect(res.order?.status).toBe('COMPLETED')
    expect(res.order?.lines).toEqual([
      { id: 1, stocktakeId: 9, inventoryId: 1, bookQty: 10, countedQty: 8, diffQty: -2 },
      { id: 2, stocktakeId: 9, inventoryId: 2, bookQty: 3, countedQty: 4, diffQty: 1 },
    ])
    expect(res.rows?.find((r) => r.id === 1)).toMatchObject({
      qtyTotal: 8,
      qtyAvailable: 4,
      qtyLocked: 4,
    })
    expect(res.rows?.find((r) => r.id === 2)).toMatchObject({
      qtyTotal: 4,
      qtyAvailable: 4,
      qtyLocked: 0,
    })
  })

  it('非进行中提交：409 原文', () => {
    const { order, rowSet } = inProgressOrder()
    const res = submitStocktakeLocal(rowSet, { ...order, status: 'COMPLETED' }, { 1: 8, 2: 4 })
    expect(res).toMatchObject({
      ok: false,
      code: 'ILLEGAL_STATE_TRANSITION',
      message: '只有进行中的盘点单可提交，当前状态: COMPLETED',
    })
  })
})

describe('盘点取消本地规则（与 InventoryService.cancelStocktake 同源）', () => {
  it('进行中取消：落 CANCELLED', () => {
    const { order } = inProgressOrder()
    const res = cancelStocktakeLocal(order)
    expect(res.ok).toBe(true)
    expect(res.order?.status).toBe('CANCELLED')
  })

  it('非进行中取消：409 原文', () => {
    const { order } = inProgressOrder()
    const res = cancelStocktakeLocal({ ...order, status: 'CANCELLED' })
    expect(res).toMatchObject({
      ok: false,
      code: 'ILLEGAL_STATE_TRANSITION',
      message: '只有进行中的盘点单可取消，当前状态: CANCELLED',
    })
  })
})

describe('盘点列表本地规则（与后端列表端点逐项同语义，契约 v1.0.19）', () => {
  function header(partial: Partial<StocktakeDetailRecord>): StocktakeDetailRecord {
    return {
      id: 0,
      scopeType: 'PRODUCT',
      status: 'IN_PROGRESS',
      customerId: 11,
      customerCode: '5PAE001',
      warehouseId: 21,
      warehouseCode: 'MUSEZIYING',
      productId: 31,
      sku: 'MUSETESTSKU01',
      locationId: null,
      locationCode: null,
      createdAtIso: '2026-12-08T00:00:00Z',
      lines: [],
      ...partial,
    }
  }
  const listFixture = (): StocktakeDetailRecord[] => [
    header({ id: 1, status: 'COMPLETED', createdAtIso: '2026-12-06T01:00:00Z' }),
    header({
      id: 2,
      scopeType: 'LOCATION',
      productId: null,
      sku: null,
      locationId: 101,
      locationCode: 'MUSEKW01',
      createdAtIso: '2026-12-07T03:00:00Z',
    }),
    header({ id: 3, createdAtIso: '2026-12-08T05:00:00Z' }),
    header({ id: 4, customerId: 12, warehouseId: 99, createdAtIso: '2026-12-08T06:00:00Z' }),
  ]

  it('仓库维度隔离 + id 降序 + 服务端式分页（total 为过滤后全集）', () => {
    const page0 = listStocktakesLocal(listFixture(), { warehouseId: 21, page: 0, size: 2 })
    expect(page0.total).toBe(3)
    expect(page0.items.map((i) => i.id)).toEqual([3, 2])
    const page1 = listStocktakesLocal(listFixture(), { warehouseId: 21, page: 1, size: 2 })
    expect(page1.items.map((i) => i.id)).toEqual([1])
    expect(page1.total).toBe(3)
    // 他仓单不出现在本仓列表（id 4 属仓 99）
    const other = listStocktakesLocal(listFixture(), { warehouseId: 99 })
    expect(other.items.map((i) => i.id)).toEqual([4])
  })

  it('status / scopeType / customerId 等值筛选逐项', () => {
    const all = listFixture()
    expect(
      listStocktakesLocal(all, { warehouseId: 21, status: 'COMPLETED' }).items.map((i) => i.id),
    ).toEqual([1])
    expect(
      listStocktakesLocal(all, { warehouseId: 21, scopeType: 'LOCATION' }).items.map((i) => i.id),
    ).toEqual([2])
    expect(listStocktakesLocal(all, { warehouseId: 21, customerId: 12 }).total).toBe(0)
    expect(
      listStocktakesLocal(all, {
        warehouseId: 21,
        status: 'IN_PROGRESS',
        scopeType: 'PRODUCT',
      }).items.map((i) => i.id),
    ).toEqual([3])
  })

  it('创建时间窗双闭：恰在 from / to 界上的单据命中，窗外不命中', () => {
    const all = listFixture()
    const bounded = listStocktakesLocal(all, {
      warehouseId: 21,
      from: '2026-12-07T03:00:00Z',
      to: '2026-12-08T05:00:00Z',
    })
    expect(bounded.items.map((i) => i.id)).toEqual([3, 2])
    const future = listStocktakesLocal(all, { warehouseId: 21, from: '2027-01-01T00:00:00Z' })
    expect(future.total).toBe(0)
    expect(future.items).toEqual([])
  })

  it('列表项为单头形状：不带 lines 行明细', () => {
    const page = listStocktakesLocal(listFixture(), { warehouseId: 21 })
    expect(page.items[0]).not.toHaveProperty('lines')
    expect(page.items[0]).toMatchObject({ id: 3, status: 'IN_PROGRESS', customerCode: '5PAE001' })
  })
})
