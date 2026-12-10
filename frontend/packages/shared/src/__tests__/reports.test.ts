import { describe, expect, it, vi } from 'vitest'
import {
  createApiClient,
  getOmpAgeAnalysis,
  getOmpInventoryAnalysis,
  getOmsAgeAnalysis,
  getOmsInventoryAnalysis,
  type FetchFn,
  type PeriodAnalysisDto,
} from '../api'
import {
  ageAnalysisLocal,
  buildMockReportDataset,
  MOCK_REPORT_PRODUCTS,
  periodAnalysisLocal,
} from '../reports'

/**
 * 统计分析两报表（统计分析两页接线包 2026-12-10，契约 OMP v1.0.21 /
 * OMS v1.0.18，后端 §63，TC-WP10-005 ★）：
 * - real 四端点路径/参数逐字（OMS 带 account 定范围、不带 customerId；
 *   OMP 筛选可选、缺省不下发）；
 * - mock 本地规则与后端 InventoryReportService 逐项同语义：期间统计
 *   分类映射/期初承接/合计 = 明细之和/负值 anomaly 标记与原因原文/
 *   窗口倒置 400 原文；库龄分段/计量/加权平均/合计勾稽。
 * 演示数据集以固定锚点 2026-12-10 构建（日偏移著录，断言与日期解耦于
 * 运行日）：正品行（期初 20、窗内七类流水齐备）、次品行（退件/移库/
 * 处置）、欧洲仓行、他客户负值脏账行各一。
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

const PERIOD_DTO: PeriodAnalysisDto = {
  rows: [],
  totals: {
    openingQty: 0,
    inboundQty: 0,
    returnQty: 0,
    transferQty: 0,
    outboundQty: 0,
    adjustQty: 0,
    stocktakeQty: 0,
    disposalQty: 0,
    closingQty: 0,
  },
  anomalies: [],
  from: '2026-11-11T00:00:00.000Z',
  to: '2026-12-10T23:59:59.999Z',
}

describe('统计分析 · real 端点（契约 OMP v1.0.21 / OMS v1.0.18）', () => {
  it('OMS 库存分析：路径逐字；account 定范围、窗口与筛选入 query、不带 customerId', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok(PERIOD_DTO)))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    const result = await getOmsInventoryAnalysis(client, 'devcust', {
      from: '2026-11-11T00:00:00.000Z',
      to: '2026-12-10T23:59:59.999Z',
      warehouseId: 21,
      productId: 31,
    })
    expect(result).toEqual(PERIOD_DTO)
    const url = new URL(fetchFn.mock.calls[0]![0])
    expect(url.pathname).toBe('/api/oms/report/inventory-analysis')
    expect(url.searchParams.get('account')).toBe('devcust')
    expect(url.searchParams.get('from')).toBe('2026-11-11T00:00:00.000Z')
    expect(url.searchParams.get('to')).toBe('2026-12-10T23:59:59.999Z')
    expect(url.searchParams.get('warehouseId')).toBe('21')
    expect(url.searchParams.get('productId')).toBe('31')
    expect(url.searchParams.get('customerId')).toBeNull()
    expect(fetchFn.mock.calls[0]![1]?.method).toBe('GET')
  })

  it('OMS 库龄分析：asOf 缺省不下发（后端取当日 UTC）、仅带 account', async () => {
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse(ok({ rows: [], totals: {}, asOf: '2026-12-10' })),
    )
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await getOmsAgeAnalysis(client, 'devcust')
    const url = new URL(fetchFn.mock.calls[0]![0])
    expect(url.pathname).toBe('/api/oms/report/age-analysis')
    expect(url.searchParams.get('account')).toBe('devcust')
    expect(url.searchParams.get('asOf')).toBeNull()
    await getOmsAgeAnalysis(client, 'devcust', { asOf: '2026-12-01', warehouseId: 21 })
    const url2 = new URL(fetchFn.mock.calls[1]![0])
    expect(url2.searchParams.get('asOf')).toBe('2026-12-01')
    expect(url2.searchParams.get('warehouseId')).toBe('21')
  })

  it('OMP 库存分析：路径逐字；客户/仓/产品筛选入 query、缺省不下发', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok(PERIOD_DTO)))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await getOmpInventoryAnalysis(client, {
      from: '2026-11-11T00:00:00.000Z',
      to: '2026-12-10T23:59:59.999Z',
      customerId: 11,
    })
    const url = new URL(fetchFn.mock.calls[0]![0])
    expect(url.pathname).toBe('/api/omp/report/inventory-analysis')
    expect(url.searchParams.get('customerId')).toBe('11')
    expect(url.searchParams.get('warehouseId')).toBeNull()
    expect(url.searchParams.get('productId')).toBeNull()
    expect(url.searchParams.get('account')).toBeNull()
  })

  it('OMP 库龄分析：空筛选裸路径；asOf 与筛选逐字', async () => {
    const fetchFn = vi.fn<FetchFn>(async () =>
      jsonResponse(ok({ rows: [], totals: {}, asOf: '2026-12-10' })),
    )
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await getOmpAgeAnalysis(client)
    expect(fetchFn.mock.calls[0]![0]).toBe('http://api.test/api/omp/report/age-analysis')
    await getOmpAgeAnalysis(client, { asOf: '2026-11-30', customerId: 12, productId: 33 })
    const url = new URL(fetchFn.mock.calls[1]![0])
    expect(url.searchParams.get('asOf')).toBe('2026-11-30')
    expect(url.searchParams.get('customerId')).toBe('12')
    expect(url.searchParams.get('productId')).toBe('33')
  })
})

// ---------------------------------------------------------------------------
// 本地规则（锚点 2026-12-10；默认窗 = 近 30 天 [11-11, 12-10]）
// ---------------------------------------------------------------------------

const dataset = buildMockReportDataset(new Date('2026-12-10T12:00:00.000Z'))
const WIN = { fromIso: '2026-11-11T00:00:00.000Z', toIso: '2026-12-10T23:59:59.999Z' }

describe('期间统计本地规则（与 InventoryReportService 同语义）', () => {
  it('全量：四行分行（正品/次品/欧洲仓/他客户脏账）、逐列值与合计 = 明细之和', () => {
    const result = periodAnalysisLocal(dataset.txs, WIN)
    expect(result.ok).toBe(true)
    const value = result.value!
    expect(value.rows.length).toBe(4)
    const [g1, g2, g4, g3] = value.rows as [
      PeriodAnalysisDto['rows'][number],
      PeriodAnalysisDto['rows'][number],
      PeriodAnalysisDto['rows'][number],
      PeriodAnalysisDto['rows'][number],
    ]
    // 行序：客户/仓/产品/质量（POSITIVE 先于 DEFECTIVE）
    expect([g1.customerId, g1.warehouseId, g1.productId, g1.quality]).toEqual([
      11,
      21,
      31,
      'POSITIVE',
    ])
    expect(g1).toMatchObject({
      openingQty: 20,
      inboundQty: 10,
      returnQty: 3,
      transferQty: -4,
      outboundQty: -6,
      adjustQty: -1,
      stocktakeQty: -2,
      disposalQty: 0,
      closingQty: 20,
      anomaly: false,
    })
    expect([g2.customerId, g2.warehouseId, g2.productId, g2.quality]).toEqual([
      11,
      21,
      31,
      'DEFECTIVE',
    ])
    expect(g2).toMatchObject({
      openingQty: 0,
      inboundQty: 0,
      returnQty: 5,
      transferQty: 4,
      outboundQty: 0,
      adjustQty: 0,
      stocktakeQty: 0,
      disposalQty: -2,
      closingQty: 7,
      anomaly: false,
    })
    expect([g4.customerId, g4.warehouseId, g4.productId]).toEqual([11, 22, 32])
    expect(g4).toMatchObject({ openingQty: 0, inboundQty: 8, outboundQty: -3, closingQty: 5 })
    expect([g3.customerId, g3.warehouseId, g3.productId]).toEqual([12, 21, 33])
    expect(g3).toMatchObject({ openingQty: 0, outboundQty: -5, closingQty: -5, anomaly: true })
    expect(g3.anomalyReasons).toEqual(['期末库存为负（-5）'])
    expect(value.totals).toEqual({
      openingQty: 20,
      inboundQty: 18,
      returnQty: 8,
      transferQty: 0,
      outboundQty: -14,
      adjustQty: -1,
      stocktakeQty: -2,
      disposalQty: -2,
      closingQty: 27,
    })
    // 合计恒等于明细逐列之和（结构性勾稽复核）
    for (const col of [
      'openingQty',
      'inboundQty',
      'returnQty',
      'transferQty',
      'outboundQty',
      'adjustQty',
      'stocktakeQty',
      'disposalQty',
      'closingQty',
    ] as const) {
      expect(value.totals[col]).toBe(value.rows.reduce((s, r) => s + r[col], 0))
    }
    expect(value.anomalies).toEqual([g3])
    expect(value.from).toBe(WIN.fromIso)
    expect(value.to).toBe(WIN.toIso)
  })

  it('全窗（覆盖期初来源流水）：期初归零、入库并入 40 天前上架', () => {
    const result = periodAnalysisLocal(dataset.txs, {
      fromIso: '2026-10-01T00:00:00.000Z',
      toIso: WIN.toIso,
    })
    const g1 = result.value!.rows[0]!
    expect(g1).toMatchObject({ openingQty: 0, inboundQty: 30, closingQty: 20 })
  })

  it('筛选：客户定界（12 只见脏账行）/ 仓库（22 只见欧洲仓行）/ 产品（31 两质量行）', () => {
    const byCustomer = periodAnalysisLocal(dataset.txs, { ...WIN, customerId: 12 })
    expect(byCustomer.value!.rows.length).toBe(1)
    expect(byCustomer.value!.rows[0]).toMatchObject({ customerId: 12, closingQty: -5 })
    expect(byCustomer.value!.totals.closingQty).toBe(-5)
    const byWarehouse = periodAnalysisLocal(dataset.txs, { ...WIN, warehouseId: 22 })
    expect(byWarehouse.value!.rows.length).toBe(1)
    expect(byWarehouse.value!.rows[0]).toMatchObject({ warehouseId: 22, closingQty: 5 })
    const byProduct = periodAnalysisLocal(dataset.txs, { ...WIN, productId: 31 })
    expect(byProduct.value!.rows.length).toBe(2)
    expect(byProduct.value!.totals.closingQty).toBe(27)
  })

  it('窗口后移至流水之后：期初承接期末、脏账行双原因（期初+期末为负）', () => {
    const result = periodAnalysisLocal(dataset.txs, {
      fromIso: '2026-12-11T00:00:00.000Z',
      toIso: '2026-12-12T23:59:59.999Z',
    })
    const rows = result.value!.rows
    expect(rows.length).toBe(4)
    const g3 = rows.find((r) => r.customerId === 12)!
    expect(g3).toMatchObject({ openingQty: -5, closingQty: -5, anomaly: true })
    expect(g3.anomalyReasons).toEqual(['期初库存为负（-5）', '期末库存为负（-5）'])
    const g1 = rows.find((r) => r.productId === 31 && r.quality === 'POSITIVE')!
    expect(g1).toMatchObject({ openingQty: 20, closingQty: 20, inboundQty: 0 })
  })

  it('窗口倒置：ok=false + 后端原文（VALIDATION_FAILED）', () => {
    const result = periodAnalysisLocal(dataset.txs, {
      fromIso: '2026-12-10T00:00:00.000Z',
      toIso: '2026-12-01T00:00:00.000Z',
    })
    expect(result.ok).toBe(false)
    expect(result.code).toBe('VALIDATION_FAILED')
    expect(result.message).toBe('统计窗口非法：from / to 必填且 to 不得早于 from')
    expect(result.value).toBeUndefined()
  })
})

describe('库龄分析本地规则（与 InventoryReportService 同语义）', () => {
  it('全量（asOf = 锚点日）：三行分段/计量/加权逐项 + 合计勾稽', () => {
    const value = ageAnalysisLocal(dataset.batches, MOCK_REPORT_PRODUCTS, { asOf: '2026-12-10' })
    expect(value.asOf).toBe('2026-12-10')
    expect(value.rows.length).toBe(3)
    const [g1, g2, g4] = value.rows as [
      (typeof value.rows)[number],
      (typeof value.rows)[number],
      (typeof value.rows)[number],
    ]
    expect(g1).toMatchObject({
      customerId: 11,
      productId: 31,
      quality: 'POSITIVE',
      bucket0To30: 12,
      bucket31To60: 8,
      bucket61To90: 0,
      bucket91To180: 0,
      bucketOver180: 0,
      totalQty: 20,
      totalWeightKg: 10,
      totalVolumeCbm: 0.008,
      totalDeclaredAmount: 200,
      averageAgeDays: 23,
      anomaly: false,
    })
    expect(g2).toMatchObject({
      quality: 'DEFECTIVE',
      bucket0To30: 3,
      bucket31To60: 4,
      totalQty: 7,
      totalWeightKg: 3.5,
      totalVolumeCbm: 0.0028,
      totalDeclaredAmount: 70,
      averageAgeDays: 28.14,
    })
    expect(g4).toMatchObject({
      warehouseId: 22,
      productId: 32,
      bucket91To180: 5,
      totalQty: 5,
      totalWeightKg: 25,
      totalVolumeCbm: 5,
      totalDeclaredAmount: 250,
      averageAgeDays: 101,
    })
    expect(value.totals).toEqual({
      bucket0To30: 15,
      bucket31To60: 12,
      bucket61To90: 0,
      bucket91To180: 5,
      bucketOver180: 0,
      totalQty: 32,
      totalWeightKg: 38.5,
      totalVolumeCbm: 5.0108,
      totalDeclaredAmount: 520,
      averageAgeDays: 36.31,
    })
    // 与期间统计期末勾稽：库龄合计件数 = 同窗期间统计在库分组期末之和（正品 20 + 次品 7 + 欧洲仓 5）
    const period = periodAnalysisLocal(dataset.txs, WIN)
    const closingSum = period
      .value!.rows.filter((r) => r.customerId === 11)
      .reduce((s, r) => s + r.closingQty, 0)
    expect(value.totals.totalQty).toBe(closingSum)
  })

  it('asOf 前移：未来批次跳过、段位随库龄重算（30 天整落 0~30 段）', () => {
    const value = ageAnalysisLocal(dataset.batches, MOCK_REPORT_PRODUCTS, { asOf: '2026-11-29' })
    expect(value.rows.length).toBe(3)
    const g1 = value.rows.find((r) => r.productId === 31 && r.quality === 'POSITIVE')!
    // 11-30 批次（asOf 之后）跳过；10-31 批次库龄恰 30 天 → 0~30 段
    expect(g1).toMatchObject({ bucket0To30: 8, bucket31To60: 0, totalQty: 8 })
    const g4 = value.rows.find((r) => r.productId === 32)!
    // 09-01 批次库龄 90 天 → 61~90 段
    expect(g4).toMatchObject({ bucket61To90: 5, bucket91To180: 0, totalQty: 5 })
    expect(value.totals.totalQty).toBe(17)
  })

  it('筛选：客户 12 无在库批次（脏账行不入批次统计）→ 空集 + 合计全零', () => {
    const value = ageAnalysisLocal(dataset.batches, MOCK_REPORT_PRODUCTS, {
      asOf: '2026-12-10',
      customerId: 12,
    })
    expect(value.rows).toEqual([])
    expect(value.totals.totalQty).toBe(0)
    expect(value.totals.averageAgeDays).toBe(0)
  })
})
